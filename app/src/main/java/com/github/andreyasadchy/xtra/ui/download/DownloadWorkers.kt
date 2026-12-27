package com.github.andreyasadchy.xtra.ui.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Commands and completion run on the service main thread. The writer may block
// on IO even after cancellation, so it remains registered through persistence.
internal class DownloadWorkers(
    private val scope: CoroutineScope,
    private val write: suspend (Int) -> Unit,
    private val checkpoint: suspend (Int) -> Unit,
    private val finished: (id: Int, stop: Stop?, idle: Boolean) -> Unit,
    private val checkpointFailed: (Exception) -> Unit,
) {
    enum class Stop { PAUSE, STOP, CANCEL }

    private class Worker(val job: Job) {
        var stop: Stop? = null
        var restart = false
    }

    private val workers = mutableMapOf<Int, Worker>()

    fun start(id: Int) {
        workers[id]?.let {
            if (it.stop != null && it.stop != Stop.CANCEL) it.restart = true
            return
        }
        val worker = Worker(scope.launch(start = CoroutineStart.LAZY) { write(id) })
        workers[id] = worker
        scope.launch {
            worker.job.join()
            if (worker.stop == Stop.PAUSE || worker.stop == Stop.STOP) {
                try {
                    checkpoint(id)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Never start from a checkpoint that may predate the final append.
                    worker.restart = false
                    worker.stop = Stop.STOP
                    checkpointFailed(e)
                }
            }
            workers.remove(id)
            finished(id, worker.stop, workers.isEmpty() && !worker.restart)
            if (worker.restart) start(id)
        }
    }

    fun stop(id: Int, reason: Stop) {
        val worker = workers[id] ?: return finished(id, reason, workers.isEmpty())
        if (worker.stop == Stop.CANCEL) return
        worker.stop = reason
        worker.restart = false
        worker.job.cancel()
    }
}
