package io.github.c52e.filcamera.camera

/** Confined to the Camera2 handler. The revision survives session restarts. */
internal class CaptureLifecycle {
    private enum class Phase {
        IDLE,
        FOCUSING,
        CAPTURING,
        PROCESSING,
    }

    private var phase = Phase.IDLE
    var revision = 0L
        private set

    val busy
        get() = phase != Phase.IDLE

    val focusing
        get() = phase == Phase.FOCUSING

    val capturing
        get() = phase == Phase.CAPTURING

    val processing
        get() = phase == Phase.PROCESSING

    // Once the frame is handed off, changing EV can no longer affect this shot.
    val cameraPending
        get() = focusing || capturing

    fun beginFocus(whiteBalancePending: Boolean): Boolean {
        if (busy || whiteBalancePending) return false
        phase = Phase.FOCUSING
        revision++
        return true
    }

    /** Only the first of AF/AE convergence and the focus timeout submits a still. */
    fun beginStill(): Boolean {
        if (!focusing) return false
        phase = Phase.CAPTURING
        return true
    }

    fun acceptsStill(shotRevision: Long) = capturing && shotRevision == revision

    fun beginProcessing(): Boolean {
        if (!capturing) return false
        phase = Phase.PROCESSING
        return true
    }

    /** Stop and abort must not release a frame already handed to the processing queue. */
    fun cancelPending() {
        if (cameraPending) phase = Phase.IDLE
    }

    fun finishProcessing() {
        if (processing) phase = Phase.IDLE
    }
}
