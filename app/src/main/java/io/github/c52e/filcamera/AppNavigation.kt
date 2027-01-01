package io.github.c52e.filcamera

import androidx.compose.runtime.saveable.Saver

// Saved values also appear in older activity state and UI.page diagnostics.
internal enum class AppPage(val id: String) {
    CAMERA("camera"),
    LIBRARY("library"),
    PHOTO("photo"),
    EDIT("edit");

    companion object {
        val saver =
            Saver<AppPage, String>(
                save = { it.id },
                restore = { id -> entries.firstOrNull { it.id == id } ?: CAMERA },
            )
    }
}

internal enum class AppPanel(val id: String) {
    NONE(""),
    RECIPE("recipe"),
    STOCK("stock"),
    EV("ev"),
    WB("wb"),
    SETTINGS("settings"),
    DIAGNOSTICS("diagnostics"),
    LICENSE("license"),
    DEVELOPER("developer"),
    PHOTO_ACTIONS("photoActions");

    val isRecipe
        get() = this == RECIPE || this == STOCK

    val isQuickControl
        get() = this == EV || this == WB

    val isCameraAdjustment
        get() = isRecipe || isQuickControl

    companion object {
        val saver =
            Saver<AppPanel, String>(
                save = { it.id },
                restore = { id -> entries.firstOrNull { it.id == id } ?: NONE },
            )
    }
}

internal enum class DeletionTarget {
    PHOTO,
    VERSION,
}
