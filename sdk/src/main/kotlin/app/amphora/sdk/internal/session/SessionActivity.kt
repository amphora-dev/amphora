package app.amphora.sdk.internal.session

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.amphora.sdk.R
import app.amphora.sdk.internal.AmphoraJson
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.LocaleWrap
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.internal.window.SurfaceHost
import app.amphora.sdk.internal.window.TouchMode
import app.amphora.ui.components.AmphoraHaptics
import app.amphora.ui.theme.Amphora
import app.amphora.ui.theme.AmphoraTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException

/**
 * The session's window, in the `:wine` process: the Wine desktop, scaled to
 * the screen, with Amphora's overlay on top (start-up progress, the session
 * menu on the back gesture). The session itself lives in [SessionHost].
 */
internal class SessionActivity : ComponentActivity() {
    private lateinit var surface: SurfaceHost
    private lateinit var hudLayer: TouchPassthroughLayout
    private lateinit var gamepadLayer: ComposeView
    private lateinit var menuHandle: ComposeView
    private lateinit var overlay: ComposeView
    private lateinit var insets: WindowInsetsControllerCompat
    private lateinit var inputMethods: InputMethodManager
    private var imeVisible = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleWrap.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val spec = intent.getStringExtra(EXTRA_SPEC)?.let(::decode)
        // A spec starts one session, once. The system hands the same intent back when it
        // recreates the activity after the session process died (from recents, or under a
        // later launch into the same task): running it again would start a session nobody
        // planned, in a prefix nobody prepared.
        val replayed =
            savedInstanceState != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!SessionHost.active && (spec == null || replayed)) {
            // A resume or a replay for a session that has ended: nothing to show.
            finishAndRemoveTask()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        inputMethods = getSystemService(InputMethodManager::class.java)
        insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hideSystemBars()

        surface = SurfaceHost(this)
        // Layer 1: Non-interactive HUD, first-launch menu hint, and trackpad virtual cursor.
        val hudCompose =
            ComposeView(this).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    val ui by SessionHost.ui.collectAsStateWithLifecycle()
                    val transform by surface.transformFlow.collectAsStateWithLifecycle()
                    val cursor by SessionHost.trackpadCursor.collectAsStateWithLifecycle()
                    AmphoraTheme {
                        ui?.let {
                            SessionHudLayer(
                                ui = it,
                                presentMetrics = surface::presentMetrics,
                                transform = transform,
                                cursor = cursor,
                            )
                        }
                    }
                }
            }
        hudLayer =
            TouchPassthroughLayout(this).apply {
                addView(hudCompose, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }

        // Layer 2: Virtual Xbox controller (only visible when toggled on; empty areas pass through).
        gamepadLayer =
            ComposeView(this).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                isVisible = false
                setContent {
                    val ui by SessionHost.ui.collectAsStateWithLifecycle()
                    val currentUi = ui
                    if (currentUi?.virtualGamepadVisible == true) {
                        AmphoraTheme {
                            VirtualGamepadOverlay(
                                scaleFactor = currentUi.gamepadScale.factor,
                                surfaceAlpha = currentUi.gamepadOpacity.surfaceAlpha,
                                onUpdate = SessionHost::updateOverlayGamepad,
                            )
                        }
                    }
                }
            }

        // Layer 2.5: Tiny top-center pull handle (independent small touch view so Layer 1 stays
        // 100% touch-passthrough while giving touch users a clear, thumb-safe menu trigger).
        menuHandle =
            ComposeView(this).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                isVisible = false
                setContent {
                    AmphoraTheme {
                        val colors = Amphora.colors
                        val view = LocalView.current
                        val desc = stringResource(R.string.amphora_menu_handle_desc)
                        Box(
                            Modifier
                                .windowInsetsPadding(WindowInsets.displayCutout)
                                .size(width = 80.dp, height = 40.dp)
                                .semantics { contentDescription = desc }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Button,
                                    onClickLabel = desc,
                                ) {
                                    AmphoraHaptics.tick(view)
                                    SessionHost.toggleMenu()
                                }
                                .padding(top = 14.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Box(
                                Modifier
                                    .size(width = 50.dp, height = 10.dp)
                                    .clip(CircleShape)
                                    .background(colors.canvas.copy(alpha = 0.42f))
                                    .border(0.5.dp, colors.hairlineStrong.copy(alpha = 0.55f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(width = 34.dp, height = 3.dp)
                                        .clip(CircleShape)
                                        .background(colors.text.copy(alpha = 0.62f)),
                                )
                            }
                        }
                    }
                }
            }

        // Layer 3: Modal overlay (BootScreen, SessionMenu, EndingScreen).
        overlay =
            ComposeView(this).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    val ui by SessionHost.ui.collectAsStateWithLifecycle()
                    AmphoraTheme { ui?.let { SessionOverlay(it, actions) } }
                }
            }
        val root = FrameLayout(this)
        root.addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(hudLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(gamepadLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(
            menuHandle,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL),
        )
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val visible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())
            if (imeVisible && !visible) keyboardClosed()
            imeVisible = visible
            windowInsets
        }

        onBackPressedDispatcher.addCallback(this) { SessionHost.toggleMenu() }
        SessionHost.attach(surface) { finishAndRemoveTask() }

        if (!SessionHost.active && spec != null) {
            val bounds = windowManager.currentWindowMetrics.bounds
            SessionHost.begin(applicationContext, spec, bounds.width(), bounds.height())
        } else if (spec != null && spec.id != SessionHost.spec?.id) {
            AmphoraLog.w("session ${spec.id} asked for while ${SessionHost.spec?.id} runs; ignored")
        }

        lifecycleScope.launch {
            SessionHost.ui.collect { ui ->
                val visible = ui?.overlayVisible ?: true
                if (overlay.isVisible != visible) {
                    // Gone, not transparent: a visible modal overlay would swallow the game's touches.
                    overlay.isVisible = visible
                    if (visible) hideKeyboard() else SessionHost.focusTarget?.requestFocus()
                }
                val padVisible = ui?.virtualGamepadVisible == true
                if (gamepadLayer.isVisible != padVisible) {
                    gamepadLayer.isVisible = padVisible
                }
                val handleVisible = ui?.stage == Stage.Running && !visible
                if (menuHandle.isVisible != handleVisible) {
                    menuHandle.isVisible = handleVisible
                }
                syncPointerCapture()
            }
        }
        lifecycleScope.launch {
            SessionHost.pointerCapture.collect {
                syncPointerCapture()
            }
        }
    }

    private val actions =
        object : OverlayActions {
            override fun resume() = SessionHost.closeMenu()

            override fun keyboard() {
                SessionHost.closeMenu()
                surface.post {
                    val target = SessionHost.softKeyboard(true) ?: return@post
                    target.requestFocus()
                    inputMethods.restartInput(target)
                    WindowCompat.getInsetsController(window, target).show(WindowInsetsCompat.Type.ime())
                }
            }

            override fun end() = SessionHost.end()

            override fun close() = SessionHost.exit()

            override fun setScale(mode: ScaleMode) = SessionHost.setScale(mode)

            override fun setHud(mode: HudMode) = SessionHost.setHud(mode)

            override fun setHudCorner(corner: HudCorner) = SessionHost.setHudCorner(corner)

            override fun setTouchMode(mode: TouchMode) = SessionHost.setTouchMode(mode)

            override fun setVirtualGamepad(enabled: Boolean) = SessionHost.setVirtualGamepad(enabled)

            override fun setGamepadScale(scale: GamepadScale) = SessionHost.setGamepadScale(scale)

            override fun setGamepadOpacity(opacity: GamepadOpacity) = SessionHost.setGamepadOpacity(opacity)

            override fun sendShortcutKey(keyCode: Int, metaState: Int) {
                SessionHost.closeMenu()
                surface.post { SessionHost.sendShortcutKey(keyCode, metaState) }
            }

            override fun dismissTrackpadGuide() = SessionHost.dismissTrackpadGuide()
        }

    /** Back to raw keys, and the bars the keyboard brought along go away again. */
    private fun keyboardClosed() {
        SessionHost.softKeyboard(false)?.let(inputMethods::restartInput)
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        SessionHost.onForeground()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::insets.isInitialized) hideSystemBars()
        syncPointerCapture(hasFocus)
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::overlay.isInitialized && !overlay.isVisible && SessionHost.dispatchGamepadKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (::overlay.isInitialized && !overlay.isVisible && SessionHost.dispatchGamepadMotion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    private fun syncPointerCapture(focused: Boolean = hasWindowFocus()) {
        if (!::overlay.isInitialized) return
        val target = SessionHost.focusTarget ?: return
        val shouldCapture = focused && !overlay.isVisible && SessionHost.pointerCapture.value
        if (shouldCapture) {
            if (!target.hasPointerCapture()) {
                target.requestFocus()
                target.requestPointerCapture()
            }
        } else if (target.hasPointerCapture()) {
            target.releasePointerCapture()
        }
    }

    override fun onDestroy() {
        if (::surface.isInitialized) SessionHost.detach(surface)
        super.onDestroy()
    }

    private fun hideSystemBars() {
        insets.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun hideKeyboard() {
        insets.hide(WindowInsetsCompat.Type.ime())
    }

    private fun decode(json: String): SessionSpec? = try {
        AmphoraJson.decodeFromString(SessionSpec.serializer(), json)
    } catch (e: SerializationException) {
        AmphoraLog.e("bad session spec", e)
        null
    } catch (e: IllegalArgumentException) {
        AmphoraLog.e("bad session spec", e)
        null
    }

    companion object {
        private const val EXTRA_SPEC = "app.amphora.sdk.session.SPEC"

        /**
         * Starts a session. Clears the task: what is left of an ended session
         * (its process dies without finishing the activity) must not be
         * brought back with its old spec.
         */
        fun launchIntent(context: Context, specJson: String): Intent = Intent(context, SessionActivity::class.java)
            .putExtra(EXTRA_SPEC, specJson)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

        /** True for the task [SessionActivity] runs in. */
        fun owns(task: ActivityManager.AppTask): Boolean =
            task.taskInfo?.baseIntent?.component?.className == SessionActivity::class.java.name

        fun resumeIntent(context: Context): Intent = Intent(context, SessionActivity::class.java)
    }
}

/** Strictly non-interactive container for Layer 1 so touches always pass straight to the game. */
private class TouchPassthroughLayout(context: Context) : FrameLayout(context) {
    init {
        isClickable = false
        isFocusable = false
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean = false
}
