package io.github.c52e.filcamera

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.nio.ByteBuffer
import org.json.JSONObject

/** All new photos use JPEG. Historical files are located through their saved manifest. */
object PhotoOutput {
    const val extension = "jpg"
    const val mime = "image/jpeg"
    private const val productionEncoder = "android-bitmap"

    data class Encoding(val encoder: String, val encodeMs: Double, val metadataPublishMs: Double)

    fun metadata(file: File, encoding: Encoding? = null) =
        JSONObject()
            .put("file", file.name)
            .put("format", "JPG")
            .put("mime", mime)
            .put("quality", 95)
            .put("colorSpace", "sRGB")
            .put("encoder", encoding?.encoder ?: "unspecified")
            .put("sampling", "4:2:0")
            .apply {
                if (encoding != null) {
                    put("encodeMs", encoding.encodeMs)
                    put("metadataPublishMs", encoding.metadataPublishMs)
                }
            }

    // The direct libjpeg-turbo candidate passed quality but regressed native-size
    // encoding on the qualification device. Select the qualified encoder here;
    // this is not an error-triggered fallback or a quality change.
    fun write(
        rgba: ByteBuffer,
        width: Int,
        height: Int,
        file: File,
        framing: CaptureFraming? = null,
        captureMetadata: Map<String, String> = emptyMap(),
    ): Encoding {
        val bitmap = FilmOutput.bitmap(rgba, width, height)
        return try {
            write(bitmap, file, framing, captureMetadata)
        } finally {
            bitmap.recycle()
        }
    }

    fun write(
        bitmap: Bitmap,
        file: File,
        framing: CaptureFraming? = null,
        captureMetadata: Map<String, String> = emptyMap(),
    ): Encoding {
        val pending = File(file.parentFile, file.name + ".pending")
        try {
            val start = android.os.SystemClock.elapsedRealtimeNanos()
            pending.outputStream().buffered().use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it))
            }
            val encoded = android.os.SystemClock.elapsedRealtimeNanos()
            ExifInterface(pending).apply {
                captureMetadata.forEach { (tag, value) -> setAttribute(tag, value) }
                setAttribute(ExifInterface.TAG_SOFTWARE, "FILCamera ${BuildConfig.VERSION_NAME}")
                setAttribute(ExifInterface.TAG_ORIENTATION, "1")
                setAttribute(ExifInterface.TAG_COLOR_SPACE, "1")
                framing?.optics?.focalMm?.let {
                    setAttribute(
                        ExifInterface.TAG_FOCAL_LENGTH,
                        "${kotlin.math.round(it*1_000_000).toLong()}/1000000",
                    )
                }
                (framing?.targetMm ?: framing?.optics?.equivalentMm)?.let {
                    setAttribute(
                        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                        kotlin.math.round(it).toInt().toString(),
                    )
                }
                saveAttributes()
            }
            check(pending.renameTo(file)) { "Cannot publish photo" }
            return Encoding(
                productionEncoder,
                (encoded - start) / 1e6,
                (android.os.SystemClock.elapsedRealtimeNanos() - encoded) / 1e6,
            )
        } finally {
            pending.delete()
        }
    }

    fun result(dir: File, report: JSONObject): File? {
        return try {
            val explicit = report.optJSONObject("output")?.optString("file")
            val name =
                explicit?.takeIf { it.isNotBlank() }
                    ?: report.getJSONObject("files").keys().asSequence().firstOrNull {
                        it.startsWith("final.") && it.substringAfterLast('.') != "f32"
                    }
                    ?: return null
            if (File(name).name != name) return null
            File(dir, name).takeIf { it.isFile }
        } catch (_: Exception) {
            null
        }
    }
}
