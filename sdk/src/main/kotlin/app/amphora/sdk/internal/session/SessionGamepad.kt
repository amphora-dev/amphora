package app.amphora.sdk.internal.session

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.CombinedVibration
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.RequiresApi
import app.amphora.sdk.internal.driver.WineDriver
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Native transport to `wineandroid.so`'s host-side gamepad hub (memfd seqlock + eventfd). */
internal interface GamepadPort {
    @Suppress("LongParameterList")
    fun connect(id: Int, vid: Int, pid: Int, version: Int, busType: Int, flags: Int, name: String): Boolean

    fun disconnect(id: Int)

    @Suppress("LongParameterList")
    fun update(id: Int, buttons: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int, hatX: Int, hatY: Int)

    companion object {
        val Native: GamepadPort =
            object : GamepadPort {
                override fun connect(
                    id: Int,
                    vid: Int,
                    pid: Int,
                    version: Int,
                    busType: Int,
                    flags: Int,
                    name: String,
                ): Boolean = WineDriver.wine_gamepad_connect(id, vid, pid, version, busType, flags, name)

                override fun disconnect(id: Int) = WineDriver.wine_gamepad_disconnect(id)

                override fun update(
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
                ) = WineDriver.wine_gamepad_update(id, buttons, lx, ly, rx, ry, lt, rt, hatX, hatY)
            }
    }
}

/** Pure snapshot of a single gamepad's normalized state (matches `include/wine/android_gamepad.h`). */
internal data class GamepadState(
    var buttons: Int = 0,
    var lx: Int = 0,
    var ly: Int = 0,
    var rx: Int = 0,
    var ry: Int = 0,
    var lt: Int = 0,
    var rt: Int = 0,
    var hatX: Int = 0,
    var hatY: Int = 0,
    var dpadButtonMask: Int = 0,
)

/**
 * Bridges Android physical gamepads (via [InputManager]) and virtual/test gamepads
 * onto the shared `wineandroid.so` -> `winebus.sys` memfd+eventfd channel.
 *
 * Rumble callbacks from Wine are coalesced non-blockingly on the main handler
 * so high-frequency haptics updates never stall game threads or UI dispatch.
 */
