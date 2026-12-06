package dev.vis.booru.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.util.Locale
import java.util.TimeZone

/**
 * Philomena boorus (Derpibooru, Furbooru, Ponybooru). Their tags contain spaces ("pinkie pie") and
 * searches are comma separated, so the app keeps tags in the usual underscore form and converts
 * at the edge: `pinkie_pie -explicit` → `pinkie pie, -explicit`.
 */
internal class Philomena(private val api: BooruApi) {

    suspend fun page(source: Source, query: String, cursor: String?, limit: Int): PostPage {
        val page = cursor?.toIntOrNull() ?: 1
        var sort = ""
        val terms = mutableListOf<String>()
        query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { t ->
            val low = t.lowercase()
            when {
                low.startsWith("order:") || low.startsWith("sort:") -> sort = when (low.substringAfter(':').substringBefore(':')) {
                    "score" -> "&sf=score&sd=desc"
                    "random" -> "&sf=random"
                    "favcount", "faves" -> "&sf=faves&sd=desc"
                    "id_asc", "id" -> "&sf=id&sd=asc"
                    else -> ""
                }
                else -> terms += t.replace('_', ' ')
            }
        }
        val q = BooruApi.enc(terms.joinToString(", ").ifEmpty { "*" })
        val key = if (source.apiKey.isNotBlank()) "&key=${BooruApi.enc(source.apiKey)}" else ""
        val url = "${source.apiUrl}/api/v1/json/search/images?q=$q&page=$page&per_page=${limit.coerceAtMost(50)}$sort$key"
        val root = AppJson.parseToJsonElement(api.get(source, url)) as? JsonObject
            ?: throw ApiException("Unexpected response from ${source.name}")
        root.str("error")?.let { throw ApiException(it) }
        val images = (root["images"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        // Only an empty page ends it; hidden or duplicate images make pages come back short.
        return PostPage(images.mapNotNull { parse(source, it) }, if (images.isEmpty()) null else "${page + 1}")
    }

    private fun parse(src: Source, o: JsonObject): Post? {
        val id = o.long("id") ?: return null
        if (o.bool("hidden_from_users") == true || o.str("duplicate_of") != null) return null
        val reps = o.obj("representations") ?: return null
        val format = o.str("format")?.lowercase()
        val video = format == "webm" || format == "mp4"
        // Video thumbnails are webm too; the CDN also has gif/mp4 renditions next to them.
        fun still(url: String?) = if (video) url?.replace(Regex("\\.webm$"), ".gif") else url
        val full = reps.str("full")
        val tags = (o["tags"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.map { it.replace(' ', '_') }
        val groups = tags.groupBy { t ->
            when {
                t.startsWith("artist:") -> TagCategory.ARTIST
                t.startsWith("oc:") -> TagCategory.CHARACTER
                t in RATING_TAGS || t.contains(':') -> TagCategory.META
                else -> TagCategory.GENERAL
            }
        }.toSortedMap(compareBy { it.ordinal })
        return Post(
            sourceId = src.id, id = id,
            previewUrl = still(reps.str("thumb")),
            sampleUrl = if (video) null else reps.str("large") ?: reps.str("medium"),
            fileUrl = full,
            videoUrl = if (format == "webm") full?.replace(Regex("\\.webm$"), ".mp4") else null,
            width = o.int("width") ?: 0, height = o.int("height") ?: 0,
            rating = when {
                "explicit" in tags -> Rating.EXPLICIT
                "questionable" in tags -> Rating.QUESTIONABLE
                "suggestive" in tags -> Rating.SENSITIVE
                "safe" in tags -> Rating.GENERAL
                else -> Rating.UNKNOWN
            },
            score = o.int("score"), favCount = o.int("faves"),
            tags = tags, tagGroups = groups.ifEmpty { null },
            source = o.str("source_url"), ext = format, fileSize = o.long("size"),
            createdAt = o.str("created_at")?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() },
        )
    }

    suspend fun autocomplete(source: Source, term: String): List<TagSuggestion> {
        val q = BooruApi.enc(term.replace('_', ' ') + "*")
        val root = AppJson.parseToJsonElement(api.get(source, "${source.apiUrl}/api/v1/json/search/tags?q=$q&per_page=12&sf=images&sd=desc")) as? JsonObject
            ?: return emptyList()
        return (root["tags"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { t ->
            val name = t.str("name") ?: return@mapNotNull null
            val cat = when (t.str("category")) {
                "character", "oc" -> TagCategory.CHARACTER
                "origin" -> TagCategory.ARTIST
                "species" -> TagCategory.SPECIES
                "rating", "error", "spoiler" -> TagCategory.META
                "content-official", "content-fanmade" -> TagCategory.COPYRIGHT
                else -> TagCategory.GENERAL
            }
            TagSuggestion(name.replace(' ', '_'), t.int("images"), cat)
        }
    }

    companion object {
        private val RATING_TAGS = setOf("safe", "suggestive", "questionable", "explicit", "semi-grimdark", "grimdark", "grotesque")
    }
}

/** Shimmie2 boorus (Rule34.paheal) through the Danbooru 1 style XML API every Shimmie site has. */
internal class Shimmie(private val api: BooruApi) {

    suspend fun page(source: Source, query: String, cursor: String?, limit: Int): PostPage {
        val page = cursor?.toIntOrNull() ?: 1
        // Shimmie spells metatags with "=" (id=123); accept the id:123 the rest of the app uses.
        val tags = query.trim().split(Regex("\\s+")).joinToString(" ") { if (it.startsWith("id:")) "id=" + it.removePrefix("id:") else it }
        val url = "${source.apiUrl}/api/danbooru/find_posts?tags=${BooruApi.enc(tags)}&page=$page&limit=$limit"
        val xml = api.get(source, url)
        val items = POST.findAll(xml).map { m -> ATTR.findAll(m.value).associate { it.groupValues[1] to unescape(it.groupValues[2].ifEmpty { it.groupValues[3] }) } }.toList()
        val posts = items.mapNotNull { a ->
            val id = a["id"]?.toLongOrNull() ?: return@mapNotNull null
            val file = a["file_url"]?.ifBlank { null }
            val ext = a["file_name"]?.substringAfterLast('.', "")?.lowercase()?.ifBlank { null }
            Post(
                sourceId = source.id, id = id,
                previewUrl = a["preview_url"]?.ifBlank { null } ?: file, sampleUrl = null, fileUrl = file,
                width = a["width"]?.toIntOrNull() ?: 0, height = a["height"]?.toIntOrNull() ?: 0,
                rating = when (a["rating"]) { "s" -> Rating.GENERAL; "q" -> Rating.QUESTIONABLE; "e" -> Rating.EXPLICIT; else -> Rating.UNKNOWN },
                score = a["score"]?.toIntOrNull(),
                tags = a["tags"].orEmpty().split(' ').filter { it.isNotBlank() },
                source = a["source"]?.ifBlank { null }, md5 = a["md5"], ext = ext,
                createdAt = a["date"]?.let(::parseDate),
            )
        }
        return PostPage(posts, if (items.isEmpty()) null else "${page + 1}")
    }

    /** `{"Pokemon": {"newtag": "Porkyman", "count": 1}, "pokemon_go": 12}`: aliases point at their real tag. */
    suspend fun autocomplete(source: Source, term: String): List<TagSuggestion> {
        val root = AppJson.parseToJsonElement(api.get(source, "${source.apiUrl}/api/internal/autocomplete?s=${BooruApi.enc(term)}")) as? JsonObject
            ?: return emptyList()
        return root.entries.map { (name, v) ->
            when (v) {
                is JsonObject -> TagSuggestion(v.str("newtag") ?: name, v.int("count"), null)
                else -> TagSuggestion(name, (v as? JsonPrimitive)?.contentOrNull?.toIntOrNull(), null)
            }
        }.distinctBy { it.name.lowercase() }.take(12)
    }

    private fun parseDate(s: String): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time / 1000
    }.getOrNull()

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&apos;", "'").replace("&#039;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    companion object {
        private val POST = Regex("<post\\s[^>]*>")
        private val ATTR = Regex("(\\w+)=(?:'([^']*)'|\"([^\"]*)\")")
    }
}

/** A [ApiType.CUSTOM] site: everything comes from the site's [CustomApi] description. */
internal class Custom(private val api: BooruApi) {

    suspend fun page(source: Source, query: String, cursor: String?, limit: Int): PostPage {
        val c = source.custom ?: throw ApiException("${source.name} has no API settings yet. Edit the site to fill them in.")
        val page = cursor?.toIntOrNull() ?: 0
        val body = api.get(source, CustomApi.fill(c.postsUrl, source, tags = query, page = page, limit = limit))
        AutoSetup.notJson(body)?.let { throw ApiException("$it.") } // XML; web pages are caught in BooruApi.get
        val root = runCatching { AppJson.parseToJsonElement(body) }.getOrElse { throw ApiException("${source.name} didn't send JSON: ${body.trim().take(80)}") }
        if (root is JsonObject && (root.str("success") == "false" || root.str("error") != null)) {
            throw ApiException(root.str("message") ?: root.str("reason") ?: root.str("error") ?: "Request failed")
        }
        // A bare list counts too: Gelbooru.com wraps posts in {"post": [...]}, Safebooru doesn't.
        val items = when (val list = at(root, c.postsPath) ?: root.takeIf { it is JsonArray }) {
            is JsonArray -> list.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(list) // some APIs return a lone post unwrapped
            else -> emptyList()
        }
        val posts = items.mapNotNull { parse(source, c, it) }
        // Only an empty page ends it; short pages happen when a site hides posts.
        return PostPage(posts, if (items.isEmpty()) null else "${page + 1}")
    }

    private fun parse(src: Source, c: CustomApi, o: JsonObject): Post? {
        fun s(path: String) = if (path.isBlank()) null else (at(o, path) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
        fun url(path: String) = s(path)?.let {
            when {
                it.startsWith("//") -> "https:$it"
                it.startsWith("/") -> src.apiUrl + it
                else -> it
            }
        }
        val id = s(c.idField)?.toLongOrNull() ?: return null
        val file = url(c.fileField)
        val preview = url(c.previewField) ?: url(c.sampleField) ?: file
        if (file == null && preview == null) return null
        val (tags, ownGroups) = tags(at(o, c.tagsField))
        val groups = ownGroups ?: postTagGroups(o, tags)
        val rating = s(c.ratingField)?.lowercase()
        return Post(
            sourceId = src.id, id = id,
            previewUrl = preview, sampleUrl = url(c.sampleField), fileUrl = file,
            width = s(c.widthField)?.toDoubleOrNull()?.toInt() ?: 0,
            height = s(c.heightField)?.toDoubleOrNull()?.toInt() ?: 0,
            rating = when (rating) {
                "g", "general", "s", "safe" -> Rating.GENERAL
                "sensitive" -> Rating.SENSITIVE
                "q", "questionable" -> Rating.QUESTIONABLE
                "e", "explicit" -> Rating.EXPLICIT
                else -> Rating.UNKNOWN
            },
            score = s(c.scoreField)?.toDoubleOrNull()?.toInt(),
            tags = tags, tagGroups = groups,
            source = s(c.sourceField), md5 = s(c.md5Field),
            ext = s(c.extField) ?: file?.substringBefore('?')?.substringAfterLast('.', "")?.ifBlank { null },
            createdAt = s(c.createdField)?.let { v ->
                v.toLongOrNull() ?: runCatching { OffsetDateTime.parse(v).toEpochSecond() }.getOrNull()
            },
        )
    }

    /**
     * Categories a post carries next to a flat tag list, in the shapes booru software uses:
     *  - Danbooru and its forks: `tag_string_artist`, `tag_string_character`, … (also `tags_artist`, …).
     *  - Gelbooru 0.2 forks asked with `fields=tag_info`: `tag_info: [{"tag", "type"}]`.
     * Tags not named in any category stay general. Null when the post has none of these.
     */
    internal fun postTagGroups(o: JsonObject, tags: List<String>): Map<TagCategory, List<String>>? {
        val types = HashMap<String, TagCategory>()
        for ((k, v) in o) {
            val cat = SPLIT_KEY.matchEntire(k)?.groupValues?.get(1) ?: continue
            val names = when (v) {
                is JsonPrimitive -> v.contentOrNull.orEmpty().split(' ')
                is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                else -> emptyList()
            }
            names.filter { it.isNotBlank() }.forEach { types[it.replace(' ', '_').lowercase()] = category(cat) }
        }
        (o["tag_info"] as? JsonArray)?.forEach { e ->
            val t = e as? JsonObject ?: return@forEach
            val name = t.str("tag") ?: t.str("name") ?: return@forEach
            types[name.replace(' ', '_').lowercase()] = typeCategory(t.str("type") ?: t.str("category"))
        }
        if (types.isEmpty() || types.values.all { it == TagCategory.GENERAL }) return null
        // Some sites leave the general tags out of the main list; take every tag the categories name.
        val all = (tags + types.keys.filter { k -> tags.none { it.lowercase() == k } }).distinct()
        return all.groupBy { types[it.lowercase()] ?: TagCategory.GENERAL }.toSortedMap(compareBy { it.ordinal })
    }

    /** A tag type by name or by number (Danbooru / Gelbooru numbering: 0 general, 1 artist, 3 copyright, 4 character, 5 meta). */
    private fun typeCategory(t: String?) = when (t?.lowercase()?.trim()) {
        null, "", "0", "general", "tag" -> TagCategory.GENERAL
        "1" -> TagCategory.ARTIST
        "3" -> TagCategory.COPYRIGHT
        "4" -> TagCategory.CHARACTER
        "5" -> TagCategory.META
        "6" -> TagCategory.OTHER
        else -> category(t)
    }

    /** Tags as a space separated string, an array of names (or of {name, type} objects), or an object of arrays keyed by category. */
    private fun tags(el: kotlinx.serialization.json.JsonElement?): Pair<List<String>, Map<TagCategory, List<String>>?> = when (el) {
        is JsonPrimitive -> (el.contentOrNull.orEmpty().split(' ').filter { it.isNotBlank() }) to null
        is JsonArray -> {
            // Objects may carry their type: Sankaku-style {"name", "type"}, Szurubooru-style {"names": [...], "category"}.
            val entries = el.mapNotNull { e ->
                (e as? JsonPrimitive)?.contentOrNull?.let { it to null }
                    ?: (e as? JsonObject)?.let { t ->
                        val name = t.str("name") ?: t.str("tag") ?: ((t["names"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull
                        name?.let { it to (t.str("category") ?: t.str("type") ?: t.str("tag_type")) }
                    }
            }.map { (n, type) -> n.replace(' ', '_') to type }
            val names = entries.map { it.first }
            val groups = if (entries.any { it.second != null })
                entries.groupBy({ typeCategory(it.second) }, { it.first }).toSortedMap(compareBy { it.ordinal })
            else null
            names to groups?.takeIf { g -> g.keys.any { it != TagCategory.GENERAL } }
        }
        is JsonObject -> {
            val groups = el.entries.mapNotNull { (k, v) ->
                val names = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                if (names.isEmpty()) null else category(k) to names
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.flatten() }.toSortedMap(compareBy { it.ordinal })
            groups.values.flatten() to groups.ifEmpty { null }
        }
        else -> emptyList<String>() to null
    }

    private fun category(k: String) = when (k.lowercase()) {
        "artist", "artists" -> TagCategory.ARTIST
        "copyright", "copyrights", "series" -> TagCategory.COPYRIGHT
        "character", "characters" -> TagCategory.CHARACTER
        "species" -> TagCategory.SPECIES
        "meta", "metadata" -> TagCategory.META
        "general", "tags" -> TagCategory.GENERAL
        else -> TagCategory.OTHER
    }

    suspend fun autocomplete(source: Source, term: String): List<TagSuggestion> {
        val c = source.custom ?: return emptyList()
        if (c.autocompleteUrl.isBlank()) return emptyList()
        val root = AppJson.parseToJsonElement(api.get(source, CustomApi.fill(c.autocompleteUrl, source, term = term)))
        val list = at(root, c.autocompletePath) as? JsonArray ?: return emptyList()
        return list.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val name = (at(o, c.autocompleteNameField) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val count = if (c.autocompleteCountField.isBlank()) null else (at(o, c.autocompleteCountField) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()
            TagSuggestion(name.replace(' ', '_'), count, null)
        }.take(12)
    }

    companion object {
        /** Danbooru-style per-category tag fields: `tag_string_artist`, `tags_character`, … */
        private val SPLIT_KEY = Regex("""(?:tag_string|tags?)_(artist|copyright|character|species|general|meta|metadata|lore|series|model)""")

        /** Follow a dot path ("file.url", "media.0.src"); a blank path is the element itself. */
        fun at(el: kotlinx.serialization.json.JsonElement?, path: String): kotlinx.serialization.json.JsonElement? {
            var cur = el
            for (part in path.split('.').filter { it.isNotBlank() }) {
                cur = when (cur) {
                    is JsonObject -> cur[part]
                    is JsonArray -> part.toIntOrNull()?.let { cur.getOrNull(it) }
                    else -> null
                } ?: return null
            }
            return cur
        }
    }
}
