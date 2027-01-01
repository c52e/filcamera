package io.github.c52e.filcamera

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PhotoImage(
    file: File?,
    modifier: Modifier = Modifier,
    maxEdge: Int = 2048,
    loading: Boolean = false,
) {
    key(file?.path, file?.lastModified(), maxEdge) {
        val loaded by
            produceState<Result<android.graphics.Bitmap>?>(null) {
                if (file != null)
                    value =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                BitmapEditInput.decode(
                                    file,
                                    maxEdge = maxEdge,
                                    supportedOnly = false,
                                )
                            }
                        }
            }
        val bitmap = loaded?.getOrNull()
        if (bitmap != null) Image(bitmap.asImageBitmap(), tr(Texts.string.photo), modifier)
        else
            PhotoPlaceholder(
                modifier,
                loading = (file != null && loaded == null) || (file == null && loading),
                failed = loaded?.isFailure == true,
            )
    }
}

@Composable
private fun PhotoPlaceholder(
    modifier: Modifier,
    loading: Boolean = false,
    failed: Boolean = false,
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (loading)
            CircularProgressIndicator(
                Modifier.size(24.dp).semantics {
                    contentDescription = tr(Texts.string.loading_photo)
                },
                color = Muted,
                strokeWidth = 2.dp,
            )
        else
            Text(
                tr(if (failed) Texts.string.photo_load_failed else Texts.string.photo_no_preview),
                color = Muted,
            )
    }
}

@Composable
internal fun GalleryImage(source: File, repository: PhotoRepository) {
    key(source.path, source.lastModified()) {
        val thumbnail by
            produceState<Result<File>?>(null) {
                value = withContext(Dispatchers.IO) { runCatching { repository.thumbnail(source) } }
            }
        val file = thumbnail?.getOrNull()
        if (file != null) PhotoImage(file, Modifier.fillMaxSize(), 512)
        else
            PhotoPlaceholder(
                Modifier.fillMaxSize(),
                loading = thumbnail == null,
                failed = thumbnail?.isFailure == true,
            )
    }
}
