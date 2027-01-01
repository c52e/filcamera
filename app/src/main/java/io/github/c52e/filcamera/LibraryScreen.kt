package io.github.c52e.filcamera

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun LibraryTopBar(
    page: AppPage,
    ui: CameraViewModel.Ui,
    selectionCount: Int,
    transfers: PhotoTransfers,
    onBack: () -> Unit,
    selectAll: () -> Unit,
    publish: () -> Unit,
    export: () -> Unit,
    delete: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CameraIconButton(
            if (selectionCount > 0) CameraIcons.Close else CameraIcons.Back,
            if (selectionCount > 0) tr(Texts.string.cancel) else tr(Texts.string.back),
            !ui.working,
            onClick = onBack,
        )
        Text(
            if (selectionCount > 0) tr(Texts.string.value_selected, selectionCount)
            else
                when (page) {
                    AppPage.LIBRARY -> tr(Texts.string.library)
                    AppPage.EDIT -> tr(Texts.string.darkroom)
                    AppPage.CAMERA,
                    AppPage.PHOTO -> tr(Texts.string.photo)
                },
            fontSize = 20.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        if (page == AppPage.LIBRARY) {
            if (selectionCount > 0) {
                @Composable
                fun selectionAction(
                    icon: androidx.compose.ui.graphics.vector.ImageVector,
                    label: Int,
                    action: () -> Unit,
                ) {
                    Box(Modifier.width(48.dp)) {
                        CameraIconButton(
                            icon,
                            tr(label),
                            ui.libraryLoaded && !ui.working && !transfers.batchPending,
                            onClick = action,
                        )
                    }
                }
                selectionAction(CameraIcons.SelectAll, Texts.string.select_all, selectAll)
                selectionAction(
                    CameraIcons.SaveToGallery,
                    Texts.string.save_latest_to_gallery,
                    publish,
                )
                selectionAction(CameraIcons.ExportOriginals, Texts.string.export_originals, export)
                selectionAction(CameraIcons.Delete, Texts.string.delete, delete)
            } else
                TextButton(onClick = transfers.importPhotos, enabled = !ui.working) {
                    Text(tr(Texts.string.import_photos))
                }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.LibraryScreen(
    ui: CameraViewModel.Ui,
    repository: PhotoRepository,
    libraryGridState: LazyGridState,
    selectedPhotos: List<String>,
    togglePhoto: (String) -> Unit,
    openPhoto: (PhotoRepository.Photo) -> Unit,
) {
    if (ui.photos.isEmpty())
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(tr(Texts.string.library_empty), color = Muted)
        }
    else
        LazyVerticalGrid(
            GridCells.Adaptive(110.dp),
            Modifier.weight(1f),
            state = libraryGridState,
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(ui.photos, key = { it.id }) { entry ->
                Column(
                    Modifier.clipRounded()
                        .semantics {
                            contentDescription = tr(Texts.string.open_photo_value, entry.id)
                        }
                        .combinedClickable(
                            enabled = !ui.working,
                            onLongClick = { togglePhoto(entry.id) },
                            onLongClickLabel = tr(Texts.string.select_photo),
                            onClick = { openPhoto(entry) },
                        )
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .aspectRatio(1f)
                            .background(Color(0xff25272a))
                            .then(
                                if (entry.id in selectedPhotos) Modifier.border(2.dp, Accent)
                                else Modifier
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        entry.displayFile?.let { GalleryImage(it, repository) }
                            ?: Text(tr(Texts.string.dng_nready_to_develop), color = Accent)
                        if (selectedPhotos.isNotEmpty())
                            Checkbox(
                                entry.id in selectedPhotos,
                                { if (!ui.working) togglePhoto(entry.id) },
                                enabled = !ui.working,
                                modifier =
                                    Modifier.align(Alignment.TopEnd)
                                        .background(Color.Black.copy(alpha = .6f), CircleShape),
                            )
                    }
                    Text(
                        SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
                            .format(Date(entry.date)),
                        fontSize = 11.sp,
                        color = Muted,
                        modifier = Modifier.padding(6.dp),
                    )
                }
            }
        }
}

private fun Modifier.clipRounded() =
    this.then(Modifier.background(Color(0xff25272a), RoundedCornerShape(10.dp)))
