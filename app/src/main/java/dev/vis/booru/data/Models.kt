package dev.vis.booru.data

import kotlinx.serialization.Serializable
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/** The API families the boorus we support speak. */
@Serializable
enum class ApiType(val label: String) {
    GELBOORU("Gelbooru 0.2"),
    DANBOORU("Danbooru"),
    E621("e621"),
    MOEBOORU("Moebooru"),
    NOZOMI("Nozomi"),
    /** Derpibooru, Furbooru, Ponybooru… Tags have spaces and are comma separated in searches. */
    PHILOMENA("Philomena"),
    /** Shimmie2 (Rule34.paheal) through its Danbooru-style XML API. */
    SHIMMIE("Shimmie"),
    /** Anything else with a JSON API: URL templates and field paths are set per site ([CustomApi]). */
    CUSTOM("Custom");

    /** Meta tag that sorts by score / randomly on this API family (Nozomi only knows "popular"). */
    val scoreSort get() = when (this) { GELBOORU -> "sort:score"; NOZOMI -> "order:popular"; SHIMMIE -> "order:score_desc"; else -> "order:score" }
    val randomSort get() = if (this == GELBOORU) "sort:random" else "order:random"

    /** e621 refuses autocomplete for fewer than 3 characters. */
    val minAutocomplete get() = if (this == E621) 3 else 1

    val userLabel get() = when (this) {
        GELBOORU -> "User ID"
        DANBOORU, E621, MOEBOORU, NOZOMI, PHILOMENA, SHIMMIE, CUSTOM -> "Username"
    }
    val keyLabel get() = when (this) {
        MOEBOORU -> "Password hash"
        else -> "API key"
    }
}

@Serializable
enum class Rating(val short: String, val label: String) {
    GENERAL("G", "General"),
    SENSITIVE("S", "Sensitive"),
    QUESTIONABLE("Q", "Questionable"),
    EXPLICIT("E", "Explicit"),
    UNKNOWN("?", "Unknown");

    val nsfw get() = this == QUESTIONABLE || this == EXPLICIT
}

@Serializable
enum class TagCategory(val label: String) {
    ARTIST("Artist"),
    COPYRIGHT("Copyright"),
    CHARACTER("Character"),
    SPECIES("Species"),
    GENERAL("General"),
    META("Meta"),
    OTHER("Other"),
}

/** A booru the app can talk to. Presets ship with the app; users can add their own. */
@Serializable
data class Source(
    val id: String,
    val name: String,
    val type: ApiType,
    /** Base URL the API lives on (no trailing slash). */
    val apiUrl: String,
    /** Base URL of the website for "open in browser"; defaults to [apiUrl]. */
    val webUrl: String = "",
    val user: String = "",
    val apiKey: String = "",
    /** Hint shown when the site needs an account before the API answers. */
    val needsAuth: Boolean = false,
    /** Switched-off sites stay in the list but are left out of browsing and Everything. */
    val enabled: Boolean = true,
    /** How to talk to a [ApiType.CUSTOM] site. */
    val custom: CustomApi? = null,
) {
    val web: String get() = webUrl.ifBlank { apiUrl }
    val host: String get() = runCatching { java.net.URI(web).host }.getOrNull()?.removePrefix("www.") ?: web
    val hasAuth: Boolean get() = user.isNotBlank() && apiKey.isNotBlank()

    fun postPageUrl(id: Long): String = when (type) {
        ApiType.GELBOORU -> "$web/index.php?page=post&s=view&id=$id"
        ApiType.DANBOORU, ApiType.E621 -> "$web/posts/$id"
        ApiType.MOEBOORU -> "$web/post/show/$id"
        ApiType.NOZOMI -> "$web/post/$id.html"
        ApiType.PHILOMENA -> "$web/images/$id"
        ApiType.SHIMMIE -> "$web/post/view/$id"
        ApiType.CUSTOM -> custom?.let { CustomApi.fill(CustomApi.webPage(it.postPage, it.postsUrl), this, id = id.toString()) } ?: web
    }

    /** The site's own icon; the avatar falls back to a monogram when it doesn't load. */
    val faviconUrl: String get() = "$web/favicon.ico"

    /** Where to get an API key for this site, if we know. */
    val keyHelpUrl: String? get() = when {
        host.contains("rule34.xxx") -> "https://rule34.xxx/index.php?page=account&s=options"
        host.contains("gelbooru.com") -> "https://gelbooru.com/index.php?page=account&s=options"
        type == ApiType.DANBOORU -> "$web/profile"
        type == ApiType.E621 -> "$web/users/home"
        type == ApiType.PHILOMENA -> "$web/registrations/edit"
        else -> null
    }
}

