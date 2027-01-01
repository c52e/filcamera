package io.github.c52e.filcamera

import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AppPanels(
    model: CameraViewModel,
    camera: CameraCoordinator.State,
    panel: AppPanel,
    page: AppPage,
    landscape: Boolean,
    photo: PhotoRepository.Photo?,
    version: PhotoRepository.Version?,
    transfers: PhotoTransfers,
    openPanel: (AppPanel) -> Unit,
    openLibrary: () -> Unit,
    requestDeletion: (DeletionTarget) -> Unit,
) {
    if (panel != AppPanel.NONE && !(page == AppPage.CAMERA && panel.isCameraAdjustment))
        CameraParameterPanel(
            landscape && page == AppPage.CAMERA,
            onDismiss = { openPanel(AppPanel.NONE) },
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .then(
                        if (landscape && page == AppPage.CAMERA) Modifier.fillMaxHeight()
                        else
                            Modifier.heightIn(
                                max = (LocalConfiguration.current.screenHeightDp * .8f).dp
                            )
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                when (panel) {
                    AppPanel.NONE,
                    AppPanel.RECIPE,
                    AppPanel.STOCK,
                    AppPanel.EV,
                    AppPanel.WB -> Unit

                    AppPanel.SETTINGS -> SettingsPanel(model.preferences, openLibrary, openPanel)
                    AppPanel.DIAGNOSTICS -> DiagnosticsPanel()
                    AppPanel.LICENSE -> LicensePanel()
                    AppPanel.DEVELOPER -> DeveloperPanel(model, camera)
                    AppPanel.PHOTO_ACTIONS ->
                        if (photo != null)
                            PhotoActions(
                                model,
                                photo,
                                version,
                                transfers,
                                requestDeletion,
                                dismiss = { openPanel(AppPanel.NONE) },
                            )
                }
            }
        }
}

@Composable
private fun SettingsPanel(
    preferences: AppPreferences,
    openLibrary: () -> Unit,
    openPanel: (AppPanel) -> Unit,
) {
    val autoSaveToGallery by preferences.autoSaveToGallery.collectAsState()
    Text("FILCamera", fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Text(tr(Texts.string.value_raw_film_camera, BuildConfig.VERSION_NAME), color = Muted)
    Spacer(Modifier.height(20.dp))
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = autoSaveToGallery,
                role = Role.Switch,
                onValueChange = preferences::setAutoSaveToGallery,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr(Texts.string.auto_save_to_gallery), Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = autoSaveToGallery, onCheckedChange = null)
    }
    Text(
        tr(
            if (autoSaveToGallery) Texts.string.original_storage_notice
            else Texts.string.app_only_storage_notice
        ),
        color = Muted,
    )
    Spacer(Modifier.height(16.dp))
    GuideSettings(preferences)
    TextButton(
        onClick = {
            openLibrary()
            openPanel(AppPanel.NONE)
        }
    ) {
        Text(tr(Texts.string.open_photo_library))
    }
    TextButton(onClick = { openPanel(AppPanel.LICENSE) }) {
        Text(tr(Texts.string.open_source_licenses_and_attribution))
    }
    TextButton(onClick = { openPanel(AppPanel.DIAGNOSTICS) }) {
        Text(tr(Texts.string.diagnostic_details))
    }
    TextButton(onClick = { openPanel(AppPanel.DEVELOPER) }) {
        Text(tr(Texts.string.developer_options))
    }
}

@Composable
private fun LicensePanel() {
    val context = LocalContext.current
    Text(tr(Texts.string.open_source_licenses), fontSize = 24.sp)
    val notice by
        produceState("") {
            value =
                withContext(Dispatchers.IO) {
                    context.assets.open("third-party-notices.txt").bufferedReader().use {
                        it.readText()
                    }
                }
        }
    Text(notice, fontSize = 12.sp)
}

@Composable
private fun DeveloperPanel(model: CameraViewModel, camera: CameraCoordinator.State) {
    Text(tr(Texts.string.diagnostics), fontSize = 24.sp)
    var comparison by remember { mutableStateOf(model.camera.comparison) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr(Texts.string.save_preview_comparisons), Modifier.weight(1f))
        Switch(
            comparison,
            {
                comparison = it
                model.camera.comparison = it
            },
        )
    }
    Text(tr(Texts.string.off_by_default_adds_shutter_delay_and_two_comparison_jpgs), color = Muted)
    TextButton(onClick = { model.camera.regenerate() }) {
        Text(tr(Texts.string.rebuild_preview_lut))
    }
    Text(camera.diagnostics, fontSize = 12.sp, color = Muted)
}

@Composable
private fun PhotoActions(
    model: CameraViewModel,
    photo: PhotoRepository.Photo,
    version: PhotoRepository.Version?,
    transfers: PhotoTransfers,
    requestDeletion: (DeletionTarget) -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    Text(tr(Texts.string.photo_actions), fontSize = 22.sp)
    if (version != null) {
        TextButton(
            onClick = {
                val uri =
                    FileProvider.getUriForFile(
                        context,
                        context.packageName + ".photos",
                        version.file,
                    )
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "image/jpeg"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData =
                                android.content.ClipData.newRawUri(tr(Texts.string.photo), uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        tr(Texts.string.share_photo),
                    )
                )
                dismiss()
            }
        ) {
            Text(tr(Texts.string.share_jpg))
        }
        TextButton(
            onClick = {
                model.publish(photo, version)
                dismiss()
            }
        ) {
            Text(tr(Texts.string.save_to_system_gallery))
        }
        TextButton(
            onClick = {
                requestDeletion(DeletionTarget.VERSION)
                dismiss()
            }
        ) {
            Text(tr(Texts.string.delete_this_developed_version))
        }
    }
    TextButton(
        enabled = !transfers.originalPending,
        onClick = {
            dismiss()

            transfers.exportOriginal(photo)
        },
    ) {
        Text(tr(Texts.string.export_original))
    }
    TextButton(
        onClick = {
            requestDeletion(DeletionTarget.PHOTO)
            dismiss()
        }
    ) {
        Text(
            tr(Texts.string.delete_original_and_all_versions),
            color = MaterialTheme.colorScheme.error,
        )
    }
}
