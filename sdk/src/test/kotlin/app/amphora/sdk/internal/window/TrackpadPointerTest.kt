package app.amphora.sdk.internal.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadPointerTest {
    private data class RecordedMotion(val action: Int, val x: Int, val y: Int, val buttons: Int, val vscroll: Int)

    private fun newPointer(
        width: Int = 1280,
        height: Int = 720,
        sensitivity: Float = TrackpadPointer.DEFAULT_BASE_SENSITIVITY,
        scrollStepDp: Float = TrackpadPointer.DEFAULT_SCROLL_STEP_DP,
    ): Pair<TrackpadPointer, MutableList<RecordedMotion>> {
        val events = ArrayList<RecordedMotion>()
        val pointer =
            TrackpadPointer(
                desktopWidth = width,
                desktopHeight = height,
                sink = { action, x, y, buttons, vscroll ->
                    events += RecordedMotion(action, x, y, buttons, vscroll)
                },
                baseSensitivity = sensitivity,
                scrollStepDp = scrollStepDp,
            )
        return pointer to events
    }

    @Test
    fun `initializes at center of desktop and clamps on resize`() {
        val (pointer, _) = newPointer(1280, 720)
        assertEquals(640, pointer.cursorX)
        assertEquals(360, pointer.cursorY)

        pointer.resize(640, 480)
        assertEquals(639, pointer.cursorX)
        assertEquals(360, pointer.cursorY)
    }

    @Test
    fun `one-finger drag emits hover motion without pressing buttons and clamps to bounds`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 0L)
        pointer.onMove(TouchPoint(0, 120f, 110f), timeMs = 30L)
        pointer.onUp(0, timeMs = 280L)

        assertEquals(1, events.size)
        val move = events.single()
        assertEquals(TrackpadPointer.ACTION_HOVER_MOVE, move.action)
        assertEquals(0, move.buttons)
        assertEquals(0, move.vscroll)
        assertTrue("cursor moved right: ${move.x}", move.x > 640)
        assertTrue("cursor moved down: ${move.y}", move.y > 360)

        // Extreme swipe clamps strictly inside [0, width-1] x [0, height-1]
        pointer.onDown(0, 0f, 0f, timeMs = 400L)
        pointer.onMove(TouchPoint(0, 2000f, 2000f), timeMs = 420L)
        pointer.onUp(0, timeMs = 700L)
        assertEquals(1279, pointer.cursorX)
        assertEquals(719, pointer.cursorY)

        pointer.onDown(0, 2000f, 2000f, timeMs = 800L)
        pointer.onMove(TouchPoint(0, 0f, 0f), timeMs = 820L)
        pointer.onUp(0, timeMs = 1100L)
        assertEquals(0, pointer.cursorX)
        assertEquals(0, pointer.cursorY)
    }

    @Test
    fun `sub-pixel movements accumulate cleanly across small deltas`() {
        val (pointer, events) = newPointer(1280, 720, sensitivity = 1f)
        pointer.onDown(0, 0f, 0f, timeMs = 0L)
        // Ten tiny 0.3dp nudges at slow intervals should accumulate >= 3 pixels
        var x = 0f
        var t = 0L
        repeat(10) {
            x += 0.3f
            t += 50L
            pointer.onMove(TouchPoint(0, x, 0f), timeMs = t)
        }
        pointer.onUp(0, timeMs = t + 50L)

        assertTrue("accumulated sub-pixel movement emitted hover events", events.isNotEmpty())
        assertTrue("cursor advanced past 642, was ${pointer.cursorX}", pointer.cursorX >= 643)
        assertTrue(events.all { it.action == TrackpadPointer.ACTION_HOVER_MOVE && it.buttons == 0 })
    }

    @Test
    fun `one-finger quick tap emits left click press and release at cursor`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 50f, 50f, timeMs = 100L)
        pointer.onUp(0, timeMs = 180L)

        assertEquals(
            listOf(
                RecordedMotion(TrackpadPointer.ACTION_BUTTON_PRESS, 640, 360, TrackpadPointer.BUTTON_PRIMARY, 0),
                RecordedMotion(TrackpadPointer.ACTION_BUTTON_RELEASE, 640, 360, 0, 0),
            ),
            events,
        )
    }

    @Test
    fun `double-tap and drag holds primary button during drag and releases on up`() {
        val (pointer, events) = newPointer(1280, 720)
        // First quick tap
        pointer.onDown(0, 100f, 100f, timeMs = 100L)
        pointer.onUp(0, timeMs = 160L)
        events.clear()

        // Second tap within window followed by drag beyond slop
        pointer.onDown(0, 102f, 101f, timeMs = 260L)
        // Small jitter below TAP_SLOP_DP should not drift cursor before drag starts
        pointer.onMove(TouchPoint(0, 104f, 101f), timeMs = 275L)
        assertTrue(events.isEmpty())
        assertFalse(pointer.isDragging)

        // Exceed slop -> begins drag with LEFTDOWN, then drags with BUTTON_PRIMARY held
        pointer.onMove(TouchPoint(0, 130f, 115f), timeMs = 300L)
        assertTrue(pointer.isDragging)
        pointer.onMove(TouchPoint(0, 160f, 130f), timeMs = 330L)
        pointer.onUp(0, timeMs = 360L)
        assertFalse(pointer.isDragging)

        assertEquals(TrackpadPointer.ACTION_BUTTON_PRESS, events.first().action)
        assertEquals(TrackpadPointer.BUTTON_PRIMARY, events.first().buttons)
        assertEquals(640, events.first().x)
        assertEquals(360, events.first().y)

        val moves = events.drop(1).dropLast(1)
        assertTrue("expected drag moves", moves.isNotEmpty())
        assertTrue(
            moves.all {
                it.action == TrackpadPointer.ACTION_MOVE && it.buttons == TrackpadPointer.BUTTON_PRIMARY
            },
        )

        assertEquals(TrackpadPointer.ACTION_BUTTON_RELEASE, events.last().action)
        assertEquals(0, events.last().buttons)
        assertEquals(pointer.cursorX, events.last().x)
        assertEquals(pointer.cursorY, events.last().y)
    }

    @Test
    fun `two-finger quick tap emits right click without spurious left click`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 100L)
        pointer.onPointerDown(1, 160f, 100f, timeMs = 115L)
        pointer.onPointerUp(1, timeMs = 190L)
        pointer.onUp(0, timeMs = 205L)

        assertEquals(
            listOf(
                RecordedMotion(TrackpadPointer.ACTION_BUTTON_PRESS, 640, 360, TrackpadPointer.BUTTON_SECONDARY, 0),
                RecordedMotion(TrackpadPointer.ACTION_BUTTON_RELEASE, 640, 360, 0, 0),
            ),
            events,
        )
    }

    @Test
    fun `two-finger vertical drag emits scroll steps without moving cursor or clicking`() {
        val (pointer, events) = newPointer(1280, 720, scrollStepDp = 20f)
        pointer.onDown(0, 100f, 200f, timeMs = 0L)
        pointer.onPointerDown(1, 160f, 200f, timeMs = 10L)

        // Drag both fingers up by 50dp -> two -1 scroll steps (remainder 10dp)
        pointer.onMove(TouchPoint(0, 100f, 150f), TouchPoint(1, 160f, 150f), timeMs = 40L)
        // Drag both fingers down by 70dp -> three +1 scroll steps (net +60dp from -10dp remainder)
        pointer.onMove(TouchPoint(0, 100f, 220f), TouchPoint(1, 160f, 220f), timeMs = 90L)
        pointer.onPointerUp(1, timeMs = 120L)
        // Lifting remaining finger slightly later must not move cursor or click
        pointer.onMove(TouchPoint(0, 125f, 240f), timeMs = 135L)
        pointer.onUp(0, timeMs = 150L)

        assertEquals(640, pointer.cursorX)
        assertEquals(360, pointer.cursorY)
        assertTrue(events.all { it.action == TrackpadPointer.ACTION_SCROLL && it.buttons == 0 })
        assertEquals(listOf(-1, -1, 1, 1, 1), events.map { it.vscroll })
    }

    @Test
    fun `cancel during drag releases primary button cleanly`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 0L)
        pointer.onUp(0, timeMs = 50L)
        events.clear()

        pointer.onDown(0, 100f, 100f, timeMs = 120L)
        pointer.onMove(TouchPoint(0, 140f, 100f), timeMs = 150L)
        assertTrue(pointer.isDragging)

        pointer.onCancel()
        assertFalse(pointer.isDragging)
        assertEquals(TrackpadPointer.ACTION_BUTTON_RELEASE, events.last().action)
        assertEquals(0, events.last().buttons)
    }

    @Test
    fun `touchMode lookup accepts trackpad and legacy touchpad key`() {
        assertEquals(TouchMode.Direct, TouchMode.of("direct"))
        assertEquals(TouchMode.Trackpad, TouchMode.of("trackpad"))
        assertEquals(TouchMode.Trackpad, TouchMode.of("touchpad"))
        assertEquals(TouchMode.Direct, TouchMode.of("unknown"))
    }
}
