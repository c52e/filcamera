package io.github.c52e.filcamera

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AppPreferences(context: Context) {
    private val prefs=context.getSharedPreferences("product",Context.MODE_PRIVATE)
    private val gallerySaving=MutableStateFlow(prefs.getBoolean(AUTO_SAVE_TO_GALLERY,true))
    val autoSaveToGallery=gallerySaving.asStateFlow()

    fun setAutoSaveToGallery(enabled: Boolean) {
        prefs.edit {putBoolean(AUTO_SAVE_TO_GALLERY,enabled)}
        gallerySaving.value=enabled
    }

    private companion object {
        const val AUTO_SAVE_TO_GALLERY="autoSaveToGallery"
    }
}
