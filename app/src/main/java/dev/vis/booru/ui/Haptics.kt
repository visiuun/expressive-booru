package dev.vis.booru.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView

/**
 * Subtle, purposeful haptics (M3: feedback confirms an action, it never decorates). Everything goes
 * through [View.performHapticFeedback], so it follows the system's touch-feedback setting and needs no
 * permission, and everything is a no-op when "Haptic feedback" is off in Settings.
 */
@Stable
class Haptics internal constructor(private val view: View?, private val enabled: () -> Boolean) {
    private fun play(constant: Int) {
        if (enabled()) view?.performHapticFeedback(constant)
    }

    /** A light detent: a pill tab changing, a radial slice coming under the finger, a choice changing. */
    fun tick() = play(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK)

    /** A switch, favorite or mute changing state. */
    fun toggle(on: Boolean) = play(
        if (Build.VERSION.SDK_INT >= 34) (if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF)
        else HapticFeedbackConstants.CLOCK_TICK,
    )

    /** Something completed: a radial action picked, a download queued. */
    fun confirm() = play(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)

    /** Something was let go without effect: a radial menu released on its centre. */
    fun reject() = play(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)

    /** A long-press that opens something (the radial menu). */
    fun longPress() = play(HapticFeedbackConstants.LONG_PRESS)

    companion object {
        val None = Haptics(null) { false }
    }
}

val LocalHaptics = staticCompositionLocalOf { Haptics.None }

/** Haptics bound to the current view; follows the setting live. */
@Composable
fun rememberHaptics(enabled: Boolean): Haptics {
    val view = LocalView.current
    val on = rememberUpdatedState(enabled)
    return remember(view) { Haptics(view) { on.value } }
}
