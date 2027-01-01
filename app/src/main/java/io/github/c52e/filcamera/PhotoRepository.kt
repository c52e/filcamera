package io.github.c52e.filcamera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL
import io.github.c52e.filcamera.rawvulkan.DngRawFile
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

/** Files are authoritative; thumbnails may always be rebuilt. All IO on FilmWorker. */
class PhotoRepository(private val context: Context) {
    data class Version(val id: String, val file: File, val record: File)

    data class Photo(
        val id: String,
        val source: File,
        val record: File,
        val date: Long,
        val versions: List<Version>,
    ) {
        val latest
            get() = versions.lastOrNull()

        val kind
            get() =
                when (source.extension.lowercase()) {
                    "jpg",
                    "jpeg" -> "jpeg"
                    "heic",
                    "heif" -> "heic"
                    else -> "dng"
                }

        val mime
            get() =
                when (kind) {
                    "jpeg" -> "image/jpeg"
                    "heic" -> "image/heic"
                    else -> "image/x-adobe-dng"
                }

        val displayFile
            get() =
                latest?.file
                    ?: source.takeIf { kind != "dng" }
                    ?: File(source.parentFile, source.nameWithoutExtension + ".preview.jpg")
                        .takeIf { it.isFile }
    }

    private val lab = File(context.filesDir, "lab")
    private val renders = File(context.filesDir, "renders")
    private val album = File(lab, "album.json")
    internal var failPublish = false

    private fun json(file: File) = runCatching { JSONObject(file.readText()) }.getOrNull()

    private fun inside(file: File): File {
        val path = file.canonicalFile
        require(path.path.startsWith(context.filesDir.canonicalPath + File.separator)) {
            tr(Texts.string.invalid_photo_path)
        }
        return path
    }

    fun scan(): List<Photo> {
        val edits =
            renders
                .listFiles()
                ?.filter { it.extension == "json" }
                ?.mapNotNull { file ->
                    json(file)?.let { j ->
                        val image =
                            File(renders, j.optJSONObject("output")?.optString("file").orEmpty())
                        if (image.isFile && image.parentFile == renders && image.extension == "jpg")
                            Triple(file, j, image)
                        else null
                    }
                }
                .orEmpty()
        val result = mutableListOf<Photo>()
        fun add(
            id: String,
            source: File,
            record: File,
            base: Version?,
            date: Long = record.lastModified(),
        ) {
            if (!source.isFile) return
            val relative = source.relativeTo(lab).invariantSeparatorsPath
            val versions = mutableListOf<Version>()
            base?.let(versions::add)
            edits
                .filter {
                    it.second
                        .optString("photoId")
                        .takeIf { key -> key.isNotBlank() }
                        ?.let { key -> key == id }
                        ?: (it.second.optJSONObject("input")?.optString("file") == relative)
                }
                .sortedBy { it.first.lastModified() }
                .forEach { versions += Version(it.first.nameWithoutExtension, it.third, it.first) }
            result +=
                Photo(id, source, record, date.takeIf { it > 0 } ?: source.lastModified(), versions)
        }
        File(lab, "pairs")
            .listFiles()
            ?.filter { it.isDirectory }
            ?.forEach { dir ->
                if (FilmWorker.isPending(dir.name)) return@forEach
                val record = File(dir, "report.json")
                val report = json(record)
                val image = report?.let { PhotoOutput.result(dir, it) }
                val source = File(dir, "original.dng")
                val date =
                    report?.optLong("capturedAtMs")?.takeIf { it > 0 }
                        ?: source.lastModified().takeIf { it > 0 }
                        ?: record.lastModified()
                add(dir.name, source, record, image?.let { Version(dir.name, it, record) }, date)
            }
        File(lab, "imports")
            .listFiles()
            ?.filter { it.extension == "json" }
            ?.forEach { record ->
                val entry = json(record) ?: return@forEach
                if (entry.optString("kind") !in listOf("dng", "jpeg", "heic")) return@forEach
                val source = inside(File(lab, entry.getString("file")))
                add("import_" + record.nameWithoutExtension, source, record, null)
            }
        return result.sortedByDescending { it.date }
    }

