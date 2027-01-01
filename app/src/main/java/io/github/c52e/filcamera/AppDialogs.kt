package io.github.c52e.filcamera

import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr

@Composable
internal fun BatchDeleteDialog(
    count: Int,
    working: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(Texts.string.delete_value_photos, count)) },
        text = {
            Text(tr(Texts.string.the_selected_originals_and_all_developed_versions_in_the_app_will))
        },
        confirmButton = {
            TextButton(enabled = !working, onClick = onConfirm) {
                Text(tr(Texts.string.confirm_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr(Texts.string.cancel)) } },
    )
}

@Composable
internal fun DeletePhotoDialog(
    deletion: DeletionTarget,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (deletion == DeletionTarget.PHOTO) tr(Texts.string.delete_this_photo)
                else tr(Texts.string.delete_this_version)
            )
        },
        text = {
            Text(
                if (deletion == DeletionTarget.PHOTO) tr(Texts.string.delete_photo_confirmation)
                else tr(Texts.string.delete_version_confirmation)
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(tr(Texts.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr(Texts.string.cancel)) } },
    )
}
