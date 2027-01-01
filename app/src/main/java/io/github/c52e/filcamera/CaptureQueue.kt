package io.github.c52e.filcamera

import android.app.Application
import android.os.Handler
import android.os.Looper
import io.github.c52e.filcamera.camera.LocalDiagnostics
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr
import org.json.JSONObject

/** Application-owned. Only the main thread mutates jobs, notices and observers. */
internal class CaptureQueue(app: Application) {
    companion object {
        const val LIMIT = 10
    }

    val repository = PhotoRepository(app)
    val store = PairCaptureStore(app)
    private val main = Handler(Looper.getMainLooper())
    private val jobs = ArrayDeque<PairCaptureStore.Saved>()
    private var writing = 0

    private data class Failure(val diagnostic: String, val count: Int)

    private val errors = linkedMapOf<String, Failure>()
    private val observers = mutableSetOf<CameraCoordinator>()

    fun attach(camera: CameraCoordinator) {
        observers.add(camera)
        publish()
    }

    fun detach(camera: CameraCoordinator) {
        observers.remove(camera)
    }

    private fun publish() {
        val notices =
            errors.values.map {
                if (it.count == 1) it.diagnostic
                else tr(Texts.string.capture_failure_count, it.count, it.diagnostic)
            }
        observers.forEach { it.queueChanged(jobs.size, writing, notices) }
    }

    fun dismissError() {
        errors.remove(errors.keys.firstOrNull() ?: return)
        publish()
    }

    private fun failure(code: String, diagnostic: String) {
        main.post {
            errors[code] = Failure(diagnostic, (errors[code]?.count ?: 0) + 1)
            publish()
        }
    }

    fun beginWrite() {
        writing++
        publish()
    }

    fun finishWrite(job: PairCaptureStore.Saved?) {
        writing--
        if (job != null) {
            job.timing.mark("developmentQueued")
            jobs.addLast(job)
            if (jobs.size == 1) startNext()
        }
        publish()
    }

    fun saveFailed(id: String, e: Exception) {
        FilmWorker.endCapture(id)
        failure(
            "SAVE-004",
            LocalDiagnostics.failure(
                "SAVE-004",
                "capture-save",
                tr(Texts.string.capture_failed_value, e.message),
                e,
            ),
        )
        main.post { refresh() }
    }

    private fun refresh() {
        observers.forEach { it.refreshLibrary() }
    }

    // Submit only one development at a time so queued LUT work runs between shots.
    private fun startNext() {
        val job = jobs.firstOrNull() ?: return
        FilmWorker.execute {
            try {
                develop(job)
            } finally {
                main.post {
                    jobs.removeFirst()
                    publish()
                    startNext()
                }
            }
        }
    }

    private fun develop(job: PairCaptureStore.Saved) {
        job.timing.mark("developmentStarted")
        var photos: List<PhotoRepository.Photo>? = null
        try {
            val dir =
                try {
                    store.develop(job)
                } finally {
                    FilmWorker.endCapture(job.id)
                }
            val catalog = job.timing.stage("catalogUpdate") { repository.scan() }
            photos = catalog
            val photo = catalog.first { it.id == dir.name }
            val warning =
                if (!job.autoSaveToGallery) null
                else
                    try {
                        job.timing.stage("albumSave") {
                            repository.publish(photo, checkNotNull(photo.latest))
                        }
                        null
                    } catch (e: Exception) {
                        LocalDiagnostics.failure(
                            "SAVE-002",
                            "gallery-save",
                            tr(
                                Texts.string
                                    .photo_retained_gallery_save_failed_retry_from_the_photo_page
                            ),
                            e,
                        )
                    }
            if (warning != null) failure("SAVE-002", warning)
            val albumStatus = if (job.autoSaveToGallery) warning ?: "saved" else "skipped"
            val delivered =
                JSONObject(photo.record.readText())
                    .put("deliveryTiming", job.timing.json())
                    .put("albumStatus", albumStatus)
            PhotoRepository.atomic(photo.record, delivered)
            val message =
                if (warning == null)
                    tr(Texts.string.saved_1f_s)
                        .format(job.timing.json().getDouble("totalMs") / 1000)
                else ""
            main.post { observers.forEach { it.delivered(dir.name, message) } }
        } catch (e: Exception) {
            failure(
                "DEV-001",
                LocalDiagnostics.failure(
                    "DEV-001",
                    "capture-development",
                    tr(Texts.string.development_failed_saved_dng_retained_value, e.message),
                    e,
                ),
            )
        } finally {
            val result = photos
            main.post {
                if (result == null) refresh() else observers.forEach { it.libraryChanged(result) }
            }
        }
    }
}
