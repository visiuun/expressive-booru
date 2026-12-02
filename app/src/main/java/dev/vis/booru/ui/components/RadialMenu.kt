package dev.vis.booru.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.vis.booru.ui.LocalHaptics
import kotlinx.coroutines.flow.drop
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A pie ("pizza") menu: long-press something, and icon-only slices fan out around the finger. Drag
 * onto a slice and let go to pick it; let go in the middle to cancel. Slices are directional, so
 * the finger only has to head the right way, not stay inside the slice.
 */

/** One slice. [label] is spoken by TalkBack and shown in a chip outside the pie while hovered. */
class RadialItem(val icon: ImageVector, val label: String, val active: Boolean = false, val onPick: () -> Unit)

private val OuterRadius = 108.dp
private val InnerRadius = 42.dp
private val Pop = 10.dp
private val Gap = 6.dp

@Stable
class RadialMenuState {
    var open by mutableStateOf(false)
        private set
    /** Centre of the pie in host coordinates; kept after closing so the exit animation stays put. */
    var center by mutableStateOf(Offset.Zero)
        private set
    var items by mutableStateOf<List<RadialItem>>(emptyList())
        private set
    var selected by mutableIntStateOf(-1)
        private set

    internal var host: LayoutCoordinates? = null
    internal var onFinished: (picked: Boolean) -> Unit = {}
    internal var hostSize = androidx.compose.ui.geometry.Size.Zero
    internal var outerPx = 0f
    internal var deadPx = 0f
    internal var slopPx = 0f
    private var source: LayoutCoordinates? = null
    private var touchStart = Offset.Zero
    private var armed = false

    private fun toHost(from: LayoutCoordinates, local: Offset): Offset? {
        val h = host ?: return null
        if (!h.isAttached || !from.isAttached) return null
        return h.localPositionOf(from, local)
    }

    /** Opens the pie at [local] inside [from]; pushed inward so it never leaves the host. */
    fun start(from: LayoutCoordinates, local: Offset, items: List<RadialItem>) {
        val p = toHost(from, local) ?: return
        val margin = outerPx + slopPx * 2
        center = Offset(
            p.x.coerceIn(margin, (hostSize.width - margin).coerceAtLeast(margin)),
            p.y.coerceIn(margin, (hostSize.height - margin).coerceAtLeast(margin)),
        )
        source = from
        touchStart = p
        // When the pie had to move, the finger starts off-centre: wait for a deliberate move before selecting.
        armed = (p - center).getDistance() < deadPx
        this.items = items
        selected = -1
        open = true
    }

    fun move(local: Offset) {
        val from = source ?: return
        val p = toHost(from, local) ?: return
        if (!armed && (p - touchStart).getDistance() > slopPx) armed = true
        if (!armed) return
        val d = p - center
        selected = if (d.getDistance() < deadPx || items.isEmpty()) -1 else {
            val sweep = 360f / items.size
            val deg = Math.toDegrees(atan2(d.y, d.x).toDouble()).toFloat()
            (((deg + 90f + sweep / 2f) % 360f + 360f) % 360f / sweep).toInt().coerceIn(0, items.lastIndex)
        }
    }

    /** Finger lifted: runs the hovered slice, if any. Returns whether something was picked. */
    fun release(): Boolean {
        val pick = items.getOrNull(selected)
        close()
        onFinished(pick != null)
        pick?.onPick?.invoke()
        return pick != null
    }

    fun close() {
        open = false
        selected = -1
        source = null
    }
}

@Composable
fun rememberRadialMenuState() = remember { RadialMenuState() }

/**
 * Hosts a [RadialMenuState]: draws the scrim and pie above [content]. Put it around the whole
 * screen area the pie may cover; triggers inside it use [Modifier.radialMenuTrigger].
 */
