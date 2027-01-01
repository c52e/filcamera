package io.github.c52e.filcamera

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import io.github.c52e.filcamera.camera.LocalDiagnostics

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

    val permission = rememberCameraPermission()
    val transfers =
        rememberPhotoTransfers(model, { ui.photos }) { id ->
            page == AppPage.PHOTO && selectedId == id
        }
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

    fun selectPhoto(target: PhotoRepository.Photo) {
        selectedId = target.id
        versionId = target.latest?.id.orEmpty()
    }

    MessageTimeout(ui, model)
    val notice: @Composable () -> Unit = {
        AppNotice(ui, camera, model) { panel = AppPanel.DIAGNOSTICS }
    }
    val landscape =
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    SystemBars(landscape)

    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxSize()) {
                if (page == AppPage.CAMERA) {
                    CameraScreen(
                        model,
                        camera,
                        ui.recipe,
                        ui.photos.firstOrNull()?.displayFile,
                        permission.granted,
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
                        requestPermission = permission.request,
                        retry = { previewEpoch++ },
                        notice = notice,
                    )
                } else {
                    if (page != AppPage.EDIT)
                        LibraryTopBar(
                            page,
                            ui,
                            selectedPhotos.size,
                            transfers,
                            onBack = {
                                if (selectedPhotos.isNotEmpty()) selectedPhotos = arrayListOf()
                                else back()
                            },
                            selectAll = { selectedPhotos = ArrayList(ui.photos.map { it.id }) },
                            publish = { model.publishPhotos(selectedPhotos.toSet()) },
                            export = { transfers.exportOriginals(selectedPhotos) },
                            delete = { batchDelete = true },
                        )
                    when (page) {
                        AppPage.CAMERA -> Unit
                        AppPage.LIBRARY ->
                            LibraryScreen(
                                ui,
                                model.repository,
                                libraryGridState,
                                selectedPhotos,
                                ::togglePhoto,
                                openPhoto = { entry ->
                                    if (selectedPhotos.isNotEmpty()) togglePhoto(entry.id)
                                    else {
                                        selectPhoto(entry)
                                        page = AppPage.PHOTO
                                    }
                                },
                            )
                        AppPage.PHOTO ->
                            PhotoScreen(
                                ui,
                                photo,
                                version,
                                ::selectPhoto,
                                selectVersion = { versionId = it },
                                editPhoto = { target ->
                                    model.edit(
                                        target,
                                        version,
                                        { page == AppPage.PHOTO && selectedId == target.id },
                                    ) {
                                        page = AppPage.EDIT
                                    }
                                },
                                showActions = { panel = AppPanel.PHOTO_ACTIONS },
                            )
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
                                notice = notice,
                            )
                    }
                }
            }
            WorkProgress(ui)
            // An overlay never participates in measuring the photo, grid or controls.
            if (page != AppPage.CAMERA && page != AppPage.EDIT)
                Box(Modifier.align(Alignment.TopCenter).padding(top = 56.dp)) { notice() }
        }
    }

    if (batchDelete && selectedPhotos.isNotEmpty())
        BatchDeleteDialog(
            selectedPhotos.size,
            ui.working,
            onConfirm = {
                model.deletePhotos(selectedPhotos.toSet())
                selectedPhotos = arrayListOf()
                batchDelete = false
            },
            onDismiss = { batchDelete = false },
        )

    AppPanels(
        model,
        camera,
        panel,
        page,
        landscape,
        photo,
        version,
        transfers,
        openPanel = { panel = it },
        openLibrary = { page = AppPage.LIBRARY },
        requestDeletion = { deletion = it },
    )

    if (photo != null)
        deletion?.let { target ->
            DeletePhotoDialog(
                target,
                onConfirm = {
                    model.delete(photo, if (target == DeletionTarget.VERSION) version else null)
                    if (target == DeletionTarget.PHOTO) page = AppPage.LIBRARY
                    deletion = null
                },
                onDismiss = { deletion = null },
            )
        }
}

@Composable
private fun SystemBars(landscape: Boolean) {
    val context = LocalContext.current
    DisposableEffect(landscape, context) {
        val window = (context as android.app.Activity).window
        val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (landscape) bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        else bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}
