package io.github.c52e.filcamera

import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

/** One owner for all lab native sessions and serial film development. Never cancel the executor. */
object FilmWorker {
    // DNG writes must never queue behind GPU work. Only one camera frame is admitted at a time.
    private val writer = Executors.newSingleThreadExecutor()
    // Hide incomplete pairs until render finishes. Gallery delivery can continue after that.
    private val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    internal fun write(work: () -> Unit) {
        writer.execute(work)
    }

    internal fun beginCapture(id: String) {
        pending.add(id)
    }

    internal fun endCapture(id: String) {
        pending.remove(id)
    }

    internal fun isPending(id: String) = id in pending

    internal fun pendingIds() = pending.toSet()

    private val owner = Executors.newSingleThreadExecutor()
    internal val dispatcher = owner.asCoroutineDispatcher()

    fun execute(work: () -> Unit) {
        owner.execute(work)
    }
}
