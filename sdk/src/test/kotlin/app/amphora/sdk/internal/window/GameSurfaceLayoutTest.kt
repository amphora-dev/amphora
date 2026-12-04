package app.amphora.sdk.internal.window

import org.junit.Assert.assertEquals
import org.junit.Test

class GameSurfaceLayoutTest {
    @Test
    fun `scale modes are looked up by their setting key, defaulting to fit`() {
        assertEquals(ScaleMode.Fit, ScaleMode.of("fit"))
        assertEquals(ScaleMode.Stretch, ScaleMode.of("stretch"))
        assertEquals(ScaleMode.Integer, ScaleMode.of("integer"))
        assertEquals(ScaleMode.Fit, ScaleMode.of("zoom"))
        assertEquals(ScaleMode.Fit, ScaleMode.of(""))
        assertEquals(ScaleMode.Fit, ScaleMode.of("STRETCH"))
    }

    @Test
    fun `fit keeps the aspect ratio and centers with bars`() {
        assertEquals(SurfaceTransform(1.5f, 1.5f, 240f, 0f), transform(1280, 720, 2400, 1080, ScaleMode.Fit))
        // Portrait screen: bars above and below.
        val portrait = transform(1280, 720, 1080, 2400, ScaleMode.Fit)
        assertTransform(SurfaceTransform(0.84375f, 0.84375f, 0f, 896.25f), portrait)
    }

    @Test
    fun `stretch fills the container`() {
        assertEquals(SurfaceTransform(1.875f, 1.5f, 0f, 0f), transform(1280, 720, 2400, 1080, ScaleMode.Stretch))
        assertEquals(SurfaceTransform(0.5f, 2f, 0f, 0f), transform(1280, 720, 640, 1440, ScaleMode.Stretch))
    }

    @Test
    fun `integer uses the largest whole multiple that fits`() {
        assertEquals(SurfaceTransform(1f, 1f, 560f, 180f), transform(1280, 720, 2400, 1080, ScaleMode.Integer))
        assertEquals(SurfaceTransform(3f, 3f, 240f, 0f), transform(640, 360, 2400, 1080, ScaleMode.Integer))
        assertEquals(SurfaceTransform(2f, 2f, 0f, 0f), transform(640, 480, 1280, 960, ScaleMode.Integer))
    }

    @Test
    fun `integer falls back to fit when the content is larger than the container`() {
        val fit = transform(1920, 1080, 1600, 720, ScaleMode.Fit)
        assertTransform(SurfaceTransform(2f / 3, 2f / 3, 160f, 0f), fit)
        assertEquals(fit, transform(1920, 1080, 1600, 720, ScaleMode.Integer))
    }

    @Test
    fun `content of the container size is left alone in every mode`() {
        for (mode in ScaleMode.entries) {
            assertEquals(mode.key, SurfaceTransform(1f, 1f, 0f, 0f), transform(1280, 720, 1280, 720, mode))
        }
    }

    @Test
    fun `unknown sizes give the identity transform`() {
        val identity = SurfaceTransform(1f, 1f, 0f, 0f)
        val sizes =
            listOf(
                listOf(0, 720, 2400, 1080),
                listOf(1280, 0, 2400, 1080),
                listOf(1280, 720, 0, 1080),
                listOf(1280, 720, 2400, -1),
            )
        for ((w, h, containerW, containerH) in sizes) {
            for (mode in ScaleMode.entries) {
                assertEquals("$w $h $containerW $containerH", identity, transform(w, h, containerW, containerH, mode))
            }
        }
    }

    @Test
    fun `present tracker computes rolling FPS and resets cleanly when idle`() {
        val tracker = PresentTracker(windowNs = 1_000_000_000L, idleTimeoutNs = 1_500_000_000L)
        assertEquals(PresentMetrics.Idle, tracker.snapshot(nowNs = 0L))

        // 60 FPS steady cadence over 600ms (37 presents, 36 intervals of 16.6667ms)
        val stepNs = 16_666_667L
        val startNs = 10_000_000_000L
        for (i in 0..36) {
            tracker.recordPresent(startNs + i * stepNs)
        }
        val metrics = tracker.snapshot(nowNs = startNs + 36 * stepNs + 5_000_000L)
        assertEquals(60f, metrics.fps, 0.25f)
        assertEquals(16.67f, metrics.frameTimeMs, 0.1f)

        // Idle timeout (> 1.5s without frames) resets cleanly to Idle
        assertEquals(PresentMetrics.Idle, tracker.snapshot(nowNs = startNs + 36 * stepNs + 1_600_000_000L))

        tracker.reset()
        assertEquals(PresentMetrics.Idle, tracker.snapshot(nowNs = startNs + 36 * stepNs))
    }

    @Test
    fun `present tracker computes 1 percent low across a 600-frame window`() {
        val tracker = PresentTracker(windowNs = 1_000_000_000L, idleTimeoutNs = 1_500_000_000L)
        val stepNs = 16_666_667L
        var ts = 10_000_000_000L
        tracker.recordPresent(ts)
        // 500 intervals: 1 isolated 50ms hitch + 499 steady 16.67ms frames.
        // Slowest 1% (5 frames) = (50 + 4 * 16.67) / 5 = 23.33ms -> ~42.9 FPS, not dragged to 20 FPS by 1 spike.
        for (i in 1..500) {
            ts += if (i == 250) 50_000_000L else stepNs
            tracker.recordPresent(ts)
        }
        val metrics = tracker.snapshot(nowNs = ts + 5_000_000L)
        assertEquals(60f, metrics.fps, 0.25f)
        assertEquals(42.86f, metrics.low1Fps, 0.5f)
        assertEquals(90, metrics.recentFrameTimesMs.size)
    }

    private fun transform(w: Int, h: Int, containerW: Int, containerH: Int, mode: ScaleMode) =
        GameSurfaceLayout.transform(w, h, containerW, containerH, mode)

    private fun assertTransform(expected: SurfaceTransform, actual: SurfaceTransform) {
        val delta = 1e-3f
        assertEquals("scaleX", expected.scaleX, actual.scaleX, delta)
        assertEquals("scaleY", expected.scaleY, actual.scaleY, delta)
        assertEquals("offsetX", expected.offsetX, actual.offsetX, delta)
        assertEquals("offsetY", expected.offsetY, actual.offsetY, delta)
    }
}
