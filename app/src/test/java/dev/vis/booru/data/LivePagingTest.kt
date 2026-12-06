package dev.vis.booru.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * Walks every page of a query with [BooruApi.page], the way a feed does, and checks it collects as
 * many posts as the site says the query has. Talks to the real sites:
 *   LIVE_SITES=1 ./gradlew :app:testReleaseUnitTest --tests '*LivePagingTest*'
 */
class LivePagingTest {
    private val api = BooruApi(Files.createTempDirectory("booru-paging").toFile())
    private fun site(id: String) = Presets.all.first { it.id == id }

    /** Every post ID the app's paging reaches for [query], walking cursors to the end. */
    private suspend fun walk(s: Source, query: String, limit: Int = 40): List<Long> {
        val ids = mutableListOf<Long>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = api.page(s, query, cursor, limit)
            ids += page.posts.map { it.id }
            cursor = page.next
            check(++pages < 800) { "runaway paging on ${s.name}" }
        } while (cursor != null)
        return ids
    }

    /** The site's own count for a query: the "count" attribute Gelbooru / Moebooru put on their XML. */
    private suspend fun xmlCount(s: Source, query: String): Int {
        val q = BooruApi.enc(query)
        val url = if (s.type == ApiType.MOEBOORU) "${s.apiUrl}/post.xml?limit=1&tags=$q" else "${s.apiUrl}/index.php?page=dapi&s=post&q=index&limit=0&tags=$q"
        return Regex("count=\"(\\d+)\"").find(api.get(s, url))!!.groupValues[1].toInt()
    }

    /** Philomena reports a "total" with every search. */
    private suspend fun philomenaCount(s: Source, query: String): Int {
        val q = BooruApi.enc(query.split(' ').joinToString(", ") { it.replace('_', ' ') })
        val o = AppJson.parseToJsonElement(api.get(s, "${s.apiUrl}/api/v1/json/search/images?q=$q&per_page=1")) as JsonObject
        return o.int("total")!!
    }

    /** Shimmie's XML carries count='N'. */
    private suspend fun shimmieCount(s: Source, query: String): Int =
        Regex("count='(\\d+)'").find(api.get(s, "${s.apiUrl}/api/danbooru/find_posts?limit=1&tags=${BooruApi.enc(query)}"))!!.groupValues[1].toInt()

    private suspend fun danbooruCount(query: String, id: String = "danbooru"): Int {
        val s = site(id)
        val o = AppJson.parseToJsonElement(api.get(s, "${s.apiUrl}/counts/posts.json?tags=${BooruApi.enc(query)}")) as JsonObject
        return o.obj("counts")!!.int("posts")!!
    }

    /** e621 has no count endpoint for searches, so count the plain page-number walk at the biggest page size. */
    private suspend fun e621Count(s: Source, query: String): Int {
        var n = 0
        for (page in 1..50) {
            val root = AppJson.parseToJsonElement(api.get(s, "${s.apiUrl}/posts.json?limit=320&page=$page&tags=${BooruApi.enc(query)}"))
            val got = ((root as? JsonObject)?.get("posts") as? JsonArray ?: root as JsonArray).size
            n += got
            if (got == 0) break
        }
        return n
    }

    @Test
    fun everyPageOfAQueryIsReached() = runBlocking {
        assumeTrue("set LIVE_SITES=1 to run against the real sites", System.getenv("LIVE_SITES") == "1")
        val cases: List<Triple<String, String, suspend () -> Int>> = listOf(
            Triple("danbooru", "hatsune_miku bunny_ears rating:g") { danbooruCount("hatsune_miku bunny_ears rating:g") },
            Triple("safebooru", "hatsune_miku bunny_ears") { xmlCount(site("safebooru"), "hatsune_miku bunny_ears") },
            Triple("tbib", "hatsune_miku bunny_ears") { xmlCount(site("tbib"), "hatsune_miku bunny_ears") },
            Triple("xbooru", "hatsune_miku bunny_ears") { xmlCount(site("xbooru"), "hatsune_miku bunny_ears") },
            Triple("hypnohub", "vocaloid") { xmlCount(site("hypnohub"), "vocaloid") },
            Triple("yandere", "hatsune_miku bunny_ears") { xmlCount(site("yandere"), "hatsune_miku bunny_ears") },
            Triple("konachan", "hatsune_miku bunny_ears") { xmlCount(site("konachan"), "hatsune_miku bunny_ears") },
            Triple("e621", "hatsune_miku rating:s") { e621Count(site("e621"), "hatsune_miku rating:s") },
            Triple("e926", "hatsune_miku") { e621Count(site("e926"), "hatsune_miku") },
            Triple("aibooru", "bunny_ears hatsune_miku") { danbooruCount("bunny_ears hatsune_miku", "aibooru") },
            Triple("konachan-net", "bunny_ears hatsune_miku") { xmlCount(site("konachan-net"), "bunny_ears hatsune_miku") },
            Triple("sakugabooru", "effects fire smoke") { xmlCount(site("sakugabooru"), "effects fire smoke") },
            Triple("mspabooru", "john_egbert rose_lalonde dave_strider") { xmlCount(site("mspabooru"), "john_egbert rose_lalonde dave_strider") },
            Triple("paheal", "Teto_Kasane") { shimmieCount(site("paheal"), "Teto_Kasane") },
            Triple("derpibooru", "pinkie_pie bunny_ears") { philomenaCount(site("derpibooru"), "pinkie_pie bunny_ears") },
            Triple("furbooru", "bunny_ears safe") { philomenaCount(site("furbooru"), "bunny_ears safe") },
            Triple("ponybooru", "pinkie_pie bunny_ears") { philomenaCount(site("ponybooru"), "pinkie_pie bunny_ears") },
        )
        val failures = mutableListOf<String>()
        for ((id, query, count) in cases) {
            val s = site(id)
            val line = runCatching {
                val expected = count()
                val ids = walk(s, query)
                val unique = ids.toSet().size
                // Posts the app can't show (no file or preview URL) are the only ones allowed to go missing.
                val ok = unique == ids.size && unique >= expected * 0.97 && unique <= expected
                if (!ok) failures += s.name
                "%-9s %-32s site says %5d, app paged %5d (%d dupes)%s".format(s.name, query, expected, unique, ids.size - unique, if (ok) "" else "  <-- MISMATCH")
            }.getOrElse { e -> failures += s.name; "%-9s FAILED: %s".format(s.name, e.message) }
            println(line)
        }
        assertTrue("Paging fell short on: $failures", failures.isEmpty())
    }

    @Test
    fun sortedQueriesStillPage() = runBlocking {
        assumeTrue(System.getenv("LIVE_SITES") == "1")
        // Sorted queries fall back to page numbers: three pages, no repeats, still in score order.
        for (id in listOf("danbooru", "safebooru", "e621", "yandere")) {
            val s = site(id)
            val query = Everything.translate("hatsune_miku order:score", s.type)
            var cursor: String? = null
            val posts = mutableListOf<Post>()
            repeat(3) { val p = api.page(s, query, cursor, 20); posts += p.posts; cursor = p.next }
            println("%-9s %-28s %d posts, %d unique, next=%s".format(s.name, query, posts.size, posts.map { it.id }.toSet().size, cursor))
            assertTrue(s.name, posts.size >= 55 && posts.map { it.id }.toSet().size == posts.size)
        }
    }

    /** A whole .nozomi ID list (big-endian uint32s). */
    private fun nozomiIds(tag: String): Set<Int> {
        val req = okhttp3.Request.Builder().url("https://j.${BooruApi.NOZOMI_CDN}/nozomi/$tag.nozomi").build()
        val bytes = api.client.newCall(req).execute().use { it.body!!.bytes() }
        val buf = java.nio.ByteBuffer.wrap(bytes)
        return (0 until bytes.size / 4).mapTo(HashSet()) { buf.getInt(it * 4) }
    }

    @Test
    fun nozomiMultiTagWalksToTheEnd() = runBlocking {
        assumeTrue(System.getenv("LIVE_SITES") == "1")
        val s = site("nozomi")
        val first = api.page(s, "bunny_ears", null, 40)
        val second = api.page(s, "bunny_ears", first.next, 40)
        assertTrue(first.posts.isNotEmpty() && second.posts.isNotEmpty() && (first.posts.map { it.id }.toSet() intersect second.posts.map { it.id }.toSet()).isEmpty())
        // Several tags: what the website shows is the intersection of the tags' ID lists.
        val query = "kagamine_rin bunny_ears"
        val expected = query.split(' ').map(::nozomiIds).reduce { a, b -> a intersect b }.size
        val got = walk(s, query, limit = 40)
        println("nozomi $query: site lists $expected, app paged ${got.size} (${got.toSet().size} unique)")
        assertTrue(got.toSet().size == got.size && got.size >= expected * 0.97 && got.size <= expected)
    }

    @Test
    fun customTemplatesMatchTheSite() = runBlocking {
        assumeTrue(System.getenv("LIVE_SITES") == "1")
        // Each "Start from" template, pointed at a real site, must page the same posts the site counts.
        val templates = CustomApi.templates.toMap()
        val cases: List<Triple<Source, String, suspend () -> Int>> = listOf(
            Triple(Source("c-dan", "Custom Danbooru", ApiType.CUSTOM, "https://danbooru.donmai.us", custom = templates["Danbooru-like"]),
                "hatsune_miku bunny_ears rating:g") { danbooruCount("hatsune_miku bunny_ears rating:g") },
            Triple(Source("c-gel", "Custom Safebooru", ApiType.CUSTOM, "https://safebooru.org", custom = templates["Gelbooru-like"]),
                "hatsune_miku bunny_ears") { xmlCount(site("safebooru"), "hatsune_miku bunny_ears") },
            Triple(Source("c-moe", "Custom yande.re", ApiType.CUSTOM, "https://yande.re", custom = templates["Moebooru-like"]),
                "hatsune_miku bunny_ears") { xmlCount(site("yandere"), "hatsune_miku bunny_ears") },
            Triple(Source("c-e6", "Custom e926", ApiType.CUSTOM, "https://e926.net", custom = templates["e621-like"]),
                "hatsune_miku") { e621Count(site("e926"), "hatsune_miku") },
        )
        val failures = mutableListOf<String>()
        for ((s, query, count) in cases) {
            val expected = count()
            val ids = walk(s, query)
            val ok = ids.toSet().size == ids.size && ids.size >= expected * 0.97 && ids.size <= expected
            if (!ok) failures += s.name
            val sample = api.posts(s, query, limit = 1).firstOrNull()
            println("%-17s site says %4d, custom paged %4d  sample: %s".format(s.name, expected, ids.size,
                sample?.let { "file=${it.fileUrl?.takeLast(30)} tags=${it.tags.size} rating=${it.rating} ${it.width}x${it.height}" }))
            assertTrue("${s.name} sample post is incomplete", sample != null && sample.fileUrl != null && sample.tags.isNotEmpty() && sample.width > 0)
        }
        assertTrue("Custom paging fell short on: $failures", failures.isEmpty())
    }
}
