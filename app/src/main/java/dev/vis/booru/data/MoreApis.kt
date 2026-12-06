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
