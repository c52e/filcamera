package io.github.c52e.filcamera

import android.app.LocaleManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.LocaleList
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** On-device acceptance. Adds a photo/copy but never deletes existing user media. */
class CameraWorkflowTest {
    @get:Rule(order = 0) val foreground = foregroundActivityRule(CameraActivity::class.java)
    @get:Rule(order = 1) val ui = createAndroidComposeRule<CameraActivity>()

    private fun <T> owned(body: () -> T): T {
        val task = FutureTask(Callable { body() })
        FilmWorker.execute { task.run() }
        return task.get(120, TimeUnit.SECONDS)
    }

    @Test
    fun localesCaptureAndDarkroom() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val report = JSONObject()
        lateinit var model: CameraViewModel
        ui.activityRule.scenario.onActivity {
            model = ViewModelProvider(it)[CameraViewModel::class.java]
        }
        val supportsLocales = android.os.Build.VERSION.SDK_INT >= 33
        val previousLocales = if (supportsLocales) Api33Locales.read(app) else null
        val previousOrientation = ui.activity.requestedOrientation
        val previousAutoSave = model.preferences.autoSaveToGallery.value
        val album = File(app.filesDir, "lab/album.json")
        fun published(id: String) = album.isFile && JSONObject(album.readText()).has(id)
        fun stage(name: String) {
            File(app.cacheDir, "workflow-stage.txt").writeText(name)
        }
        fun ready() =
            ui.waitUntil(90000) {
                model.camera.state.value.let {
                    it.ready && !it.busy && !it.updating && !it.framingPending && !it.switching
                }
            }
        fun screenshot(name: String) {
            ui.waitForIdle()
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap
                ->
                File(app.cacheDir, "workflow-$name.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
        }
        try {
            stage("startup")
            ready()
            val existing = owned { model.repository.scan() }
            val original = existing.firstOrNull()?.source
            val originalHash = original?.let { PairCaptureStore.hash(it) }
            val recipe = model.state.value.recipe.hash
            report.put("existingPhotos", existing.size)
            for (language in
                if (supportsLocales) listOf("en", "zh-CN", "zh-TW", "zh-HK", "ja")
                else listOf("system")) {
                stage("locale-$language")
                if (supportsLocales) {
                    ui.runOnIdle { Api33Locales.write(app, LocaleList.forLanguageTags(language)) }
                    ui.waitUntil(15000) {
                        ui.activity.resources.configuration.locales[0].toLanguageTag() == language
                    }
                    ready()
                }
                for (orientation in
                    listOf(
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                    )) {
                    ui.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
                    val expected =
                        if (orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
                            Configuration.ORIENTATION_PORTRAIT
                        else Configuration.ORIENTATION_LANDSCAPE
                    ui.waitUntil(15000) {
                        ui.activity.resources.configuration.orientation == expected
                    }
                    ready()
                    ui.onNodeWithContentDescription(tr(Texts.string.capture))
                        .assertIsDisplayed()
                        .assertIsEnabled()
                    ui.onNodeWithContentDescription(tr(Texts.string.settings)).performClick()
                    assertTrue(
                        ui.onAllNodesWithText("FILCamera").fetchSemanticsNodes().isNotEmpty()
                    )
                    ui.onNodeWithText(tr(Texts.string.auto_save_to_gallery)).assertIsDisplayed()
                    screenshot("$language-$orientation-settings")
                    ui.onNodeWithText(tr(Texts.string.open_source_licenses_and_attribution))
                        .performScrollTo()
                        .assertIsDisplayed()
                    ui.activityRule.scenario.onActivity {
                        it.onBackPressedDispatcher.onBackPressed()
                    }
                    ui.onNodeWithContentDescription(tr(Texts.string.color)).performClick()
                    ui.onNodeWithText(tr(Texts.string.film), useUnmergedTree = true).assertExists()
                    screenshot("$language-$orientation-controls")
                    ui.onNodeWithContentDescription(tr(Texts.string.close)).performClick()
                }
            }
            assertEquals(recipe, model.state.value.recipe.hash)
            ui.activityRule.scenario.onActivity {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            ready()
            stage("gallery-setting")
            ui.onNodeWithContentDescription(tr(Texts.string.settings)).performClick()
            val toggle = ui.onNodeWithText(tr(Texts.string.auto_save_to_gallery))
            if (!previousAutoSave) toggle.performClick()
            toggle.assertIsOn()
            ui.onNodeWithText(tr(Texts.string.original_storage_notice)).assertIsDisplayed()
            toggle.performClick().assertIsOff()
            ui.onNodeWithText(tr(Texts.string.app_only_storage_notice)).assertIsDisplayed()
            assertFalse(
                app.getSharedPreferences("product", 0).getBoolean("autoSaveToGallery", true)
            )
            ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            stage("capture")
            val previous = model.camera.state.value.completed
            ui.onNodeWithContentDescription(tr(Texts.string.capture)).performClick()
            ui.waitUntil(120000) {
                val state = model.camera.state.value
                File(app.cacheDir, "workflow-capture-state.txt").writeText(state.toString())
                state.completed != previous && !state.busy
            }
            val id = model.camera.state.value.completed
            ui.waitUntil(15000) { model.state.value.photos.any { it.id == id } }
            val photo = model.state.value.photos.first { it.id == id }
            val capture = JSONObject(photo.record.readText())
            assertEquals("complete", capture.getString("status"))
            assertEquals("skipped", capture.getString("albumStatus"))
            assertFalse(
                capture.getJSONObject("deliveryTiming").getJSONObject("stagesMs").has("albumSave")
            )
            assertFalse(published(id))
            assertEquals(
                0L,
                capture
                    .getJSONObject("render")
                    .getJSONObject("gpuTransfers")
                    .getLong("intermediateReadbackBytes"),
            )
            val version = checkNotNull(photo.latest)
            stage("gallery-batch")
            ui.onNodeWithContentDescription(tr(Texts.string.library)).performClick()
            fun saveSelection(expected: Int, cancelSelection: Boolean = false) {
                val previousMessage = model.state.value.messageId
                ui.onNodeWithContentDescription(tr(Texts.string.open_photo_value, photo.id))
                    .performTouchInput { longClick() }
                val save = ui.onNodeWithContentDescription(tr(Texts.string.save_latest_to_gallery))
                // Keep the batch queued until the new Activity has restored the selection.
                val release = CountDownLatch(1)
                FilmWorker.execute { release.await(30, TimeUnit.SECONDS) }
                try {
                    save.performClick()
                    ui.activityRule.scenario.recreate()
                    save.assertIsNotEnabled()
                    if (cancelSelection) {
                        ui.activityRule.scenario.onActivity {
                            it.onBackPressedDispatcher.onBackPressed()
                        }
                        save.assertDoesNotExist()
                    }
                } finally {
                    release.countDown()
                }
                ui.waitUntil(15000) {
                    model.state.value.let { !it.working && it.messageId != previousMessage }
                }
                assertEquals(tr(expected, 1), model.state.value.message)
                save.assertDoesNotExist()
                assertNull(model.state.value.batchFailedIds)
                model.dismissMessage(model.state.value.messageId)
                ui.waitForIdle()
            }
            saveSelection(Texts.string.batch_gallery_saved)
            assertTrue(published(id))
            val uri = owned { model.repository.publish(photo, version) }
            saveSelection(Texts.string.batch_gallery_existing)
            assertEquals(uri, owned { model.repository.publish(photo, version) })
            model.repository.failPublish = true
            try {
                saveSelection(Texts.string.batch_gallery_failed, cancelSelection = true)
            } finally {
                model.repository.failPublish = false
            }
            assertEquals(
                PairCaptureStore.hash(version.file),
                PreviewLut.digest(
                    checkNotNull(app.contentResolver.openInputStream(uri)).use { it.readBytes() }
                ),
            )
            report.put("captureMs", capture.getJSONObject("timing").optDouble("totalMs"))
            stage("darkroom")
            val dngHash = PairCaptureStore.hash(photo.source)
            ui.onNodeWithContentDescription(tr(Texts.string.open_photo_value, photo.id))
                .performClick()
            ui.onNodeWithText(tr(Texts.string.edit_and_develop)).performClick()
            ui.waitUntil(120000) {
                !model.editor.state.value.busy && model.editor.state.value.file != null
            }
            screenshot("darkroom")
            ui.runOnIdle { model.editor.change(model.editor.state.value.recipe.copy(print = 2)) }
            ui.waitUntil(120000) {
                !model.editor.state.value.busy &&
                    model.editor.state.value.resultHash == model.editor.state.value.recipe.hash
            }
            ui.onNodeWithText(tr(Texts.string.save_copy)).performClick()
            // The running save keeps the setting from the click. The next save uses the new value.
            ui.runOnIdle { model.preferences.setAutoSaveToGallery(true) }
            ui.waitUntil(120000) {
                model.state.value.photos.first { it.id == id }.versions.size == 2
            }
            val copy = checkNotNull(model.state.value.photos.first { it.id == id }.latest)
            assertNotEquals(version.id, copy.id)
            assertTrue(copy.file.isFile)
            assertFalse(published(copy.id))
            assertTrue(published(version.id))
            stage("darkroom-auto-save")
            ui.onNodeWithText(tr(Texts.string.edit_and_develop)).performClick()
            ui.waitUntil(120000) {
                !model.editor.state.value.busy && model.editor.state.value.file != null
            }
            ui.onNodeWithText(tr(Texts.string.save_copy)).performClick()
            ui.runOnIdle { model.preferences.setAutoSaveToGallery(false) }
            ui.waitUntil(120000) {
                model.state.value.photos.first { it.id == id }.versions.size == 3
            }
            val publishedCopy = checkNotNull(model.state.value.photos.first { it.id == id }.latest)
            assertNotEquals(copy.id, publishedCopy.id)
            assertTrue(publishedCopy.file.isFile)
            assertTrue(published(publishedCopy.id))
            assertFalse(published(copy.id))
            assertEquals(dngHash, PairCaptureStore.hash(photo.source))
            assertEquals(recipe, model.state.value.recipe.hash)
            if (original != null) assertEquals(originalHash, PairCaptureStore.hash(original))
            report
                .put("savedCopy", true)
                .put("originalPreserved", true)
                .put("recipePreserved", true)
            stage("passed")
        } finally {
            ui.runOnIdle { model.preferences.setAutoSaveToGallery(previousAutoSave) }
            report.put("lastStage", File(app.cacheDir, "workflow-stage.txt").readText())
            File(app.cacheDir, "workflow-report.json").writeText(report.toString(2))
            ui.activityRule.scenario.onActivity { it.requestedOrientation = previousOrientation }
            if (previousLocales != null) ui.runOnIdle { Api33Locales.write(app, previousLocales) }
        }
    }
}

// Keep API 33 types out of JUnit-reflected methods and synthetic lambda signatures on API 29–32.
@androidx.annotation.RequiresApi(33)
private object Api33Locales {
    fun read(context: android.content.Context): LocaleList =
        context.getSystemService(LocaleManager::class.java).applicationLocales

    fun write(context: android.content.Context, value: LocaleList) {
        context.getSystemService(LocaleManager::class.java).applicationLocales = value
    }
}
