package io.github.c52e.filcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewfinderGuidesTest {
    @Test
    fun gridInsets() {
        assertNull(GuideGrid.OFF.inset)
        assertEquals(1f, GuideGrid.THIRDS.inset!! * 3, 1e-6f)
        val edge = GuideGrid.GOLDEN.inset!!
        assertEquals(1.618034f, (1f - edge) / edge, 1e-5f)
    }

    @Test
    fun rollIsRelativeToNearestScreenAxis() {
        for ((x, y) in listOf(0f to 9f, 9f to 0f, 0f to -9f, -9f to 0f)) assertEquals(
            0f,
            horizonAngle(x, y)!!,
            .001f,
        )
        for ((x, y) in listOf(3f to 9f, 9f to -3f, -3f to -9f, -9f to 3f)) {
            assertEquals(18.435f, horizonAngle(x, y)!!, .001f)
            assertEquals(-18.435f, horizonAngle(-x, y)!!, .001f)
        }
    }

    @Test
    fun flatDeviceHasNoHorizon() {
        assertNull(horizonAngle(0f, 0f))
        assertNull(horizonAngle(1f, -1f))
    }
}