internal class SessionGamepad(
    context: Context,
    private val log: (String) -> Unit,
    private val port: GamepadPort = GamepadPort.Native,
    private val onPhysicalCountChanged: (Int) -> Unit = {},
) : InputManager.InputDeviceListener {
    private data class TrackedDevice(
        val id: Int,
        val virtual: Boolean,
        val hasRumble: Boolean,
        val rightStickXAxis: Int = MotionEvent.AXIS_Z,
        val rightStickYAxis: Int = MotionEvent.AXIS_RZ,
        val leftTriggerAxis: Int = MotionEvent.AXIS_LTRIGGER,
        val rightTriggerAxis: Int = MotionEvent.AXIS_RTRIGGER,
        val hasAnalogTriggers: Boolean = false,
        val state: GamepadState = GamepadState(),
    )

    private val inputManager = context.getSystemService(InputManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val devices = HashMap<Int, TrackedDevice>()
    private val pendingRumble = HashMap<Int, Runnable>()
    private var started = false

    fun start() {
        if (started) return
        started = true
        inputManager.registerInputDeviceListener(this, handler)
        for (id in inputManager.inputDeviceIds) {
            inputManager.getInputDevice(id)?.let(::maybeAttachPhysical)
        }
    }

    fun stop() {
        if (!started) return
        started = false
        inputManager.unregisterInputDeviceListener(this)
        for (r in pendingRumble.values) handler.removeCallbacks(r)
        pendingRumble.clear()
        val ids = devices.keys.toList()
        for (id in ids) {
            cancelHardwareRumble(id)
            port.disconnect(id)
        }
        devices.clear()
        notifyPhysicalCount()
    }

    // InputManager.InputDeviceListener

    override fun onInputDeviceAdded(deviceId: Int) {
        inputManager.getInputDevice(deviceId)?.let(::maybeAttachPhysical)
    }

    override fun onInputDeviceRemoved(deviceId: Int) {
        val tracked = devices.remove(deviceId) ?: return
        if (tracked.virtual) {
            devices[deviceId] = tracked
            return
        }
        pendingRumble.remove(deviceId)?.let(handler::removeCallbacks)
        port.disconnect(deviceId)
        log("amphora: gamepad removed id=$deviceId")
        notifyPhysicalCount()
    }

    override fun onInputDeviceChanged(deviceId: Int) {
        if (devices.containsKey(deviceId)) return
        inputManager.getInputDevice(deviceId)?.let(::maybeAttachPhysical)
    }

    // Physical input forwarding (called from SessionActivity)

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val tracked = devices[event.deviceId] ?: return false
        if (tracked.virtual) return false
        val down =
            when (event.action) {
                KeyEvent.ACTION_DOWN -> true
                KeyEvent.ACTION_UP -> false
                else -> return false
            }
        if (event.repeatCount > 0) return mapKeyCode(event.keyCode) != UNMAPPED_KEY

        val mapped = mapKeyCode(event.keyCode)
        if (mapped == UNMAPPED_KEY) return false

        val st = tracked.state
        when (mapped) {
            KEY_L2 -> if (!tracked.hasAnalogTriggers) st.lt = if (down) AXIS_MAX else 0
            KEY_R2 -> if (!tracked.hasAnalogTriggers) st.rt = if (down) AXIS_MAX else 0
            else -> {
                if (down) st.buttons = st.buttons or mapped else st.buttons = st.buttons and mapped.inv()
                if (mapped and DPAD_ALL_MASK != 0) {
                    if (down) {
                        st.dpadButtonMask = st.dpadButtonMask or mapped
                    } else {
                        st.dpadButtonMask = st.dpadButtonMask and mapped.inv()
                    }
                    syncHatFromDpadButtons(st)
                }
            }
        }
        pushState(tracked)
        return true
    }

    fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_MOVE) return false
        val src = event.source
        if ((src and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK &&
            (src and InputDevice.SOURCE_GAMEPAD) != InputDevice.SOURCE_GAMEPAD
        ) {
            return false
        }
        val tracked = devices[event.deviceId] ?: return false
        if (tracked.virtual) return false
        val device = event.device ?: inputManager.getInputDevice(event.deviceId)
        val st = tracked.state

        st.lx = normalizeStickAxis(event, device, MotionEvent.AXIS_X, invert = false)
        st.ly = normalizeStickAxis(event, device, MotionEvent.AXIS_Y, invert = true)
        st.rx = normalizeStickAxis(event, device, tracked.rightStickXAxis, invert = false)
        st.ry = normalizeStickAxis(event, device, tracked.rightStickYAxis, invert = true)

        if (tracked.hasAnalogTriggers) {
            st.lt = normalizeTriggerAxis(event, device, tracked.leftTriggerAxis)
            st.rt = normalizeTriggerAxis(event, device, tracked.rightTriggerAxis)
        }

        val hx = hatDirection(event.getAxisValue(MotionEvent.AXIS_HAT_X))
        val hy = hatDirection(event.getAxisValue(MotionEvent.AXIS_HAT_Y))
        if (hx != 0 || hy != 0 || st.dpadButtonMask == 0) {
            st.hatX = hx
            st.hatY = hy
            st.buttons = (st.buttons and DPAD_ALL_MASK.inv()) or dpadMaskFromHat(hx, hy)
        }

        pushState(tracked)
        return true
    }

    // Virtual / deterministic test gamepad API (shares the exact same memfd+eventfd path)

    fun connectVirtual(id: Int, name: String, hasRumble: Boolean): Boolean {
        val flags = FLAG_VIRTUAL or if (hasRumble) FLAG_RUMBLE else 0
        if (!port.connect(id, DEFAULT_XBOX_VID, DEFAULT_XBOX_PID, DEFAULT_VERSION, BUS_USB, flags, name)) {
            return false
        }
        devices[id] = TrackedDevice(id = id, virtual = true, hasRumble = hasRumble)
        log("amphora: virtual gamepad connected id=$id name=$name rumble=$hasRumble")
        return true
    }

    @Suppress("LongParameterList")
    fun updateVirtual(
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
    ): Boolean {
        val tracked = devices[id] ?: return false
        val st = tracked.state
        st.buttons = buttons
        st.lx = lx
        st.ly = ly
        st.rx = rx
        st.ry = ry
        st.lt = lt
        st.rt = rt
        st.hatX = hatX
        st.hatY = hatY
        pushState(tracked)
        return true
    }

    fun disconnectVirtual(id: Int) {
        val tracked = devices.remove(id) ?: return
        pendingRumble.remove(id)?.let(handler::removeCallbacks)
        port.disconnect(id)
        log("amphora: virtual gamepad disconnected id=${tracked.id}")
    }

    // Rumble callback from Wine (non-blocking coalescing)

    fun onRumble(id: Int, lowFreq: Int, highFreq: Int, durationMs: Int) {
        val tracked = devices[id] ?: return
        log("amphora: gamepad rumble id=$id low=$lowFreq high=$highFreq dur=$durationMs")
        if (tracked.virtual || !tracked.hasRumble) return

        pendingRumble.remove(id)?.let(handler::removeCallbacks)
        val task =
            Runnable {
                pendingRumble.remove(id)
                applyHardwareRumble(id, lowFreq, highFreq, durationMs)
            }
        pendingRumble[id] = task
        handler.post(task)
    }

    private fun maybeAttachPhysical(device: InputDevice) {
        if (device.isVirtual || devices.containsKey(device.id)) return
        if (!isPhysicalGamepad(device)) return

        val hasRx = device.getMotionRange(MotionEvent.AXIS_Z) != null
        val rightX = if (hasRx) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX
        val rightY =
            if (device.getMotionRange(MotionEvent.AXIS_RZ) != null) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY
        val leftTrig =
            when {
                device.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null -> MotionEvent.AXIS_LTRIGGER
                device.getMotionRange(MotionEvent.AXIS_BRAKE) != null -> MotionEvent.AXIS_BRAKE
                else -> -1
            }
        val rightTrig =
            when {
                device.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null -> MotionEvent.AXIS_RTRIGGER
                device.getMotionRange(MotionEvent.AXIS_GAS) != null -> MotionEvent.AXIS_GAS
                else -> -1
            }
        val hasRumble = deviceHasRumble(device)
        val flags = if (hasRumble) FLAG_RUMBLE else 0
        val vid = device.vendorId.takeIf { it > 0 } ?: DEFAULT_XBOX_VID
        val pid = device.productId.takeIf { it > 0 } ?: DEFAULT_XBOX_PID
        val name = device.name.ifBlank { "Android Gamepad" }

        if (!port.connect(device.id, vid, pid, DEFAULT_VERSION, BUS_UNKNOWN, flags, name)) return
        devices[device.id] =
            TrackedDevice(
                id = device.id,
                virtual = false,
                hasRumble = hasRumble,
                rightStickXAxis = rightX,
                rightStickYAxis = rightY,
                leftTriggerAxis = leftTrig,
                rightTriggerAxis = rightTrig,
                hasAnalogTriggers = leftTrig >= 0 || rightTrig >= 0,
            )
        log("amphora: gamepad connected id=${device.id} vid=${vid.toString(16)} pid=${pid.toString(16)} name=$name")
        notifyPhysicalCount()
    }

    private fun notifyPhysicalCount() {
        onPhysicalCountChanged(devices.values.count { !it.virtual })
    }

    private fun pushState(tracked: TrackedDevice) {
        val st = tracked.state
        port.update(tracked.id, st.buttons, st.lx, st.ly, st.rx, st.ry, st.lt, st.rt, st.hatX, st.hatY)
    }

    private fun deviceHasRumble(device: InputDevice): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        device.vibratorManager.vibratorIds.isNotEmpty()
    } else {
        @Suppress("DEPRECATION")
        device.vibrator.hasVibrator()
    }

    private fun applyHardwareRumble(id: Int, lowFreq: Int, highFreq: Int, durationMs: Int) {
        val device = inputManager.getInputDevice(id) ?: return
        val lowAmp = scaleAmplitude(lowFreq)
        val highAmp = scaleAmplitude(highFreq)
        val dur = durationMs.coerceIn(0, MAX_RUMBLE_MS).toLong()
        if ((lowAmp == 0 && highAmp == 0) || dur == 0L) {
            cancelHardwareRumble(id)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            applyRumbleApi31(device, lowAmp, highAmp, dur)
        } else {
            @Suppress("DEPRECATION")
            val v = device.vibrator
            if (v.hasVibrator()) {
                val amp = max(lowAmp, highAmp)
                v.vibrate(VibrationEffect.createOneShot(dur, amp))
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyRumbleApi31(device: InputDevice, lowAmp: Int, highAmp: Int, dur: Long) {
        val mgr = device.vibratorManager
        val ids = mgr.vibratorIds
        if (ids.isEmpty()) return
        val combined =
            if (ids.size >= 2) {
                val parallel = CombinedVibration.startParallel()
                if (lowAmp > 0) parallel.addVibrator(ids[0], VibrationEffect.createOneShot(dur, lowAmp))
                if (highAmp > 0) parallel.addVibrator(ids[1], VibrationEffect.createOneShot(dur, highAmp))
                parallel.combine()
            } else {
                CombinedVibration.createParallel(VibrationEffect.createOneShot(dur, max(lowAmp, highAmp)))
            }
        mgr.vibrate(combined)
    }

    private fun cancelHardwareRumble(id: Int) {
        val device = inputManager.getInputDevice(id) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            device.vibratorManager.cancel()
        } else {
            @Suppress("DEPRECATION")
            device.vibrator.cancel()
        }
    }

    companion object {
        const val BTN_A = 1 shl 0
        const val BTN_B = 1 shl 1
        const val BTN_X = 1 shl 2
        const val BTN_Y = 1 shl 3
        const val BTN_LB = 1 shl 4
        const val BTN_RB = 1 shl 5
        const val BTN_BACK = 1 shl 6
        const val BTN_START = 1 shl 7
        const val BTN_L3 = 1 shl 8
        const val BTN_R3 = 1 shl 9
        const val BTN_DPAD_UP = 1 shl 10
        const val BTN_DPAD_RIGHT = 1 shl 11
        const val BTN_DPAD_DOWN = 1 shl 12
        const val BTN_DPAD_LEFT = 1 shl 13
        const val BTN_GUIDE = 1 shl 16

        const val FLAG_RUMBLE = 1 shl 0
        const val FLAG_VIRTUAL = 1 shl 1

        private const val BUS_UNKNOWN = 0
        private const val BUS_USB = 1
        private const val DEFAULT_XBOX_VID = 0x045e
        private const val DEFAULT_XBOX_PID = 0x028e
        private const val DEFAULT_VERSION = 0x0114

        private const val DPAD_ALL_MASK = BTN_DPAD_UP or BTN_DPAD_RIGHT or BTN_DPAD_DOWN or BTN_DPAD_LEFT
        private const val UNMAPPED_KEY = 0
        private const val KEY_L2 = -1
        private const val KEY_R2 = -2

        private const val AXIS_MIN = -32768
        private const val AXIS_MAX = 32767
        private const val DEFAULT_FLAT = 0.05f
        private const val HAT_THRESHOLD = 0.5f
        private const val MAX_RUMBLE_MS = 10_000

        internal fun isPhysicalGamepad(device: InputDevice): Boolean {
            val sources = device.sources
            val isGamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
            val isJoystick = (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (!isGamepad && !isJoystick) return false
            val hasKeys = device.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B).any { it }
            val hasSticks =
                device.getMotionRange(MotionEvent.AXIS_X) != null &&
                    device.getMotionRange(MotionEvent.AXIS_Y) != null
            return hasKeys || hasSticks
        }

        internal fun mapKeyCode(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> BTN_A
            KeyEvent.KEYCODE_BUTTON_B -> BTN_B
            KeyEvent.KEYCODE_BUTTON_X -> BTN_X
            KeyEvent.KEYCODE_BUTTON_Y -> BTN_Y
            KeyEvent.KEYCODE_BUTTON_L1 -> BTN_LB
            KeyEvent.KEYCODE_BUTTON_R1 -> BTN_RB
            KeyEvent.KEYCODE_BUTTON_L2 -> KEY_L2
            KeyEvent.KEYCODE_BUTTON_R2 -> KEY_R2
            KeyEvent.KEYCODE_BUTTON_SELECT -> BTN_BACK
            KeyEvent.KEYCODE_BUTTON_START -> BTN_START
            KeyEvent.KEYCODE_BUTTON_THUMBL -> BTN_L3
            KeyEvent.KEYCODE_BUTTON_THUMBR -> BTN_R3
            KeyEvent.KEYCODE_BUTTON_MODE -> BTN_GUIDE
            KeyEvent.KEYCODE_DPAD_UP -> BTN_DPAD_UP
            KeyEvent.KEYCODE_DPAD_RIGHT -> BTN_DPAD_RIGHT
            KeyEvent.KEYCODE_DPAD_DOWN -> BTN_DPAD_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> BTN_DPAD_LEFT
            else -> UNMAPPED_KEY
        }

        internal fun scaleStick(raw: Float, flat: Float, invert: Boolean): Int {
            val clamped = raw.coerceIn(-1f, 1f)
            if (abs(clamped) <= flat) return 0
            val v = if (invert) -clamped else clamped
            return if (v >= 0f) {
                (v * AXIS_MAX).roundToInt().coerceIn(0, AXIS_MAX)
            } else {
                (v * (-AXIS_MIN)).roundToInt().coerceIn(AXIS_MIN, 0)
            }
        }

        internal fun scaleTrigger(raw: Float): Int =
            (raw.coerceIn(0f, 1f) * AXIS_MAX).roundToInt().coerceIn(0, AXIS_MAX)

        internal fun scaleAmplitude(intensity: Int): Int {
            val clamped = intensity.coerceIn(0, 65535)
            if (clamped == 0) return 0
            return ((clamped * 255 + 32767) / 65535).coerceIn(1, 255)
        }

        internal fun hatDirection(raw: Float): Int = when {
            raw <= -HAT_THRESHOLD -> -1
            raw >= HAT_THRESHOLD -> 1
            else -> 0
        }

        internal fun dpadMaskFromHat(hatX: Int, hatY: Int): Int {
            var mask = 0
            if (hatY < 0) mask = mask or BTN_DPAD_UP
            if (hatY > 0) mask = mask or BTN_DPAD_DOWN
            if (hatX < 0) mask = mask or BTN_DPAD_LEFT
            if (hatX > 0) mask = mask or BTN_DPAD_RIGHT
            return mask
        }

        private fun syncHatFromDpadButtons(st: GamepadState) {
            st.hatX =
                when {
                    (st.dpadButtonMask and BTN_DPAD_LEFT) != 0 -> -1
                    (st.dpadButtonMask and BTN_DPAD_RIGHT) != 0 -> 1
                    else -> 0
                }
            st.hatY =
                when {
                    (st.dpadButtonMask and BTN_DPAD_UP) != 0 -> -1
                    (st.dpadButtonMask and BTN_DPAD_DOWN) != 0 -> 1
                    else -> 0
                }
        }

        private fun normalizeStickAxis(event: MotionEvent, device: InputDevice?, axis: Int, invert: Boolean): Int {
            val range = device?.getMotionRange(axis, event.source) ?: device?.getMotionRange(axis)
            val flat = range?.flat?.coerceAtLeast(DEFAULT_FLAT) ?: DEFAULT_FLAT
            return scaleStick(event.getAxisValue(axis), flat, invert)
        }

        private fun normalizeTriggerAxis(event: MotionEvent, device: InputDevice?, axis: Int): Int {
            if (axis < 0) return 0
            val value = event.getAxisValue(axis)
            val range = device?.getMotionRange(axis, event.source) ?: device?.getMotionRange(axis)
            val normalized =
                if (range != null && range.min < 0f && range.max > range.min) {
                    (value - range.min) / (range.max - range.min)
                } else {
                    value
                }
            return scaleTrigger(normalized)
        }
    }
}
