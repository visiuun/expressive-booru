package dev.vis.booru.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phone-sized safe area in px at 2.625x (411 x 800 dp). */
class PieLayoutTest {
    private val d = 2.625f
    private val w = 411 * d
    private val h = 800 * d

    private fun pie(x: Float, y: Float) = layoutPie(
        x * d, y * d, 0f, 0f, w, h, 6,
        inner = 42 * d, outer = 108 * d, pad = 10 * d, minSliceArc = 64 * d, gap = 6 * d, corner = 12 * d,
    )

    @Test fun fullCircleInTheMiddle() {
        val p = pie(205f, 400f)
        assertTrue(p.full)
        assertEquals(60f, p.sweep, 0.01f)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), p.order)
        // Item 0 at the top, download (4) lower left, favorite (5) upper left.
        assertEquals(0, p.order[p.slotAt(-90f)])
        assertEquals(4, p.order[p.slotAt(150f)])
        assertEquals(5, p.order[p.slotAt(210f)])
    }

    @Test fun staysUnderTheFingerAtEveryEdge() {
        for ((x, y) in listOf(30f to 400f, 381f to 400f, 205f to 30f, 205f to 770f, 40f to 40f, 371f to 760f)) {
            val p = pie(x, y)
            assertEquals("x at $x,$y", x * d, p.cx, 0.5f)
            assertEquals("y at $x,$y", y * d, p.cy, 0.5f)
            assertFalse(p.full)
            assertTrue("fits at $x,$y", p.fits(0f, 0f, w, h, 10 * d))
            // Slices stay at least the minimum width at the rim.
            assertTrue("slice width at $x,$y", Math.toRadians(p.sweep.toDouble()) * p.outer >= 64 * d - 1)
        }
    }

    @Test fun leftEdgeKeepsFavoriteAboveDownload() {
        val p = pie(30f, 400f)
        val fav = p.order.indexOf(5)
        val dl = p.order.indexOf(4)
        val favY = kotlin.math.sin(Math.toRadians(p.slotCenter(fav).toDouble()))
        val dlY = kotlin.math.sin(Math.toRadians(p.slotCenter(dl).toDouble()))
        assertTrue("favorite above download", favY < dlY)
    }

    @Test fun pointingPastAFanPicksTheNearEndOnly() {
        val p = pie(30f, 400f)
        val end = p.start + p.span
        assertEquals(p.order.size - 1, p.slotAt(end + 10f))
        assertEquals(0, p.slotAt(p.start - 10f))
        assertEquals(-1, p.slotAt(p.start + p.span / 2f + 180f))
    }
}
