package io.github.c52e.filcamera

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryBatchTest {
    private fun photo(id: String, vararg versions: String): PhotoRepository.Photo {
        val record = File("$id.json")
        return PhotoRepository.Photo(
            id,
            File("$id.jpg"),
            record,
            0,
            versions.map { PhotoRepository.Version(it, File("$it.jpg"), record) },
        )
    }

    @Test
    fun latestOnlyAndFailuresDoNotStopOtherPhotos() {
        val photos =
            listOf(
                photo("a", "base", "edited"),
                photo("b"),
                photo("c", "broken"),
                photo("d", "existing"),
                photo("e", "last"),
            )
        val attempted = mutableListOf<String>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val failures = mutableListOf<Exception>()
        val error = IOException("write failed")
        val result =
            publishLatest(photos, { i, n -> progress += i to n }, { failures += it }) { _, version
                ->
                attempted += version.id
                if (version.id == "broken") throw error
                version.id != "existing"
            }
        assertEquals(listOf("edited", "broken", "existing", "last"), attempted)
        assertEquals((1..5).map { it to 5 }, progress)
        assertEquals(listOf(error), failures)
        assertEquals(GalleryBatchResult(2, 1, 1, listOf("c")), result)
    }

    @Test
    fun undevelopedImportsNeverPublishTheSource() {
        val result =
            publishLatest(listOf(photo("import")), { _, _ -> }, { throw it }) { _, _ ->
                error("No rendered version")
            }
        assertEquals(GalleryBatchResult(0, 0, 1, emptyList()), result)
    }
}
