package io.github.c52e.filcamera

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.round

internal enum class GuideGrid(val label: Int, val inset: Float?) {
    OFF(Texts.string.off, null),
    THIRDS(Texts.string.grid_thirds, 1f / 3f),
    GOLDEN(Texts.string.grid_golden, .381966f),
}

@Composable
internal fun GuideSettings(preferences: AppPreferences) {
    val grid by preferences.guideGrid.collectAsState()
    val level by preferences.showLevel.collectAsState()
    Text(tr(Texts.string.guide_grid))
    Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        GuideGrid.entries.forEach { mode ->
            val selected = grid == mode
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).selectable(
                    selected,
                    role = Role.RadioButton,
                ) {
                    preferences.setGuideGrid(mode)
                },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tr(mode.label),
                    Modifier.fillMaxWidth()
                        .background(
                            if (selected) Accent.copy(alpha = .2f) else Color.Transparent,
                            RoundedCornerShape(18.dp),
                        )
                        .padding(vertical = 8.dp),
                    color = if (selected) Accent else Muted,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(level, role = Role.Switch, onValueChange = preferences::setShowLevel),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr(Texts.string.camera_level), Modifier.weight(1f))
        Switch(level, onCheckedChange = null)
    }
}

// A quarter turn swaps the screen axes. Measure against the nearest axis even
// when the screen rotation is locked. Near face-up/down there is no stable horizon.
internal fun horizonAngle(x: Float, y: Float): Float? {
    if (x * x + y * y < 4f) return null
    val degrees = Math.toDegrees(atan2(x, y).toDouble()).toFloat()
    return degrees - 90f * round(degrees / 90f)
}

@Composable
private fun rememberHorizon(): State<Float?> {
    val context = LocalContext.current
    val angle = remember { mutableStateOf<Float?>(null) }
    DisposableEffect(context) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor =
            manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
                ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener =
            object : SensorEventListener {
                var x = 0f
                var y = 0f
                var last = 0L

                override fun onSensorChanged(event: SensorEvent) {
                    val alpha =
                        if (last == 0L) 1f
                        else ((event.timestamp - last) / 120_000_000f).coerceIn(0f, 1f)
                    last = event.timestamp
                    x += alpha * (event.values[0] - x)
                    y += alpha * (event.values[1] - y)
                    angle.value = horizonAngle(x, y)
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
        if (sensor != null)
            manager?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        onDispose { manager?.unregisterListener(listener) }
    }
    return angle
}

@Composable
internal fun ViewfinderGuides(preferences: AppPreferences, aspect: Float) {
    val grid by preferences.guideGrid.collectAsState()
    val level by preferences.showLevel.collectAsState()
    if (aspect <= 0f || (!level && grid == GuideGrid.OFF)) return
    val horizon = if (level) rememberHorizon() else null
    Canvas(Modifier.fillMaxSize()) {
        val w = minOf(size.width, size.height * aspect)
        val h = minOf(size.height, size.width / aspect)
        val angle = horizon?.value
        translate((size.width - w) / 2, (size.height - h) / 2) {
            val inset = grid.inset ?: 1f / 3f
            val left = w * inset
            val right = w - left
            val top = h * inset
            fun guide(a: Offset, b: Offset) {
                drawLine(Color.Black.copy(alpha = .18f), a, b, 1.dp.toPx())
                drawLine(Color.White.copy(alpha = .46f), a, b, .5.dp.toPx())
            }
            if (grid != GuideGrid.OFF) {
                guide(Offset(left, 0f), Offset(left, h))
                guide(Offset(right, 0f), Offset(right, h))
                guide(Offset(0f, h - top), Offset(w, h - top))
                if (angle == null) guide(Offset(0f, top), Offset(w, top))
                else {
                    guide(Offset(0f, top), Offset(left, top))
                    guide(Offset(right, top), Offset(w, top))
                }
            }
            if (angle != null) {
                val aligned = abs(angle) <= 1f
                val pivot = Offset(w / 2, if (grid == GuideGrid.OFF) h / 2 else top)
                val radius = minOf((right - left) / 2, h * .35f)
                val delta = Offset(radius, 0f)
                rotate(if (aligned) 0f else angle, pivot) {
                    drawLine(
                        Color.Black.copy(alpha = .22f),
                        pivot - delta,
                        pivot + delta,
                        2.dp.toPx(),
                    )
                    drawLine(
                        if (aligned) Accent else Color.White,
                        pivot - delta,
                        pivot + delta,
                        1.5.dp.toPx(),
                    )
                }
            }
        }
    }
}
