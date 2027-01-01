package io.github.c52e.filcamera

internal data class GalleryBatchResult(
    val saved: Int,
    val existing: Int,
    val undeveloped: Int,
    val failedIds: List<String>,
)

/**
 * Process the selected library entries in order. A display thumbnail or imported original is never
 * a developed version.
 */
internal fun publishLatest(
    photos: List<PhotoRepository.Photo>,
    progress: (Int, Int) -> Unit,
    onFailure: (Exception) -> Unit,
    publish: (PhotoRepository.Photo, PhotoRepository.Version) -> Boolean,
): GalleryBatchResult {
    var saved = 0
    var existing = 0
    var undeveloped = 0
    val failedIds = mutableListOf<String>()
    photos.forEachIndexed { index, photo ->
        progress(index + 1, photos.size)
        val version = photo.latest
        if (version == null) {
            undeveloped++
            return@forEachIndexed
        }
        try {
            if (publish(photo, version)) saved++ else existing++
        } catch (e: Exception) {
            failedIds += photo.id
            onFailure(e)
        }
    }
    return GalleryBatchResult(saved, existing, undeveloped, failedIds)
}
