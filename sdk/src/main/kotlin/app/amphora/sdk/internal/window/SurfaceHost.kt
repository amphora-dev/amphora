package app.amphora.sdk.internal.window

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.floor
import kotlin.math.min
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How the Wine desktop is put on the screen ("display.scale"). */
internal enum class ScaleMode(val key: String) {
    /** Largest size that keeps the aspect ratio; bars on two sides. */
    Fit("fit"),

    /** Fills the screen; distorts when aspect ratios differ. */
    Stretch("stretch"),

    /** Largest whole multiple: sharpest for pixel art. Falls back to [Fit] when the desktop is larger than the screen. */
    Integer("integer"),
    ;

    companion object {
        fun of(key: String): ScaleMode = entries.firstOrNull { it.key == key } ?: Fit
    }
}

/** Scale and offset that place content of one size inside a container of another. */
internal data class SurfaceTransform(val scaleX: Float, val scaleY: Float, val offsetX: Float, val offsetY: Float)

/** Rolling presentation cadence computed over recent frames. */
internal data class PresentMetrics(
    val fps: Float,
    val frameTimeMs: Float,
    val low1Fps: Float = 0f,
    val recentFrameTimesMs: List<Float> = emptyList(),
) {
    val active: Boolean get() = fps > 0f

    companion object {
        val Idle: PresentMetrics = PresentMetrics(0f, 0f)
    }
}

/**
 * Zero-allocation, thread-safe rolling frame-present tracker.
 * Computes FPS and average frame time over a recent [windowNs] window and resets
 * cleanly to [PresentMetrics.Idle] after [idleTimeoutNs] without new frames.
 */
