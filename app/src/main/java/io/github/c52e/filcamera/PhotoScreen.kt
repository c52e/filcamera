package io.github.c52e.filcamera

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr

@Composable
internal fun ColumnScope.PhotoScreen(
    ui: CameraViewModel.Ui,
    photo: PhotoRepository.Photo?,
    version: PhotoRepository.Version?,
    selectPhoto: (PhotoRepository.Photo) -> Unit,
    selectVersion: (String) -> Unit,
    editPhoto: (PhotoRepository.Photo) -> Unit,
    showActions: () -> Unit,
) {
    if (photo == null)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(tr(Texts.string.photo_removed))
        }
    else {
        val photoIndex = ui.photos.indexOfFirst { it.id == photo.id }
        key(photo.id) {
            ZoomPhoto(
                version?.file ?: photo.displayFile,
                Modifier.weight(1f).fillMaxWidth(),
                photoIndex > 0,
                photoIndex < ui.photos.lastIndex,
            ) { direction ->
                ui.photos.getOrNull(photoIndex + direction)?.let { target -> selectPhoto(target) }
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = 200.dp)
                .verticalScroll(rememberScrollState())
                .padding(8.dp)
        ) {
            if (photo.versions.size > 1)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    photo.versions.forEachIndexed { i, v ->
                        TextButton(onClick = { selectVersion(v.id) }) {
                            Text(
                                if (v == version) tr(Texts.string.version_value, i + 1)
                                else tr(Texts.string.version_value_2, i + 1)
                            )
                        }
                    }
                }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Button(onClick = { editPhoto(photo) }, enabled = !ui.working) {
                    Text(tr(Texts.string.edit_and_develop))
                }
                TextButton(onClick = showActions) { Text(tr(Texts.string.more)) }
            }
        }
    }
}
