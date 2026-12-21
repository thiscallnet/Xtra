package com.github.andreyasadchy.xtra.ui.following.overview

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shares one read within a refresh, including a null result. Cancellation leaves it retryable. */
internal class RefreshRead<T>(private val load: suspend () -> T) {
    private val mutex = Mutex()
    private var result: Result<T>? = null

    suspend fun get(): T = mutex.withLock {
        val existing = result
        if (existing != null) existing.getOrThrow()
        else load().also { result = Result.success(it) }
    }
}
