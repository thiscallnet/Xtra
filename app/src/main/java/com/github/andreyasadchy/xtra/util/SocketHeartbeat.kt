package com.github.andreyasadchy.xtra.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One cancellable deadline per connection. IRC uses a ping followed by a pong
 * deadline, while Hermes provides its own inactivity timeout in the welcome. */
internal class SocketHeartbeat(
    private val scope: CoroutineScope,
    private val ping: () -> Boolean,
    private val expire: () -> Unit,
) {
    private var pending: Job? = null

    fun resetChatPing() {
        cancel()
        pending = scope.launch {
            delay(270_000L)
            if (ping()) delay(10_000L)
            expire()
        }
    }

    fun resetReadTimeout(timeoutMs: Long) {
        cancel()
        pending = scope.launch {
            delay(timeoutMs)
            expire()
        }
    }

    fun cancel() {
        pending?.cancel()
        pending = null
    }
}
