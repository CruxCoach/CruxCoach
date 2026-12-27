package com.cruxcoach.android.util

import android.app.Application
import android.util.Log
import android.view.Choreographer
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.assertEquals

/**
 * The frame monitor asks for the next frame in every frame, and it ran on every phone, also in the release build. The
 * device check of 0.2.6 found the main thread busy with nothing to draw. Without `log.tag.PERF` it must not ask at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PerfLoggerFrameMonitorTest {

    /** The frames asked for and not drawn yet. */
    private val asked = ArrayDeque<Choreographer.FrameCallback>()
    private var time = 0L

    private fun start() = PerfLogger.startFrameMonitor { asked += it }

    private fun drawFrame() {
        time += 16_000_000
        asked.removeFirst().doFrame(time)
    }

    @After
    fun off() {
        ShadowLog.setLoggable(PerfLogger.TAG, Log.INFO)
        // The monitor is one for the process: it ends with the next frame. One that never ends must fail its test, not
        // keep the whole run busy here.
        repeat(3) { if (asked.isNotEmpty()) drawFrame() }
    }

    @Test
    fun `without the switch no frame is asked for`() {
        start()
        assertEquals(0, asked.size)
    }

    @Test
    fun `with the switch it follows every frame and ends once the switch is off`() {
        // As `adb shell setprop log.tag.PERF DEBUG` does on a phone.
        ShadowLog.setLoggable(PerfLogger.TAG, Log.DEBUG)
        start()
        // A second start, as after a rotation, adds no second loop.
        start()
        repeat(3) {
            assertEquals(1, asked.size)
            drawFrame()
        }
        ShadowLog.setLoggable(PerfLogger.TAG, Log.INFO)
        drawFrame()
        assertEquals(0, asked.size)
        // And it can be switched on again.
        ShadowLog.setLoggable(PerfLogger.TAG, Log.DEBUG)
        start()
        assertEquals(1, asked.size)
    }
}
