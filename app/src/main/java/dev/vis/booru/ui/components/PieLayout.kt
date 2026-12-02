package dev.vis.booru.ui.components

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/**
 * Where a radial menu's slices go. Angles are degrees, clockwise from +x (screen coordinates).
 * Slot k spans [start + k·sweep, start + (k+1)·sweep] and shows item [order]`[k]`.
 */
data class PieLayout(
    val cx: Float,
    val cy: Float,
    val start: Float,
    val sweep: Float,
    val inner: Float,
    val outer: Float,
    val corner: Float,
    val order: List<Int>,
    val full: Boolean,
) {
    val span: Float get() = sweep * order.size
    fun slotCenter(k: Int): Float = start + (k + 0.5f) * sweep

    /** Slot the finger points at; outside a partial fan, the nearest end slot within [tolerance]. */
    fun slotAt(angle: Float, tolerance: Float = 25f): Int {
        val n = order.size
        if (n == 0) return -1
        val rel = norm(angle - start)
        if (rel < span) return (rel / sweep).toInt().coerceIn(0, n - 1)
        val pastEnd = rel - span
        val beforeStart = 360f - rel
        return when {
            pastEnd <= beforeStart && pastEnd <= tolerance -> n - 1
            beforeStart < pastEnd && beforeStart <= tolerance -> 0
            else -> -1
        }
    }
}

internal fun norm(deg: Float): Float = ((deg % 360f) + 360f) % 360f

private fun rad(deg: Float) = Math.toRadians(deg.toDouble())

/**
 * Lays out [n] slices around a touch at ([x], [y]) inside the safe rectangle.
 *
 * The hub stays under the finger. With room all round, the slices make a full circle, item 0 at
 * the top and the rest clockwise. Near an edge they fan across the widest open arc instead, in
 * the same circular order (cut on the blocked side, so each item stays on its side of the
 * circle), and the fan reaches further out when the arc is tight so slices keep a usable size.
 *
 * [pad] is extra room the hovered slice needs (it pops outward); [minSliceArc] is the smallest
 * slice width at the rim; [gap] and [corner] are the full-size slice gap and corner radius.
 */
fun layoutPie(
    x: Float, y: Float,
    left: Float, top: Float, right: Float, bottom: Float,
    n: Int,
    inner: Float, outer: Float, pad: Float,
    minSliceArc: Float, gap: Float, corner: Float,
): PieLayout {
    // The hub may overhang the edge; it never leaves the finger.
    val cx = if (right > left) x.coerceIn(left, right) else (left + right) / 2f
    val cy = if (bottom > top) y.coerceIn(top, bottom) else (top + bottom) / 2f
    val count = n.coerceAtLeast(1)

    fun full() = PieLayout(cx, cy, -90f - 180f / count, 360f / count, inner, outer, corner, (0 until n).toList(), true)

    val step = 2f
    val samples = (360f / step).toInt()
    var chosen: Pair<Float, IntArray>? = null // radius to (run start index, run length)
    var bestRatio = -1f
    for (scale in floatArrayOf(1f, 1.2f, 1.4f, 1.65f, 1.9f)) {
        val r = outer * scale
        val reach = r + pad
        val free = BooleanArray(samples) { i ->
            val a = rad(i * step)
            val px = cx + (cos(a) * reach).toFloat()
            val py = cy + (sin(a) * reach).toFloat()
            px in left..right && py in top..bottom
        }
        if (free.all { it }) {
            if (scale == 1f) return full()
            continue
        }
        val run = longestRun(free) ?: continue
        val spanDeg = (run[1] - 1) * step
        val needed = count * Math.toDegrees((minSliceArc / r).toDouble()).toFloat()
        val ratio = spanDeg / needed
        if (ratio > bestRatio) { bestRatio = ratio; chosen = r to run }
        if (spanDeg >= needed) { chosen = r to run; break }
    }
    val (r, run) = chosen ?: return full()
    val span = ((run[1] - 1) * step).coerceAtLeast(count * 10f)
    val start = run[0] * step
    val sweep = span / count

    // Keep the circular order, cut on the blocked side.
    val cut = start + span / 2f + 180f
    val order = (0 until n).sortedBy { i -> norm(-90f + i * 360f / count - cut) }

    // Narrow slices get smaller corners and start further out so they never pinch to nothing.
    // When the fan reaches further, the band keeps the normal pie's thickness instead of
    // stretching into long blades: it just sits further from the hub.
    val c = corner * (sweep / 60f).coerceAtMost(1f)
    val h = gap / 2f + c
    val ringInner = maxOf(inner, (h / sin(rad(sweep * 0.3f))).toFloat() - c, r - (outer - inner))
    val ringOuter = maxOf(r, ringInner + 2 * c + minSliceArc * 0.75f)
    return PieLayout(cx, cy, start, sweep, ringInner, ringOuter, c, order, false)
}

/** Longest circular run of true values: [start index, length], or null when there is none. */
private fun longestRun(free: BooleanArray): IntArray? {
    val n = free.size
    val firstBlocked = free.indexOfFirst { !it }
    if (firstBlocked < 0) return intArrayOf(0, n)
    var best: IntArray? = null
    var runStart = -1
    var len = 0
    for (k in 1..n) {
        val i = (firstBlocked + k) % n
        if (free[i]) {
            if (len == 0) runStart = i
            len++
            if (best == null || len > best[1]) best = intArrayOf(runStart, len)
        } else len = 0
    }
    return best
}

/** Whether every slice's corners lie inside the rectangle (used by tests). */
internal fun PieLayout.fits(left: Float, top: Float, right: Float, bottom: Float, pad: Float): Boolean =
    (0..order.size).all { k ->
        val a = rad(start + k * sweep)
        val px = cx + (cos(a) * (outer + pad)).toFloat()
        val py = cy + (sin(a) * (outer + pad)).toFloat()
        px >= left - 1f && px <= right + 1f && py >= top - 1f && py <= bottom + 1f
    }

@Suppress("unused")
private fun asinDeg(v: Float) = Math.toDegrees(asin(v.toDouble())).toFloat()
