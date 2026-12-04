package app.amphora

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.core.content.edit
import app.amphora.sdk.AmphoraLocale
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.engine.Component
import app.amphora.sdk.session.LaunchResult
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionState
import app.amphora.sdk.settings.SettingLevel
import java.lang.ref.WeakReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The app's object graph: the SDK plus the few things screens share. Manual
 * DI, one per process, created on first use (never in the `:wine` process).
 */
class AppGraph(val app: Application) {
    /** Work that must outlive the screen that started it: launches, removals. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val sdk: AmphoraSdk = AmphoraSdk.get(app)
    val messages = Messages()
    val prefs = UiPrefs(app)
    val launcher = Launcher(sdk, messages, scope, ::string)

    /** Resolves a string resource using the currently active in-app language. */
    fun string(@StringRes id: Int, vararg args: Any): String = AmphoraLocale.wrap(app).getString(id, *args)
}

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("no AppGraph") }

/** One-line notices for the snackbar, with an optional action (Undo, Log). */
class Messages {
    private val flow = MutableSharedFlow<Message>(extraBufferCapacity = 8)
    val events: SharedFlow<Message> = flow.asSharedFlow()
    private val dismissFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val dismissals: SharedFlow<Unit> = dismissFlow.asSharedFlow()

    fun show(
        text: String,
        tone: Message.Tone = Message.Tone.Info,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
    ) {
        flow.tryEmit(Message(text, tone, actionLabel, onAction))
    }

    fun dismiss() {
        dismissFlow.tryEmit(Unit)
    }
}

data class Message(
    val text: String,
    val tone: Tone,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
) {
    enum class Tone { Info, Ok, Warn, Error }
}

/** UI preferences: not settings (those belong to the SDK), just how screens are shown. */
class UiPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _settingsLevel = MutableStateFlow(readLevel())
    val settingsLevel: StateFlow<SettingLevel> = _settingsLevel.asStateFlow()

    fun setSettingsLevel(level: SettingLevel) {
        prefs.edit { putString(KEY_LEVEL, level.name) }
        _settingsLevel.value = level
    }

    /** Where the add-game browser was last, so it reopens there. */
    var browseDir: String?
        get() = prefs.getString(KEY_BROWSE, null)
        set(value) = prefs.edit { putString(KEY_BROWSE, value) }

    private fun readLevel(): SettingLevel =
        prefs.getString(KEY_LEVEL, null)?.let { name -> SettingLevel.entries.firstOrNull { it.name == name } }
            ?: SettingLevel.Basic

    private companion object {
        const val KEY_LEVEL = "settings.level"
        const val KEY_BROWSE = "browse.dir"
    }
}

/** The key a launch button registers under in [LaunchAnchors]. */
val LaunchTarget.anchorKey: String
    get() =
        when (this) {
            is LaunchTarget.Play -> "game:${game.id}"
            is LaunchTarget.Tool -> "tool:${tool.name}"
        }

/**
 * Where each launch button is now, so a flood that left from it can come back
 * to it. Holds layout coordinates weakly: screens come and go, and a detached
 * button is simply not there to land on.
 */
class LaunchAnchors {
    private val coordinates = HashMap<String, WeakReference<LayoutCoordinates>>()

    fun put(key: String, layout: LayoutCoordinates) {
        coordinates[key] = WeakReference(layout)
    }

    fun boundsOf(key: String): Rect? = coordinates[key]?.get()
        ?.takeIf { it.isAttached }
        ?.boundsInRoot()
        ?.takeIf { it.width > 1f && it.height > 1f }
}

/**
 * The flood that was on screen when the library went behind the session. The
 * system's task snapshot of the library shows it, so the library comes back
 * showing it too, then returns it to the button it left from.
 */
data class ReturnFlood(val anchorKey: String, val floodColor: Color, val accentMorph: Boolean)

/** Active Canvas color-flood expansion from the tapped Start button into [SessionActivity]. */
data class LaunchTransition(
    val target: LaunchTarget,
    val origin: Rect?,
    val floodColor: Color,
    val accentMorph: Boolean = true,
    val startedAt: Long = System.currentTimeMillis(),
    val onCovered: () -> Unit,
)

/**
 * Starts sessions and turns every outcome into something the user can read.
 * Launches run in the app scope: leaving the screen must not cancel one
 * halfway through handing over to the session process.
 */
