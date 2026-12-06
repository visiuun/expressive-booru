package dev.vis.booru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSnifferTest {
    private fun bytes(vararg b: Int) = ByteArray(32).also { b.forEachIndexed { i, v -> it[i] = v.toByte() } }
    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1).copyOf(32)

    @Test fun recognisesMedia() {
        assertEquals("jpg", MediaSniffer.ext(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("png", MediaSniffer.ext(bytes(0x89, 'P'.code, 'N'.code, 'G'.code)))
        assertEquals("gif", MediaSniffer.ext(ascii("GIF89a")))
        assertEquals("webp", MediaSniffer.ext(ascii("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ")))
        assertEquals("mp4", MediaSniffer.ext(ascii("\u0000\u0000\u0000\u0018ftypisom")))
        assertEquals("avif", MediaSniffer.ext(ascii("\u0000\u0000\u0000\u001cftypavif")))
        assertEquals("webm", MediaSniffer.ext(bytes(0x1A, 0x45, 0xDF, 0xA3)))
    }

    @Test fun errorPagesAreCaught() {
        assertTrue(MediaSniffer.isPage("\n<!DOCTYPE html><html><title>403 Forbidden</title>".toByteArray()))
        assertTrue(MediaSniffer.isPage("""{"success": false, "message": "hotlinking not allowed"}""".toByteArray()))
        assertTrue(MediaSniffer.isPage(ByteArray(0)))
        assertFalse(MediaSniffer.isPage(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertFalse(MediaSniffer.isPage("<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\">".toByteArray()))
        assertFalse(MediaSniffer.isPage(ascii("8BPS\u0000\u0001 photoshop")))
    }

    @Test fun extensionFollowsTheRealType() {
        assertEquals("a_b.png", MediaSniffer.withExt("a_b.jpg", "png"))
        assertEquals("a_b.jpeg", MediaSniffer.withExt("a_b.jpeg", "jpg"))
        assertEquals("a.b_c.webp", MediaSniffer.withExt("a.b_c.jpg", "webp"))
    }
}
