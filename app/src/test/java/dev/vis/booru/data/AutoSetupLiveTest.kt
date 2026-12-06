package dev.vis.booru.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * "Set up from documentation" without the AI (no Gemini Nano on the JVM): docs excerpts for each
 * software family must turn into Custom settings that load real posts.
 *   LIVE_SITES=1 ./gradlew :app:testDebugUnitTest --tests '*AutoSetupLiveTest*'
 */
class AutoSetupLiveTest {
    private val api = BooruApi(Files.createTempDirectory("booru-setup").toFile())
    private val setup = AutoSetup(api)

    private val cases = listOf(
        // Danbooru's help:api style: relative paths only, so the address comes from the form.
        Triple("https://danbooru.donmai.us", """
            GET /posts/1.json returns a JSON representation of a post.
            You can find tags that start with the letter a by calling GET /tags.json?search[name_matches]=a*.
            Authentication: pass login and api_key.
        """, ApiType.DANBOORU),
        Triple("", """
            Posts List  Url for API access: https://safebooru.org/index.php?page=dapi&s=post&q=index
            limit How many posts you want to retrieve. pid The page number. tags The tags to search for. json Set to 1 for JSON formatted response.
        """, ApiType.GELBOORU),
        Triple("https://yande.re", """
            List: The base URL is /post.xml. limit How many posts you want to retrieve. page The page number. tags The tags to search for.
        """, ApiType.MOEBOORU),
        Triple("https://e926.net", """
            Search Posts  GET /posts.json  limit, tags, page. Returns posts with files.original, files.preview and tags grouped by category.
        """, ApiType.E621),
    )

    @Test
    fun docsTurnIntoWorkingSettings() = runBlocking {
        assumeTrue(System.getenv("LIVE_SITES") == "1")
        val failures = mutableListOf<String>()
        for ((url, docs, family) in cases) {
            val r = runCatching { setup.run(docs, url) }
            val line = r.fold(
                { "%-28s posts=%s better=%s file=%s tags=%s  %s".format(it.apiUrl, it.posts, it.betterType, it.config.fileField, it.config.tagsField, it.message) },
                { "FAILED $url: ${it.message}" },
            )
            println(line)
            val res = r.getOrNull()
            if (res == null || (res.posts ?: 0) == 0 || res.betterType != family) failures += url.ifBlank { family.label }
        }
        assertTrue("Setup failed for: $failures", failures.isEmpty())
    }

    @Test
    fun condenseKeepsTheUsefulLines() {
        val docs = (1..400).joinToString("\n") { "Some long prose paragraph number $it about the history of the site." } +
            "\nGET /posts.json?tags=x&page=2\n\"file_url\": the image"
        val out = AutoSetup.condense(docs)
        assertTrue(out.contains("/posts.json") && out.contains("file_url") && out.length < 2_000)
    }
}
