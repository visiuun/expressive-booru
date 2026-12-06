package dev.vis.booru.data

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomTagsTest {
    private val custom = Custom(BooruApi(java.io.File("build/tmp")))
    private fun obj(json: String) = AppJson.parseToJsonElement(json) as JsonObject

    @Test fun danbooruSplitStrings() {
        val o = obj("""{"tag_string": "1girl pokemon mugicha yumeko_(pokemon) novelai",
            "tag_string_general": "1girl", "tag_string_character": "yumeko_(pokemon)", "tag_string_copyright": "pokemon",
            "tag_string_artist": "mugicha", "tag_string_meta": "", "tag_string_model": "novelai"}""")
        val g = custom.postTagGroups(o, listOf("1girl", "pokemon", "mugicha", "yumeko_(pokemon)", "novelai"))!!
        assertEquals(listOf("mugicha"), g[TagCategory.ARTIST])
        assertEquals(listOf("pokemon"), g[TagCategory.COPYRIGHT])
        assertEquals(listOf("yumeko_(pokemon)"), g[TagCategory.CHARACTER])
        assertEquals(listOf("1girl"), g[TagCategory.GENERAL])
        assertEquals(listOf("novelai"), g[TagCategory.OTHER])
    }

    @Test fun gelbooruTagInfo() {
        val o = obj("""{"tags": "a b c", "tag_info": [{"tag": "a", "type": "artist"}, {"tag": "b", "type": "4"}, {"tag": "c", "type": "general"}]}""")
        val g = custom.postTagGroups(o, listOf("a", "b", "c"))!!
        assertEquals(listOf("a"), g[TagCategory.ARTIST])
        assertEquals(listOf("b"), g[TagCategory.CHARACTER])
        assertEquals(listOf("c"), g[TagCategory.GENERAL])
    }

    @Test fun plainPostsStayUncategorized() = assertNull(custom.postTagGroups(obj("""{"tags": "a b"}"""), listOf("a", "b")))
}
