package dev.vis.booru.data

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class FitTest {
    private fun post(json: String) = AppJson.parseToJsonElement(json) as JsonObject

    @Test fun aHiddenFirstPostDoesNotBlankTheFileFields() {
        // Danbooru leaves the file URLs out of posts a signed-out visitor can't see.
        val posts = listOf(
            post("""{"id": 3, "tag_string": "a b"}"""),
            post("""{"id": 2, "file_url": "https://x/f.png", "large_file_url": "https://x/s.jpg", "preview_file_url": "https://x/p.jpg"}"""),
            post("""{"id": 1, "file_url": "https://x/g.png", "large_file_url": "https://x/t.jpg", "preview_file_url": "https://x/q.jpg"}"""),
        )
        val c = AutoSetup(BooruApi(java.io.File("build/tmp"))).fit(CustomApi(fileField = "", sampleField = "", previewField = ""), posts)
        assertEquals("file_url", c.fileField)
        assertEquals("large_file_url", c.sampleField)
        assertEquals("preview_file_url", c.previewField)
    }

    @Test fun aWorkingPathIsKept() {
        val posts = listOf(post("""{"id": 1, "file": {"url": "https://x/f.png"}, "file_url": "https://x/f.png"}"""))
        assertEquals("file.url", AutoSetup(BooruApi(java.io.File("build/tmp"))).fit(CustomApi(fileField = "file.url"), posts).fileField)
    }
}
