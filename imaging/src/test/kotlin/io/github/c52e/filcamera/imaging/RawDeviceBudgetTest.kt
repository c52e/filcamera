package io.github.c52e.filcamera.imaging

import org.junit.Assert.*
import org.junit.Test

class RawDeviceBudgetTest {
    private val range = 134_217_728L

    @Test fun fullFrameOverRangeAndOverCeilingIsUnsupported() {
        val plan=RawDeviceBudget.plan(4080,3072,4080,3072,3_000_000,range)
        assertEquals(150_405_120L,4080L*3072*RawDeviceBudget.BYTES_12)
        assertEquals(RawDeviceBudget.Mode.UNSUPPORTED,plan.mode)
        val reason=requireNotNull(plan.reason)
        assertTrue(reason.contains("134217728"))
        assertTrue(reason.contains("11184810"))
        assertTrue(reason.contains("12533760"))
        assertTrue(reason.contains("3000000"))
    }

    @Test fun cropThatFitsCeilingFallsBackToOneToOne() {
        val plan=RawDeviceBudget.plan(4080,3072,2720,2048,60_000_000,range)
        assertEquals(RawDeviceBudget.Mode.ONE_TO_ONE,plan.mode)
        assertEquals(2720,plan.outputWidth)
        assertEquals(2048,plan.outputHeight)
        assertEquals(5_570_560L,plan.outputPixels)
        assertNull(plan.reason)
    }

    @Test fun cropOverCallerCeilingIsUnsupportedWhenDownscaleExceedsRange() {
        val plan=RawDeviceBudget.plan(4080,3072,2720,2048,3_000_000,range)
        assertEquals(RawDeviceBudget.Mode.UNSUPPORTED,plan.mode)
        val reason=requireNotNull(plan.reason)
        assertTrue(reason.contains("134217728"))
        assertTrue(reason.contains("11184810"))
        assertTrue(reason.contains("5570560"))
    }

    @Test fun capableDeviceKeepsDownscaledPathAtThreeMegapixels() {
        val plan=RawDeviceBudget.plan(4080,3072,2720,2048,3_000_000,1_073_741_824L)
        assertEquals(RawDeviceBudget.Mode.DOWNSCALED,plan.mode)
        assertEquals(1996,plan.outputWidth)
        assertEquals(1502,plan.outputHeight)
        assertEquals(1996L*1502,plan.outputPixels)
        assertNull(plan.reason)
    }

    @Test fun capableDeviceKeepsDownscaledPathAtSixtyMegapixels() {
        val plan=RawDeviceBudget.plan(4080,3072,2720,2048,60_000_000,1_073_741_824L)
        assertEquals(RawDeviceBudget.Mode.DOWNSCALED,plan.mode)
        assertEquals(2720,plan.outputWidth)
        assertEquals(2048,plan.outputHeight)
        assertEquals(5_570_560L,plan.outputPixels)
    }

    @Test fun activeAreaExactlyAtRangeBoundaryStillAllowsFiveStage() {
        assertEquals(11_184_810L,4097L*2730)
        val plan=RawDeviceBudget.plan(4097,2730,1000,1000,60_000_000,range)
        assertEquals(RawDeviceBudget.Mode.DOWNSCALED,plan.mode)
        assertEquals(1000,plan.outputWidth)
        assertEquals(1000,plan.outputHeight)
        assertNotEquals(RawDeviceBudget.Mode.DOWNSCALED,RawDeviceBudget.plan(4098,2730,1000,1000,60_000_000,range).mode)
    }

    @Test fun horizontalIntermediateOverRangeBlocksDownscaledPath() {
        val plan=RawDeviceBudget.plan(4080,3072,4080,3072,11_000_000,range)
        assertTrue(3822L*2877*12<=range)
        assertTrue(3822L*3072*12>range)
        assertNotEquals(RawDeviceBudget.Mode.DOWNSCALED,plan.mode)
    }

    @Test fun fitsAndPixelBoundaries() {
        assertEquals(11_184_810L,RawDeviceBudget.maxPixelsForTwelveByteBuffers(range))
        assertEquals(8L,RawDeviceBudget.maxPixelsForTwelveByteBuffers(100))
        assertEquals(1L,RawDeviceBudget.maxPixelsForTwelveByteBuffers(12))
        assertEquals(0L,RawDeviceBudget.maxPixelsForTwelveByteBuffers(11))
        assertFalse(RawDeviceBudget.fits(range,0))
        assertTrue(RawDeviceBudget.fits(range,range))
        assertFalse(RawDeviceBudget.fits(range,range+1))
        assertFalse(RawDeviceBudget.fits(0,0))
        assertFalse(RawDeviceBudget.fits(-1,1))
    }
}