class Launcher(
    private val sdk: AmphoraSdk,
    private val messages: Messages,
    private val scope: CoroutineScope,
    private val string: (Int, Array<out Any>) -> String,
) {
    private val _transition = MutableStateFlow<LaunchTransition?>(null)
    val transition: StateFlow<LaunchTransition?> = _transition.asStateFlow()
    private var transitionCleanupJob: Job? = null
    private val _returning = MutableStateFlow<ReturnFlood?>(null)
    val returning: StateFlow<ReturnFlood?> = _returning.asStateFlow()
    val anchors = LaunchAnchors()

    /** The component [target] needs that this recipe lacks (x86 without FEX), if any. */
    fun missingComponent(target: LaunchTarget): Component? {
        val game = (target as? LaunchTarget.Play)?.game ?: return null
        return Component.Fex.takeIf { !game.arch.native && it !in sdk.recipe.components }
    }

    fun launch(
        target: LaunchTarget,
        origin: Rect? = null,
        accentMorph: Boolean = true,
        floodColor: Color = Color(0xFF0B0C0E),
        hostContext: Context? = null,
    ) {
        val canFlood = sdk.runtime.current != null && sdk.sessions.state.value is SessionState.Idle
        val covered = CompletableDeferred<Unit>()
        val active =
            if (canFlood) {
                LaunchTransition(
                    target = target,
                    origin = origin,
                    floodColor = floodColor,
                    accentMorph = accentMorph,
                    onCovered = { covered.complete(Unit) },
                )
            } else {
                null
            }
        if (active != null) {
            transitionCleanupJob?.cancel()
            _returning.value = null
            _transition.value = active
        }
        val hostActivity = hostContext?.findActivity()
        scope.launch {
            val result =
                sdk.sessions.launch(
                    target = target,
                    floodColor = active?.floodColor?.toArgb(),
                    hostActivity = hostActivity,
                    awaitReadyToPresent = active?.let { { covered.await() } },
                    launchStartedAt = active?.startedAt ?: System.currentTimeMillis(),
                )
            when (result) {
                is LaunchResult.Started -> {
                    result.warnings.forEach { messages.show(it, Message.Tone.Warn) }
                    if (active != null) {
                        // Hold solid flood until SessionActivity covers MainActivity (ON_STOP),
                        // with a fallback timeout if the host stayed visible.
                        transitionCleanupJob?.cancel()
                        transitionCleanupJob =
                            scope.launch {
                                delay(TRANSITION_HANDOFF_TIMEOUT_MS)
                                if (_transition.value === active) _transition.value = null
                            }
                    }
                }
                is LaunchResult.Busy -> {
                    covered.cancel()
                    if (active != null && _transition.value === active) _transition.value = null
                    messages.show(string(R.string.msg_session_busy, arrayOf(result.session.title)), Message.Tone.Warn)
                }
                LaunchResult.RuntimeNotReady -> {
                    covered.cancel()
                    if (active != null && _transition.value === active) _transition.value = null
                    messages.show(string(R.string.msg_runtime_not_ready, emptyArray()), Message.Tone.Warn)
                }
                is LaunchResult.Failed -> {
                    covered.cancel()
                    if (active != null && _transition.value === active) _transition.value = null
                    messages.show(string(R.string.msg_launch_failed, arrayOf(result.message)), Message.Tone.Error)
                }
            }
        }
    }

    /** Clears the launch flood overlay once SessionActivity has taken the foreground. */
    fun clearTransition() {
        transitionCleanupJob?.cancel()
        transitionCleanupJob = null
        _transition.value = null
    }

    /**
     * The library stopped: a flood still on screen is what its task snapshot shows,
     * so keep it as the return flood the library comes back with.
     */
    fun onHostStopped() {
        val active = _transition.value ?: return
        _returning.value = ReturnFlood(active.target.anchorKey, active.floodColor, active.accentMorph)
        clearTransition()
    }

    /** The return flood has landed (or faded): the library is itself again. */
    fun clearReturn() {
        _returning.value = null
    }

    fun resume() {
        if (!sdk.sessions.resume()) {
            messages.show(string(R.string.msg_session_already_ended, emptyArray()), Message.Tone.Info)
        }
    }

    fun end() {
        scope.launch {
            sdk.sessions.end()
            messages.show(string(R.string.msg_session_ended, emptyArray()), Message.Tone.Ok)
        }
    }

    private companion object {
        const val TRANSITION_HANDOFF_TIMEOUT_MS = 2_500L
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
