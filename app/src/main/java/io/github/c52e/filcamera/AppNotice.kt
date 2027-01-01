package io.github.c52e.filcamera

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import kotlinx.coroutines.delay

@Composable
internal fun MessageTimeout(ui: CameraViewModel.Ui, model: CameraViewModel) {
    val owner = LocalLifecycleOwner.current
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(ui.messageId, ui.message, ui.messagePersistent, owner, accessibility) {
        if (ui.message.isNotBlank() && !ui.messagePersistent)
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val timeout =
                    accessibility?.calculateRecommendedTimeoutMillis(
                        3000L,
                        containsIcons = false,
                        containsText = true,
                        containsControls = false,
                    ) ?: 3000L
                delay(timeout)
                model.dismissMessage(ui.messageId)
            }
    }
}

@Composable
internal fun AppNotice(
    ui: CameraViewModel.Ui,
    camera: CameraCoordinator.State,
    model: CameraViewModel,
    diagnostics: () -> Unit,
) {
    val error = camera.captureErrors.firstOrNull()?.takeIf { ui.message.isBlank() }
    val text = error ?: ui.message
    if (text.isNotBlank())
        Surface(
            modifier =
                Modifier.padding(horizontal = 12.dp).widthIn(max = 420.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            shape = RoundedCornerShape(12.dp),
            color = Color(0xff343027),
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    text,
                    Modifier.fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(remember(ui.messageId, error) { ScrollState(0) })
                        .padding(vertical = 12.dp),
                    fontSize = 13.sp,
                )
                if (error != null || ui.messagePersistent)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (text.contains("FILCamera "))
                            TextButton(onClick = diagnostics) {
                                Text(tr(Texts.string.diagnostic_details))
                            }
                        TextButton(
                            onClick = {
                                if (error != null) model.camera.dismissCaptureError()
                                else model.dismissMessage(ui.messageId)
                            }
                        ) {
                            Text(tr(Texts.string.close))
                        }
                    }
            }
        }
}

@Composable
internal fun BoxScope.WorkProgress(ui: CameraViewModel.Ui) {
    if (ui.working)
        Column(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (ui.progressText.isNotEmpty())
                Text(
                    ui.progressText,
                    Modifier.background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    fontSize = 13.sp,
                )
        }
}
