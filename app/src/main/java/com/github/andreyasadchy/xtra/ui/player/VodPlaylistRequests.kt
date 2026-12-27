package com.github.andreyasadchy.xtra.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow

// Main-thread only. Initial loads can survive view recreation. A refresh belongs
// to one failed controller/item and must still match when the observer resumes.
internal class VodPlaylistRequests {
    class Request(val position: Long?, val refresh: Boolean)
    class Response(val request: Request, val result: Result<Pair<String, List<String>>>)

    val result = MutableStateFlow<Response?>(null)
    private var current: Request? = null
    private var stillFailed: (() -> Boolean)? = null

    fun begin(position: Long?, guard: (() -> Boolean)?): Request {
        result.value = null
        stillFailed = guard
        return Request(position, guard != null).also { current = it }
    }

    suspend fun load(request: Request, fetch: suspend () -> Pair<String, List<String>>) {
        val response = try {
            Result.success(fetch())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
        if (request === current) result.value = Response(request, response)
    }

    fun accepts(request: Request) = current === request && stillFailed?.invoke() != false

    fun retryGuard(request: Request) = stillFailed.takeIf { request === current }

    fun detach() {
        if (current?.refresh == true) {
            current = null
            stillFailed = null
            result.value = null
        }
    }
}
