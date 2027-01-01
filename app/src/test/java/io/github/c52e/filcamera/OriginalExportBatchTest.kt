package io.github.c52e.filcamera

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class OriginalExportBatchTest {
    private fun photo(id: String, vararg edits: String) =
        PhotoRepository.Photo(
            id,
            File(id),
            File("$id.json"),
            0,
            edits.map { PhotoRepository.Version(it, File(it), File("$it.json")) },
        )

    private val photos =
        listOf(photo("raw.dng", "base.jpg", "edit.jpg"), photo("import.jpg"), photo("last.heic"))

    @Test
    fun collisionsKeepTheOriginalExtension() {
        val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER, "shot.DNG", "shot_02.dng")
        assertEquals("shot_03.dng", availableOriginalName("shot.dng", names))
        assertEquals("shot.jpg", availableOriginalName("shot.jpg", names))
    }

    @Test
    fun exportsEachSourceOnceAndContinuesAfterFailure() {
        val attempted = mutableListOf<String>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val failures = mutableListOf<Exception>()
        val error = IOException("write failed")
        val result =
            exportOriginalBatch(photos, { i, n -> progress += i to n }, { failures += it }) {
                attempted += it.source.name
                if (it.id == "import.jpg") throw error
            }
        assertEquals(listOf("raw.dng", "import.jpg", "last.heic"), attempted)
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progress)
        assertEquals(listOf(error), failures)
        assertEquals(OriginalExportResult(listOf("import.jpg"), false), result)
    }

    @Test
    fun noSpaceKeepsFailedAndUnattemptedPhotosForRetry() {
        val attempted = mutableListOf<String>()
        val result =
            exportOriginalBatch(photos, { _, _ -> }, {}) {
                attempted += it.id
                if (it.id == "import.jpg") throw IOException("provider", IOException("ENOSPC"))
            }
        assertEquals(listOf("raw.dng", "import.jpg"), attempted)
        assertEquals(OriginalExportResult(listOf("import.jpg", "last.heic"), true), result)
    }

    @Test
    fun successClearsTheSelection() {
        assertEquals(
            OriginalExportResult(emptyList(), false),
            exportOriginalBatch(photos, { _, _ -> }, { throw it }) {},
        )
    }
}
