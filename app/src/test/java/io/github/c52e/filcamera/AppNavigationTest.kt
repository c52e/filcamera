package io.github.c52e.filcamera

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

class AppNavigationTest {
    private val scope = SaverScope { it is String }

    @Test
    fun pagesKeepSavedValuesAndDiagnosticNames() {
        val ids = listOf("camera", "library", "photo", "edit")
        assertEquals(ids, AppPage.entries.map { it.id })
        for (page in AppPage.entries) {
            assertEquals(page.id, with(AppPage.saver) { scope.save(page) })
            assertEquals(page, AppPage.saver.restore(page.id))
        }
        assertEquals(AppPage.CAMERA, AppPage.saver.restore("unknown"))
    }

    @Test
    fun panelsRestoreLegacyValuesAndKeepCameraControlsInline() {
        val ids =
            setOf(
                "",
                "recipe",
                "stock",
                "ev",
                "wb",
                "settings",
                "license",
                "diagnostics",
                "developer",
                "photoActions",
            )
        assertEquals(ids, AppPanel.entries.map { it.id }.toSet())
        for (panel in AppPanel.entries) {
            assertEquals(panel.id, with(AppPanel.saver) { scope.save(panel) })
            assertEquals(panel, AppPanel.saver.restore(panel.id))
            assertEquals(panel.id in setOf("recipe", "stock", "ev", "wb"), panel.isCameraAdjustment)
        }
        assertEquals(AppPanel.NONE, AppPanel.saver.restore("unknown"))
    }
}
