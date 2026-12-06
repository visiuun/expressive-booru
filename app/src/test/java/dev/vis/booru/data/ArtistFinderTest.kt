package dev.vis.booru.data

import dev.vis.booru.data.ArtistFinder.Answer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

class ArtistFinderTest {
    private val paheal = Presets.all.first { it.id == "paheal" }
    private val rule34 = Presets.all.first { it.id == "rule34" }
    private val danbooru = Presets.all.first { it.id == "danbooru" }

    private fun post(vararg tags: String, groups: Map<TagCategory, List<String>>? = null, source: String? = null) =
        Post(sourceId = "x", id = 1, previewUrl = null, sampleUrl = null, fileUrl = "https://x/a.jpg", tags = tags.toList(), tagGroups = groups, source = source)

    @Test
    fun tagsThatNameThemselves() {
        assertEquals(listOf("artist:kate", "bob_(artist)"), ArtistFinder.declared(listOf("1girl", "artist:kate", "bob_(artist)", "artist:", "sky_(series)")))
    }

    @Test
    fun accountInTheSourceLink() {
        assertEquals(listOf("qst671"), ArtistFinder.accounts("https://x.com/Qst671/status/123456"))
        assertEquals(listOf("someone"), ArtistFinder.accounts("https://twitter.com/someone"))
        assertEquals(listOf("pie-killer"), ArtistFinder.accounts("https://pie-killer.tumblr.com/post/1"))
        assertEquals(listOf("drawer"), ArtistFinder.accounts("https://www.deviantart.com/drawer/art/thing-1"))
        assertEquals(listOf("name"), ArtistFinder.accounts("https://baraag.net/@name/1234"))
        assertEquals(listOf("name"), ArtistFinder.accounts("https://bsky.app/profile/name.bsky.social/post/3k"))
        // Links with no account in them.
        assertEquals(emptyList<String>(), ArtistFinder.accounts("https://x.com/i/status/1"))
        assertEquals(emptyList<String>(), ArtistFinder.accounts("https://www.artstation.com/artwork/abc"))
        assertEquals(emptyList<String>(), ArtistFinder.accounts("https://www.pixiv.net/artworks/123"))
        assertEquals(emptyList<String>(), ArtistFinder.accounts("made it myself"))
        assertEquals(emptyList<String>(), ArtistFinder.accounts(null))
    }

    @Test
    fun aTagThatIsTheLinkedAccountIsTheArtist() {
        val tags = listOf("Deadlock_(game)", "Mina_Ha", "Qst671")
        assertEquals(listOf("Qst671"), ArtistFinder.fromSourceLink("https://x.com/qst671_/status/1", tags))
        assertEquals(emptyList<String>(), ArtistFinder.fromSourceLink("https://x.com/someone_else/status/1", tags))
        assertEquals("too short to trust", emptyList<String>(), ArtistFinder.fromSourceLink("https://x.com/ha/status/1", listOf("ha")))
    }

    @Test
    fun whichTagsAreAskedAbout() {
        // No types from the site: every tag could be the artist.
        assertEquals(listOf("a", "b"), ArtistFinder.pool(paheal, post("a", "b")))
        // Hand-sorted sites: an artist can be among the general tags, never among the sorted ones.
        val groups = mapOf(TagCategory.CHARACTER to listOf("miku"), TagCategory.GENERAL to listOf("1girl", "newartist"))
        assertEquals(listOf("1girl", "newartist"), ArtistFinder.pool(rule34, post("miku", "1girl", "newartist", groups = groups)))
        // Carefully sorted sites: no artist tag means no artist.
        assertEquals(emptyList<String>(), ArtistFinder.pool(danbooru, post("miku", "1girl", groups = groups)))

        assertTrue(ArtistFinder.couldBeAName("creamboyo"))
        assertFalse(ArtistFinder.couldBeAName("deadlock_(game)"))
        assertFalse(ArtistFinder.couldBeAName("rating:safe"))
        assertFalse(ArtistFinder.couldBeAName("2024"))
    }

