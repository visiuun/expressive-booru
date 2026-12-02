package dev.vis.booru.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiTagTest {
    private fun post(vararg tags: String) = Post(sourceId = "s", id = 1, tags = tags.toList())

    @Test fun recognisesEachSitesSpelling() {
        assertTrue(post("1girl", "ai-generated").isAi) // Danbooru, yande.re
        assertTrue(post("ai_generated").isAi) // Gelbooru, Rule34, e621
        assertTrue(post("AI_Assisted").isAi)
        assertTrue(post("stable_diffusion").isAi)
        assertTrue(post("novelai").isAi)
    }

    @Test fun ignoresLookalikes() {
        assertFalse(post("1girl", "solo").isAi)
        assertFalse(post("aiko_(character)", "aiming").isAi)
        assertFalse(post("rain").isAi)
    }
}