/**
 * A site described by hand. URL templates take placeholders:
 *   {base} the API base URL, {web} the website URL, {tags} the search (joined with [tagSeparator]),
 *   {page} the page number (counting from [firstPage]), {limit} posts per page, {offset} posts to skip,
 *   {user} / {key} your account, {term} the text being autocompleted, {id} a post ID.
 * Field paths are dot separated and may index arrays: `posts`, `file.url`, `media.0.src`.
 */
@Serializable
data class CustomApi(
    val postsUrl: String = "{base}/posts.json?tags={tags}&page={page}&limit={limit}",
    val tagSeparator: String = " ",
    val firstPage: Int = 1,
    /** Where the list of posts is in the response; blank when the response is the list itself. */
    val postsPath: String = "",
    val idField: String = "id",
    val fileField: String = "file_url",
    val sampleField: String = "sample_url",
    val previewField: String = "preview_url",
    /** A space separated string, an array of names, or an object of arrays by category. */
    val tagsField: String = "tags",
    val widthField: String = "width",
    val heightField: String = "height",
    val ratingField: String = "rating",
    val scoreField: String = "score",
    val md5Field: String = "md5",
    val extField: String = "",
    val sourceField: String = "source",
    val createdField: String = "created_at",
    val autocompleteUrl: String = "",
    val autocompletePath: String = "",
    val autocompleteNameField: String = "name",
    val autocompleteCountField: String = "post_count",
    val postPage: String = "{web}/posts/{id}",
    /** Send the account as HTTP Basic auth instead of (or as well as) URL parameters. */
    val basicAuth: Boolean = false,
) {
    companion object {
        /** Expand a URL template; values are URL-encoded. */
        fun fill(template: String, s: Source, tags: String = "", page: Int = 0, limit: Int = 0, term: String = "", id: String = ""): String {
            val c = s.custom ?: CustomApi()
            fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
            val joined = tags.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(c.tagSeparator)
            return template
                .replace("{base}", s.apiUrl).replace("{web}", s.web)
                .replace("{tags}", enc(joined)).replace("{page}", "${page + c.firstPage}")
                .replace("{limit}", "$limit").replace("{offset}", "${page * limit}")
                .replace("{user}", enc(s.user)).replace("{key}", enc(s.apiKey))
                .replace("{term}", enc(term)).replace("{id}", enc(id))
        }

        /**
         * A post page template that opens the website, not the API. The AI (and people) often copy the
         * API's form, like `{base}/posts/{id}.json` or `.../index.php?page=dapi&...`, which shows raw JSON
         * in the browser. Strip the data format, point it at {web}, and when it is still an API address
         * (or has no {id}) use the page the site's software normally has, judged from [postsUrl].
         */
        fun webPage(template: String, postsUrl: String = ""): String {
            var t = template.trim().replace("{base}", "{web}")
            // A data format: "/posts/{id}.json", "?format=json", "&json=1", "&api_version=2".
            t = t.replace(Regex("""\.(json|xml)(?=$|[?#])""", RegexOption.IGNORE_CASE), "")
            t = t.replace(Regex("""([?&])(format=(json|xml)|json=1|api_version=\d+)(&|$)""", RegexOption.IGNORE_CASE)) { m ->
                if (m.groupValues[4] == "&") m.groupValues[1] else ""
            }.trimEnd('?', '&')
            val api = Regex("""page=dapi|/api/|/api$|\.json|\.xml""", RegexOption.IGNORE_CASE).containsMatchIn(t)
            if (t.isNotBlank() && "{id}" in t && !api) return t
            val p = postsUrl.lowercase()
            return when {
                "page=dapi" in p -> "{web}/index.php?page=post&s=view&id={id}"
                "/post.json" in p || "/post/index" in p -> "{web}/post/show/{id}"
                "/api/v1/json" in p -> "{web}/images/{id}"
                "/api/danbooru" in p -> "{web}/post/view/{id}"
                else -> "{web}/posts/{id}"
            }
        }

        /** Starting points for common software, so only the address needs changing. */
        val templates: List<Pair<String, CustomApi>> = listOf(
            "Danbooru-like" to CustomApi(
                sampleField = "large_file_url", previewField = "preview_file_url", tagsField = "tag_string",
                widthField = "image_width", heightField = "image_height", extField = "file_ext",
                autocompleteUrl = "{base}/tags.json?search[name_matches]={term}*&search[order]=count&limit=12",
            ),
            "Gelbooru-like" to CustomApi(
                postsUrl = "{base}/index.php?page=dapi&s=post&q=index&json=1&tags={tags}&pid={page}&limit={limit}&fields=tag_info",
                firstPage = 0, postsPath = "post", md5Field = "hash", createdField = "",
                autocompleteUrl = "{base}/autocomplete.php?q={term}", autocompleteNameField = "value", autocompleteCountField = "",
                postPage = "{web}/index.php?page=post&s=view&id={id}",
            ),
            "Moebooru-like" to CustomApi(
                postsUrl = "{base}/post.json?tags={tags}&page={page}&limit={limit}", sampleField = "sample_url",
                autocompleteUrl = "{base}/tag.json?name={term}*&order=count&limit=12", autocompleteCountField = "count",
                postPage = "{web}/post/show/{id}", createdField = "",
            ),
            "e621-like" to CustomApi(
                // Current e621 layout; older forks wrap the list in "posts", which is found either way.
                postsPath = "posts", fileField = "files.original.url", sampleField = "files.sample.jpg", previewField = "files.preview.jpg",
                widthField = "files.original.width", heightField = "files.original.height", scoreField = "stats.score.total",
                md5Field = "files.meta.md5", extField = "files.meta.ext", sourceField = "sources.0",
                autocompleteUrl = "{base}/tags/autocomplete.json?search[name_matches]={term}",
            ),
        )
    }
}

