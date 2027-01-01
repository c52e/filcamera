package io.github.c52e.filcamera

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.c52e.filcamera.camera.LocalDiagnostics

internal class CameraPermission(val granted: Boolean, val request: () -> Unit)

@Composable
internal fun rememberCameraPermission(): CameraPermission {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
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
    LaunchedEffect(Unit) {
        if (!permission && !asked) {
            asked = true
            prefs.edit().putBoolean("cameraAsked", true).apply()
            permissionRequest.launch(Manifest.permission.CAMERA)
        }
    }

    return CameraPermission(permission) { permissionRequest.launch(Manifest.permission.CAMERA) }
}
