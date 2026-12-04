package app.amphora.sdk.internal.session

import android.annotation.SuppressLint
import android.content.Context
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.core.content.edit
import app.amphora.sdk.R
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.LocaleWrap
import app.amphora.sdk.internal.driver.WineDriver
import app.amphora.sdk.internal.window.DriverPort
import app.amphora.sdk.internal.window.PresentMetrics
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.internal.window.SurfaceHost
import app.amphora.sdk.internal.window.TopView
import app.amphora.sdk.internal.window.TouchMode
import app.amphora.sdk.internal.window.TrackpadCursorState
import app.amphora.sdk.internal.window.WindowTree
import app.amphora.sdk.session.SessionPhase
import app.amphora.sdk.settings.Resolution
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Where a session is, as the session process sees it. */
internal enum class Stage(@get:StringRes val labelRes: Int) {
    Driver(R.string.amphora_stage_driver),
    Launch(R.string.amphora_stage_launch),
    Desktop(R.string.amphora_stage_desktop),
    GameWindow(R.string.amphora_stage_game),
    Running(R.string.amphora_stage_running),
    Ending(R.string.amphora_stage_ending),
    Failed(R.string.amphora_stage_failed),
    ;

    val booting: Boolean get() = this == Driver || this == Launch || this == Desktop || this == GameWindow
}

/** In-session performance HUD level ("display.hud"). */
internal enum class HudMode(val key: String) {
    Off("off"),
    Mini("mini"),
    Fps("fps"),
    Detail("detail"),
    ;

    /** Cycles through the visible HUD tiers when the user taps the HUD directly. */
    fun nextActive(): HudMode = when (this) {
        Off -> Mini
        Mini -> Fps
        Fps -> Detail
        Detail -> Mini
    }

    companion object {
        fun of(key: String): HudMode = entries.firstOrNull { it.key == key } ?: Off
    }
}

/** Corner where the performance HUD snaps when chosen from the session menu. */
internal enum class HudCorner {
    TopLeft,
    TopRight,
    BottomLeft,
    BottomRight,
}

/** Performance HUD background opacity preset. */
internal enum class HudOpacity(val key: String, val bgAlpha: Float, val borderAlpha: Float, val label: String) {
    Ghost("ghost", 0.30f, 0.35f, "30%"),
    Balanced("balanced", 0.58f, 0.72f, "60%"),
    Solid("solid", 0.84f, 1.0f, "85%"),
    ;

    companion object {
        fun of(key: String?): HudOpacity = entries.firstOrNull { it.key == key } ?: Balanced
    }
}

/** On-screen virtual gamepad sizing multiplier. */
internal enum class GamepadScale(val factor: Float) {
    Compact(0.85f),
    Standard(1.0f),
    Large(1.15f),
}

/** On-screen virtual gamepad surface opacity preset. */
internal enum class GamepadOpacity(val surfaceAlpha: Float, val label: String) {
    Subtle(0.35f, "35%"),
    Balanced(0.55f, "55%"),
    Bold(0.75f, "75%"),
}

internal data class SessionUi(
    val title: String,
    val gameId: String? = null,
    val iconPath: String? = null,
    val exePath: String? = null,
    val isGame: Boolean = true,
    val stage: Stage,
    val startedAt: Long,
    /** When the user tapped launch, so the boot timer runs on from the tap; [startedAt] when unknown. */
    val launchedAt: Long = startedAt,
    val desktop: Resolution,
    val scale: ScaleMode,
    val hud: HudMode = HudMode.Off,
    val hudCorner: HudCorner = HudCorner.TopRight,
    val hudOpacity: HudOpacity = HudOpacity.Balanced,
    val hudLocked: Boolean = false,
    val touchMode: TouchMode = TouchMode.Direct,
    val virtualGamepad: Boolean = false,
    val gamepadScale: GamepadScale = GamepadScale.Standard,
    val gamepadOpacity: GamepadOpacity = GamepadOpacity.Balanced,
    val physicalGamepads: Int = 0,
    val dpi: Int,
    val runtime: String,
    val graphicsStack: String = "Turnip UBWC · SurfaceControl",
    val syncAudioStack: String = "Android fsync · AAudio",
    val logFile: File,
    val runningSince: Long? = null,
    val failure: String? = null,
    val menuOpen: Boolean = false,
    val menuHandleVisible: Boolean = true,
    val trackpadGuideVisible: Boolean = false,
) {
    val overlayVisible: Boolean get() = stage != Stage.Running || menuOpen || trackpadGuideVisible
    val virtualGamepadVisible: Boolean
        get() = stage == Stage.Running && !menuOpen && !trackpadGuideVisible && virtualGamepad
}

