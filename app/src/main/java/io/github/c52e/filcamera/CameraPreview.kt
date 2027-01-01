package io.github.c52e.filcamera

import android.view.Surface
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr

@Suppress("DEPRECATION")
internal fun rotation(context: android.content.Context) =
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
