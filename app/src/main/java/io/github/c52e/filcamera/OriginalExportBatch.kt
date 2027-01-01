package io.github.c52e.filcamera

internal data class OriginalExportResult(val failedIds: List<String>, val storageFull: Boolean)

internal fun availableOriginalName(name: String, used: Set<String>): String {
    if (name !in used) return name
    val stem = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.')
    return generateSequence(2) { it + 1 }
        .map { "${stem}_${it.toString().padStart(2,'0')}.$extension" }
        .first { it !in used }
}

internal fun exportOriginalBatch(
    photos: List<PhotoRepository.Photo>,
    progress: (Int, Int) -> Unit,
    onFailure: (Exception) -> Unit,
    export: (PhotoRepository.Photo) -> Unit,
): OriginalExportResult {
    val failed = mutableListOf<String>()
    photos.forEachIndexed { index, photo ->
        progress(index + 1, photos.size)
        try {
            export(photo)
        } catch (e: Exception) {
            onFailure(e)
            failed += photo.id
            // Document providers can forward only the message of a remote write error.
            if (
                generateSequence<Throwable>(e) { it.cause }
                    .any {
                        (it is android.system.ErrnoException &&
                            it.errno == android.system.OsConstants.ENOSPC) ||
                            it.message.orEmpty().let { message ->
                                "ENOSPC" in message ||
                                    message.contains("no space left", ignoreCase = true)
                            }
                    }
            ) {
                photos.drop(index + 1).mapTo(failed) { it.id }
                return OriginalExportResult(failed, true)
            }
        }
    }
    return OriginalExportResult(failed, false)
}