@Serializable
data class Post(
    val sourceId: String,
    val id: Long,
    val previewUrl: String? = null,
    val sampleUrl: String? = null,
    val fileUrl: String? = null,
    /** Playable video when it differs from [fileUrl] (e.g. e621's mp4 variant of a webm). */
    val videoUrl: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val rating: Rating = Rating.UNKNOWN,
    val score: Int? = null,
    val favCount: Int? = null,
    val tags: List<String> = emptyList(),
    /** Tags split by category when the API tells us; null when it only gives a flat list. */
    val tagGroups: Map<TagCategory, List<String>>? = null,
    val source: String? = null,
    val md5: String? = null,
    val ext: String? = null,
    val fileSize: Long? = null,
    /** Epoch seconds. */
    val createdAt: Long? = null,
) {
    val key: String get() = "$sourceId:$id"

    val extension: String
        get() = (ext ?: fileUrl?.substringBefore('?')?.substringAfterLast('.', "") ?: "").lowercase()

    val isVideo: Boolean get() = extension in VIDEO_EXT
    val isGif: Boolean get() = extension == "gif"
    val isAnimated: Boolean get() = isVideo || isGif || "animated" in tags

    /** Made or assisted by an image generator, by whichever tag the site uses for it. */
    val isAi: Boolean get() = tags.any { isAiTag(it) }

    val aspect: Float get() = if (width > 0 && height > 0) (width.toFloat() / height).coerceIn(0.33f, 3f) else 1f

    val artists: List<String>
        get() = tagGroups?.get(TagCategory.ARTIST).orEmpty()
            .filterNot { it in IGNORED_ARTIST_TAGS }
            // Philomena namespaces artists ("artist:name"); file names and metadata want just the name.
            .map { it.removePrefix("artist:") }

    /** This post with [names] (tags of its own) counted as its artists, whatever group they were in. */
    fun withArtistTags(names: Collection<String>): Post {
        val found = names.toSet()
        if (found.isEmpty()) return this
        val groups = tagGroups ?: mapOf(TagCategory.GENERAL to tags)
        val rest = groups.mapValues { (category, list) -> if (category == TagCategory.ARTIST) list else list.filterNot { it in found } }
        val sorted = rest + (TagCategory.ARTIST to (groups[TagCategory.ARTIST].orEmpty() + found).distinct())
        return copy(tagGroups = sorted.filterValues { it.isNotEmpty() }.toSortedMap(compareBy { it.ordinal }))
    }

    /** URL to show in the viewer for an image post. Animated GIFs always use the original. */
    fun viewerUrl(original: Boolean): String? = when {
        isGif -> fileUrl ?: sampleUrl
        original -> fileUrl ?: sampleUrl ?: previewUrl
        else -> sampleUrl ?: fileUrl ?: previewUrl
    }

    fun playableUrl(): String? = videoUrl ?: fileUrl

    companion object {
        val VIDEO_EXT = setOf("mp4", "webm", "mov", "m4v", "mkv")

        /**
         * Danbooru/yande.re use "ai-generated", Gelbooru-likes and e621 "ai_generated"; some add
         * the tool's name instead or as well.
         */
        private val AI_TAGS = setOf(
            "ai_generated", "ai_assisted", "ai_art", "ai_created", "ai_image", "ai_artwork", "ai_upscaled",
            "stable_diffusion", "novelai", "nai_diffusion", "midjourney", "dall-e", "dall_e", "niji_journey",
        )

        fun isAiTag(tag: String): Boolean {
            val t = tag.lowercase().replace('-', '_').replace(' ', '_')
            return t in AI_TAGS || t.startsWith("ai_generated") || t.startsWith("ai_assisted")
        }
        private val IGNORED_ARTIST_TAGS = setOf("artist_request", "unknown_artist", "anonymous_artist", "conditional_dnp", "sound_warning", "third-party_edit", "avoid_posting")
    }
}

