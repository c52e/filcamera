package io.github.c52e.filcamera

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import androidx.exifinterface.media.ExifInterface.*
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JpegCaptureMetadataTest {
    @Test
    fun camera2DngWithPrimaryDirectoryExposureKeepsOriginalValues() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val source = File.createTempFile("camera2-", ".dng", dir)
        val result = File.createTempFile("result-", ".jpg", dir)
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            val bytes = ByteBuffer.allocate(102).order(ByteOrder.LITTLE_ENDIAN)
            bytes.putShort(0x4949).putShort(42).putInt(8).putShort(5)
            fun tag(id: Int, type: Int, count: Int, value: Int) {
                bytes.putShort(id.toShort()).putShort(type.toShort()).putInt(count).putInt(value)
            }
            tag(33434, 5, 1, 74)
            tag(34855, 3, 1, 1032)
            tag(36867, 2, 20, 82)
            tag(41989, 3, 1, 23)
            tag(50706, 1, 4, 0x401)
            bytes.putInt(0).putInt(1).putInt(100).put("2026:11:17 23:43:48".toByteArray())
            source.writeBytes(bytes.array())
            PhotoOutput.write(
                bitmap,
                result,
                captureMetadata = JpegCaptureMetadata.read(source, null),
            )
            ExifInterface(result).apply {
                assertEquals("2026:11:17 23:43:48", getAttribute(TAG_DATETIME_ORIGINAL))
                assertEquals(1032, getAttributeInt(TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
                assertEquals(0.01, getAttributeDouble(TAG_EXPOSURE_TIME, 0.0), 0.000001)
                assertEquals(23, getAttributeInt(TAG_FOCAL_LENGTH_IN_35MM_FILM, 0))
                assertNull(getAttribute(TAG_OFFSET_TIME_ORIGINAL))
            }
        } finally {
            bitmap.recycle()
            source.delete()
            result.delete()
        }
    }

    @Test
    fun invalidDngMetadataDoesNotPreventWritingRecordedFields() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val source = File.createTempFile("invalid-", ".dng", dir)
        val result = File.createTempFile("result-", ".jpg", dir)
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            source.writeText("Invalid TIFF data")
            val recorded = JSONObject().put(TAG_DATETIME_ORIGINAL, "2026:11:17 23:43:48")
            PhotoOutput.write(
                bitmap,
                result,
                captureMetadata = JpegCaptureMetadata.read(source, recorded),
            )
            ExifInterface(result).apply {
                assertEquals("2026:11:17 23:43:48", getAttribute(TAG_DATETIME_ORIGINAL))
                assertNull(getAttribute(TAG_SUBSEC_TIME_ORIGINAL))
                assertNull(getAttribute(TAG_FOCAL_LENGTH_IN_35MM_FILM))
            }
        } finally {
            bitmap.recycle()
            source.delete()
            result.delete()
        }
    }

    @Test
    fun savedJpegCopiesOnlyCaptureFields() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val source = File.createTempFile("source-", ".jpg", dir)
        val result = File.createTempFile("result-", ".jpg", dir)
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            ExifInterface(source).apply {
                setAttribute(TAG_DATETIME_ORIGINAL, "2020:02:03 04:05:06")
                setAttribute(TAG_OFFSET_TIME_ORIGINAL, "-03:30")
                setAttribute(TAG_MODEL, "Test camera")
                setAttribute(TAG_EXPOSURE_TIME, "0.008")
                setAttribute(TAG_PHOTOGRAPHIC_SENSITIVITY, "320")
                setAttribute(TAG_ORIENTATION, "6")
                setAttribute(TAG_IMAGE_DESCRIPTION, "private recipe")
                setLatLong(31.2, 121.4)
                saveAttributes()
            }
            PhotoOutput.write(
                bitmap,
                result,
                captureMetadata = JpegCaptureMetadata.read(source, null),
            )
            ExifInterface(result).apply {
                assertEquals("2020:02:03 04:05:06", getAttribute(TAG_DATETIME_ORIGINAL))
                assertEquals("-03:30", getAttribute(TAG_OFFSET_TIME_ORIGINAL))
                assertEquals("Test camera", getAttribute(TAG_MODEL))
                assertEquals(0.008, getAttributeDouble(TAG_EXPOSURE_TIME, 0.0), 0.000001)
                assertEquals(320, getAttributeInt(TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
                assertEquals(1, getAttributeInt(TAG_ORIENTATION, 0))
                assertEquals(1, getAttributeInt(TAG_COLOR_SPACE, 0))
                assertEquals("FILCamera ${BuildConfig.VERSION_NAME}", getAttribute(TAG_SOFTWARE))
                assertNull(getAttribute(TAG_F_NUMBER))
                assertNull(getAttribute(TAG_IMAGE_DESCRIPTION))
                assertNull(latLong)
            }
        } finally {
            bitmap.recycle()
            source.delete()
            result.delete()
        }
    }
}
