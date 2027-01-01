package io.github.c52e.filcamera

import androidx.test.platform.app.InstrumentationRegistry
import io.github.c52e.filcamera.imaging.*
import io.github.c52e.filcamera.rawvulkan.VulkanRawDeveloper
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Test

class ImagePipelineTest {
    private companion object {
        const val AUTO = -1
        const val R32F = 0
    }

    @Test fun syntheticRawToPrint() = render(false)

    @Test fun fp32DensityToPrint() = render(true)

    private fun render(forceFloatDensity: Boolean) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val large = args.getString("fullSensor") == "true"
        val task = FutureTask {
            FilmEngine.close()
            fun deviceBytes(): Long {
                val domains = JSONObject(FilmEngine.memorySnapshot()).getJSONArray("domains")
                return (0 until domains.length())
                    .map { domains.getJSONObject(it) }
                    .single { it.getString("name") == "gpu_device" }
                    .getLong("current_bytes")
            }
            val baseline = deviceBytes()
            val assets = prepareFilmAssets(app)
            val w = if (large) 4080 else 512
            val h = if (large) 3072 else 384
            val bytes = ByteBuffer.allocateDirect(w * h * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (y in 0 until h) for (x in 0 until w) bytes.putShort(
                (64 + (x * 7 + y * 3 + (x xor y) % 31) % 950).toShort()
            )
            bytes.rewind()
            val frame =
                RawFrame(
                    w,
                    h,
                    w * 2,
                    2,
                    bytes,
                    BayerPattern.GBRG,
                    FloatArray(4) { 64f },
                    1023f,
                    floatArrayOf(1.8f, 1f, 1f, 1.3f),
                    floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
                    0,
                    0,
                    w,
                    h,
                )
            try {
                FilmEngine.testLimitedRange(true)
                if (forceFloatDensity) FilmEngine.testStorage(R32F)
                check(FilmEngine.testDensityGuards() >= 4)
                for (limit in listOf(60_000_000, if (large) 3_000_000 else 60000)) {
                    val developer = VulkanRawDeveloper(limit)
                    developer.developGpuProPhoto(frame, 90).use { input ->
                        check(deviceBytes() >= baseline + input.width.toLong() * input.height * 12)
                        check(developer.diagnostics["submitCount"] == 1)
                        check(developer.diagnostics["waitCount"] == 1)
                        check(developer.diagnostics["deviceStorageBufferRange"] == 134217728L)
                        check(
                            (developer.diagnostics["largestBufferRange"] as Long) in
                                w.toLong() * h * 2..134217728L
                        )
                        val rgba = FilmOutput.buffer(input.width, input.height)
                        var first: ByteArray? = null
                        repeat(2) { pass ->
                            val report =
                                JSONObject(
                                    FilmEngine.render(
                                        assets.path,
                                        input.width,
                                        input.height,
                                        FilmRecipe(),
                                        System.nanoTime(),
                                        123L,
                                        rgba,
                                        null,
                                        input.gpuImage,
                                        cacheFilm = true,
                                    )
                                )
                            val transfers = report.getJSONObject("gpuTransfers")
                            if (forceFloatDensity) check(transfers.getInt("storageMode") == R32F)
                            check(
                                report.getJSONObject("filmCache").getString("state") ==
                                    if (pass == 0) "miss" else "hit"
                            )
                            check(transfers.getLong("largestBufferRange") in 1..134217728L) {
                                transfers.toString()
                            }
                            check(transfers.getLong("intermediateReadbackBytes") == 0L)
                            check(transfers.getLong("imageUploadBytes") == 0L)
                            check(
                                transfers.getLong("outputReadbackBytes") ==
                                    input.width.toLong() * input.height * 4
                            )
                            val pixels = ByteArray(rgba.capacity())
                            rgba.rewind()
                            rgba.get(pixels)
                            if (pass == 0) {
                                check(pixels.any { it.toInt() != 0 && it.toInt() != -1 })
                                if (!forceFloatDensity && args.getString("dumpPixels") == "true")
                                    File(app.cacheDir, "synthetic-$w-$limit.rgba")
                                        .writeBytes(pixels)
                                first = pixels
                            } else check(first!!.contentEquals(pixels))
                            android.util.Log.i("ImagePipeline", "$w $limit $pass $transfers")
                        }
                    }
                }
            } finally {
                FilmEngine.close()
                FilmEngine.testStorage(AUTO)
                FilmEngine.testLimitedRange(false)
            }
            check(deviceBytes() == baseline) { "Image budget retained after close" }
        }
        FilmWorker.execute { task.run() }
        task.get(240, TimeUnit.SECONDS)
    }
}
