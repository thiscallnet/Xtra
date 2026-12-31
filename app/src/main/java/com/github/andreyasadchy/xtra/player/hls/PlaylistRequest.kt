package com.github.andreyasadchy.xtra.player.hls

import okhttp3.Call
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** HttpEngine responds to interruption. OkHttp also needs Call.cancel during a blocking body read. */
internal class PlaylistRequest<T>(load: ((Call) -> Unit) -> T) {
    @Volatile private var call: Call? = null
    private val task = FutureTask { load(::register) }

    private fun register(request: Call) {
        call = request
        if (task.isCancelled) request.cancel()
    }

    fun run() = task.run()

    fun cancel() {
        if (task.cancel(true)) call?.cancel()
    }

    fun await(timeoutMs: Long = 750, onTimeout: (() -> Unit)? = null): T? = try {
        task.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        throw InterruptedIOException()
    } catch (_: TimeoutException) {
        onTimeout?.invoke()
        null
    } catch (_: ExecutionException) {
        null
    } catch (_: CancellationException) {
        null
    } finally {
        cancel()
    }
}
