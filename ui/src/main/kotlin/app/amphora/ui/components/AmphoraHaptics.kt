package app.amphora.ui.components

import android.view.HapticFeedbackConstants
import android.view.View

/**
 * Semantic View-level haptics that automatically respect Android's system touch-feedback
 * setting. Keep haptics strictly on user-committed state transitions — never on scrolling
 * or programmatic updates.
 */
public object AmphoraHaptics {
    /** Crisp detent for segmented picks, switches, menu selections, and drag thresholds. */
    public fun tick(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Decisive confirmation for primary launches and saves. */
    public fun confirm(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    /** Subtle rejection pulse when an action is unavailable or blocked. */
    public fun reject(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
    }
}
