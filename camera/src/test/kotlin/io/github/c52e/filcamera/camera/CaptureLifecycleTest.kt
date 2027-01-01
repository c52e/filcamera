package io.github.c52e.filcamera.camera

import io.github.c52e.filcamera.imaging.TimestampPairer
import org.junit.Assert.*
import org.junit.Test

class CaptureLifecycleTest {
    private val shot = CaptureLifecycle()

    private fun assertIdle() {
        assertFalse(shot.busy)
        assertFalse(shot.cameraPending)
        assertFalse(shot.focusing)
        assertFalse(shot.capturing)
        assertFalse(shot.processing)
    }

    @Test
    fun whiteBalanceAndBusyShotsRejectShutterWithoutChangingRevision() {
        assertIdle()
        assertFalse(shot.beginFocus(whiteBalancePending = true))
        assertEquals(0L, shot.revision)
        assertIdle()

        assertTrue(shot.beginFocus(false))
        assertEquals(1L, shot.revision)
        assertTrue(shot.busy)
        assertTrue(shot.cameraPending)
        assertTrue(shot.focusing)
        assertFalse(shot.capturing)
        assertFalse(shot.processing)
        assertFalse(shot.beginFocus(false))

        assertTrue(shot.beginStill())
        assertTrue(shot.busy)
        assertTrue(shot.cameraPending)
        assertFalse(shot.focusing)
        assertTrue(shot.capturing)
        assertFalse(shot.processing)
        assertFalse(shot.beginFocus(false))

        assertTrue(shot.beginProcessing())
        assertTrue(shot.busy)
        // EV and focus restoration are gated on cameraPending, not on processing.
        assertFalse(shot.cameraPending)
        assertFalse(shot.capturing)
        assertTrue(shot.processing)
        assertFalse(shot.beginFocus(false))
        assertEquals(1L, shot.revision)
        shot.finishProcessing()
        assertIdle()
    }

    @Test
    fun focusTimeoutAndConvergenceCanOnlySubmitOneStill() {
        assertFalse(shot.beginStill())
        assertTrue(shot.beginFocus(false))
        assertTrue(shot.beginStill())
        assertFalse(shot.beginStill())
        assertTrue(shot.beginProcessing())
        assertFalse(shot.beginStill())
        assertFalse(shot.beginProcessing())
    }

    @Test
    fun stopDuringFocusRejectsLateTimeout() {
        shot.beginFocus(false)
        shot.cancelPending()
        assertFalse(shot.beginStill())
        assertIdle()
    }

    @Test
    fun abortedShotCannotAffectRetryOnSameSession() {
        shot.beginFocus(false)
        shot.beginStill()
        val first = shot.revision
        assertTrue(shot.acceptsStill(first))
        shot.cancelPending()
        assertIdle()
        assertFalse(shot.acceptsStill(first))
        assertFalse(shot.beginProcessing())

        assertTrue(shot.beginFocus(false))
        assertFalse(shot.acceptsStill(first))
        assertTrue(shot.beginStill())
        assertEquals(first + 1, shot.revision)
        assertFalse(shot.acceptsStill(first))
        assertTrue(shot.acceptsStill(shot.revision))
        shot.beginProcessing()
        assertFalse(shot.acceptsStill(shot.revision))
    }

    @Test
    fun stopAndReopenKeepDeliveredFrameBusyUntilProcessingFinishes() {
        shot.beginFocus(false)
        shot.beginStill()
        shot.beginProcessing()
        shot.cancelPending()
        shot.cancelPending()
        assertTrue(shot.processing)
        assertTrue(shot.busy)
        assertFalse(shot.beginFocus(false))
        shot.finishProcessing()
        assertIdle()
        assertTrue(shot.beginFocus(false))
    }

    @Test
    fun processingStartFailureReleasesShutterAndDuplicateFinishCannotCancelNextShot() {
        shot.beginFocus(false)
        shot.beginStill()
        shot.beginProcessing()
        shot.finishProcessing()
        assertIdle()
        shot.beginFocus(false)
        shot.finishProcessing()
        assertTrue(shot.focusing)
        shot.beginStill()
        shot.finishProcessing()
        assertTrue(shot.capturing)
    }

    @Test
    fun processingWaitsForBothImageAndMetadataInEitherOrder() {
        val pairer =
            TimestampPairer<Long, Long>(2, { fail("Unexpected discard") }) { image, result ->
                assertEquals(image, result)
                assertTrue(shot.beginProcessing())
            }
        for (imageFirst in listOf(true, false)) {
            shot.beginFocus(false)
            shot.beginStill()
            val time = shot.revision
            if (imageFirst) pairer.image(time, time) else pairer.result(time, time)
            assertTrue(shot.capturing)
            if (imageFirst) pairer.result(time, time) else pairer.image(time, time)
            assertTrue(shot.processing)
            shot.finishProcessing()
            assertIdle()
        }
    }
}
