package app.amphora.sdk.internal.window

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** How touch input maps to Windows mouse events ("input.touch"). */
internal enum class TouchMode(val key: String) {
    /** Finger position maps directly to the Wine desktop coordinates. */
    Direct("direct"),

    /** Relative laptop-style trackpad with a persistent virtual cursor. */
    Trackpad("trackpad"),
    ;

    companion object {
        fun of(key: String): TouchMode = when (key) {
            "trackpad", "touchpad" -> Trackpad
            else -> Direct
        }
    }
}

/** Snapshot of the virtual cursor for Layer 1 rendering. */
internal data class TrackpadCursorState(
    val x: Float,
    val y: Float,
    val dragging: Boolean = false,
    val lastMovedMs: Long = 0L,
)

/** Single pointer sample in logical dp coordinates. */
internal data class TouchPoint(val id: Int, val x: Float, val y: Float)

/** Receives mouse events emitted by [TrackpadPointer], matching `wineandroid.drv`'s motion protocol. */
internal fun interface TrackpadSink {
    fun onMotion(action: Int, x: Int, y: Int, buttons: Int, vscroll: Int)
}

/**
 * Pure-JVM trackpad state machine converting relative multi-touch gestures (in dp)
 * into Wine desktop mouse events (`[0, desktopWidth - 1] × [0, desktopHeight - 1]`).
 *
 * Gestures:
 * - 1-finger drag: smooth relative hover (`WM_MOUSEMOVE`, no button pressed) with velocity acceleration.
 * - 1-finger quick tap: left click (`BUTTON_PRIMARY` press + release).
 * - Double-tap and drag: holds `BUTTON_PRIMARY` across movement and releases on finger-up.
 * - 2-finger quick tap: right click (`BUTTON_SECONDARY` press + release).
 * - 2-finger vertical drag: vertical mouse wheel scroll (`ACTION_SCROLL` step accumulator).
 */
