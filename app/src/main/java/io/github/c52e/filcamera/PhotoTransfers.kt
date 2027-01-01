package io.github.c52e.filcamera

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.c52e.filcamera.camera.LocalDiagnostics
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PhotoTransfers(
    val importPhotos: () -> Unit,
    val exportOriginals: (List<String>) -> Unit,
    val exportOriginal: (PhotoRepository.Photo) -> Unit,
    val batchPending: Boolean,
    val originalPending: Boolean,
)

// Keep the launchers and pending destinations alive when a panel or page closes.
@Composable
internal fun rememberPhotoTransfers(
    model: CameraViewModel,
    currentPhotos: () -> List<PhotoRepository.Photo>,
    isCurrentPhoto: (String) -> Boolean,
): PhotoTransfers {
    var exportId by rememberSaveable { mutableStateOf("") }
    var exportName by rememberSaveable { mutableStateOf("") }
    val exportScope = rememberCoroutineScope()

    fun finishOriginalExport(uri: Uri?) {
        val photo = currentPhotos().firstOrNull { it.id == exportId }
        val name = exportName
        exportId = ""
        exportName = ""
        if (photo != null && uri != null) model.export(photo, uri, name)
    }

    val importPhotos = rememberLauncherForActivityResult(PhotoImportContract()) { model.import(it) }
    var pendingExportIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val exportDirectory =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            val ids = pendingExportIds
            pendingExportIds = emptyList()
            if (tree != null) model.exportOriginals(ids.toSet(), tree)
        }
    val exportDng =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/x-adobe-dng"),
            ::finishOriginalExport,
        )
    val exportJpeg =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/jpeg"),
            ::finishOriginalExport,
        )
    val exportHeic =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/heic"),
            ::finishOriginalExport,
        )

    fun exportOriginal(photo: PhotoRepository.Photo) {
        exportScope.launch {
            try {
                val name =
                    withContext(FilmWorker.dispatcher) {
                        model.repository.originalExportName(photo)
                    }
                if (!isCurrentPhoto(photo.id) || exportId.isNotEmpty()) return@launch
                exportId = photo.id
                exportName = name
                when (photo.kind) {
                    "heic" -> exportHeic.launch(name)
                    "jpeg" -> exportJpeg.launch(name)
                    else -> exportDng.launch(name)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                exportId = ""
                exportName = ""
                model.message(
                    LocalDiagnostics.failure(
                        "IO-002",
                        "export-original",
                        e.message ?: tr(Texts.string.operation_failed),
                        e,
                    )
                )
            }
        }
    }
    return PhotoTransfers(
        importPhotos = { importPhotos.launch(arrayOf("image/*")) },
        exportOriginals = { ids ->
            pendingExportIds = ids.toList()
            exportDirectory.launch(null)
        },
        exportOriginal = ::exportOriginal,
        batchPending = pendingExportIds.isNotEmpty(),
        originalPending = exportId.isNotEmpty(),
    )
}