@Composable
fun RadialMenuHost(state: RadialMenuState, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val density = LocalDensity.current
    val haptics = LocalHaptics.current
    with(density) {
        state.outerPx = (OuterRadius + Pop).toPx()
        state.deadPx = (InnerRadius * 0.8f).toPx()
        state.slopPx = 12.dp.toPx()
    }
    state.onFinished = { picked -> if (picked) haptics.confirm() }
    LaunchedEffect(state) {
        snapshotFlow { state.open }.drop(1).collect { if (it) haptics.longPress() }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.selected }.drop(1).collect { if (it >= 0 && state.open) haptics.tick() }
    }
    Box(
        modifier.onGloballyPositioned {
            state.host = it
            state.hostSize = androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())
        },
    ) {
        content()
        RadialOverlay(state)
    }
}

@Composable
private fun RadialOverlay(state: RadialMenuState) {
    val motion = MaterialTheme.motionScheme
    val progress by animateFloatAsState(if (state.open) 1f else 0f, motion.fastSpatialSpec(), label = "radialScale")
    val alpha by animateFloatAsState(if (state.open) 1f else 0f, motion.fastEffectsSpec(), label = "radialAlpha")
    if (alpha <= 0.01f && !state.open) return

    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val outer = with(density) { OuterRadius.toPx() }
    val inner = with(density) { InnerRadius.toPx() }
    val pop = with(density) { Pop.toPx() }
    val gap = with(density) { Gap.toPx() }
    val corner = with(density) { 12.dp.toPx() }
    val items = state.items
    val n = items.size.coerceAtLeast(1)
    val sweep = 360f / n
    val c = state.center

    // Per-slice "lift" so the hovered slice pops out with a spring and the old one settles back.
    val lifts = items.indices.map { i ->
        animateFloatAsState(if (i == state.selected) 1f else 0f, motion.fastSpatialSpec(), label = "slice$i").value
    }
    val sliceColor = scheme.secondaryContainer
    val sliceContent = scheme.onSecondaryContainer
    val hotColor = scheme.primary
    val hotContent = scheme.onPrimary
    val hubColor = scheme.surfaceContainerHighest

    Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)))
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = 0.6f + 0.4f * progress
                scaleY = 0.6f + 0.4f * progress
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(
                    if (size.width > 0) c.x / size.width else 0.5f,
                    if (size.height > 0) c.y / size.height else 0.5f,
                )
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                items.indices.forEach { i ->
                    val lift = lifts[i]
                    val mid = Math.toRadians((-90f + i * sweep).toDouble())
                    val shift = Offset((cos(mid) * pop * lift).toFloat(), (sin(mid) * pop * lift).toFloat())
                    slice(
                        c + shift, inner, outer + pop * 0.5f * lift,
                        start = -90f - sweep / 2f + i * sweep, sweep = sweep, gap = gap, corner = corner,
                        color = lerp(sliceColor, hotColor, lift),
                    )
                }
                // Hub: letting go here cancels.
                drawCircle(hubColor, radius = inner - gap, center = c)
            }
            Icon(
                Icons.Rounded.Close, null, tint = scheme.onSurfaceVariant,
                modifier = Modifier.pinAt(c.x, c.y).size(22.dp),
            )
            items.forEachIndexed { i, item ->
                val lift = lifts[i]
                val mid = Math.toRadians((-90f + i * sweep).toDouble())
                val r = (inner + outer) / 2f + pop * 1.25f * lift
                val iconSize = with(density) { (26.dp + 4.dp * lift).toPx() }
                val x = c.x + (cos(mid) * r).toFloat()
                val y = c.y + (sin(mid) * r).toFloat()
                Icon(
                    item.icon, item.label,
                    tint = lerp(sliceContent, hotContent, lift),
                    modifier = Modifier.pinAt(x, y).size(with(density) { iconSize.toDp() }),
                )
            }
            items.getOrNull(state.selected)?.let { item ->
                val clear = outer + pop + with(density) { 28.dp.toPx() }
                val above = c.y - clear - with(density) { 20.dp.toPx() } > 0f
                Surface(
                    shape = CircleShape, color = scheme.inverseSurface, contentColor = scheme.inverseOnSurface,
                    modifier = Modifier.pinAt(c.x, if (above) c.y - clear else c.y + clear),
                ) {
                    Text(item.label, style = MaterialTheme.typography.labelLargeEmphasized, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            }
        }
    }
}

