package dev.vis.booru.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Request

/**
 * Finds the artist of posts whose site didn't say which of their tags that is, so downloads are
 * always named after the artist when the post carries one. Some sites have no tag types at all
 * (Rule34.paheal), custom sites only have what their API happens to send, and on community-run
 * sites a new artist's tag often sits among the general tags until someone sorts it.
 *
 * The steps run from most to least certain, each only on posts that still have no artist:
 *  1. Tags that say so themselves: `artist:name`, `name_(artist)`.
 *  2. The post's source link: a tag that matches the account it points at (x.com/name, …).
 *  3. The same file on Danbooru (by md5), which sorts its tags carefully.
 *  4. The tags' names in the big tag databases (Danbooru, e621, then Rule34's suggestions for
 *     names those two don't know): a tag they list as an artist's is one.
 *
 * A step that fails (no connection, a site that is down) is skipped; the others still run.
 */
internal class ArtistFinder(private val api: BooruApi) {

    /** One database's answer about a name: whether it lists it as an artist, and on how many posts. */
    data class Answer(val artist: Boolean, val posts: Int)

    // Answers by lower-case tag name. A name that is present was asked; an empty list means nobody knows it.
    private val databases = Lru<List<Answer>>()
    private val suggestions = Lru<List<Answer>>()

