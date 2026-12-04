package app.amphora.ui.components

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * The system animator duration scale (Developer options, or "Remove animations"
 * in accessibility). 0 means the user turned motion off: transitions should jump
 * to their end state, and hand-written delays should scale with it.
 */
@Composable
public fun rememberAnimatorScale(): Float {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }
}

/** [ms] scaled by the animator duration scale. */
public fun scaledMs(ms: Int, scale: Float): Long = (ms * scale).toLong().coerceAtLeast(0L)
