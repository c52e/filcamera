package io.github.c52e.filcamera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.c52e.filcamera.rawvulkan.NativeBuffer
import io.github.c52e.filcamera.rawvulkan.VulkanRawDeveloper
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LargePhotoGpuTest {
    /** Cross the old Adreno addressing boundary with a real GPU bitmap handoff. */
    @Test
    fun bitmapAndGrainAcross24BitBoundary() {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("largePhotoRegression") == "true"
        )
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val task =
            FutureTask(
                Callable {
                    val w = 4096
                    val h = 4112
                    val boundary = 1 shl 24
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val samples =
                        intArrayOf(
                            0,
                            1,
                            boundary - 2,
                            boundary - 1,
                            boundary,
                            boundary + 1,
                            boundary + w,
                            w * h - 1,
                        )
                    FilmEngine.close()
                    try {
                        FilmEngine.testLimitedRange(true)
                        bitmap.eraseColor(Color.rgb(123, 123, 123))
                        samples.forEachIndexed { i, p ->
                            bitmap.setPixel(
                                p % w,
                                p / w,
                                Color.rgb(20 + i * 30, 220 - i * 24, 70 + i * 9),
                            )
                        }
                        val oracle =
                            ColorSpace.connect(
                                ColorSpace.get(ColorSpace.Named.SRGB),
                                BitmapEditInput.linearProPhoto,
                            )
                        VulkanRawDeveloper.convertSrgbBitmap(
                                bitmap,
                                BitmapEditInput.srgbToProPhoto,
                                readbackForTest = true,
                            )
                            .use { input ->
                                val pixels = input.pixels.asFloatBuffer()
                                for (p in samples) {
                                    val color = bitmap.getColor(p % w, p / w)
                                    val expected =
                                        oracle.transform(color.red(), color.green(), color.blue())
                                    for (c in 0..2) check(
                                        kotlin.math.abs(pixels.get(3 * p + c) - expected[c]) <=
                                            5e-6f
                                    ) {
                                        "Bitmap mismatch at pixel $p channel $c"
                                    }
                                }
                                val assets = prepareFilmAssets(app)
                                val recipe =
                                    FilmRecipe(
                                        filmDiffusionStrength = 0,
                                        printDiffusionStrength = 0,
                                        halationStrength = 0,
                                    )
                                val output = FilmOutput.buffer(w, h)
                                fun render(seed: Long): ByteArray {
                                    val result =
                                        JSONObject(
                                            FilmEngine.render(
                                                assets.path,
                                                w,
                                                h,
                                                recipe,
                                                SystemClock.elapsedRealtimeNanos(),
                                                seed,
                                                output,
                                                gpuImage = input.gpuImage,
                                            )
                                        )
                                    check(!result.getBoolean("cancelled"))
                                    check(
                                        result
                                            .getJSONObject("gpuTransfers")
                                            .getLong("largestBufferRange") in 1..134217728L
                                    )
                                    val window = ByteArray(2 * w * 4)
                                    output.duplicate().apply {
                                        clear()
                                        position((boundary - w) * 4)
                                        get(window)
                                    }
                                    return window
                                }
                                val first = render(123L)
                                val other = render(124L)
                                check(first.contentEquals(render(123L))) {
                                    "Fixed seed changed across the 24-bit boundary"
                                }
                                // Each side must contain actual grain, including the first row past
                                // 2^24.
                                for (start in listOf(0, w)) {
                                    val changed =
                                        (start until start + w).count { i ->
                                            first[i * 4] != other[i * 4]
                                        }
                                    check(changed > w / 4) {
                                        "Only $changed pixels respond to grain at offset $start"
                                    }
                                }
                            }
                    } finally {
                        bitmap.recycle()
                        FilmEngine.close()
                        FilmEngine.testLimitedRange(false)
                    }
                }
            )
        FilmWorker.execute { task.run() }
        task.get(240, TimeUnit.SECONDS)
    }

    /** Opt-in: the full-resolution spatial pipeline needs several GB of GPU memory. */
    @Test
    fun halationPreservesIdenticalRows() {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("largePhotoRegression") == "true"
        )
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val task =
            FutureTask(
                Callable {
                    val assets = prepareFilmAssets(app)
                    for ((width, height) in listOf(259 to 33, 7032 to 4688)) {
                        val row =
                            FloatArray(width * 3) { i ->
                                val x = (i / 3).toFloat() / (width - 1)
                                when (i % 3) {
                                    0 -> .015f + .2f * x
                                    1 -> .025f + .12f * x
                                    else -> .04f + .08f * x
                                }
                            }
                        NativeBuffer.allocate(width * height * 12) { buffer ->
                                val floats = buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
                                repeat(height) { floats.put(row) }
                            }
                            .use { input ->
                                NativeBuffer.allocate(width * height * 4).use { output ->
                                    try {
                                        val result =
                                            JSONObject(
                                                FilmEngine.render(
                                                    assets.path,
                                                    width,
                                                    height,
                                                    FilmRecipe(
                                                        filmDiffusionStrength = 0,
                                                        printDiffusionStrength = 0,
                                                        grainStrength = 0,
                                                    ),
                                                    SystemClock.elapsedRealtimeNanos(),
                                                    123L,
                                                    output.pixels,
                                                    input.pixels,
                                                    cacheFilm = false,
                                                )
                                            )
                                        assertTrue(
                                            result.toString(),
                                            !result.getBoolean("cancelled"),
                                        )
                                        val bytes = output.pixels
                                        var maxError = 0
                                        for (y in 1 until height) for (x in 0 until width) for (c in
                                            0..3) {
                                            val expected = bytes.get(x * 4 + c).toInt() and 255
                                            val actual =
                                                bytes.get((y * width + x) * 4 + c).toInt() and 255
                                            maxError =
                                                maxOf(maxError, kotlin.math.abs(actual - expected))
                                        }
                                        assertTrue(
                                            "${width}x$height row mismatch: $maxError",
                                            maxError <= 2,
                                        )
                                    } finally {
                                        FilmEngine.close()
                                    }
                                }
                            }
                    }
                }
            )
        FilmWorker.execute { task.run() }
        task.get(180, TimeUnit.SECONDS)
    }
}
