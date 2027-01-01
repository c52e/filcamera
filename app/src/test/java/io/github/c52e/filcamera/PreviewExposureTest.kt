package io.github.c52e.filcamera

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class PreviewExposureTest {
    @Test
    fun compensationIsAppliedBeforeClampingAndSmoothing() {
        fun response(target: Float, compensation: Float): Float {
            val smoother = PreviewExposure()
            smoother.update(target, true, 1_000_000_000L, compensation)
            return smoother.update(target, true, 1_250_000_000L, compensation)
        }
        assertEquals(response(3f, 0f), response(4f, -1f), 0f)
        assertEquals(response(-5f, 0f), response(-6f, 1f), 0f)
        assertEquals(response(1f, 0f), response(3f, -2f), 0f)
        assertEquals(response(-3f, 0f), response(-5f, 2f), 0f)
    }

    @Test
    fun responseIsIndependentOfFrameRateAndDoesNotOvershoot() {
        fun response(hz: Int): Float {
            val smoother = PreviewExposure()
            smoother.update(-1f, true, 1_000_000_000L)
            for (i in 1..hz) {
                val ev = smoother.update(-1f, true, 1_000_000_000L + i * 1_000_000_000L / hz)
                assertTrue(ev in -1f..0f)
            }
            return smoother.value
        }
        assertEquals(response(30), response(60), 1e-6f)
        assertTrue(abs(response(30) + 1f) < .06f)
    }

    @Test
    fun disableAndResumeAreBounded() {
        val smoother = PreviewExposure()
        smoother.update(-20f, true, 1_000_000_000L)
        assertTrue(smoother.update(-20f, true, 20_000_000_000L) in -2.1f..0f)
        assertEquals(0f, smoother.update(-20f, false, 21_000_000_000L, 2f), 0f)
        val enabled = smoother.update(20f, true, 21_033_333_333L)
        assertTrue(enabled in 0f..0.2f)
        assertEquals(enabled, smoother.update(20f, true, 20_000_000_000L), 0f)
    }
}
