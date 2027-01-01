package io.github.c52e.filcamera

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import io.github.c52e.filcamera.camera.LocalDiagnostics
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class CameraViewModel(app: Application) : AndroidViewModel(app) {
    data class Ui(
        val photos: List<PhotoRepository.Photo> = emptyList(),
        val libraryLoaded: Boolean = false,
        val recipe: FilmRecipe = FilmRecipe(),
        val message: String = "",
        val working: Boolean = false,
        val messagePersistent: Boolean = true,
        val messageId: Long = 0,
        val progressText: String = "",
        val batchFailedIds: List<String>? = null,
    )

    private val loaded = runCatching { FilmRecipe.load(app) }
    private val mutable =
        MutableStateFlow(
            Ui(
                recipe = loaded.getOrDefault(FilmRecipe()),
                message =
                    loaded
                        .exceptionOrNull()
                        ?.let {
                            LocalDiagnostics.failure(
                                "APP-002",
                                "restore-recipe",
                                tr(
                                    Texts.string
                                        .could_not_restore_the_last_recipe_using_defaults_value,
                                    it.message,
                                ),
                                it,
                            )
                        }
                        .orEmpty(),
            )
        )
    val state = mutable.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private val captures = (app as FILCameraApplication).captures
    val repository = captures.repository
    internal val preferences = AppPreferences(app)
    val camera = CameraCoordinator(app, captures, ::libraryChanged, ::refresh)
    internal val captureOrientation = CaptureOrientation()
    val editor = EditSession(app, repository, ::refresh)

    init {
        refresh()
    }

    fun capture(rotation: Int) = camera.capture(rotation, preferences.autoSaveToGallery.value)

    fun saveCopy(done: (PhotoRepository.Version?, String?) -> Unit) =
        editor.save(preferences.autoSaveToGallery.value, done)

    fun recipe(value: FilmRecipe) {
        value.save(getApplication())
        mutable.value = mutable.value.copy(recipe = value)
        camera.changeRecipe(value)
    }

    private fun libraryChanged(photos: List<PhotoRepository.Photo>) {
        mutable.value = mutable.value.copy(photos = photos, libraryLoaded = true)
    }

    fun refresh() {
        FilmWorker.execute {
            try {
                val photos = repository.scan()
                main.post { libraryChanged(photos) }
            } catch (e: Exception) {
                message(
                    LocalDiagnostics.failure(
                        "LIB-001",
                        "library-scan",
                        e.message ?: tr(Texts.string.could_not_read_library),
                        e,
                    )
                )
            }
        }
    }

    fun message(value: String, persistent: Boolean = true) {
        main.post {
            mutable.value =
                mutable.value.copy(
                    message = value,
                    messagePersistent = persistent,
                    messageId = mutable.value.messageId + 1,
                )
        }
    }

    fun dismissMessage(id: Long) {
        main.post {
            if (mutable.value.messageId == id) mutable.value = mutable.value.copy(message = "")
        }
    }

    private enum class WorkStage(val label: String, val code: String) {
        IMPORT_PHOTOS("import-photos", "IO-001"),
        EXPORT_ORIGINAL("export-original", "IO-002"),
        PUBLISH_GALLERY("publish-gallery", "SAVE-002"),
        EXPORT_ORIGINALS("export-originals", "IO-002"),
        PUBLISH_GALLERY_BATCH("publish-gallery-batch", "SAVE-002"),
        DELETE("delete", "LIB-002"),
        DELETE_BATCH("delete-batch", "LIB-003"),
        OPEN_EDITOR("open-editor", "EDIT-001"),
    }

    private fun work(
        stage: WorkStage,
        persistentResult: () -> Boolean = { false },
        body: () -> String,
    ) {
        if (mutable.value.working) return
        val operation = java.util.UUID.randomUUID().toString().take(8)
        LocalDiagnostics.event("WORK.start", "operation=$operation stage=${stage.label}")
        mutable.value = mutable.value.copy(working = true)
        FilmWorker.execute {
            var failed = false
            val text =
                try {
                    body()
                } catch (e: Exception) {
                    failed = true
                    LocalDiagnostics.failure(
                        stage.code,
                        stage.label,
                        e.message ?: tr(Texts.string.operation_failed),
                        e,
                        "operation=$operation",
                    )
                }
            val persistent = failed || persistentResult()
            LocalDiagnostics.event(
                "WORK.finish",
                "operation=$operation stage=${stage.label} failed=$failed",
            )
            main.post {
                mutable.value =
                    mutable.value.copy(
                        working = false,
                        message = text,
                        messagePersistent = persistent,
                        messageId = mutable.value.messageId + 1,
                        progressText = "",
                    )
                refresh()
            }
        }
    }

    private fun progress(label: Int, current: Int, total: Int) {
        main.post { mutable.value = mutable.value.copy(progressText = tr(label, current, total)) }
    }

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        var hasFailures = false
        work(WorkStage.IMPORT_PHOTOS, persistentResult = { hasFailures }) {
            val result =
                repository.importPhotos(uris) { current, total ->
                    progress(Texts.string.importing_photos, current, total)
                }
            hasFailures = result.failures.isNotEmpty()
            result.failures.forEach {
                LocalDiagnostics.failure(
                    "IO-001",
                    "import-photo",
                    it.error.message ?: tr(Texts.string.operation_failed),
                    it.error,
                    "item=${it.index}",
                )
            }
            buildString {
                append(tr(Texts.string.photos_imported, result.photos.size))
                if (hasFailures) {
                    append('\n')
                    append(
                        tr(Texts.string.photos_import_failed, result.failures.size, result.skipped)
                    )
                    result.failures.take(3).forEach {
                        append('\n')
                        append(
                            tr(
                                Texts.string.photo_import_failure,
                                it.index,
                                it.error.message ?: tr(Texts.string.operation_failed),
                            )
                        )
                    }
                }
            }
        }
    }

    fun export(photo: PhotoRepository.Photo, uri: Uri, suggestedName: String) =
        work(WorkStage.EXPORT_ORIGINAL) {
            repository.exportOriginal(photo, uri, suggestedName)
            tr(Texts.string.original_exported)
        }

    fun publish(photo: PhotoRepository.Photo, version: PhotoRepository.Version) =
        work(WorkStage.PUBLISH_GALLERY) {
            repository.publish(photo, version)
            tr(Texts.string.saved_to_system_gallery)
        }

    fun exportOriginals(ids: Set<String>, tree: Uri) {
        if (ids.isEmpty()) return
        var hasFailures = false
        work(WorkStage.EXPORT_ORIGINALS, persistentResult = { hasFailures }) {
            val library = mutable.value
            val photos =
                (if (library.libraryLoaded) library.photos else repository.scan()).filter {
                    it.id in ids
                }
            check(photos.size == ids.size) { tr(Texts.string.photo_removed) }
            val result =
                repository.exportOriginals(
                    photos,
                    tree,
                    progress = { current, total ->
                        progress(Texts.string.exporting_originals, current, total)
                    },
                    onFailure = { e ->
                        LocalDiagnostics.failure(
                            "IO-002",
                            "export-original",
                            tr(Texts.string.operation_failed),
                            e,
                        )
                    },
                )
            hasFailures = result.failedIds.isNotEmpty()
            finishBatch(result.failedIds)
            buildString {
                append(tr(Texts.string.originals_exported, photos.size - result.failedIds.size))
                if (hasFailures)
                    append("\n" + tr(Texts.string.originals_not_exported, result.failedIds.size))
                if (result.storageFull)
                    append("\n" + tr(Texts.string.not_enough_storage_free_up_space_first))
            }
        }
    }

    fun publishPhotos(ids: Set<String>) {
        val photos = mutable.value.photos.filter { it.id in ids }
        if (photos.isEmpty()) return
        var hasFailures = false
        work(WorkStage.PUBLISH_GALLERY_BATCH, persistentResult = { hasFailures }) {
            val result =
                publishLatest(
                    photos,
                    progress = { current, total ->
                        progress(Texts.string.saving_photos, current, total)
                    },
                    onFailure = { e ->
                        LocalDiagnostics.failure(
                            "SAVE-002",
                            "gallery-save",
                            tr(Texts.string.operation_failed),
                            e,
                        )
                    },
                ) { photo, version ->
                    repository.publishVersion(photo, version).created
                }
            hasFailures = result.failedIds.isNotEmpty()
            finishBatch(result.failedIds)
            listOfNotNull(
                    if (result.saved > 0) tr(Texts.string.batch_gallery_saved, result.saved)
                    else null,
                    if (result.existing > 0)
                        tr(Texts.string.batch_gallery_existing, result.existing)
                    else null,
                    if (result.undeveloped > 0)
                        tr(Texts.string.batch_gallery_undeveloped, result.undeveloped)
                    else null,
                    if (hasFailures) tr(Texts.string.batch_gallery_failed, result.failedIds.size)
                    else null,
                )
                .joinToString("\n")
        }
    }

    // An empty list clears the selection. Null means the UI has consumed the result.
    private fun finishBatch(failedIds: List<String>) {
        main.post { mutable.value = mutable.value.copy(batchFailedIds = failedIds) }
    }

    fun consumeBatchResult() {
        mutable.value = mutable.value.copy(batchFailedIds = null)
    }

    fun delete(photo: PhotoRepository.Photo, version: PhotoRepository.Version?) =
        work(WorkStage.DELETE) {
            if (version == null) repository.deletePhoto(photo)
            else repository.deleteVersion(photo, version)
            ""
        }

    fun deletePhotos(ids: Set<String>) {
        val photos = mutable.value.photos.filter { it.id in ids }
        work(WorkStage.DELETE_BATCH) {
            var failed = 0
            photos.forEach { photo ->
                try {
                    repository.deletePhoto(photo)
                } catch (e: Exception) {
                    failed++
                    LocalDiagnostics.failure(
                        "LIB-002",
                        "delete",
                        tr(Texts.string.operation_failed),
                        e,
                    )
                }
            }
            check(failed == 0) {
                tr(Texts.string.deleted_value_photos, photos.size - failed) +
                    tr(Texts.string.value_could_not_be_deleted_please_retry, failed) +
                    tr(Texts.string.system_gallery_copies_retained)
            }
            ""
        }
    }

    fun edit(
        photo: PhotoRepository.Photo,
        version: PhotoRepository.Version?,
        current: () -> Boolean = { true },
        done: () -> Unit,
    ) {
        work(WorkStage.OPEN_EDITOR) {
            val recipe = repository.recipe(photo, version)
            main.post {
                if (current()) {
                    editor.open(photo, recipe)
                    done()
                }
            }
            ""
        }
    }

    override fun onCleared() {
        camera.close()
        editor.close()
        super.onCleared()
    }
}