internal class TrackpadPointer(
    desktopWidth: Int,
    desktopHeight: Int,
    private val sink: TrackpadSink,
    private val onCursorChanged: (TrackpadCursorState) -> Unit = {},
    private val baseSensitivity: Float = DEFAULT_BASE_SENSITIVITY,
    private val scrollStepDp: Float = DEFAULT_SCROLL_STEP_DP,
) {
    private var width: Int = desktopWidth.coerceAtLeast(1)
    private var height: Int = desktopHeight.coerceAtLeast(1)

    private var cursorXF: Float = (this.width / 2f).coerceIn(0f, maxX)
    private var cursorYF: Float = (this.height / 2f).coerceIn(0f, maxY)

    private val maxX: Float get() = (width - 1).coerceAtLeast(0).toFloat()
    private val maxY: Float get() = (height - 1).coerceAtLeast(0).toFloat()

    val cursorX: Int get() = cursorXF.roundToInt().coerceIn(0, (width - 1).coerceAtLeast(0))
    val cursorY: Int get() = cursorYF.roundToInt().coerceIn(0, (height - 1).coerceAtLeast(0))
    val isDragging: Boolean get() = draggingLeft

    private val activeIds = IntArray(MAX_POINTERS)
    private val activeX = FloatArray(MAX_POINTERS)
    private val activeY = FloatArray(MAX_POINTERS)
    private var activeCount = 0

    private var primaryId = INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var gestureStartMs = 0L
    private var lastMoveMs = 0L
    private var totalTravelDp = 0f
    private var maxPointers = 0

    private var lastTapUpMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var doubleTapPending = false
    private var draggingLeft = false

    private var twoFingerStartMs = 0L
    private var twoFingerLastMidX = 0f
    private var twoFingerLastMidY = 0f
    private var twoFingerTravelDp = 0f
    private var scrollAccumDp = 0f
    private var scrolled = false
    private var rightClickFired = false

    fun currentState(lastMovedMs: Long = 0L): TrackpadCursorState =
        TrackpadCursorState(cursorXF, cursorYF, draggingLeft, lastMovedMs)

    fun resize(desktopWidth: Int, desktopHeight: Int) {
        val newW = desktopWidth.coerceAtLeast(1)
        val newH = desktopHeight.coerceAtLeast(1)
        if (newW == width && newH == height) return
        width = newW
        height = newH
        cursorXF = cursorXF.coerceIn(0f, maxX)
        cursorYF = cursorYF.coerceIn(0f, maxY)
        notifyCursor(lastMoveMs)
    }

    fun onDown(pointerId: Int, xDp: Float, yDp: Float, timeMs: Long) {
        if (draggingLeft) {
            draggingLeft = false
            sink.onMotion(ACTION_BUTTON_RELEASE, cursorX, cursorY, 0, 0)
        }
        activeCount = 1
        activeIds[0] = pointerId
        activeX[0] = xDp
        activeY[0] = yDp

        primaryId = pointerId
        downX = xDp
        downY = yDp
        gestureStartMs = timeMs
        lastMoveMs = timeMs
        totalTravelDp = 0f
        maxPointers = 1
        scrolled = false
        rightClickFired = false
        twoFingerTravelDp = 0f
        scrollAccumDp = 0f

        doubleTapPending =
            lastTapUpMs > 0L &&
            (timeMs - lastTapUpMs) in 0L..DOUBLE_TAP_WINDOW_MS &&
            hypot(xDp - lastTapX, yDp - lastTapY) <= DOUBLE_TAP_SLOP_DP
    }

    fun onPointerDown(pointerId: Int, xDp: Float, yDp: Float, timeMs: Long) {
        if (indexOfPointer(pointerId) < 0 && activeCount < MAX_POINTERS) {
            activeIds[activeCount] = pointerId
            activeX[activeCount] = xDp
            activeY[activeCount] = yDp
            activeCount++
        }
        if (draggingLeft) {
            draggingLeft = false
            sink.onMotion(ACTION_BUTTON_RELEASE, cursorX, cursorY, 0, 0)
            notifyCursor(timeMs)
        }
        doubleTapPending = false
        maxPointers = max(maxPointers, activeCount)
        if (activeCount == 2) {
            twoFingerStartMs = timeMs
            twoFingerTravelDp = 0f
            scrollAccumDp = 0f
            twoFingerLastMidX = (activeX[0] + activeX[1]) * 0.5f
            twoFingerLastMidY = (activeY[0] + activeY[1]) * 0.5f
        }
    }

    fun onMove(vararg pointers: TouchPoint, timeMs: Long) {
        val n = pointers.size.coerceAtMost(MAX_POINTERS)
        val ids = IntArray(n)
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        for (i in 0 until n) {
            ids[i] = pointers[i].id
            xs[i] = pointers[i].x
            ys[i] = pointers[i].y
        }
        onMove(n, ids, xs, ys, timeMs)
    }

    fun onMove(count: Int, ids: IntArray, xs: FloatArray, ys: FloatArray, timeMs: Long) {
        if (activeCount <= 0 || count <= 0) return

        if (activeCount == 1 && maxPointers == 1) {
            val sampleIndex = findSample(count, ids, primaryId)
            if (sampleIndex < 0) return
            val nx = xs[sampleIndex]
            val ny = ys[sampleIndex]
            val dx = nx - activeX[0]
            val dy = ny - activeY[0]
            activeX[0] = nx
            activeY[0] = ny

            val dist = hypot(dx, dy)
            if (dist <= 0f) return
            totalTravelDp += dist

            if (doubleTapPending) {
                if (totalTravelDp <= TAP_SLOP_DP) {
                    lastMoveMs = timeMs
                    return
                }
                doubleTapPending = false
                lastTapUpMs = 0L
                draggingLeft = true
                sink.onMotion(ACTION_BUTTON_PRESS, cursorX, cursorY, BUTTON_PRIMARY, 0)
                notifyCursor(timeMs)
            }

            val dtMs = (timeMs - lastMoveMs).coerceIn(MIN_DT_MS, MAX_DT_MS)
            lastMoveMs = timeMs
            val speed = dist / dtMs.toFloat()
            val gain = baseSensitivity * (1f + (speed * ACCEL_FACTOR).coerceIn(0f, MAX_ACCEL_BONUS))

            val prevX = cursorX
            val prevY = cursorY
            cursorXF = (cursorXF + dx * gain).coerceIn(0f, maxX)
            cursorYF = (cursorYF + dy * gain).coerceIn(0f, maxY)
            val newX = cursorX
            val newY = cursorY
            if (newX != prevX || newY != prevY) {
                if (draggingLeft) {
                    sink.onMotion(ACTION_MOVE, newX, newY, BUTTON_PRIMARY, 0)
                } else {
                    sink.onMotion(ACTION_HOVER_MOVE, newX, newY, 0, 0)
                }
                notifyCursor(timeMs)
            }
            return
        }

        // Update all tracked pointers first.
        for (i in 0 until activeCount) {
            val sampleIndex = findSample(count, ids, activeIds[i])
            if (sampleIndex >= 0) {
                activeX[i] = xs[sampleIndex]
                activeY[i] = ys[sampleIndex]
            }
        }

        if (activeCount == 2 && maxPointers == 2) {
            val midX = (activeX[0] + activeX[1]) * 0.5f
            val midY = (activeY[0] + activeY[1]) * 0.5f
            val dMidX = midX - twoFingerLastMidX
            val dMidY = midY - twoFingerLastMidY
            twoFingerLastMidX = midX
            twoFingerLastMidY = midY
            twoFingerTravelDp += hypot(dMidX, dMidY)
            if (twoFingerTravelDp > TAP_SLOP_DP) {
                scrolled = true
                scrollAccumDp += dMidY
                while (scrollAccumDp >= scrollStepDp) {
                    scrollAccumDp -= scrollStepDp
                    sink.onMotion(ACTION_SCROLL, cursorX, cursorY, 0, 1)
                }
                while (scrollAccumDp <= -scrollStepDp) {
                    scrollAccumDp += scrollStepDp
                    sink.onMotion(ACTION_SCROLL, cursorX, cursorY, 0, -1)
                }
            }
        }
    }

    fun onPointerUp(pointerId: Int, timeMs: Long) {
        val idx = indexOfPointer(pointerId)
        if (idx < 0) return
        for (i in idx until activeCount - 1) {
            activeIds[i] = activeIds[i + 1]
            activeX[i] = activeX[i + 1]
            activeY[i] = activeY[i + 1]
        }
        activeCount = (activeCount - 1).coerceAtLeast(0)
        lastMoveMs = timeMs
    }

    fun onUp(pointerId: Int, timeMs: Long) {
        when {
            draggingLeft -> {
                draggingLeft = false
                sink.onMotion(ACTION_BUTTON_RELEASE, cursorX, cursorY, 0, 0)
                notifyCursor(timeMs)
            }
            maxPointers == 1 &&
                (timeMs - gestureStartMs) in 0L..TAP_MAX_DURATION_MS &&
                totalTravelDp <= TAP_SLOP_DP -> {
                sink.onMotion(ACTION_BUTTON_PRESS, cursorX, cursorY, BUTTON_PRIMARY, 0)
                sink.onMotion(ACTION_BUTTON_RELEASE, cursorX, cursorY, 0, 0)
                if (doubleTapPending) {
                    doubleTapPending = false
                    lastTapUpMs = 0L
                } else {
                    lastTapUpMs = timeMs
                    lastTapX = downX
                    lastTapY = downY
                }
                notifyCursor(timeMs)
            }
            maxPointers == 2 &&
                !scrolled &&
                !rightClickFired &&
                (timeMs - twoFingerStartMs) in 0L..TAP_MAX_DURATION_MS &&
                twoFingerTravelDp <= TAP_SLOP_DP -> {
                rightClickFired = true
                sink.onMotion(ACTION_BUTTON_PRESS, cursorX, cursorY, BUTTON_SECONDARY, 0)
                sink.onMotion(ACTION_BUTTON_RELEASE, cursorX, cursorY, 0, 0)
                lastTapUpMs = 0L
                notifyCursor(timeMs)
            }
            else -> {
                if (doubleTapPending) {
                    doubleTapPending = false
                    lastTapUpMs = 0L
                }
            }
        }
        activeCount = 0
        primaryId = INVALID_POINTER_ID
    }

    fun onCancel() {
        if (draggingLeft) {
            draggingLeft = false
            sink.onMotion(ACTION_BUTTON_RELEASE, cursorX, cursorY, 0, 0)
            notifyCursor(lastMoveMs)
        }
        activeCount = 0
        primaryId = INVALID_POINTER_ID
        doubleTapPending = false
        scrolled = false
        rightClickFired = false
    }

    private fun indexOfPointer(pointerId: Int): Int {
        for (i in 0 until activeCount) {
            if (activeIds[i] == pointerId) return i
        }
        return -1
    }

    private fun findSample(count: Int, ids: IntArray, pointerId: Int): Int {
        for (i in 0 until count) {
            if (ids[i] == pointerId) return i
        }
        return -1
    }

    private fun notifyCursor(timeMs: Long) {
        onCursorChanged(TrackpadCursorState(cursorXF, cursorYF, draggingLeft, timeMs))
    }

    companion object {
        // Android MotionEvent constants mirrored here so this state machine stays pure-JVM testable.
        const val ACTION_MOVE: Int = 2
        const val ACTION_HOVER_MOVE: Int = 7
        const val ACTION_SCROLL: Int = 8
        const val ACTION_BUTTON_PRESS: Int = 11
        const val ACTION_BUTTON_RELEASE: Int = 12
        const val BUTTON_PRIMARY: Int = 1
        const val BUTTON_SECONDARY: Int = 2

        const val TAP_MAX_DURATION_MS: Long = 220L
        const val DOUBLE_TAP_WINDOW_MS: Long = 280L
        const val TAP_SLOP_DP: Float = 10f
        const val DOUBLE_TAP_SLOP_DP: Float = 36f
        const val DEFAULT_SCROLL_STEP_DP: Float = 24f
        const val DEFAULT_BASE_SENSITIVITY: Float = 1.6f

        private const val MIN_DT_MS: Long = 4L
        private const val MAX_DT_MS: Long = 50L
        private const val ACCEL_FACTOR: Float = 0.65f
        private const val MAX_ACCEL_BONUS: Float = 1.4f
        private const val MAX_POINTERS: Int = 10
        private const val INVALID_POINTER_ID: Int = -1
    }
}
