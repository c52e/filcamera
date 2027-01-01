package io.github.c52e.filcamera

import android.content.ContentValues
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore.Images.Media
import androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhotoExportNameTest {
    @Test
    fun timestampNamesPairOriginalsAndVersionsAndStillFindLegacyExports() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "export-test-${UUID.randomUUID()}").apply { mkdirs() }
        val context =
            object : ContextWrapper(app) {
                override fun getFilesDir() = directory
            }
        val repository = PhotoRepository(context)
        val resolver = context.contentResolver
        val galleryUris = mutableSetOf<Uri>()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val jpeg = File(directory, "image.jpg")
        val source = File(directory, "original.dng").apply { writeText("DNG placeholder") }
        val captureTime = "2388:11:21 13:05:59"

        fun photo(time: String?): PhotoRepository.Photo {
            val id = "pair_${UUID.randomUUID()}"
            val record = File(directory, "$id.json")
            val metadata = JSONObject().put(TAG_DATETIME_ORIGINAL, time)
            record.writeText(JSONObject().put("captureExif", metadata).toString())
            return PhotoRepository.Photo(
                id,
                source,
                record,
                0,
                listOf(PhotoRepository.Version(id, jpeg, record)),
            )
        }
        fun displayName(uri: Uri): String =
            checkNotNull(
                resolver.query(uri, arrayOf(Media.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            )
        fun insertJpeg(name: String): Uri {
            val uri =
                checkNotNull(
                        resolver.insert(
                            Media.EXTERNAL_CONTENT_URI,
                            ContentValues().apply {
                                put(Media.DISPLAY_NAME, name)
                                put(Media.RELATIVE_PATH, "Pictures/FILCamera/")
                                put(Media.MIME_TYPE, "image/jpeg")
                                put(Media.IS_PENDING, 1)
                            },
                        )
                    )
                    .also { galleryUris += it }
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(jpeg.readBytes()) }
            resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null)
            return uri
        }

        try {
            jpeg.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            val first = photo(captureTime)
            val second = photo(captureTime)
            val firstVersion = checkNotNull(first.latest)
            val secondVersion = checkNotNull(second.latest)
            val firstUri = repository.publish(first, firstVersion).also { galleryUris += it }
            assertEquals("FILCamera_23881121_130559.jpg", displayName(firstUri))
            assertEquals("FILCamera_23881121_130559.dng", repository.originalExportName(first))
            assertEquals("FILCamera_23881121_130559_02.dng", repository.originalExportName(second))
            val secondUri =
                PhotoRepository(context).publish(second, secondVersion).also { galleryUris += it }
            assertEquals("FILCamera_23881121_130559_02.jpg", displayName(secondUri))
            assertEquals(firstUri, repository.publish(first, firstVersion))

            listOf("edit", "edit_02").forEach { suffix ->
                val edit = firstVersion.copy(id = "edit_${UUID.randomUUID()}")
                val uri = repository.publish(first, edit).also { galleryUris += it }
                assertEquals("FILCamera_23881121_130559_$suffix.jpg", displayName(uri))
            }
            val third = photo(captureTime)
            val proposed = "FILCamera_23881121_130559_03.dng"
            assertEquals(proposed, repository.originalExportName(photo(captureTime)))
            assertEquals(proposed, repository.originalExportName(third))
            val exported = File(directory, "exported.dng")
            repository.exportOriginal(third, Uri.fromFile(exported), proposed)
            assertEquals(source.readText(), exported.readText())
            assertEquals(
                "FILCamera_23881121_130559_04.dng",
                repository.originalExportName(photo(captureTime)),
            )
            val occupied = proposed.substringBeforeLast('.') + ".jpg"
            assertEquals(occupied, displayName(insertJpeg(occupied)))
            val thirdUri =
                repository.publish(third, checkNotNull(third.latest)).also { galleryUris += it }
            val actual = displayName(thirdUri)
            assertNotEquals(occupied, actual)
            assertEquals(
                actual.substringBeforeLast('.') + ".dng",
                repository.originalExportName(third),
            )

            val undated = photo(null)
            assertEquals("FILCamera_${undated.id}.dng", repository.originalExportName(undated))

            val legacy = photo(captureTime)
            val legacyName = "FILCamera_${legacy.id}.jpg"
            val legacyUri = insertJpeg(legacyName)
            val recovered =
                repository.publish(legacy, checkNotNull(legacy.latest)).also { galleryUris += it }
            assertEquals(
                android.content.ContentUris.parseId(legacyUri),
                android.content.ContentUris.parseId(recovered),
            )
            assertEquals(legacyName, displayName(recovered))
        } finally {
            galleryUris.distinctBy(android.content.ContentUris::parseId).forEach {
                resolver.delete(it, null, null)
            }
            bitmap.recycle()
            directory.deleteRecursively()
        }
    }
}
