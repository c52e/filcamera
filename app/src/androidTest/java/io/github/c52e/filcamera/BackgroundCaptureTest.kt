package io.github.c52e.filcamera

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** On-device regressions retain the captured photos. */
class BackgroundCaptureTest {
    @get:Rule(order = 0) val foreground = foregroundActivityRule(CameraActivity::class.java)
    @get:Rule(order = 1) val ui = createAndroidComposeRule<CameraActivity>()

    @Test
    fun burstWhileDeveloping() {
        lateinit var model: CameraViewModel
        ui.activityRule.scenario.onActivity {
            model = ViewModelProvider(it)[CameraViewModel::class.java]
        }
        ui.waitUntil(90000) {
            model.state.value.libraryLoaded && model.camera.state.value.canCapture
        }
        val before = model.state.value.photos.map { it.id }.toSet()
        val shutter = ui.onNodeWithContentDescription(tr(Texts.string.capture))
        model.camera.resetFrameProbe()
        val autoSave = model.preferences.autoSaveToGallery.value
        try {
            // Two gallery errors should leave one notice even after a successful shot.
            model.repository.failPublish = true
            repeat(3) { index ->
                ui.runOnIdle { model.preferences.setAutoSaveToGallery(index < 2) }
                shutter.assertIsEnabled().performClick()
                ui.waitUntil(15000) { model.camera.state.value.let { s -> s.ready && !s.busy } }
                val frames = model.camera.frameProbe().getInt("frames")
                ui.waitUntil(5000) { model.camera.frameProbe().getInt("frames") > frames }
            }
            ui.waitUntil(360000) {
                model.camera.state.value.developing == 0 &&
                    model.state.value.photos.count {
                        it.id !in before && it.latest?.file?.isFile == true
                    } == 3
            }
            val error = model.camera.state.value.captureErrors.single()
            assertTrue(error.contains("SAVE-002"))
            assertTrue(error.startsWith(tr(Texts.string.capture_failure_count, 2, "")))
            ui.onNodeWithText(error).assertIsDisplayed()
            ui.runOnIdle { model.camera.dismissCaptureError() }
            ui.onNodeWithText(error).assertDoesNotExist()
        } finally {
            model.repository.failPublish = false
            ui.runOnIdle { model.preferences.setAutoSaveToGallery(autoSave) }
        }
        shutter.assertIsEnabled()
    }

    @Test
    fun queueSurvivesActivityReplacementAndIoFailures() {
        lateinit var old: CameraViewModel
        ui.activityRule.scenario.onActivity {
            old = ViewModelProvider(it)[CameraViewModel::class.java]
        }
        ui.waitUntil(90000) { old.camera.state.value.canCapture }
        val shutter = ui.onNodeWithContentDescription(tr(Texts.string.capture))
        val pairs = File(old.getApplication<android.app.Application>().filesDir, "lab/pairs")
        val writer = CountDownLatch(1)
        val gpu = CountDownLatch(1)
        try {
            // Block only this new capture's temporary path, never touch existing photos.
            FilmWorker.write { writer.await(30, TimeUnit.SECONDS) }
            shutter.performClick()
            ui.waitUntil(15000) { FilmWorker.pendingIds().size == 1 }
            val failedWrite = FilmWorker.pendingIds().single()
            assertTrue(File(pairs, "$failedWrite/original.dng.pending").mkdirs())
            writer.countDown()
            ui.waitUntil(15000) {
                old.camera.state.value.let {
                    it.canCapture && it.captureErrors.any { text -> "SAVE-004" in text }
                }
            }
            ui.runOnIdle { old.camera.dismissCaptureError() }

            FilmWorker.execute { gpu.await(90, TimeUnit.SECONDS) }
            shutter.performClick()
            ui.waitUntil(15000) {
                old.camera.state.value.let { it.canCapture && it.developing == 1 }
            }
            val failedRender = FilmWorker.pendingIds().single()
            assertTrue(File(pairs, "$failedRender/final.jpg.pending").mkdir())
            PairCaptureStore.verifyDngRoundTrip = true
            shutter.performClick()
            ui.waitUntil(15000) {
                old.camera.state.value.let { it.canCapture && it.developing == 2 }
            }
            PairCaptureStore.verifyDngRoundTrip = false
            val successful = (FilmWorker.pendingIds() - failedRender).single()
            // recreate() retains the ViewModel. Finish and relaunch to exercise onCleared().
            ui.activityRule.scenario.close()
            launchForeground(CameraActivity::class.java)
            val activity =
                ui.runOnUiThread {
                    ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<CameraActivity>()
                        .single()
                }
            try {
                val fresh =
                    ui.runOnUiThread { ViewModelProvider(activity)[CameraViewModel::class.java] }
                assertNotSame(old, fresh)
                assertEquals(2, fresh.camera.state.value.developing)
                gpu.countDown()
                ui.waitUntil(180000) {
                    fresh.camera.state.value.let { it.developing == 0 && it.canCapture }
                }
                val photos = fresh.state.value.photos
                assertTrue(photos.first { it.id == failedRender }.source.isFile)
                val photo = photos.first { it.id == successful }
                assertTrue(photo.latest?.file?.isFile == true)
                val report = JSONObject(photo.record.readText())
                assertTrue(report.getJSONObject("dngRoundTrip").getDouble("maxError") <= 1e-5)
                assertEquals(report.getLong("capturedAtMs"), photo.date)
                assertTrue(fresh.camera.state.value.captureErrors.single().contains("DEV-001"))
                ui.runOnUiThread { fresh.camera.dismissCaptureError() }
            } finally {
                ui.runOnUiThread { activity.finish() }
            }
        } finally {
            PairCaptureStore.verifyDngRoundTrip = false
            writer.countDown()
            gpu.countDown()
        }
    }

