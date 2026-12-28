package io.github.c52e.filcamera.imaging

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Selects the RAW development resolution that fits the device's Vulkan storage-buffer range. */
object RawDeviceBudget {
    const val BYTES_12 = 12
    const val BYTES_4 = 4

    enum class Mode { DOWNSCALED, ONE_TO_ONE, UNSUPPORTED }
    data class Plan(val mode: Mode, val outputWidth: Int, val outputHeight: Int, val outputPixels: Long, val reason: String?)

    fun maxPixelsForTwelveByteBuffers(rangeBytes: Long): Long = rangeBytes / BYTES_12
    fun fits(rangeBytes: Long, bytes: Long): Boolean = bytes in 1..rangeBytes

    fun plan(activeWidth: Int, activeHeight: Int, cropWidth: Int, cropHeight: Int, ceilingPixels: Int, rangeBytes: Long): Plan {
        val activePixels = activeWidth.toLong() * activeHeight
        val cropPixels = cropWidth.toLong() * cropHeight
        val scale = min(1.0, sqrt(ceilingPixels.toDouble() / cropPixels))
        val w = max(1, min(ceilingPixels, floor(cropWidth * scale).toInt()))
        val h = max(1, min(ceilingPixels / w, floor(cropHeight * scale).toInt()))
        val src4 = activePixels * BYTES_4
        val src12 = activePixels * BYTES_12
        val mid12 = w.toLong() * activeHeight * BYTES_12
        val out12 = w.toLong() * h * BYTES_12
        if (fits(rangeBytes, src4) && fits(rangeBytes, src12) && fits(rangeBytes, mid12) && fits(rangeBytes, out12))
            return Plan(Mode.DOWNSCALED, w, h, w.toLong() * h, null)
        if (cropPixels <= ceilingPixels && fits(rangeBytes, cropPixels * BYTES_12) && fits(rangeBytes, src4))
            return Plan(Mode.ONE_TO_ONE, cropWidth, cropHeight, cropPixels, null)
        val maxPixels = maxPixelsForTwelveByteBuffers(rangeBytes)
        val allowed = minOf(maxPixels, ceilingPixels.toLong())
        val detail = if (fits(rangeBytes, src4)) "develop a crop of at most $allowed pixels"
            else "the active area's 4-byte source buffers require $src4 bytes, which the device cannot provide"
        return Plan(Mode.UNSUPPORTED, 0, 0, 0,
            "device storage buffer range $rangeBytes bytes supports at most $maxPixels pixels; " +
                "this capture's active area is $activePixels pixels and its crop is $cropPixels pixels; $detail")
    }
}
