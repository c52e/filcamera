package io.github.c52e.filcamera

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("product", Context.MODE_PRIVATE)
    private val gallerySaving = MutableStateFlow(prefs.getBoolean(AUTO_SAVE_TO_GALLERY, true))
    val autoSaveToGallery = gallerySaving.asStateFlow()
    private val grid =
        MutableStateFlow(
            GuideGrid.entries.firstOrNull { it.name == prefs.getString(GUIDE_GRID, null) }
                ?: GuideGrid.OFF
        )
    val guideGrid = grid.asStateFlow()
    private val level = MutableStateFlow(prefs.getBoolean(SHOW_LEVEL, false))
    val showLevel = level.asStateFlow()

    fun setGuideGrid(mode: GuideGrid) {
        prefs.edit { putString(GUIDE_GRID, mode.name) }
        grid.value = mode
    }

    fun setShowLevel(enabled: Boolean) {
        prefs.edit { putBoolean(SHOW_LEVEL, enabled) }
        level.value = enabled
    }

    fun setAutoSaveToGallery(enabled: Boolean) {
        prefs.edit { putBoolean(AUTO_SAVE_TO_GALLERY, enabled) }
        gallerySaving.value = enabled
    }

    private companion object {
        const val GUIDE_GRID = "guideGrid"
        const val SHOW_LEVEL = "showLevel"
        const val AUTO_SAVE_TO_GALLERY = "autoSaveToGallery"
    }
}
