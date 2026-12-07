package dev.nikonsnap.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Tactile haptic palette modeled after mechanical Nikon camera controls:
 * dial detents, fine knurled ticks, shutter release lock-on, and switch snaps.
 */
@Stable
class CameraHaptics(private val view: View) {

    fun dialDetent() {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(code)
    }

    fun dialMicroTick() {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(code)
    }

    fun shutterRelease() {
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    fun mechanicalToggle() {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun softReject() {
        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
    }
}

@Composable
fun rememberCameraHaptics(): CameraHaptics {
    val view = LocalView.current
    return remember(view) { CameraHaptics(view) }
}