    @Test
    fun previewAndShutterResumeBeforeFilmDevelopment() {
        lateinit var model: CameraViewModel
        ui.activityRule.scenario.onActivity {
            model = ViewModelProvider(it)[CameraViewModel::class.java]
        }
        ui.waitUntil(90000) { model.camera.state.value.canCapture }
        model.camera.resetFrameProbe()
        ui.waitUntil(10000) { model.camera.frameProbe().getInt("frames") >= 3 }
        val autoSave = model.preferences.autoSaveToGallery.value
        val release = CountDownLatch(1)
        val ids = mutableSetOf<String>()
        val shutter = ui.onNodeWithContentDescription(tr(Texts.string.capture))
        // Block the GPU owner. All ten DNGs must still reach disk.
        FilmWorker.execute { release.await(90, TimeUnit.SECONDS) }
        try {
            for (count in 1..10) {
                shutter.assertIsEnabled().performClick()
                ui.waitUntil(15000) {
                    model.camera.state.value.let { it.developing == count && it.ready && !it.busy }
                }
                ids.add((FilmWorker.pendingIds() - ids).single())
                ui.onNodeWithText(tr(Texts.string.developing_count, count)).assertIsDisplayed()
                val frames = model.camera.frameProbe().getInt("frames")
                ui.waitUntil(5000) { model.camera.frameProbe().getInt("frames") > frames + 2 }
                if (count == 1) ui.runOnIdle { model.preferences.setAutoSaveToGallery(!autoSave) }
            }
            shutter.assertIsNotEnabled()
        } finally {
            release.countDown()
            ui.runOnIdle { model.preferences.setAutoSaveToGallery(autoSave) }
        }
        ui.waitUntil(90000) { model.camera.state.value.developing < 10 }
        shutter.assertIsEnabled()
        assertTrue(model.state.value.photos.any { it.id == ids.first() && it.latest != null })
        val firstDate = model.state.value.photos.first { it.id == ids.first() }.date
        val recipe = model.state.value.recipe
        val requests = model.camera.state.value.lutRequests
        try {
            ui.runOnIdle { model.recipe(recipe.copy(film = if (recipe.film == 0) 1 else 0)) }
            ui.waitUntil(90000) {
                model.camera.state.value.let { it.lutRequests > requests && it.canCapture }
            }
            assertTrue(
                "Preview waited for the whole burst",
                model.camera.state.value.developing > 0,
            )
            val starts = model.camera.state.value.sourceStarts
            ui.onNodeWithContentDescription(tr(Texts.string.library)).performClick()
            ui.onNodeWithContentDescription(tr(Texts.string.back)).performClick()
            ui.waitUntil(90000) {
                model.camera.state.value.let { it.sourceStarts > starts && it.canCapture }
            }
            assertTrue(
                "Camera restart waited for the whole burst",
                model.camera.state.value.developing > 0,
            )
        } finally {
            ui.runOnIdle { model.recipe(recipe) }
        }
        ui.waitUntil(360000) {
            model.camera.state.value.let { it.developing == 0 && it.canCapture }
        }
        shutter.assertIsEnabled()
        ui.waitUntil(15000) { model.state.value.photos.map { it.id }.containsAll(ids) }
        ids.forEachIndexed { index, id ->
            val photo = model.state.value.photos.first { it.id == id }
            assertTrue(photo.source.isFile)
            assertTrue(photo.latest?.file?.isFile == true)
            val capture = JSONObject(photo.record.readText())
            if (index == 0) assertEquals(firstDate, photo.date)
            assertEquals(capture.getLong("capturedAtMs"), photo.date)
            assertEquals(recipe.hash, capture.getString("recipeHash"))
            val queues = capture.getJSONObject("deliveryTiming").getJSONObject("queueMs")
            assertTrue(queues.getDouble("writer") >= 0 && queues.getDouble("development") >= 0)
            val publish = if (index == 0) autoSave else !autoSave
            assertEquals(if (publish) "saved" else "skipped", capture.getString("albumStatus"))
            assertEquals(
                publish,
                capture.getJSONObject("deliveryTiming").getJSONObject("stagesMs").has("albumSave"),
            )
        }
    }
}