@Serializable
data class Favorite(val post: Post, val addedAt: Long)

@Serializable
data class SavedSearch(val sourceId: String, val query: String, val time: Long = System.currentTimeMillis())

data class TagSuggestion(val name: String, val count: Int?, val category: TagCategory?)

open class ApiException(message: String, val needsAuth: Boolean = false) : Exception(message)

/** The site sent a web page (bot check, sign-in wall) where API data should be; [url] is the address that did it. */
class WebPageException(message: String, val url: String) : ApiException(message)

/** The sites the app ships with. IDs are stable; settings refer to them. */
object Presets {
    val all: List<Source> = listOf(
        Source("rule34", "Rule34", ApiType.GELBOORU, "https://api.rule34.xxx", "https://rule34.xxx", needsAuth = true),
        Source("gelbooru", "Gelbooru", ApiType.GELBOORU, "https://gelbooru.com", needsAuth = true),
        Source("safebooru", "Safebooru", ApiType.GELBOORU, "https://safebooru.org"),
        Source("danbooru", "Danbooru", ApiType.DANBOORU, "https://danbooru.donmai.us"),
        Source("e621", "e621", ApiType.E621, "https://e621.net"),
        Source("e926", "e926", ApiType.E621, "https://e926.net"),
        Source("yandere", "yande.re", ApiType.MOEBOORU, "https://yande.re"),
        Source("konachan", "Konachan", ApiType.MOEBOORU, "https://konachan.com"),
        Source("xbooru", "Xbooru", ApiType.GELBOORU, "https://xbooru.com"),
        Source("tbib", "TBIB", ApiType.GELBOORU, "https://tbib.org"),
        Source("hypnohub", "HypnoHub", ApiType.GELBOORU, "https://hypnohub.net"),
        Source("nozomi", "Nozomi", ApiType.NOZOMI, "https://j.gold-usergeneratedcontent.net", "https://nozomi.la"),
        Source("paheal", "Rule34.paheal", ApiType.SHIMMIE, "https://rule34.paheal.net"),
        Source("konachan-net", "Konachan.net", ApiType.MOEBOORU, "https://konachan.net"),
        Source("aibooru", "AIBooru", ApiType.DANBOORU, "https://aibooru.online"),
        Source("sakugabooru", "Sakugabooru", ApiType.MOEBOORU, "https://www.sakugabooru.com"),
        Source("mspabooru", "MSPABooru", ApiType.GELBOORU, "https://mspabooru.com"),
        Source("derpibooru", "Derpibooru", ApiType.PHILOMENA, "https://derpibooru.org"),
        Source("furbooru", "Furbooru", ApiType.PHILOMENA, "https://furbooru.org"),
        Source("ponybooru", "Ponybooru", ApiType.PHILOMENA, "https://ponybooru.org"),
    )
    const val DEFAULT_ID = "rule34"
}

fun relativeTime(epochSeconds: Long?): String {
    epochSeconds ?: return ""
    val diff = System.currentTimeMillis() / 1000 - epochSeconds
    return when {
        diff < 60 -> "just now"
        diff < 3600 -> "${diff / 60}m ago"
        diff < 86400 -> "${diff / 3600}h ago"
        diff < TimeUnit.DAYS.toSeconds(30) -> "${diff / 86400}d ago"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epochSeconds * 1000))
    }
}

fun formatDate(epochSeconds: Long?): String =
    epochSeconds?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it * 1000)) } ?: ""

fun humanSize(bytes: Long?): String {
    bytes ?: return ""
    val units = arrayOf("B", "KB", "MB", "GB")
    var v = bytes.toDouble(); var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return if (i == 0) "$bytes B" else String.format(java.util.Locale.US, "%.1f %s", v, units[i])
}

fun compactCount(n: Int?): String = when {
    n == null -> ""
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f)
    n >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", n / 1_000f)
    else -> n.toString()
}