    private class Lru<V> : LinkedHashMap<String, V>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>) = size > 30_000
    }

    suspend fun fill(source: Source, posts: List<Post>): List<Post> {
        if (posts.none { it.artists.isEmpty() }) return posts
        var out = posts.map { p ->
            if (p.artists.isNotEmpty()) p else p.withArtistTags(declared(p.tags).ifEmpty { fromSourceLink(p.source, pool(source, p)) })
        }
        // Danbooru can't be asked about its own posts, and its forks hold other files.
        if (source.type != ApiType.DANBOORU) out = step(out) { api.artistsFromDanbooru(it) }
        return step(out) { byName(source, it) }
    }

    private suspend fun step(posts: List<Post>, find: suspend (List<Post>) -> List<Post>): List<Post> =
        if (posts.none { it.artists.isEmpty() }) posts else runCatching { find(posts) }.getOrDefault(posts)

    private suspend fun byName(source: Source, posts: List<Post>): List<Post> {
        val pools = posts.filter { it.artists.isEmpty() }.associate { it.key to pool(source, it).filter(::couldBeAName).take(MAX_TAGS_PER_POST) }
        val wanted = pools.values.flatten().map { it.lowercase() }.toSet()
        if (wanted.isEmpty()) return posts
        askDatabases(wanted)
        // A second opinion on every name the databases call an artist: Rule34's tag suggestions,
        // which know western artists and characters the anime and furry boards don't.
        var budget = MAX_SUGGESTION_LOOKUPS
        suspend fun suggest(name: String) {
            if (synchronized(suggestions) { name in suggestions } || budget-- <= 0) return
            val answer = askSuggestions(name)
            synchronized(suggestions) { suggestions[name] = answer }
        }
        wanted.filter { isArtist(answers(it)) }.forEach { suggest(it) }
        // Names neither database has heard of are usually artists they don't carry; the suggestions
        // know many of those too. One name per request, so only a few per post are asked.
        if (!source.host.contains("rule34.xxx")) {
            for (tags in pools.values) {
                tags.map { it.lowercase() }.filter { name -> synchronized(databases) { databases[name] }?.isEmpty() == true }
                    .take(SUGGESTIONS_PER_POST).forEach { suggest(it) }
            }
        }
        // Last check, against the post's own site: "Chi-Chi" is a little-known artist elsewhere and
        // a character with thousands of posts on Rule34.paheal. A name the site uses far more than
        // the artist has posts anywhere is something else there.
        val artists = wanted.filter { isArtist(answers(it)) }.filter { name ->
            val known = answers(name).filter { it.artist }.maxOf { it.posts }
            val here = usedHere(source, name)
            here == null || here.artist == true || here.posts <= known * FAR_MORE
        }.toSet()
        return posts.map { p ->
            val tags = pools[p.key] ?: return@map p
            p.withArtistTags(tags.filter { it.lowercase() in artists })
        }
    }

    /** What the post's own site knows about a tag, from its tag suggestions: how many posts, and its type if the site has types. */
    private class Usage(val posts: Int, val artist: Boolean?)

    private val usage = Lru<Usage?>()

    private suspend fun usedHere(source: Source, name: String): Usage? {
        val key = "${source.id}:$name"
        synchronized(usage) { if (key in usage) return usage[key] }
        val found = runCatching { api.autocomplete(source, name) }.getOrNull()
            ?.firstOrNull { it.name.lowercase() == name }
            ?.let { s -> s.count?.let { Usage(it, s.category?.let { c -> c == TagCategory.ARTIST }) } }
        synchronized(usage) { usage[key] = found }
        return found
    }

    private fun answers(name: String): List<Answer> =
        synchronized(databases) { databases[name] }.orEmpty() + synchronized(suggestions) { suggestions[name] }.orEmpty()

    private suspend fun askDatabases(names: Set<String>) {
        val missing = synchronized(databases) { names.filter { it !in databases } }
        if (missing.isEmpty()) return
        val danbooru = Presets.all.first { it.type == ApiType.DANBOORU }
        val e621 = Presets.all.first { it.type == ApiType.E621 }
        for (chunk in missing.chunked(NAMES_PER_REQUEST)) {
            val list = BooruApi.enc(chunk.joinToString(","))
            val found = HashMap<String, MutableList<Answer>>()
            // Each database is asked on its own: one being down mustn't lose the other's answer.
            // Both number their tag types the same way: 1 is an artist.
            val asked = listOf(
                danbooru to "${danbooru.apiUrl}/tags.json?limit=1000&only=name,category,post_count&search%5Bname_comma%5D=$list",
                e621 to "${e621.apiUrl}/tags.json?limit=320&search%5Bname%5D=$list",
            ).count { (site, url) ->
                runCatching {
                    (AppJson.parseToJsonElement(api.get(site, url)) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.forEach { t ->
                        val name = t.str("name")?.lowercase() ?: return@forEach
                        found.getOrPut(name) { mutableListOf() } += Answer(t.int("category") == 1, t.int("post_count") ?: 0)
                    }
                }.isSuccess
            }
            // Only remember "nobody knows it" when somebody was actually reached.
            if (asked > 0) synchronized(databases) { chunk.forEach { databases[it] = found[it].orEmpty() } }
        }
    }

    /** `[{"label": "name (633)", "value": "name", "type": "artist"}]`; only an exact match counts. */
    private suspend fun askSuggestions(name: String): List<Answer> = withContext(Dispatchers.IO) {
        runCatching {
            val body = api.client.newCall(Request.Builder().url("https://ac.rule34.xxx/autocomplete.php?q=${BooruApi.enc(name)}").build())
                .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
            (body?.let { AppJson.parseToJsonElement(it) } as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { it.str("value")?.lowercase() == name }
                .map { Answer(it.str("type") == "artist", COUNT_IN_LABEL.find(it.str("label").orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: 1) }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val NAMES_PER_REQUEST = 80
        private const val MAX_TAGS_PER_POST = 150
        private const val SUGGESTIONS_PER_POST = 4
        private const val MAX_SUGGESTION_LOOKUPS = 60
        /** How many times more a site may use a name than the artist has posts elsewhere before it is taken for something else. */
        private const val FAR_MORE = 50
        private val COUNT_IN_LABEL = Regex("\\((\\d+)\\)\\s*$")

        /** Site types whose tag types are kept by hand and lag behind: an artist can sit among the general tags. */
        private val LOOSELY_TYPED = setOf(ApiType.GELBOORU, ApiType.SHIMMIE, ApiType.CUSTOM)

        /**
         * The tags of [post] that could be a missed artist: all of them when the site gave no types,
         * the general ones on sites that sort tags by hand, none where the site sorts them carefully.
         */
        fun pool(source: Source, post: Post): List<String> {
            val groups = post.tagGroups ?: return post.tags
            if (source.type !in LOOSELY_TYPED) return emptyList()
            return groups[TagCategory.GENERAL].orEmpty() + groups[TagCategory.OTHER].orEmpty()
        }

        /** Tags that name themselves as the artist: `artist:name` and `name_(artist)`. */
        fun declared(tags: List<String>): List<String> = tags.filter { t ->
            val low = t.lowercase()
            (low.startsWith("artist:") && low.length > 7) || low.endsWith("_(artist)")
        }

        /** Not worth asking about: qualified names like `name_(series)`, namespaced or numeric tags. */
        fun couldBeAName(tag: String): Boolean =
            tag.length in 2..60 && ':' !in tag && ',' !in tag && !tag.endsWith(")") && tag.any { it.isLetter() }

        /**
         * An artist's entry counts when a database lists the name as an artist's on at least one
         * post, and no database knows it better as something else ("sky" is an artist somewhere,
         * and a very common ordinary tag everywhere).
         */
        fun isArtist(answers: List<Answer>): Boolean {
            val asArtist = answers.filter { it.artist }.maxOfOrNull { it.posts } ?: return false
            val asOther = answers.filter { !it.artist }.maxOfOrNull { it.posts } ?: 0
            return asArtist >= 1 && asArtist >= asOther
        }

        /** The tags among [tags] that are the account [source] links to, compared without case or punctuation. */
        fun fromSourceLink(source: String?, tags: List<String>): List<String> {
            val accounts = accounts(source).map(::plain).filter { it.length >= 3 }.toSet()
            if (accounts.isEmpty()) return emptyList()
            return tags.filter { plain(it) in accounts }
        }

        private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /** Account names in a source link, for the sites artists post on. Empty when the link has none. */
        fun accounts(source: String?): List<String> {
            val url = source?.trim()?.lowercase()?.takeIf { it.startsWith("http") } ?: return emptyList()
            return ACCOUNT_LINKS.mapNotNull { it.find(url)?.groupValues?.get(1) }.filter { it !in NOT_ACCOUNTS }
        }

        private val NOT_ACCOUNTS = setOf("www", "i", "intent", "home", "search", "hashtag", "share", "p", "reel", "explore", "art", "artwork", "artworks", "posts", "view", "user", "users", "profile", "en", "m", "mobile", "media", "status", "gallery")

        private val ACCOUNT_LINKS = listOf(
            Regex("""://(?:www\.|mobile\.|m\.)?(?:twitter|x|fxtwitter|vxtwitter|nitter)\.(?:com|net)/([a-z0-9_]{1,30})(?:[/?#]|$)"""),
            Regex("""://([a-z0-9-]{2,40})\.tumblr\.com"""),
            Regex("""://(?:www\.)?tumblr\.com/(?:blog/)?([a-z0-9-]{2,40})(?:[/?#]|$)"""),
            Regex("""://([a-z0-9-]{2,40})\.deviantart\.com"""),
            Regex("""://(?:www\.)?deviantart\.com/([a-z0-9-]{2,40})(?:[/?#]|$)"""),
            Regex("""://([a-z0-9-]{2,40})\.newgrounds\.com"""),
            Regex("""://(?:www\.)?newgrounds\.com/art/view/([a-z0-9-]{2,40})/"""),
            Regex("""://(?:www\.)?patreon\.com/(?:c/)?([a-z0-9_]{2,40})(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?artstation\.com/([a-z0-9_]{2,40})(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?instagram\.com/([a-z0-9_.]{2,40})(?:[/?#]|$)"""),
            Regex("""://bsky\.app/profile/([a-z0-9-]{2,40})(?:\.bsky\.social)?(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?furaffinity\.net/(?:user|gallery)/([a-z0-9_.~-]{2,40})(?:[/?#]|$)"""),
            Regex("""://([a-z0-9-]{2,40})\.fanbox\.cc"""),
            Regex("""://(?:www\.)?pixiv\.net/fanbox/creator/([a-z0-9_-]{2,40})(?:[/?#]|$)"""),
            Regex("""://([a-z0-9-]{2,40})\.gumroad\.com"""),
            Regex("""://(?:www\.)?ko-fi\.com/([a-z0-9_]{2,40})(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?subscribestar\.(?:adult|com)/([a-z0-9_-]{2,40})(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?itaku\.ee/profile/([a-z0-9_]{2,40})(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?weasyl\.com/~([a-z0-9_]{2,40})(?:[/?#]|$)"""),
            Regex("""://(?:www\.)?inkbunny\.net/([a-z0-9_]{2,40})(?:[/?#]|$)"""),
            Regex("""://[a-z0-9.-]+/@([a-z0-9_]{2,40})(?:[/?#]|$)"""), // Mastodon-style: baraag.net/@name
        )
    }
}
