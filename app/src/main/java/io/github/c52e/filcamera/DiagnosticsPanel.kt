package io.github.c52e.filcamera

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import io.github.c52e.filcamera.camera.LocalDiagnostics
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DiagnosticsPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reports by
        produceState(listOf(LocalDiagnostics.summary())) {
            value = withContext(Dispatchers.IO) { LocalDiagnostics.recentReports() }
        }
    var selected by remember { mutableIntStateOf(0) }
    val report = reports.getOrElse(selected) { reports.first() }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }

    fun exportDiagnostics(deliver: suspend (File) -> Unit) {
        busy = true
        feedback = ""
        scope.launch {
            try {
                val file =
                    withContext(Dispatchers.IO) {
                        LocalDiagnostics.export(context.applicationContext)
                    }
                deliver(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                feedback = tr(Texts.string.diagnostic_export_failed)
            } finally {
                busy = false
            }
        }
    }

    val saveReport =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain")
        ) { uri ->
            if (uri != null) {
                exportDiagnostics { file ->
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { output ->
                            file.inputStream().use { input -> input.copyTo(output) }
                        }
                    }
                }
            }
        }

    Text(tr(Texts.string.diagnostic_details), fontSize = 24.sp)
    Text(tr(Texts.string.diagnostic_privacy), color = Muted, fontSize = 13.sp)
    Spacer(Modifier.height(8.dp))
    TextButton(
        onClick = {
            context
                .getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(
                    ClipData.newPlainText(
                        "FILCamera diagnostics",
                        report.substringBefore("\nException:\n").take(6000),
                    )
                )
            feedback = tr(Texts.string.diagnostic_copied)
        }
    ) {
        Text(tr(Texts.string.diagnostic_copy))
    }
    TextButton(
        enabled = !busy,
        onClick = {
            exportDiagnostics { file ->
                val uri =
                    FileProvider.getUriForFile(context, context.packageName + ".photos", file)
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri("FILCamera diagnostics", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        tr(Texts.string.diagnostic_export),
                    )
                )
            }
        },
    ) {
        Text(tr(Texts.string.diagnostic_export))
    }
    TextButton(
        enabled = !busy,
        onClick = {
            feedback = ""
            try {
                saveReport.launch("FILCamera-diagnostics.txt")
            } catch (e: ActivityNotFoundException) {
                feedback = tr(Texts.string.diagnostic_export_failed)
            }
        },
    ) {
        Text(tr(Texts.string.diagnostic_save))
    }
    if (busy) {
        Text(tr(Texts.string.diagnostic_exporting), color = Accent)
    } else if (feedback.isNotBlank()) {
        Text(feedback, color = Accent)
    }
    Text(tr(Texts.string.diagnostic_recent), fontSize = 14.sp)
    if (reports.size > 1)
        reports.forEachIndexed { index, text ->
            TextButton(onClick = { selected = index }) {
                Text(
                    (if (selected == index) "• " else "") + text.lineSequence().first(),
                    fontSize = 11.sp,
                )
            }
        }
    SelectionContainer {
        Text(
            report,
            Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
            fontSize = 11.sp,
        )
    }
}
