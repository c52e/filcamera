package io.github.c52e.filcamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import io.github.c52e.filcamera.camera.LocalDiagnostics
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val Accent = Color(0xffe1c18c)
internal val Muted = Color(0xffaaa9a5)

class CameraActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle =
                androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle =
                androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(
                colorScheme =
                    darkColorScheme(
                        primary = Accent,
                        background = Color(0xff101113),
                        surface = Color(0xff1b1d20),
                        onPrimary = Color.Black,
                    )
            ) {
                CameraApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun CameraApp(model: CameraViewModel = viewModel()) {
    val ui by model.state.collectAsState()
    val camera by model.camera.state.collectAsState()
    val edit by model.editor.state.collectAsState()
    val context = LocalContext.current
    var page by rememberSaveable(stateSaver = AppPage.saver) { mutableStateOf(AppPage.CAMERA) }
    // Keep the library position while its grid is absent on photo/editor/camera pages.
    val libraryGridState = rememberLazyGridState()
    var selectedId by rememberSaveable { mutableStateOf("") }
    var versionId by rememberSaveable { mutableStateOf("") }
    var previewEpoch by remember { mutableIntStateOf(0) }
    var panel by rememberSaveable(stateSaver = AppPanel.saver) { mutableStateOf(AppPanel.NONE) }
    var deletion by remember { mutableStateOf<DeletionTarget?>(null) }
    var selectedPhotos by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var batchDelete by rememberSaveable { mutableStateOf(false) }
    fun togglePhoto(id: String) {
        selectedPhotos =
            ArrayList(if (id in selectedPhotos) selectedPhotos - id else selectedPhotos + id)
    }
    LaunchedEffect(page, ui.photos, ui.libraryLoaded) {
        if (page != AppPage.LIBRARY) selectedPhotos = arrayListOf()
        else if (ui.libraryLoaded && selectedPhotos.isNotEmpty()) {
            val available = ui.photos.mapTo(hashSetOf()) { it.id }
            selectedPhotos = ArrayList(selectedPhotos.filter { it in available })
        }
    }
    var permission by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val prefs = remember { context.getSharedPreferences("product", 0) }
    var asked by remember { mutableStateOf(prefs.getBoolean("cameraAsked", false)) }
    val permissionRequest =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permission = it
            LocalDiagnostics.event("APP.permission", "camera=$it")
        }
    var exportId by rememberSaveable { mutableStateOf("") }
    var exportName by rememberSaveable { mutableStateOf("") }
    val exportScope = rememberCoroutineScope()
    fun finishOriginalExport(uri: Uri?) {
        val photo = ui.photos.firstOrNull { it.id == exportId }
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
    var editExpanded by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(page) {
        LocalDiagnostics.event("UI.page", page.id)
        if (page != AppPage.EDIT) editExpanded = true
    }
    LaunchedEffect(edit.message) {
        if (edit.message.contains("FILCamera ")) model.message(edit.message)
    }
    val photo = ui.photos.firstOrNull { it.id == selectedId }
    val version = photo?.versions?.firstOrNull { it.id == versionId } ?: photo?.latest
    fun back() {
        if (page == AppPage.EDIT && edit.saving) return
        panel = AppPanel.NONE
        if (page == AppPage.EDIT) {
            model.editor.close()
            page = AppPage.PHOTO
        } else if (page == AppPage.PHOTO) page = AppPage.LIBRARY else page = AppPage.CAMERA
    }
    BackHandler(page != AppPage.CAMERA || panel != AppPanel.NONE) {
        if (batchDelete) batchDelete = false
        else if (selectedPhotos.isNotEmpty()) selectedPhotos = arrayListOf()
        else if (panel != AppPanel.NONE) panel = AppPanel.NONE else back()
    }
    LaunchedEffect(page, photo?.id) {
        if (page == AppPage.EDIT && photo != null && !model.editor.isOpen)
            model.edit(photo, version, { page == AppPage.EDIT && selectedId == photo.id }) {}
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, ui.batchFailedIds) {
        val failedIds = ui.batchFailedIds ?: return@LaunchedEffect
        owner.lifecycle.withResumed {
            if (page == AppPage.LIBRARY && selectedPhotos.isNotEmpty())
                selectedPhotos = ArrayList(failedIds)
            model.consumeBatchResult()
        }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            LocalDiagnostics.event("APP.lifecycle", event.name)
            if (event == Lifecycle.Event.ON_RESUME) {
                permission =
                    context.checkSelfPermission(Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(page, owner) {
        val editing = page == AppPage.EDIT
        val observer = LifecycleEventObserver { _, event ->
            if (editing) {
                if (event == Lifecycle.Event.ON_STOP) model.editor.pause()
                if (event == Lifecycle.Event.ON_START) model.editor.resume()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        if (!permission && !asked) {
            asked = true
            prefs.edit().putBoolean("cameraAsked", true).apply()
            permissionRequest.launch(Manifest.permission.CAMERA)
        }
    }
    fun saveCopy() {
        model.saveCopy { result, error ->
            if (result != null) {
                versionId = result.id
                model.refresh()
                model.editor.close()
                page = AppPage.PHOTO
            }
            model.message(error.orEmpty())
        }
    }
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
    @Composable
    fun notice() {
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
                                TextButton(onClick = { panel = AppPanel.DIAGNOSTICS }) {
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
    val landscape =
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    DisposableEffect(landscape, context) {
        val window = (context as android.app.Activity).window
        val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (landscape) bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        else bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxSize()) {
                if (page == AppPage.CAMERA) {
                    CameraScreen(
                        model,
                        camera,
                        ui.recipe,
                        ui.photos.firstOrNull()?.displayFile,
                        permission,
                        previewEpoch,
                        landscape,
                        panel,
                        openPanel = { panel = it },
                        openLibrary = { page = AppPage.LIBRARY },
                        capture = {
                            model.capture(
                                model.captureOrientation.displayDegreesForCapture(rotation(context))
                            )
                        },
                        requestPermission = {
                            permissionRequest.launch(Manifest.permission.CAMERA)
                        },
                        retry = { previewEpoch++ },
                        notice = { notice() },
                    )
                } else {
                    if (page != AppPage.EDIT)
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CameraIconButton(
                                if (selectedPhotos.isNotEmpty()) CameraIcons.Close
                                else CameraIcons.Back,
                                if (selectedPhotos.isNotEmpty()) tr(Texts.string.cancel)
                                else tr(Texts.string.back),
                                !ui.working,
                            ) {
                                if (selectedPhotos.isNotEmpty()) selectedPhotos = arrayListOf()
                                else back()
                            }
                            Text(
                                if (selectedPhotos.isNotEmpty())
                                    tr(Texts.string.value_selected, selectedPhotos.size)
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
                                if (selectedPhotos.isNotEmpty()) {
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
                                                ui.libraryLoaded &&
                                                    !ui.working &&
                                                    pendingExportIds.isEmpty(),
                                                onClick = action,
                                            )
                                        }
                                    }
                                    selectionAction(
                                        CameraIcons.SelectAll,
                                        Texts.string.select_all,
                                    ) {
                                        selectedPhotos = ArrayList(ui.photos.map { it.id })
                                    }
                                    selectionAction(
                                        CameraIcons.SaveToGallery,
                                        Texts.string.save_latest_to_gallery,
                                    ) {
                                        model.publishPhotos(selectedPhotos.toSet())
                                    }
                                    selectionAction(
                                        CameraIcons.ExportOriginals,
                                        Texts.string.export_originals,
                                    ) {
                                        pendingExportIds = selectedPhotos.toList()
                                        exportDirectory.launch(null)
                                    }
                                    selectionAction(CameraIcons.Delete, Texts.string.delete) {
                                        batchDelete = true
                                    }
                                } else
                                    TextButton(
                                        onClick = { importPhotos.launch(arrayOf("image/*")) },
                                        enabled = !ui.working,
                                    ) {
                                        Text(tr(Texts.string.import_photos))
                                    }
                            }
                        }
                    when (page) {
                        AppPage.CAMERA -> Unit
                        AppPage.LIBRARY -> {
                            if (ui.photos.isEmpty())
                                Box(
                                    Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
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
                                                    contentDescription =
                                                        tr(Texts.string.open_photo_value, entry.id)
                                                }
                                                .combinedClickable(
                                                    enabled = !ui.working,
                                                    onLongClick = { togglePhoto(entry.id) },
                                                    onLongClickLabel =
                                                        tr(Texts.string.select_photo),
                                                    onClick = {
                                                        if (selectedPhotos.isNotEmpty())
                                                            togglePhoto(entry.id)
                                                        else {
                                                            selectedId = entry.id
                                                            versionId = entry.latest?.id.orEmpty()
                                                            page = AppPage.PHOTO
                                                        }
                                                    },
                                                )
                                        ) {
                                            Box(
                                                Modifier.fillMaxWidth()
                                                    .aspectRatio(1f)
                                                    .background(Color(0xff25272a))
                                                    .then(
                                                        if (entry.id in selectedPhotos)
                                                            Modifier.border(2.dp, Accent)
                                                        else Modifier
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                entry.displayFile?.let {
                                                    GalleryImage(it, model.repository)
                                                }
                                                    ?: Text(
                                                        tr(Texts.string.dng_nready_to_develop),
                                                        color = Accent,
                                                    )
                                                if (selectedPhotos.isNotEmpty())
                                                    Checkbox(
                                                        entry.id in selectedPhotos,
                                                        { if (!ui.working) togglePhoto(entry.id) },
                                                        enabled = !ui.working,
                                                        modifier =
                                                            Modifier.align(Alignment.TopEnd)
                                                                .background(
                                                                    Color.Black.copy(alpha = .6f),
                                                                    CircleShape,
                                                                ),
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
                        AppPage.PHOTO -> {
                            if (photo == null)
                                Box(
                                    Modifier.weight(1f).fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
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
                                        ui.photos.getOrNull(photoIndex + direction)?.let { target ->
                                            selectedId = target.id
                                            versionId = target.latest?.id.orEmpty()
                                        }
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
                                                TextButton(onClick = { versionId = v.id }) {
                                                    Text(
                                                        if (v == version)
                                                            tr(Texts.string.version_value, i + 1)
                                                        else tr(Texts.string.version_value_2, i + 1)
                                                    )
                                                }
                                            }
                                        }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                    ) {
                                        Button(
                                            onClick = {
                                                model.edit(
                                                    photo,
                                                    version,
                                                    {
                                                        page == AppPage.PHOTO &&
                                                            selectedId == photo.id
                                                    },
                                                ) {
                                                    page = AppPage.EDIT
                                                }
                                            },
                                            enabled = !ui.working,
                                        ) {
                                            Text(tr(Texts.string.edit_and_develop))
                                        }
                                        TextButton(onClick = { panel = AppPanel.PHOTO_ACTIONS }) {
                                            Text(tr(Texts.string.more))
                                        }
                                    }
                                }
                            }
                        }
                        AppPage.EDIT ->
                            EditorScreen(
                                edit,
                                version?.file ?: photo?.displayFile,
                                landscape,
                                editExpanded,
                                { editExpanded = !editExpanded },
                                model.editor::change,
                                ::back,
                                ::saveCopy,
                                !ui.working && !edit.saving,
                                notice = { notice() },
                            )
                    }
                }
            }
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
            // An overlay never participates in measuring the photo, grid or controls.
            if (page != AppPage.CAMERA && page != AppPage.EDIT)
                Box(Modifier.align(Alignment.TopCenter).padding(top = 56.dp)) { notice() }
        }
    }
    if (batchDelete && selectedPhotos.isNotEmpty())
        AlertDialog(
            onDismissRequest = { batchDelete = false },
            title = { Text(tr(Texts.string.delete_value_photos, selectedPhotos.size)) },
            text = {
                Text(
                    tr(
                        Texts.string
                            .the_selected_originals_and_all_developed_versions_in_the_app_will
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !ui.working,
                    onClick = {
                        model.deletePhotos(selectedPhotos.toSet())
                        selectedPhotos = arrayListOf()
                        batchDelete = false
                    },
                ) {
                    Text(tr(Texts.string.confirm_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { batchDelete = false }) { Text(tr(Texts.string.cancel)) }
            },
        )
    if (panel != AppPanel.NONE && !(page == AppPage.CAMERA && panel.isCameraAdjustment))
        CameraParameterPanel(
            landscape && page == AppPage.CAMERA,
            onDismiss = { panel = AppPanel.NONE },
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
                    AppPanel.SETTINGS -> {
                        val autoSaveToGallery by
                            model.preferences.autoSaveToGallery.collectAsState()
                        Text("FILCamera", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(
                            tr(Texts.string.value_raw_film_camera, BuildConfig.VERSION_NAME),
                            color = Muted,
                        )
                        Spacer(Modifier.height(20.dp))
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = autoSaveToGallery,
                                    role = Role.Switch,
                                    onValueChange = model.preferences::setAutoSaveToGallery,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tr(Texts.string.auto_save_to_gallery),
                                Modifier.weight(1f).padding(end = 12.dp),
                            )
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
                        GuideSettings(model.preferences)
                        TextButton(
                            onClick = {
                                page = AppPage.LIBRARY
                                panel = AppPanel.NONE
                            }
                        ) {
                            Text(tr(Texts.string.open_photo_library))
                        }
                        TextButton(onClick = { panel = AppPanel.LICENSE }) {
                            Text(tr(Texts.string.open_source_licenses_and_attribution))
                        }
                        TextButton(onClick = { panel = AppPanel.DIAGNOSTICS }) {
                            Text(tr(Texts.string.diagnostic_details))
                        }
                        TextButton(onClick = { panel = AppPanel.DEVELOPER }) {
                            Text(tr(Texts.string.developer_options))
                        }
                    }
                    AppPanel.DIAGNOSTICS -> DiagnosticsPanel()
                    AppPanel.LICENSE -> {
                        Text(tr(Texts.string.open_source_licenses), fontSize = 24.sp)
                        val notice by
                            produceState("") {
                                value =
                                    withContext(Dispatchers.IO) {
                                        context.assets
                                            .open("third-party-notices.txt")
                                            .bufferedReader()
                                            .use { it.readText() }
                                    }
                            }
                        Text(notice, fontSize = 12.sp)
                    }
                    AppPanel.DEVELOPER -> {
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
                        Text(
                            tr(
                                Texts.string
                                    .off_by_default_adds_shutter_delay_and_two_comparison_jpgs
                            ),
                            color = Muted,
                        )
                        TextButton(onClick = { model.camera.regenerate() }) {
                            Text(tr(Texts.string.rebuild_preview_lut))
                        }
                        Text(camera.diagnostics, fontSize = 12.sp, color = Muted)
                    }
                    AppPanel.PHOTO_ACTIONS ->
                        if (photo != null) {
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
                                                        android.content.ClipData.newRawUri(
                                                            tr(Texts.string.photo),
                                                            uri,
                                                        )
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                },
                                                tr(Texts.string.share_photo),
                                            )
                                        )
                                        panel = AppPanel.NONE
                                    }
                                ) {
                                    Text(tr(Texts.string.share_jpg))
                                }
                                TextButton(
                                    onClick = {
                                        model.publish(photo, version)
                                        panel = AppPanel.NONE
                                    }
                                ) {
                                    Text(tr(Texts.string.save_to_system_gallery))
                                }
                                TextButton(
                                    onClick = {
                                        deletion = DeletionTarget.VERSION
                                        panel = AppPanel.NONE
                                    }
                                ) {
                                    Text(tr(Texts.string.delete_this_developed_version))
                                }
                            }
                            TextButton(
                                enabled = exportId.isEmpty(),
                                onClick = {
                                    panel = AppPanel.NONE
                                    exportScope.launch {
                                        try {
                                            val name =
                                                withContext(FilmWorker.dispatcher) {
                                                    model.repository.originalExportName(photo)
                                                }
                                            if (
                                                page != AppPage.PHOTO ||
                                                    selectedId != photo.id ||
                                                    exportId.isNotEmpty()
                                            )
                                                return@launch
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
                                },
                            ) {
                                Text(tr(Texts.string.export_original))
                            }
                            TextButton(
                                onClick = {
                                    deletion = DeletionTarget.PHOTO
                                    panel = AppPanel.NONE
                                }
                            ) {
                                Text(
                                    tr(Texts.string.delete_original_and_all_versions),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                }
            }
        }
    if (deletion != null && photo != null)
        AlertDialog(
            onDismissRequest = { deletion = null },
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
            confirmButton = {
                TextButton(
                    onClick = {
                        model.delete(
                            photo,
                            if (deletion == DeletionTarget.VERSION) version else null,
                        )
                        if (deletion == DeletionTarget.PHOTO) page = AppPage.LIBRARY
                        deletion = null
                    }
                ) {
                    Text(tr(Texts.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deletion = null }) { Text(tr(Texts.string.cancel)) }
            },
        )
}

private fun Modifier.clipRounded() =
    this.then(Modifier.background(Color(0xff25272a), RoundedCornerShape(10.dp)))

@Suppress("DEPRECATION")
private fun rotation(context: android.content.Context) =
    when ((context as android.app.Activity).windowManager.defaultDisplay.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

@Composable
internal fun CameraPreview(model: CameraViewModel) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var view by remember { mutableStateOf<io.github.c52e.filcamera.preview.FilmPreviewView?>(null) }
    var resumeGeneration by remember { mutableIntStateOf(0) }
    var showing by remember {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(owner, model) {
        val orientation =
            object : android.view.OrientationEventListener(context.applicationContext) {
                override fun onOrientationChanged(degrees: Int) {
                    model.captureOrientation.update(degrees)
                }
            }
        fun start() {
            if (orientation.canDetectOrientation()) orientation.enable()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> start()
                Lifecycle.Event.ON_PAUSE -> orientation.disable()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) start()
        onDispose {
            orientation.disable()
            owner.lifecycle.removeObserver(observer)
        }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> showing = true
                Lifecycle.Event.ON_PAUSE -> {
                    resumeGeneration++
                    showing = false
                    view?.let { model.camera.stop(it) }
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view?.let { model.camera.stop(it) }
        }
    }
    DisposableEffect(context) {
        val displays = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val listener =
            object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) = Unit

                override fun onDisplayRemoved(id: Int) = Unit

                override fun onDisplayChanged(id: Int) {
                    view?.let {
                        if (it.displayRotationDegrees != rotation(context))
                            model.camera.clearTapFocus()
                        it.displayRotationDegrees = rotation(context)
                    }
                }
            }
        displays.registerDisplayListener(
            listener,
            android.os.Handler(android.os.Looper.getMainLooper()),
        )
        onDispose { displays.unregisterDisplayListener(listener) }
    }
    val focus by model.camera.focus.collectAsState()
    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { model.camera.clearTapFocus() }
            .semantics {
                contentDescription = tr(Texts.string.viewfinder_tap_to_focus_and_meter)
                onClick(tr(Texts.string.focus_and_meter_at_center)) {
                    view?.let { model.camera.tapFocus(it.width * .5f, it.height * .5f) }
                    true
                }
            }
            .pointerInput(model) { detectTapGestures { model.camera.tapFocus(it.x, it.y) } }
    ) {
        if (showing)
            key(resumeGeneration) {
                var aspect by remember { mutableFloatStateOf(0f) }
                AndroidView(
                    factory = {
                        model.camera.createPreview(it, rotation(context)).also { created ->
                            view = created
                            created.onImageAspectChanged = { aspect = it }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    update = { it.displayRotationDegrees = rotation(context) },
                )
                ViewfinderGuides(model.preferences, aspect)
            }
        focus?.let { marker ->
            val color =
                when (marker.status.phase) {
                    io.github.c52e.filcamera.camera.FocusPhase.FOCUSED -> Color(0xff9ddeac)
                    io.github.c52e.filcamera.camera.FocusPhase.FAILED,
                    io.github.c52e.filcamera.camera.FocusPhase.TIMEOUT -> Color(0xffffb28a)
                    else -> Accent
                }
            Canvas(
                Modifier.fillMaxSize().semantics { contentDescription = marker.status.phase.label }
            ) {
                val radius = 26.dp.toPx()
                val center = Offset(marker.x * size.width, marker.y * size.height)
                drawRect(
                    color,
                    center - Offset(radius, radius),
                    Size(radius * 2, radius * 2),
                    style = Stroke(1.5.dp.toPx()),
                )
                drawCircle(color, 2.dp.toPx(), center)
            }
            Text(
                marker.status.phase.label,
                Modifier.align(Alignment.TopCenter)
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = .5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                color = color,
                fontSize = 12.sp,
            )
        }
    }
}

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
private fun GalleryImage(source: File, repository: PhotoRepository) {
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