internal class PresentTracker(
    private val windowNs: Long = DEFAULT_WINDOW_NS,
    private val idleTimeoutNs: Long = DEFAULT_IDLE_TIMEOUT_NS,
) {
    private val lock = Any()
    private val timestamps = LongArray(CAPACITY)
    private var writeIndex = 0
    private var count = 0
    private var lastTimestampNs = 0L

    fun recordPresent(timestampNs: Long = System.nanoTime()) {
        synchronized(lock) {
            timestamps[writeIndex] = timestampNs
            writeIndex = (writeIndex + 1) and MASK
            if (count < CAPACITY) count++
            lastTimestampNs = timestampNs
        }
    }

    fun snapshot(nowNs: Long = System.nanoTime()): PresentMetrics {
        synchronized(lock) {
            if (count < 2 || nowNs - lastTimestampNs > idleTimeoutNs) return PresentMetrics.Idle
            val cutoff = nowNs - windowNs
            val newestIdx = (writeIndex - 1) and MASK
            val newestNs = timestamps[newestIdx]
            if (newestNs < cutoff) return PresentMetrics.Idle

            var inWindow = 1
            var oldestNs = newestNs
            var i = 1
            while (i < count) {
                val idx = (newestIdx - i) and MASK
                val ts = timestamps[idx]
                if (ts < cutoff) break
                oldestNs = ts
                inWindow++
                i++
            }
            val spanNs = newestNs - oldestNs
            if (inWindow < 2 || spanNs <= 0L) return PresentMetrics.Idle
            val avgFrameNs = spanNs.toDouble() / (inWindow - 1)
            val lowWindow = minOf(count - 1, LOWS_FRAMES)
            val allIntervals = ArrayList<Float>(lowWindow)
            for (k in lowWindow downTo 1) {
                val prev = timestamps[(newestIdx - k) and MASK]
                val curr = timestamps[(newestIdx - k + 1) and MASK]
                val dtMs = ((curr - prev) / NANOS_PER_MILLISECOND).toFloat()
                if (dtMs > 0f && dtMs < 500f) allIntervals.add(dtMs)
            }
            val recentMs =
                if (allIntervals.size > GRAPH_FRAMES) {
                    allIntervals.subList(allIntervals.size - GRAPH_FRAMES, allIntervals.size).toList()
                } else {
                    allIntervals
                }
            val low1 =
                if (allIntervals.size >= 8) {
                    val sorted = allIntervals.sorted()
                    val worstCount = (sorted.size / 100).coerceAtLeast(1)
                    var worstSum = 0.0
                    for (j in (sorted.size - worstCount) until sorted.size) {
                        worstSum += sorted[j]
                    }
                    val avgWorstMs = worstSum / worstCount
                    if (avgWorstMs > 0.0) (1000.0 / avgWorstMs).toFloat() else 0f
                } else {
                    0f
                }
            return PresentMetrics(
                fps = (NANOS_PER_SECOND / avgFrameNs).toFloat(),
                frameTimeMs = (avgFrameNs / NANOS_PER_MILLISECOND).toFloat(),
                low1Fps = low1,
                recentFrameTimesMs = recentMs,
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            writeIndex = 0
            count = 0
            lastTimestampNs = 0L
        }
    }

    companion object {
        private const val CAPACITY = 1024
        private const val MASK = CAPACITY - 1
        private const val LOWS_FRAMES = 600
        private const val GRAPH_FRAMES = 90
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val NANOS_PER_MILLISECOND = 1_000_000.0
        const val DEFAULT_WINDOW_NS: Long = 750_000_000L
        const val DEFAULT_IDLE_TIMEOUT_NS: Long = 1_500_000_000L
    }
}

internal object GameSurfaceLayout {
    fun transform(
        contentWidth: Int,
        contentHeight: Int,
        containerWidth: Int,
        containerHeight: Int,
        mode: ScaleMode,
    ): SurfaceTransform {
        if (contentWidth <= 0 || contentHeight <= 0 || containerWidth <= 0 || containerHeight <= 0) {
            return SurfaceTransform(1f, 1f, 0f, 0f)
        }
        val sx = containerWidth.toFloat() / contentWidth
        val sy = containerHeight.toFloat() / contentHeight
        val fit = min(sx, sy)
        val (scaleX, scaleY) =
            when (mode) {
                ScaleMode.Stretch -> sx to sy
                ScaleMode.Fit -> fit to fit
                ScaleMode.Integer -> floor(fit).let { if (it >= 1f) it to it else fit to fit }
            }
        return SurfaceTransform(
            scaleX = scaleX,
            scaleY = scaleY,
            offsetX = ((containerWidth - contentWidth * scaleX) / 2f),
            offsetY = ((containerHeight - contentHeight * scaleY) / 2f),
        )
    }
}

/** Holds the desktop view at its own size and scales it onto the screen. */
internal class SurfaceHost(context: Context) : ViewGroup(context) {
    var mode: ScaleMode = ScaleMode.Fit
        set(value) {
            field = value
            requestLayout()
        }

    private var content: View? = null
    private val presents = PresentTracker()

    private val _transform = MutableStateFlow<SurfaceTransform?>(null)
    val transformFlow: StateFlow<SurfaceTransform?> = _transform.asStateFlow()

    /** Optional fallback handler for touches landing in letterbox bars (e.g. Trackpad mode). */
    var letterboxTouchHandler: ((MotionEvent) -> Boolean)? = null

    /** Last applied transform, for the session menu and HUD cursor projection. */
    var transform: SurfaceTransform? = null
        private set

    init {
        setBackgroundColor(Color.BLACK)
    }

    fun recordPresent(timestampNs: Long = System.nanoTime()) {
        presents.recordPresent(timestampNs)
    }

    fun resetPresentMetrics() {
        presents.reset()
    }

    fun presentMetrics(nowNs: Long = System.nanoTime()): PresentMetrics = presents.snapshot(nowNs)

    fun show(view: View) {
        if (content === view) return
        (view.parent as? ViewGroup)?.removeView(view)
        removeAllViews()
        addView(view)
        content = view
        presents.reset()
    }

    fun clear() {
        removeAllViews()
        content = null
        presents.reset()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean =
        letterboxTouchHandler?.invoke(event) ?: super.onTouchEvent(event)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        content?.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val view = content ?: return
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val t = GameSurfaceLayout.transform(view.measuredWidth, view.measuredHeight, right - left, bottom - top, mode)
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = t.scaleX
        view.scaleY = t.scaleY
        view.translationX = t.offsetX
        view.translationY = t.offsetY
        transform = t
        _transform.value = t
    }
}
