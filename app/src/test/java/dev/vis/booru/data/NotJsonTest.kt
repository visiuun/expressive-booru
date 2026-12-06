package dev.vis.booru.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotJsonTest {
    @Test fun jsonPasses() = assertNull(AutoSetup.notJson("""  [{"id": 1}]"""))

    @Test fun webPagesAreNamedAsSuch() {
        assertTrue(AutoSetup.notJson("<!DOCTYPE html><html><title>Just a moment...</title>")!!.contains("web page"))
        assertTrue(AutoSetup.notJson("\n<html lang=\"en\"><body>Login</body></html>")!!.contains("web page"))
    }

    @Test fun xmlIsNamedAsXml() =
        assertEquals(true, AutoSetup.notJson("""<?xml version="1.0"?><posts count="3"></posts>""")?.contains("XML"))

    @Test fun webPageDetection() {
        assertTrue(AutoSetup.isWebPage("  <!DOCTYPE html><html><title>Just a moment...</title>"))
        assertEquals(false, AutoSetup.isWebPage("""{"id": 1}"""))
        assertEquals(false, AutoSetup.isWebPage("""<?xml version="1.0"?><posts/>"""))
    }
}

class CleanJsonTest {
    @Test fun commentsAndTrailingCommasAreDropped() {
        val ai = """
            ```json
            {
              "postsUrl": "{base}/posts.json?tags={tags}&page={page}&limit={limit}",
              "firstPage": 0,
              // Assuming the first page is 0 (or 1), check docs
              "postPage": "https://site.example/posts/{id}", /* the web page */
              "tagSeparator": " // not a comment ",
            }
            ```
        """.trimIndent()
        val o = AppJson.parseToJsonElement(Regex("""\{[\s\S]*\}""").find(AutoSetup.cleanJson(ai))!!.value) as kotlinx.serialization.json.JsonObject
        assertEquals("\"https://site.example/posts/{id}\"", o["postPage"].toString())
        assertEquals("\" // not a comment \"", o["tagSeparator"].toString())
        assertEquals("0", o["firstPage"].toString())
    }
}
