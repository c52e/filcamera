package io.github.c52e.filcamera

import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/** One owner for all lab native sessions and camera save work. Never cancel the executor. */
object FilmWorker {
    private val owner=Executors.newSingleThreadExecutor()
    internal val dispatcher=owner.asCoroutineDispatcher()
    fun execute(work: () -> Unit) { owner.execute(work) }
}