    @Test
    fun whenADatabaseEntryCounts() {
        assertTrue(ArtistFinder.isArtist(listOf(Answer(artist = true, posts = 133), Answer(artist = true, posts = 1))))
        assertFalse("an artist entry with no posts is a leftover", ArtistFinder.isArtist(listOf(Answer(artist = true, posts = 0))))
        assertFalse("better known as something else", ArtistFinder.isArtist(listOf(Answer(artist = true, posts = 3), Answer(artist = false, posts = 500_000))))
        assertTrue(ArtistFinder.isArtist(listOf(Answer(artist = true, posts = 241), Answer(artist = false, posts = 2))))
        assertFalse(ArtistFinder.isArtist(listOf(Answer(artist = false, posts = 10))))
        assertFalse(ArtistFinder.isArtist(emptyList()))
    }

    @Test
    fun foundArtistsMoveToTheArtistGroupAndTheFileName() {
        val flat = post("Deadlock_(game)", "Mina_Ha", "Qst671").withArtistTags(listOf("Qst671"))
        assertEquals(listOf("Qst671"), flat.artists)
        assertEquals(listOf("Deadlock_(game)", "Mina_Ha"), flat.tagGroups?.get(TagCategory.GENERAL))
        assertTrue(Downloader.fileName(flat.copy(md5 = "abc"), paheal, "https://x/a.jpg").startsWith("[Qst671] - abc_"))

        val sorted = post("miku", "1girl", "newartist", groups = mapOf(TagCategory.CHARACTER to listOf("miku"), TagCategory.GENERAL to listOf("1girl", "newartist")))
            .withArtistTags(listOf("newartist"))
        assertEquals(listOf("newartist"), sorted.artists)
        assertEquals(listOf("1girl"), sorted.tagGroups?.get(TagCategory.GENERAL))
        assertEquals(listOf("miku"), sorted.tagGroups?.get(TagCategory.CHARACTER))

        val untouched = post("a")
        assertNull(untouched.withArtistTags(emptyList()).tagGroups)
    }

    /**
     * Against the real sites: LIVE_SITES=1 ./gradlew :app:testDebugUnitTest --tests '*ArtistFinderTest*'
     * Rule34.paheal has no tag types at all, so every artist found there comes from the fallbacks.
     */
    @Test
    fun pahealPostsGetTheirArtists() = runBlocking {
        assumeTrue("set LIVE_SITES=1 to run against the real sites", System.getenv("LIVE_SITES") == "1")
        val api = BooruApi(Files.createTempDirectory("booru-test").toFile())
        val posts = api.page(paheal, "", null, limit = 60).posts
        val before = posts.count { it.artists.isNotEmpty() }
        val t0 = System.currentTimeMillis()
        val found = api.withArtists(paheal, posts)
        val ms = System.currentTimeMillis() - t0
        val after = found.count { it.artists.isNotEmpty() }
        println("paheal: ${posts.size} posts, $before with artist before, $after after, $ms ms")
        found.forEach { println("  #${it.id} ${it.artists.ifEmpty { "-" }}  <- ${it.tags.take(8)}  ${it.source.orEmpty().take(50)}") }
        assertEquals(0, before)
        assertTrue("only $after of ${posts.size} paheal posts got an artist", after >= posts.size / 4)
    }

    @Test
    fun everySiteStillFindsItsArtists() = runBlocking {
        assumeTrue("set LIVE_SITES=1 to run against the real sites", System.getenv("LIVE_SITES") == "1")
        val api = BooruApi(Files.createTempDirectory("booru-test").toFile())
        for (site in Presets.all.filterNot { it.needsAuth }) {
            val line = runCatching {
                val posts = api.page(site, "", null, limit = 40).posts
                val typed = api.withTagTypes(site, posts)
                val t0 = System.currentTimeMillis()
                val found = api.withArtists(site, posts)
                val ms = System.currentTimeMillis() - t0
                val added = found.zip(typed).filter { (f, t) -> f.artists.isNotEmpty() && t.artists.isEmpty() }
                    .joinToString { (f, _) -> "#${f.id} ${f.artists}" }
                assertTrue("${site.name} lost artists", found.zip(typed).all { (f, t) -> t.artists.isEmpty() || f.artists == t.artists })
                "%-14s %2d posts, %2d with artist from the site, %2d in the end, %5d ms  %s".format(
                    site.name, posts.size, typed.count { it.artists.isNotEmpty() }, found.count { it.artists.isNotEmpty() }, ms, added,
                )
            }.getOrElse { e -> if (e is AssertionError) throw e; "%-14s FAILED: %s".format(site.name, e.message) }
            println(line)
        }
    }
}