    fun captureRecipe(photo: Photo): FilmRecipe {
        val record =
            json(photo.record)
                ?: if (photo.kind == "dng") DngRawFile.read(photo.source).record
                else JSONObject().put("recipe", FilmRecipe().json())
        return FilmRecipe.restore(record.optJSONObject("captureRecipe") ?: record)
    }

    fun recipe(photo: Photo, version: Version?) =
        version?.let { json(it.record) }?.let { FilmRecipe.restore(it) } ?: captureRecipe(photo)

    fun thumbnail(file: File): File {
        val cache = File(context.cacheDir, "thumbnails").apply { mkdirs() }
        val key = PreviewLut.digest((file.path + file.length() + file.lastModified()).toByteArray())
        val dest = File(cache, "$key.jpg")
        if (!dest.isFile) {
            val bmp = BitmapEditInput.decode(file, maxEdge = 512, supportedOnly = false)
            try {
                PhotoOutput.write(bmp, dest)
            } finally {
                bmp.recycle()
            }
            cache
                .listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(160)
                ?.forEach { it.delete() }
        }
        return dest
    }

    fun importPhoto(uri: Uri): Photo {
        val header =
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                val bytes = ByteArray(12)
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read <= 0) break
                    count += read
                }
                bytes
            }
        return when {
            header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() -> importBitmap(uri, "jpeg")
            String(header, 4, 4, Charsets.US_ASCII) == "ftyp" -> importBitmap(uri, "heic")
            (header[0] == 0x49.toByte() && header[1] == 0x49.toByte()) ||
                (header[0] == 0x4d.toByte() && header[1] == 0x4d.toByte()) -> importDng(uri)
            else -> error(tr(Texts.string.unsupported_import_format))
        }
    }

    data class ImportFailure(val index: Int, val error: Exception)

    data class ImportResult(
        val photos: List<Photo>,
        val failures: List<ImportFailure>,
        val skipped: Int,
    )

    private class ImportStorageException :
        java.io.IOException(tr(Texts.string.not_enough_storage_free_up_space_first))

    fun importPhotos(uris: List<Uri>, progress: (Int, Int) -> Unit): ImportResult {
        val photos = mutableListOf<Photo>()
        val failures = mutableListOf<ImportFailure>()
        var skipped = 0
        for ((index, uri) in uris.withIndex()) {
            progress(index + 1, uris.size)
            try {
                photos += importPhoto(uri)
            } catch (e: Exception) {
                failures += ImportFailure(index + 1, e)
                val storageFailure =
                    e is ImportStorageException ||
                        generateSequence<Throwable>(e) { it.cause }
                            .any {
                                it is android.system.ErrnoException &&
                                    it.errno == android.system.OsConstants.ENOSPC
                            } ||
                        (e is java.io.IOException &&
                            runCatching {
                                    android.os.StatFs(lab.path).availableBytes <= 64L * 1024 * 1024
                                }
                                .getOrDefault(false))
                if (storageFailure) {
                    skipped = uris.size - index - 1
                    break
                }
            }
        }
        return ImportResult(photos, failures, skipped)
    }

    private fun ensureImportStorage() {
        if (
            android.os.StatFs(lab.apply { mkdirs() }.path).availableBytes <=
                MAX_IMPORT_FILE_BYTES + 64L * 1024 * 1024
        )
            throw ImportStorageException()
    }

    private fun copyImport(uri: Uri, pending: File, tooLarge: Int) {
        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            pending.outputStream().use { output ->
                val bytes = ByteArray(65536)
                var total = 0L
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_IMPORT_FILE_BYTES) { tr(tooLarge) }
                    output.write(bytes, 0, count)
                }
            }
        }
    }

    private fun importBitmap(uri: Uri, kind: String): Photo {
        val extension = if (kind == "jpeg") "jpg" else "heic"
        ensureImportStorage()
        val id = UUID.randomUUID().toString()
        val dir = File(lab, "imports").apply { mkdirs() }
        val pending = File(dir, "$id.pending")
        val source = File(dir, "$id.$extension")
        val record = File(dir, "$id.json")
        try {
            copyImport(uri, pending, Texts.string.image_file_too_large)
            BitmapEditInput.decode(pending, maxEdge = 512).recycle()
            check(pending.renameTo(source))
            val sha256 = PairCaptureStore.hash(source)
            atomic(
                record,
                JSONObject()
                    .put("kind", kind)
                    .put("file", "imports/$id.$extension")
                    .put("sha256", sha256)
                    .put("grainSeed", sha256.take(8).toLong(16))
                    .put("captureRecipe", JSONObject().put("recipe", FilmRecipe().json())),
            )
            return Photo("import_$id", source, record, record.lastModified(), emptyList())
        } catch (e: Throwable) {
            source.delete()
            record.delete()
            throw e
        } finally {
            pending.delete()
        }
    }

    fun importDng(uri: Uri): Photo {
        ensureImportStorage()
        val id = UUID.randomUUID().toString()
        val dir = File(lab, "imports").apply { mkdirs() }
        val pending = File(dir, "$id.pending")
        val source = File(dir, "$id.dng")
        val record = File(dir, "$id.json")
        val preview = File(dir, "$id.preview.jpg")
        try {
            copyImport(uri, pending, Texts.string.dng_file_is_too_large)
            val decoded = DngRawFile.read(pending)
            check(pending.renameTo(source))
            val sha256 = PairCaptureStore.hash(source)
            val standard = decoded.record.has("rawImport")
            val entry =
                JSONObject()
                    .put("kind", "dng")
                    .put("file", "imports/$id.dng")
                    .put("sha256", sha256)
                    .put(
                        "captureRecipe",
                        if (standard) JSONObject().put("recipe", FilmRecipe().json())
                        else decoded.record,
                    )
            if (standard) {
                entry.put("grainSeed", sha256.take(8).toLong(16)).put("rawImport", decoded.record)
                DngImportPreview.write(decoded, preview)
            }
            atomic(record, entry)
            return Photo("import_$id", source, record, record.lastModified(), emptyList())
        } catch (e: Throwable) {
            source.delete()
            record.delete()
            preview.delete()
            throw e
        } finally {
            pending.delete()
        }
    }

    fun verifySource(photo: Photo): String {
        val record = json(photo.record)
        val expected =
            record?.optString("sha256")?.takeIf { it.isNotBlank() }
                ?: record?.optJSONObject("files")?.optString("original.dng")?.takeIf {
                    it.isNotBlank()
                }
        val actual = PairCaptureStore.hash(photo.source)
        if (expected != null)
            require(actual == expected) { tr(Texts.string.original_checksum_failed) }
        return actual
    }

    fun exportOriginal(photo: Photo, uri: Uri, suggestedName: String? = null) {
        verifySource(photo)
        checkNotNull(context.contentResolver.openOutputStream(uri, "w")).use { output ->
            photo.source.inputStream().use { it.copyTo(output, 65536) }
        }
        val stem = suggestedName?.takeIf { it.isNotEmpty() }?.substringBeforeLast('.') ?: return
        if (stem == "FILCamera_${photo.id}") return
        val saved = json(album) ?: JSONObject()
        val stems = exportStems(saved)
        if (!stems.has(photo.id) && stem !in reservedStems(stems)) {
            saved.put("exportStems", stems.put(photo.id, stem))
            atomic(album, saved)
        }
    }

    internal fun exportOriginals(
        photos: List<Photo>,
        tree: Uri,
        progress: (Int, Int) -> Unit,
        onFailure: (Exception) -> Unit,
    ): OriginalExportResult {
        val resolver = context.contentResolver
        val id = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
        val ids = mutableSetOf<String>()
        val columns =
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            )
        checkNotNull(resolver.query(children, columns, null, null, null)).use { cursor ->
            while (cursor.moveToNext()) {
                names += cursor.getString(0)
                ids += cursor.getString(1)
            }
        }
        return exportOriginalBatch(photos, progress, onFailure) { photo ->
            val suggested = originalExportName(photo)
            val name = availableOriginalName(suggested, names)
            val uri =
                checkNotNull(DocumentsContract.createDocument(resolver, parent, photo.mime, name))
            // Never overwrite or clean up a document that was already present.
            check(ids.add(DocumentsContract.getDocumentId(uri)))
            names += name
            try {
                exportOriginal(photo, uri, suggested)
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                throw e
            }
        }
    }

    fun originalExportName(photo: Photo): String {
        val saved = json(album) ?: JSONObject()
        val stem = photoExportStem(photo, saved) ?: "FILCamera_${photo.id}"
        val extension = if (photo.kind == "jpeg") "jpg" else photo.kind
        return "$stem.$extension"
    }

    private fun photoExportStem(photo: Photo, saved: JSONObject): String? {
        exportStems(saved)
            .optString(photo.id)
            .takeIf { it.isNotEmpty() }
            ?.let { reserved ->
                return publishedStem(saved.optString(photo.id))?.takeUnless {
                    it == "FILCamera_${photo.id}"
                } ?: reserved
            }
        val record = json(photo.record)
        val recorded =
            record?.optJSONObject("captureExif")
                ?: record?.optJSONObject("captureRecipe")?.optJSONObject("captureExif")
        val time =
            parseCaptureTime(recorded?.optString(TAG_DATETIME_ORIGINAL))
                ?: photo.versions
                    .firstOrNull { it.id == photo.id }
                    ?.let { base ->
                        parseCaptureTime(
                            JpegCaptureMetadata.read(base.file, null)[TAG_DATETIME_ORIGINAL]
                        )
                    }
                ?: parseCaptureTime(
                    JpegCaptureMetadata.read(photo.source, null)[TAG_DATETIME_ORIGINAL]
                )
                ?: return null
        return availableExportStem(exportStems(saved), "FILCamera_${time.format(EXPORT_TIME)}")
    }

    private fun exportStems(saved: JSONObject) = saved.optJSONObject("exportStems") ?: JSONObject()

    private fun reservedStems(stems: JSONObject) =
        stems.keys().asSequence().map(stems::getString).toSet()

    private fun availableExportStem(stems: JSONObject, base: String): String {
        val reserved = reservedStems(stems)
        return generateSequence(1) { it + 1 }
            .map { index ->
                if (index == 1) base else "${base}_${index.toString().padStart(2,'0')}"
            }
            .first { candidate -> candidate !in reserved && galleryEntry("$candidate.jpg") == null }
    }

    private fun publishedStem(uri: String): String? {
        if (uri.isEmpty()) return null
        val columns =
            arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.IS_PENDING)
        return context.contentResolver.query(Uri.parse(uri), columns, null, null, null)?.use {
            cursor ->
            if (cursor.moveToFirst() && cursor.getInt(1) == 0)
                cursor.getString(0)?.substringBeforeLast('.')
            else null
        }
    }

    fun saveEdit(photo: Photo, temporary: File, details: JSONObject): Version {
        renders.mkdirs()
        val id = "edit_" + UUID.randomUUID()
        val image = File(renders, "$id.jpg")
        val record = File(renders, "$id.json")
        val pending = File(renders, "$id.pending")
        try {
            temporary.inputStream().use { input ->
                pending.outputStream().use { input.copyTo(it, 65536) }
            }
            check(pending.renameTo(image))
            details
                .put("photoId", photo.id)
                .put(
                    "output",
                    details.optJSONObject("output")?.put("file", image.name)
                        ?: PhotoOutput.metadata(image),
                )
            atomic(record, details)
            return Version(id, image, record)
        } catch (e: Exception) {
            image.delete()
            record.delete()
            throw e
        } finally {
            pending.delete()
        }
    }

    internal data class Publication(val uri: Uri, val created: Boolean)

    fun publish(photo: Photo, version: Version): Uri = publishVersion(photo, version).uri

    internal fun publishVersion(photo: Photo, version: Version): Publication {
        check(!failPublish) { tr(Texts.string.test_gallery_write_failed) }
        val resolver = context.contentResolver
        val saved = json(album) ?: JSONObject()
        saved
            .optString(version.id)
            .takeIf { it.isNotBlank() }
            ?.let { text ->
                val uri = Uri.parse(text)
                val pending =
                    resolver
                        .query(uri, arrayOf(MediaStore.Images.Media.IS_PENDING), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getInt(0) != 0 else null
                        }
                if (
                    pending == false &&
                        runCatching { resolver.openFileDescriptor(uri, "r")?.use { true } ?: false }
                            .getOrDefault(false)
                )
                    return Publication(uri, false)
                if (pending == true) resolver.delete(uri, null, null)
            }
        val legacyName = "FILCamera_${version.id}.jpg"
        // The UUID name also identifies an interrupted write before its URI was recorded.
        galleryEntry(legacyName)?.let { (uri, pending) ->
            if (!pending) {
                saved.put(version.id, uri.toString())
                atomic(album, saved)
                return Publication(uri, false)
            }
            resolver.delete(uri, null, null)
        }
        val stems = exportStems(saved)
        val photoStem = photoExportStem(photo, saved)
        val stem =
            photoStem?.let { base ->
                if (version.id == photo.id) base
                else
                    stems.optString(version.id).takeIf { it.isNotEmpty() }
                        ?: availableExportStem(stems, "${base}_edit")
            }
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, legacyName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, GALLERY_PATH)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        val uri =
            checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { out ->
                version.file.inputStream().use { it.copyTo(out, 65536) }
            }
            // Record the URI while the row is still pending, so recovery never guesses by
            // timestamp.
            if (photoStem != null && stem != null) {
                if (!stems.has(photo.id)) stems.put(photo.id, photoStem)
                saved.put("exportStems", stems.put(version.id, stem))
            }
            saved.put(version.id, uri.toString())
            atomic(album, saved)
            val published =
                ContentValues().apply {
                    if (stem != null) put(MediaStore.Images.Media.DISPLAY_NAME, "$stem.jpg")
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
            check(resolver.update(uri, published, null, null) == 1)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return Publication(uri, true)
    }

    private fun galleryEntry(name: String): Pair<Uri, Boolean>? {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val query =
            android.os.Bundle().apply {
                putString(
                    android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?",
                )
                putStringArray(
                    android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    arrayOf(name, GALLERY_PATH),
                )
                if (android.os.Build.VERSION.SDK_INT >= 30)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
        val uri =
            if (android.os.Build.VERSION.SDK_INT == 29) {
                @Suppress("DEPRECATION") MediaStore.setIncludePending(collection)
            } else collection
        return context.contentResolver
            .query(
                uri,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.IS_PENDING),
                query,
                null,
            )
            ?.use { cursor ->
                if (cursor.moveToFirst())
                    android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)) to
                        (cursor.getInt(1) != 0)
                else null
            }
    }

    fun deleteVersion(photo: Photo, version: Version) {
        require(version in photo.versions)
        check(!inside(version.file).exists() || version.file.delete())
        if (version.record != photo.record)
            check(!inside(version.record).exists() || version.record.delete())
    }

    fun deletePhoto(photo: Photo) {
        photo.versions.forEach { deleteVersion(photo, it) }
        if (photo.id.startsWith("import_")) {
            check(inside(photo.source).delete())
            inside(photo.record).delete()
            inside(
                    File(
                        photo.source.parentFile,
                        photo.source.nameWithoutExtension + ".preview.jpg",
                    )
                )
                .delete()
        } else {
            val dir = inside(requireNotNull(photo.source.parentFile))
            require(dir.parentFile == File(lab, "pairs").canonicalFile)
            dir.listFiles()?.filter { it.isFile }?.forEach { check(inside(it).delete()) }
            check(dir.delete())
        }
    }

    companion object {
        private const val GALLERY_PATH = "Pictures/FILCamera/"
        private val EXIF_TIME =
            DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
                .withResolverStyle(ResolverStyle.STRICT)
        private val EXPORT_TIME = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss", Locale.ROOT)

        private fun parseCaptureTime(value: String?): LocalDateTime? =
            try {
                value
                    ?.let { LocalDateTime.parse(it.trim(), EXIF_TIME) }
                    ?.takeIf { it.year in 1..9999 }
            } catch (_: DateTimeParseException) {
                null
            }

        private const val MAX_IMPORT_FILE_BYTES = 256L * 1024 * 1024

        fun atomic(file: File, value: JSONObject) {
            val parent = requireNotNull(file.parentFile)
            parent.mkdirs()
            val pending = File(parent, file.name + ".pending")
            try {
                pending.writeText(value.toString(2))
                java.nio.file.Files.move(
                    pending.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } finally {
                pending.delete()
            }
        }
    }
}
