package com.github.andreyasadchy.xtra.ui.player

import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture

/** Main-thread only. The publisher reads the latest player state when called. */
internal class ForegroundNotificationUpdates(private val post: (Runnable) -> Unit) {
    private var pending: SettableFuture<Void?>? = null

    fun schedule(publish: () -> ListenableFuture<Void?>): ListenableFuture<Void?> {
        pending?.let { return Futures.nonCancellationPropagating(it) }
        val next = SettableFuture.create<Void?>()
        pending = next
        post(Runnable {
            if (pending === next) publishNow(publish)
        })
        return Futures.nonCancellationPropagating(next)
    }

    fun publishNow(publish: () -> ListenableFuture<Void?>): ListenableFuture<Void?> {
        val waiting = pending
        pending = null
        val result = try {
            publish()
        } catch (error: Exception) {
            Futures.immediateFailedFuture<Void?>(error)
        }
        waiting?.setFuture(result)
        return result
    }

    fun clear() {
        val waiting = pending
        pending = null
        waiting?.set(null)
    }
}
