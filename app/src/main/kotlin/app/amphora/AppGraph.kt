package app.amphora

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.edit
import app.amphora.sdk.AmphoraLocale
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.engine.Component
import app.amphora.sdk.session.LaunchResult
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.settings.SettingLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    /** The component [target] needs that this recipe lacks (x86 without FEX), if any. */
    fun missingComponent(target: LaunchTarget): Component? {
        val game = (target as? LaunchTarget.Play)?.game ?: return null
        return Component.Fex.takeIf { !game.arch.native && it !in sdk.recipe.components }
    }

    fun launch(target: LaunchTarget) {
        scope.launch {
            when (val result = sdk.sessions.launch(target)) {
                is LaunchResult.Started -> result.warnings.forEach { messages.show(it, Message.Tone.Warn) }
                is LaunchResult.Busy ->
                    messages.show(string(R.string.msg_session_busy, arrayOf(result.session.title)), Message.Tone.Warn)
                LaunchResult.RuntimeNotReady ->
                    messages.show(string(R.string.msg_runtime_not_ready, emptyArray()), Message.Tone.Warn)
                is LaunchResult.Failed ->
                    messages.show(string(R.string.msg_launch_failed, arrayOf(result.message)), Message.Tone.Error)
            }
        }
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
}