/**
 * The session, inside the `:wine` process: loads the driver, starts Wine,
 * builds the window tree and keeps `sessions/current.json` up to date. One
 * per process, outliving activity instances; the activity only lends it a
 * [SurfaceHost] to show the desktop in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal object SessionHost : WindowTree.Events {
    private val scope = MainScope()

    /** Record writes, in order and off the main thread. */
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private val _ui = MutableStateFlow<SessionUi?>(null)
    val ui: StateFlow<SessionUi?> = _ui.asStateFlow()

    private val _pointerCapture = MutableStateFlow(false)
    val pointerCapture: StateFlow<Boolean> = _pointerCapture.asStateFlow()

    private val _trackpadCursor = MutableStateFlow(TrackpadCursorState(0f, 0f))
    val trackpadCursor: StateFlow<TrackpadCursorState> = _trackpadCursor.asStateFlow()

    var spec: SessionSpec? = null
        private set

    @SuppressLint("StaticFieldLeak")
    private var appContext: Context? = null

    // Built on the application context: the views outlive activity instances.
    @SuppressLint("StaticFieldLeak")
    private var tree: WindowTree? = null
    private var wine: java.lang.Process? = null

    // Read by writeRecord() and kept @Volatile so R8 cannot eliminate it in release builds.
    @Volatile
    private var sessionLock: SessionLock? = null
    private var records: SessionRecords? = null
    private var log: SessionLog? = null

    @SuppressLint("StaticFieldLeak")
    private var audio: SessionAudio? = null

    @SuppressLint("StaticFieldLeak")
    private var network: SessionNetwork? = null

    @SuppressLint("StaticFieldLeak")
    private var gamepad: SessionGamepad? = null

    // Lent by the activity between attach() and detach().
    @SuppressLint("StaticFieldLeak")
    private var surface: SurfaceHost? = null
    private var onExit: (() -> Unit)? = null
    private var phase = SessionPhase.Starting
    private var desktopSize: String? = null
    private var appContentReady = false
    private var contentFrameSeen = false
    private var bootRevealJob: Job? = null
    private var contentSettleJob: Job? = null
    private var startedAt = 0L
    private var heartbeat: Job? = null
    private var endVeil: CompletableDeferred<Unit>? = null
    private var exitStopped: CompletableDeferred<Unit>? = null
    private var activityStarted = false
    private val presentDrainBuf = LongArray(128)

    val active: Boolean get() = spec != null

    /** The view keys and the soft keyboard go to. */
    val focusTarget: View? get() = tree?.focusTarget

    /** Turns the desktop into a text editor for the soft keyboard, or back. Returns the view to restart input on. */
    @MainThread
    fun softKeyboard(on: Boolean): View? {
        val tree = tree ?: return null
        tree.softKeyboard = on
        return tree.focusTarget
    }

    @MainThread
    fun attach(surface: SurfaceHost, onExit: () -> Unit) {
        this.surface = surface
        this.onExit = onExit
        surface.mode = _ui.value?.scale ?: ScaleMode.Fit
        surface.letterboxTouchHandler = { event -> tree?.handleLetterboxTouch(event) ?: false }
        tree?.top?.let(surface::show)
        audio?.onForeground()
    }

    @MainThread
    fun presentMetrics(): PresentMetrics {
        val host = surface ?: return PresentMetrics.Idle
        val drained = WineDriver.drainPresents(presentDrainBuf)
        for (i in 0 until drained) host.recordPresent(presentDrainBuf[i])
        return host.presentMetrics()
    }

    @MainThread
    fun onForeground() {
        audio?.onForeground()
    }

    @MainThread
    fun onActivityStarted() {
        activityStarted = true
    }

    @MainThread
    fun onActivityStopped() {
        activityStarted = false
        exitStopped?.complete(Unit)
    }

    @MainThread
    fun detach(surface: SurfaceHost) {
        if (this.surface !== surface) return
        surface.letterboxTouchHandler = null
        surface.clear()
        this.surface = null
        onExit = null
    }

    /** Starts the session described by [spec]. Once per process. */
    @MainThread
    fun begin(context: Context, spec: SessionSpec, screenWidth: Int, screenHeight: Int, launchedAt: Long? = null) {
        check(this.spec == null) { "session already running in this process" }
        val app = context.applicationContext
        val strings = LocaleWrap.wrap(app)
        this.appContext = app
        this.spec = spec
        appContentReady = false
        contentFrameSeen = false
        bootRevealJob?.cancel()
        bootRevealJob = null
        contentSettleJob?.cancel()
        contentSettleJob = null
        startedAt = System.currentTimeMillis()
        val log = SessionLog(File(spec.logFile)).also { this.log = it }
        SessionService.start(app)
        audio = SessionAudio(app, log::line).also { it.acquire() }
        network = SessionNetwork(app, SessionNetwork.resolvFile(File(spec.prefixDir)), log::line).also { it.start() }
        val desktop = spec.desktop
        val scale = ScaleMode.of(spec.scale)
        val hud = HudMode.of(spec.hud)
        val touchMode = TouchMode.of(spec.touchMode)
        _trackpadCursor.value = TrackpadCursorState(desktop.width / 2f, desktop.height / 2f)
        val tuDebug = spec.env["TU_DEBUG"].orEmpty()
        val graphicsStack =
            if (tuDebug.contains("noubwc", ignoreCase = true)) {
                "Turnip · SurfaceControl"
            } else {
                "Turnip UBWC · SurfaceControl"
            }
        val syncStack = if (spec.env["WINEFSYNC"] == "0") "wineserver" else "Android fsync"
        val syncAudioStack = "$syncStack · AAudio"
        val uxPrefs = app.getSharedPreferences(UX_PREFS, Context.MODE_PRIVATE)
        val menuHandleVisible = uxPrefs.getBoolean(KEY_MENU_HANDLE_VISIBLE, true)
        val hudOpacity = HudOpacity.of(uxPrefs.getString(KEY_HUD_OPACITY, null))
        val hudLocked = uxPrefs.getBoolean(KEY_HUD_LOCKED, false)
        _ui.value =
            SessionUi(
                title = spec.title,
                gameId = spec.gameId,
                iconPath = spec.iconPath,
                exePath = spec.exePath,
                isGame = spec.gameId != null,
                stage = Stage.Driver,
                startedAt = startedAt,
                launchedAt = launchedAt?.takeIf { it in (startedAt - MAX_LAUNCH_LEAD_MS)..startedAt } ?: startedAt,
                desktop = desktop,
                scale = scale,
                hud = hud,
                hudOpacity = hudOpacity,
                hudLocked = hudLocked,
                touchMode = touchMode,
                dpi = spec.dpi,
                runtime = spec.runtimeName,
                graphicsStack = graphicsStack,
                syncAudioStack = syncAudioStack,
                logFile = File(spec.logFile),
                menuHandleVisible = menuHandleVisible,
            )
        surface?.mode = scale
        log.line("session process pid ${Process.myPid()}, screen ${screenWidth}x$screenHeight, desktop $desktop")

        scope.launch {
            val lock = SessionLock(File(spec.lockFile))
            try {
                withContext(Dispatchers.IO) { lock.hold() }
            } catch (e: IOException) {
                return@launch fail(strings.getString(R.string.amphora_err_lock_session, e.message ?: ""), e)
            }
            sessionLock = lock
            records = SessionRecords(File(spec.recordFile))
            writeRecord()
            heartbeat =
                scope.launch {
                    while (isActive) {
                        delay(HEARTBEAT_MS)
                        writeRecord()
                    }
                }

            try {
                withContext(Dispatchers.IO) { WineDriver.load(File(spec.unixLibDir)) }
            } catch (e: UnsatisfiedLinkError) {
                return@launch fail(strings.getString(R.string.amphora_err_load_driver, e.message ?: ""), e)
            } catch (e: SecurityException) {
                return@launch fail(strings.getString(R.string.amphora_err_load_driver, e.message ?: ""), e)
            }
            val tree =
                WindowTree(
                    context.applicationContext,
                    DriverPort.Native,
                    desktop.width,
                    desktop.height,
                    this@SessionHost,
                    spec.frameRate.toIntOrNull(),
                )
            this@SessionHost.tree = tree
            tree.touchMode = _ui.value?.touchMode ?: touchMode
            val ipcSocket =
                "amphora-wine-${context.packageName}-${Process.myPid()}".takeIf { name ->
                    try {
                        Os.setenv(IPC_SOCKET_ENV, name, true)
                        true
                    } catch (e: ErrnoException) {
                        AmphoraLog.w("failed to set $IPC_SOCKET_ENV", e)
                        false
                    }
                }
            WineDriver.start(tree)
            gamepad =
                SessionGamepad(
                    context = app,
                    log = log::line,
                    onPhysicalCountChanged = { count -> _ui.update { it?.copy(physicalGamepads = count) } },
                ).also { it.start() }
            stage(Stage.Launch)

            val process =
                try {
                    withContext(Dispatchers.IO) { startWine(spec, ipcSocket) }
                } catch (e: IOException) {
                    return@launch fail(strings.getString(R.string.amphora_err_start_wine, e.message ?: ""), e)
                }
            wine = process
            log.line("wine started")
            if (_ui.value?.stage == Stage.Launch) stage(Stage.Desktop)
            val code = withContext(Dispatchers.IO) { process.waitFor() }
            onWineExited(code)
        }
    }

    private fun startWine(spec: SessionSpec, ipcSocket: String?): java.lang.Process = ProcessBuilder(spec.argv())
        .directory(File(spec.workingDir))
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(File(spec.logFile)))
        .apply {
            environment().putAll(spec.env)
            environment()[WineProcesses.SESSION_ID_ENV] = spec.id
            if (ipcSocket != null) environment()[IPC_SOCKET_ENV] = ipcSocket
        }.start()

    private suspend fun onWineExited(code: Int) {
        log?.line("wine exited with code $code")
        val stage = _ui.value?.stage
        if (stage != null && stage.booting) {
            val message =
                appContext?.let { LocaleWrap.wrap(it).getString(R.string.amphora_err_wine_exited_early, code) }
                    ?: "Wine exited (code $code) before showing a desktop. Check the log for details."
            fail(message, null)
            return
        }
        // The driver exits the process when the desktop disconnects; this is the fallback.
        delay(EXIT_GRACE_MS)
        log?.line("still running ${EXIT_GRACE_MS}ms after wine exited; cleaning up and exiting")
        spec?.let { s ->
            withContext(Dispatchers.IO) {
                WineProcesses.sweep(
                    context = appContext,
                    prefixRoot = File(s.prefixDir),
                    runtimeRoot = runtimeRootOf(s),
                    log = log?.let { l -> { msg -> l.line(msg) } },
                )
            }
        }
        exit()
    }

    // WindowTree.Events

    override fun onDesktop(view: TopView) {
        surface?.show(view)
        spec?.let { WineDriver.wine_config_changed(it.dpi) }
    }

    override fun onDesktopSized(width: Int, height: Int) {
        desktopSize = "${width}x$height"
        if (phase == SessionPhase.Starting) phase = SessionPhase.Running
        log?.line("desktop ${width}x$height")
        val waitForGame = spec?.gameId != null && !appContentReady
        _ui.update {
            if (it == null) return@update null
            val nextStage =
                when {
                    !it.stage.booting -> it.stage
                    waitForGame -> Stage.GameWindow
                    else -> Stage.Running
                }
            it.copy(
                stage = nextStage,
                desktop = Resolution(width, height),
                runningSince =
                if (nextStage == Stage.Running) it.runningSince ?: System.currentTimeMillis() else it.runningSince,
            )
        }
        if (waitForGame && bootRevealJob == null) {
            bootRevealJob =
                scope.launch {
                    delay(APP_CONTENT_TIMEOUT_MS)
                    if (!appContentReady) {
                        log?.line("app window timeout; revealing desktop")
                        revealRunning()
                    }
                }
        }
        writeRecord()
    }

    override fun onAppContentReady() {
        if (appContentReady) return
        appContentReady = true
        bootRevealJob?.cancel()
        bootRevealJob = null
        log?.line("app window ready")
        if (desktopSize != null) {
            // When wineandroid.so reports the first 3D frame directly, wait for it (with a safe
            // fallback cap) so BootScreen opens onto a real rendered frame instead of a dark swapchain.
            val settleMs =
                when {
                    contentFrameSeen -> CONTENT_SETTLE_GDI_MS
                    WineDriver.supportsNativePresents() -> CONTENT_SETTLE_3D_NATIVE_MS
                    else -> CONTENT_SETTLE_3D_MS
                }
            scheduleContentReveal(settleMs)
        }
    }

    private fun scheduleContentReveal(delayMs: Long) {
        contentSettleJob?.cancel()
        contentSettleJob =
            scope.launch {
                delay(delayMs)
                revealRunning()
            }
    }

    private fun revealRunning() {
        _ui.update {
            if (it == null || !it.stage.booting) return@update it
            it.copy(
                stage = Stage.Running,
                runningSince = it.runningSince ?: System.currentTimeMillis(),
            )
        }
    }

    override fun onPointerCapture(capture: Boolean) {
        log?.line("pointer capture=$capture")
        _pointerCapture.value = capture
    }

    override fun onGamepadRumble(id: Int, lowFreq: Int, highFreq: Int, durationMs: Int) {
        gamepad?.onRumble(id, lowFreq, highFreq, durationMs)
    }

    override fun onFramePresented() {
        if (!WineDriver.supportsNativePresents()) surface?.recordPresent()
        if (!contentFrameSeen) {
            contentFrameSeen = true
            if (appContentReady && desktopSize != null && _ui.value?.stage?.booting == true) {
                scheduleContentReveal(CONTENT_SETTLE_GDI_MS)
            }
        }
    }

    override fun onPresentMetricsReset() {
        WineDriver.drainPresents(presentDrainBuf)
        surface?.resetPresentMetrics()
    }

    override fun onTrackpadCursor(state: TrackpadCursorState) {
        _trackpadCursor.value = state
    }

    // Physical gamepad forwarding from SessionActivity

    fun dispatchGamepadKey(event: KeyEvent): Boolean = gamepad?.dispatchKeyEvent(event) ?: false

    fun dispatchGamepadMotion(event: MotionEvent): Boolean = gamepad?.dispatchGenericMotionEvent(event) ?: false

    // Virtual / deterministic test input helpers (used by debug builds and future virtual pad)

    fun connectVirtualGamepad(id: Int, name: String, hasRumble: Boolean): Boolean =
        gamepad?.connectVirtual(id, name, hasRumble) ?: false

    @Suppress("LongParameterList")
    fun updateVirtualGamepad(
        id: Int,
        buttons: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
        hatX: Int,
        hatY: Int,
    ): Boolean = gamepad?.updateVirtual(id, buttons, lx, ly, rx, ry, lt, rt, hatX, hatY) ?: false

    fun disconnectVirtualGamepad(id: Int) {
        gamepad?.disconnectVirtual(id)
    }

    fun injectRelativeMouse(dx: Int, dy: Int, buttons: Int, action: Int, vscroll: Int): Boolean {
        val targetHwnd = tree?.desktop?.hwnd ?: 0
        return tree?.relativeMotion(targetHwnd, action, dx, dy, buttons, vscroll) ?: false
    }

    // Menu & Live Controls

    @MainThread
    fun setScale(mode: ScaleMode) {
        surface?.mode = mode
        _ui.update { it?.copy(scale = mode) }
    }

    @MainThread
    fun setHud(mode: HudMode) {
        _ui.update { it?.copy(hud = mode) }
    }

    @MainThread
    fun cycleHudMode() {
        _ui.update { ui -> ui?.copy(hud = ui.hud.nextActive()) }
    }

    @MainThread
    fun setHudCorner(corner: HudCorner) {
        _ui.update { it?.copy(hudCorner = corner) }
    }

    @MainThread
    fun setHudOpacity(opacity: HudOpacity) {
        appContext?.getSharedPreferences(UX_PREFS, Context.MODE_PRIVATE)?.edit {
            putString(KEY_HUD_OPACITY, opacity.key)
        }
        _ui.update { it?.copy(hudOpacity = opacity) }
    }

    @MainThread
    fun setHudLocked(locked: Boolean) {
        appContext?.getSharedPreferences(UX_PREFS, Context.MODE_PRIVATE)?.edit {
            putBoolean(KEY_HUD_LOCKED, locked)
        }
        _ui.update { it?.copy(hudLocked = locked) }
    }

    @MainThread
    fun setMenuHandleVisible(visible: Boolean) {
        appContext?.getSharedPreferences(UX_PREFS, Context.MODE_PRIVATE)?.edit {
            putBoolean(KEY_MENU_HANDLE_VISIBLE, visible)
        }
        _ui.update { it?.copy(menuHandleVisible = visible) }
    }

    @MainThread
    fun setTouchMode(mode: TouchMode) {
        val previous = _ui.value?.touchMode
        tree?.touchMode = mode
        var showGuide = false
        if (mode == TouchMode.Trackpad && previous != TouchMode.Trackpad) {
            val prefs = appContext?.getSharedPreferences(UX_PREFS, Context.MODE_PRIVATE)
            if (prefs != null && !prefs.getBoolean(KEY_TRACKPAD_GUIDE_SHOWN, false)) {
                prefs.edit { putBoolean(KEY_TRACKPAD_GUIDE_SHOWN, true) }
                showGuide = true
            }
        }
        _ui.update { ui ->
            ui?.copy(
                touchMode = mode,
                trackpadGuideVisible = ui.trackpadGuideVisible || showGuide,
            )
        }
    }

    @MainThread
    fun dismissTrackpadGuide() {
        _ui.update { it?.copy(trackpadGuideVisible = false) }
    }

    @MainThread
    fun setVirtualGamepad(enabled: Boolean) {
        val current = _ui.value?.virtualGamepad ?: false
        if (enabled == current) return
        if (enabled) {
            if (connectVirtualGamepad(OVERLAY_GAMEPAD_ID, OVERLAY_GAMEPAD_NAME, hasRumble = false)) {
                _ui.update { it?.copy(virtualGamepad = true) }
            }
        } else {
            disconnectVirtualGamepad(OVERLAY_GAMEPAD_ID)
            _ui.update { it?.copy(virtualGamepad = false) }
        }
    }

    @MainThread
    fun setGamepadScale(scale: GamepadScale) {
        _ui.update { it?.copy(gamepadScale = scale) }
    }

    @MainThread
    fun setGamepadOpacity(opacity: GamepadOpacity) {
        _ui.update { it?.copy(gamepadOpacity = opacity) }
    }

    /** Sends a synthetic PC shortcut keypress (press + brief hold + release) to the Wine desktop. */
    @MainThread
    fun sendShortcutKey(keyCode: Int, metaState: Int = 0) {
        val tree = tree ?: return
        val hwnd = tree.desktop?.hwnd ?: return
        val altHeld = (metaState and KeyEvent.META_ALT_ON) != 0
        val now = System.currentTimeMillis()
        if (altHeld) {
            tree.key(hwnd, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, 0, metaState))
        }
        tree.key(hwnd, KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState))
        scope.launch {
            delay(SHORTCUT_RELEASE_MS)
            val currentTree = this@SessionHost.tree ?: return@launch
            val upTime = System.currentTimeMillis()
            currentTree.key(hwnd, KeyEvent(now, upTime, KeyEvent.ACTION_UP, keyCode, 0, metaState))
            if (altHeld) {
                currentTree.key(hwnd, KeyEvent(now, upTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, 0, 0))
            }
        }
    }

    @Suppress("LongParameterList")
    fun updateOverlayGamepad(
        buttons: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        lt: Int,
        rt: Int,
        hatX: Int,
        hatY: Int,
    ) {
        updateVirtualGamepad(OVERLAY_GAMEPAD_ID, buttons, lx, ly, rx, ry, lt, rt, hatX, hatY)
    }

    fun toggleMenu() {
        _ui.update { ui ->
            when {
                ui == null -> null
                ui.stage == Stage.Running -> ui.copy(menuOpen = !ui.menuOpen)
                else -> ui
            }
        }
    }

    fun closeMenu() {
        _ui.update { it?.copy(menuOpen = false) }
    }

    /** Ends the session: `wineserver -k`, and the driver takes the process down when the desktop goes. */
    fun end() {
        val spec = spec ?: return exit()
        val current = _ui.value ?: return exit()
        if (current.stage == Stage.Ending) return
        if (current.stage == Stage.Failed) return exit()
        if (current.virtualGamepad) {
            disconnectVirtualGamepad(OVERLAY_GAMEPAD_ID)
            _ui.update { it?.copy(virtualGamepad = false) }
        }
        val veil = CompletableDeferred<Unit>().also { endVeil = it }
        stage(Stage.Ending)
        phase = SessionPhase.Ending
        val recordJob = writeRecord()
        log?.line("end requested in the session")
        scope.launch {
            // Wine's driver `_exit`s the process as soon as the desktop goes. Cover the game
            // first, then let SessionActivity finish cleanly while :wine is still alive so
            // MainActivity takes the screen with zero black window-death gap; kill Wine right after.
            withTimeoutOrNull(END_VEIL_TIMEOUT_MS) { veil.await() }
            recordJob?.join()
            val closeActivity = onExit
            if (closeActivity != null) {
                val stopped = if (activityStarted) CompletableDeferred<Unit>().also { exitStopped = it } else null
                closeActivity()
                if (stopped != null) {
                    withTimeoutOrNull(EXIT_HANDOFF_TIMEOUT_MS) { stopped.await() }
                    exitStopped = null
                }
            }
            withContext(Dispatchers.IO) { WineServer.kill(spec) }
            delay(EXIT_GRACE_MS)
            log?.line("still running ${EXIT_GRACE_MS}ms after wineserver -k; forcing cleanup")
            withContext(Dispatchers.IO) {
                WineServer.kill(spec, timeoutSeconds = FORCE_KILL_SERVER_TIMEOUT_S, force = true)
                WineProcesses.sweep(
                    context = appContext,
                    prefixRoot = File(spec.prefixDir),
                    runtimeRoot = runtimeRootOf(spec),
                    log = log?.let { l -> { msg -> l.line(msg) } },
                )
            }
            exit()
        }
    }

    /** The ending screen has covered the game in the flood color. */
    @MainThread
    fun onEndVeilCovered() {
        endVeil?.complete(Unit)
    }

    private fun runtimeRootOf(spec: SessionSpec): File? = File(spec.unixLibDir).parentFile?.parentFile?.parentFile

    /** Appends a non-fatal warning to the session log (e.g. foreground promotion degraded). */
    fun logWarning(message: String) {
        log?.line("warn: $message")
    }

    /** Leaves for good: the driver cannot be started again in this process. */
    fun exit() {
        bootRevealJob?.cancel()
        bootRevealJob = null
        contentSettleJob?.cancel()
        contentSettleJob = null
        heartbeat?.cancel()
        heartbeat = null
        gamepad?.stop()
        gamepad = null
        network?.stop()
        network = null
        audio?.release()
        audio = null
        sessionLock?.close()
        sessionLock = null
        // Stop SessionService synchronously BEFORE finishAndRemoveTask() / killProcess() so
        // AMS clears the service record and does not re-queue onTaskRemoved or restart :wine.
        appContext?.let(SessionService::stop)
        onExit?.invoke()
        // One beat for the task's close transition to take the window before the process goes.
        scope.launch {
            delay(EXIT_KILL_DELAY_MS)
            Process.killProcess(Process.myPid())
        }
    }

    private fun fail(message: String, error: Throwable?) {
        AmphoraLog.e(message, error)
        log?.line("failed: $message")
        bootRevealJob?.cancel()
        bootRevealJob = null
        contentSettleJob?.cancel()
        contentSettleJob = null
        heartbeat?.cancel()
        heartbeat = null
        gamepad?.stop()
        gamepad = null
        network?.stop()
        network = null
        audio?.release()
        audio = null
        // Keep sessionLock held while Stage.Failed is shown: :wine is still alive and
        // SessionHost.active remains true until exit() terminates the process.
        appContext?.let(SessionService::stop)
        _ui.update { it?.copy(stage = Stage.Failed, failure = message, menuOpen = false) }
    }

    private fun stage(stage: Stage) {
        _ui.update { it?.copy(stage = stage) }
    }

    private fun writeRecord(): Job? {
        if (sessionLock?.isHeld != true) return null
        val spec = spec ?: return null
        val records = records ?: return null
        val record = SessionRecord(spec, Process.myPid(), startedAt, System.currentTimeMillis(), phase, desktopSize)
        return scope.launch(writer) { records.write(record) }
    }

    private const val IPC_SOCKET_ENV = "WINE_ANDROID_SOCKET"
    private const val HEARTBEAT_MS = 5_000L
    private const val APP_CONTENT_TIMEOUT_MS = 8_000L
    private const val CONTENT_SETTLE_GDI_MS = 120L
    private const val CONTENT_SETTLE_3D_MS = 420L
    private const val CONTENT_SETTLE_3D_NATIVE_MS = 3_500L
    private const val UX_PREFS = "amphora_session_ux"
    private const val KEY_TRACKPAD_GUIDE_SHOWN = "trackpad_guide_shown"
    private const val KEY_MENU_HANDLE_VISIBLE = "menu_handle_visible"
    private const val KEY_HUD_OPACITY = "hud_opacity"
    private const val KEY_HUD_LOCKED = "hud_locked"
    private const val EXIT_GRACE_MS = 4_000L
    private const val EXIT_HANDOFF_TIMEOUT_MS = 400L
    private const val EXIT_KILL_DELAY_MS = 280L
    private const val END_VEIL_TIMEOUT_MS = 1_600L
    private const val MAX_LAUNCH_LEAD_MS = 10 * 60_000L
    private const val FORCE_KILL_SERVER_TIMEOUT_S = 2L
    private const val OVERLAY_GAMEPAD_ID = -100
    private const val OVERLAY_GAMEPAD_NAME = "Amphora Virtual Controller"
    private const val SHORTCUT_RELEASE_MS = 45L
}
