package dev.vis.booru.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefererTest {
    private fun ref(url: String) = BooruApi.refererFor(url.toHttpUrl())

    @Test fun gelbooruMediaHostsGetGelbooruReferer() {
        // Without it img4 answers a 302 instead of the file (checked 2026-12-08).
        assertEquals("https://gelbooru.com/", ref("https://img4.gelbooru.com/images/3c/6e/3c6eefd43e9cc97b180b161891891d44.jpg"))
        assertEquals("https://gelbooru.com/", ref("https://video-cdn4.gelbooru.com/images/aa/bb/x.mp4"))
        assertEquals("https://gelbooru.com/", ref("https://gelbooru.com/index.php?page=dapi"))
    }

    @Test fun nozomiCdnKeepsItsReferer() {
        assertEquals("https://nozomi.la/", ref("https://w.gold-usergeneratedcontent.net/a/b.webp"))
    }

    @Test fun lookalikesAndOtherSitesGetNone() {
        assertNull(ref("https://notgelbooru.com/x.jpg"))
        assertNull(ref("https://safebooru.org/images/x.jpg"))
        assertNull(ref("https://cdn.donmai.us/original/x.jpg"))
    }
}
