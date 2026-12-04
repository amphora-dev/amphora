package app.amphora.shell

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.amphora.LaunchAnchors
import app.amphora.Launcher
import app.amphora.LocalAppGraph
import app.amphora.R
import app.amphora.anchorKey
import app.amphora.sdk.engine.Component
import app.amphora.sdk.session.LaunchTarget
import app.amphora.ui.theme.Amphora

/**
 * Where screens start sessions. Launches that this recipe cannot run (an x86
 * game before FEX) ask first instead of failing silently in the session.
 */
@Stable
class LaunchGate internal constructor(
    private val launcher: Launcher,
    private val hostContext: Context,
    private val floodColor: Color,
) {
    internal var pending: Pending? by mutableStateOf(null)
        private set

    fun request(target: LaunchTarget, origin: Rect? = null, accentMorph: Boolean = true) {
        val missing = launcher.missingComponent(target)
        if (missing == null) {
            launcher.launch(target, origin, accentMorph, floodColor, hostContext)
        } else {
            pending = Pending(target, missing, origin, accentMorph)
        }
    }

    internal fun confirm() {
        pending?.let { launcher.launch(it.target, it.origin, it.accentMorph, floodColor, hostContext) }
        pending = null
    }

    internal fun dismiss() {
        pending = null
    }

    internal data class Pending(
        val target: LaunchTarget,
        val missing: Component,
        val origin: Rect? = null,
        val accentMorph: Boolean = true,
    )
}

/**
 * Tracks a launch button: [onBounds] gets where the flood starts, and the
 * launcher's anchors remember it so the flood can come back to it.
 */
fun Modifier.launchAnchor(anchors: LaunchAnchors, target: LaunchTarget, onBounds: (Rect) -> Unit = {}): Modifier =
    onGloballyPositioned {
        anchors.put(target.anchorKey, it)
        onBounds(it.boundsInRoot())
    }

@Composable
fun rememberLaunchGate(): LaunchGate {
    val launcher = LocalAppGraph.current.launcher
    val context = LocalContext.current
    val floodColor = Amphora.colors.canvas
    val gate = remember(launcher, context, floodColor) { LaunchGate(launcher, context, floodColor) }
    gate.pending?.let { (target, missing) ->
        val arch = (target as? LaunchTarget.Play)?.game?.arch?.label ?: "x86"
        val missingLabel = stringResource(missing.labelRes)
        ConfirmDialog(
            overline = stringResource(R.string.gate_missing_overline, missingLabel),
            title = stringResource(R.string.gate_missing_title, arch),
            message =
            stringResource(
                R.string.gate_missing_message,
                target.title,
                arch,
                missingLabel,
                missing.milestone,
            ),
            confirmLabel = stringResource(R.string.gate_launch_anyway),
            onConfirm = gate::confirm,
            onDismiss = gate::dismiss,
        )
    }
    return gate
}