/** Places a child so its centre sits at ([x], [y]) in the parent. */
private fun Modifier.pinAt(x: Float, y: Float) = layout { m, cs ->
    val p = m.measure(cs.copy(minWidth = 0, minHeight = 0))
    layout(p.width, p.height) { p.place(IntOffset((x - p.width / 2f).roundToInt(), (y - p.height / 2f).roundToInt())) }
}

private fun lerp(a: Color, b: Color, t: Float) = androidx.compose.ui.graphics.lerp(a, b, t.coerceIn(0f, 1f))

/**
 * An annular sector with evenly rounded corners and straight, parallel gaps to its neighbours.
 * Built as a smaller sector inset by [corner] on every side, then filled and outlined with a round
 * stroke [corner] thick: the stroke grows it back to full size and rounds each corner identically.
 */
private fun DrawScope.slice(
    c: Offset,
    inner: Float,
    outer: Float,
    start: Float,
    sweep: Float,
    gap: Float,
    corner: Float,
    color: Color,
) {
    val ro = outer - corner
    val ri = inner + corner
    // Distance of each straight side from the slice's boundary ray.
    val h = gap / 2f + corner
    val aOut = Math.toDegrees(asin((h / ro).coerceAtMost(1f)).toDouble()).toFloat()
    val aIn = Math.toDegrees(asin((h / ri).coerceAtMost(1f)).toDouble()).toFloat()
    if (sweep - 2 * aOut <= 0f || sweep - 2 * aIn <= 0f) return
    val path = Path().apply {
        arcTo(Rect(c, ro), start + aOut, sweep - 2 * aOut, forceMoveTo = true)
        arcTo(Rect(c, ri), start + sweep - aIn, -(sweep - 2 * aIn), forceMoveTo = false)
        close()
    }
    drawPath(path, color)
    drawPath(path, color, style = Stroke(width = corner * 2f, join = StrokeJoin.Round))
}

/**
 * Tap runs [onTap]; long-press opens the pie with [items] and tracks the finger until it lifts.
 * Shows a normal pressed state through [interaction], and gives TalkBack every slice as an action.
 */
@Composable
fun Modifier.radialMenuTrigger(
    state: RadialMenuState,
    interaction: MutableInteractionSource,
    onTap: () -> Unit,
    tapLabel: String,
    items: () -> List<RadialItem>,
): Modifier {
    // The gesture loop outlives recompositions; always call the latest callbacks.
    val tap by rememberUpdatedState(onTap)
    val itemsNow by rememberUpdatedState(items)
    val holder = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return this
        .semantics {
            onClick(tapLabel) { tap(); true }
            customActions = itemsNow().map { item -> CustomAccessibilityAction(item.label) { item.onPick(); true } }
        }
        .onGloballyPositioned { holder[0] = it }
        .pointerInput(state, interaction) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val press = PressInteraction.Press(down.position)
                interaction.tryEmit(press)
                val long = awaitLongPressOrCancellation(down.id)
                if (long == null) {
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    val tapped = up != null && up.changedToUpIgnoreConsumed() && !up.isConsumed &&
                        (up.position - down.position).getDistance() < viewConfiguration.touchSlop
                    interaction.tryEmit(if (tapped) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    if (tapped) { up.consume(); tap() }
                    return@awaitEachGesture
                }
                val c = holder[0]
                if (c == null) { interaction.tryEmit(PressInteraction.Cancel(press)); return@awaitEachGesture }
                state.start(c, long.position, itemsNow())
                val finished = drag(long.id) { change ->
                    state.move(change.position)
                    change.consume()
                }
                interaction.tryEmit(PressInteraction.Release(press))
                if (finished) {
                    currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                    state.release()
                } else {
                    state.close()
                }
            }
        }
}
