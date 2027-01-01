package io.github.c52e.filcamera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import androidx.exifinterface.media.ExifInterface
import androidx.exifinterface.media.ExifInterface.*
import io.github.c52e.filcamera.camera.CapturedFrame
import io.github.c52e.filcamera.rawvulkan.camera2DngAttributes
import java.io.File
import java.io.IOException
import java.nio.BufferUnderflowException
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

internal object JpegCaptureMetadata {
    private val tags =
        listOf(
            TAG_DATETIME_ORIGINAL,
            TAG_OFFSET_TIME_ORIGINAL,
            TAG_SUBSEC_TIME_ORIGINAL,
            TAG_MAKE,
            TAG_MODEL,
            TAG_LENS_MODEL,
            TAG_EXPOSURE_TIME,
            TAG_F_NUMBER,
            TAG_PHOTOGRAPHIC_SENSITIVITY,
            TAG_FOCAL_LENGTH,
            TAG_FOCAL_LENGTH_IN_35MM_FILM,
            TAG_EXPOSURE_BIAS_VALUE,
            TAG_FLASH,
            TAG_WHITE_BALANCE,
        )

    // Keep shutter-time values that DngCreator does not record in portable EXIF tags.
    fun atCapture(frame: CapturedFrame) =
        JSONObject().apply {
            frame.captureTime?.let { time ->
                put(
                    TAG_DATETIME_ORIGINAL,
                    time.format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)),
                )
                put(
                    TAG_OFFSET_TIME_ORIGINAL,
                    time.format(DateTimeFormatter.ofPattern("xxx", Locale.ROOT)),
                )
                if (frame.captureTimeHasSubseconds)
                    put(
                        TAG_SUBSEC_TIME_ORIGINAL,
                        time.format(DateTimeFormatter.ofPattern("SSS", Locale.ROOT)),
                    )
            }
            val step = frame.characteristics[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]
            if (step != null && step.denominator > 0)
                put(
                    TAG_EXPOSURE_BIAS_VALUE,
                    "${frame.exposureCompensationSteps.toLong()*step.numerator}/${step.denominator}",
                )
            val flash = frame.result[CaptureResult.FLASH_STATE]
            when {
                frame.characteristics[CameraCharacteristics.FLASH_INFO_AVAILABLE] == false ->
                    put(TAG_FLASH, "32")
                flash == CaptureResult.FLASH_STATE_FIRED -> put(TAG_FLASH, "1")
                flash == CaptureResult.FLASH_STATE_READY ||
                    flash == CaptureResult.FLASH_STATE_CHARGING -> put(TAG_FLASH, "0")
            }
            frame.result[CaptureResult.CONTROL_AWB_MODE]?.let {
                put(TAG_WHITE_BALANCE, if (it == CaptureResult.CONTROL_AWB_MODE_AUTO) "0" else "1")
            }
        }

    fun read(source: File, recorded: JSONObject?): Map<String, String> = buildMap {
        if (source.extension.equals("dng", ignoreCase = true))
            putAll(readOptional { camera2DngAttributes(source) }.orEmpty())
        val exif = readOptional { ExifInterface(source) }
        for (tag in tags) {
            readOptional { exif?.getAttribute(tag) }
                ?.takeIf { it.isNotBlank() && it.length <= 256 }
                ?.let { put(tag, it) }
        }
        if (!recorded?.optString(TAG_DATETIME_ORIGINAL).isNullOrBlank()) {
            remove(TAG_OFFSET_TIME_ORIGINAL)
            remove(TAG_SUBSEC_TIME_ORIGINAL)
        }
        for (tag in tags) {
            recorded
                ?.optString(tag)
                ?.takeIf { it.isNotBlank() && it.length <= 256 }
                ?.let { put(tag, it) }
        }
    }

    private inline fun <T> readOptional(read: () -> T): T? =
        try {
            read()
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: IndexOutOfBoundsException) {
            null
        } catch (_: BufferUnderflowException) {
            null
        }
}
