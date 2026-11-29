package app.amphora.sdk.internal.session

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionGamepadTest {
    @Test
    fun stickScalingAppliesDeadzoneAndOptionalYInversion() {
        assertEquals(0, SessionGamepad.scaleStick(0.03f, 0.05f, invert = false))
        assertEquals(0, SessionGamepad.scaleStick(-0.05f, 0.05f, invert = true))
        assertEquals(32767, SessionGamepad.scaleStick(1.0f, 0.05f, invert = false))
        assertEquals(-32768, SessionGamepad.scaleStick(-1.0f, 0.05f, invert = false))
        // Android Y=-1 (up) maps to XInput +32767; Android Y=+1 (down) maps to XInput -32768.
        assertEquals(32767, SessionGamepad.scaleStick(-1.0f, 0.05f, invert = true))
        assertEquals(-32768, SessionGamepad.scaleStick(1.0f, 0.05f, invert = true))
        assertEquals(32767, SessionGamepad.scaleStick(1.5f, 0.05f, invert = false))
        assertEquals(-32768, SessionGamepad.scaleStick(-1.5f, 0.05f, invert = false))
    }

    @Test
    fun triggerAndRumbleScalingClampToRanges() {
        assertEquals(0, SessionGamepad.scaleTrigger(-0.2f))
        assertEquals(0, SessionGamepad.scaleTrigger(0f))
        assertEquals(16384, SessionGamepad.scaleTrigger(0.5f))
        assertEquals(32767, SessionGamepad.scaleTrigger(1.0f))
        assertEquals(32767, SessionGamepad.scaleTrigger(1.5f))

        assertEquals(0, SessionGamepad.scaleAmplitude(0))
        assertEquals(1, SessionGamepad.scaleAmplitude(1))
        assertEquals(128, SessionGamepad.scaleAmplitude(32768))
        assertEquals(255, SessionGamepad.scaleAmplitude(65535))
        assertEquals(255, SessionGamepad.scaleAmplitude(99999))
    }

    @Test
    fun hatAndDpadMaskMatchXInputDirections() {
        assertEquals(0, SessionGamepad.hatDirection(0.2f))
        assertEquals(-1, SessionGamepad.hatDirection(-0.75f))
        assertEquals(1, SessionGamepad.hatDirection(0.5f))

        assertEquals(0, SessionGamepad.dpadMaskFromHat(0, 0))
        assertEquals(
            SessionGamepad.BTN_DPAD_UP or SessionGamepad.BTN_DPAD_RIGHT,
            SessionGamepad.dpadMaskFromHat(1, -1),
        )
        assertEquals(
            SessionGamepad.BTN_DPAD_DOWN or SessionGamepad.BTN_DPAD_LEFT,
            SessionGamepad.dpadMaskFromHat(-1, 1),
        )
    }

    @Test
    fun keyCodeMappingCoversStandardGamepadButtons() {
        assertEquals(SessionGamepad.BTN_A, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(SessionGamepad.BTN_B, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_B))
        assertEquals(SessionGamepad.BTN_X, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(SessionGamepad.BTN_Y, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_Y))
        assertEquals(SessionGamepad.BTN_LB, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_L1))
        assertEquals(SessionGamepad.BTN_RB, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_R1))
        assertEquals(SessionGamepad.BTN_BACK, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_SELECT))
        assertEquals(SessionGamepad.BTN_START, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_START))
        assertEquals(SessionGamepad.BTN_L3, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_THUMBL))
        assertEquals(SessionGamepad.BTN_R3, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_THUMBR))
        assertEquals(SessionGamepad.BTN_GUIDE, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_BUTTON_MODE))
        assertEquals(0, SessionGamepad.mapKeyCode(KeyEvent.KEYCODE_A))
    }
}
