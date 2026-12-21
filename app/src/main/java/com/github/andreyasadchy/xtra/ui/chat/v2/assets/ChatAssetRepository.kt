package com.github.andreyasadchy.xtra.ui.chat.v2.assets

import android.os.SystemClock
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensionsResolver
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.LinkedHashMap

internal val ChatAssetKey.isSevenTvPreview: Boolean
    get() = value.startsWith("https://cdn.7tv.app/emote/") && value.endsWith("_static.webp")

/** Bounded async cache. A request can only invalidate interested attached views. */
class ChatAssetRepository(
    private val scope: CoroutineScope,
    private val loader: ChatAssetLoader,
    private val maxEntries: Int = 512,
    private val maxConcurrentLoads: Int = 8,
    /** Bulk assets (picker emoji) load in their own lane so they cannot starve chat emotes. */
    private val isBulkAsset: (ChatAssetKey) -> Boolean = { false },
    private val maxConcurrentBulkLoads: Int = 6,
    /** Prefetched-but-unobserved requests allowed to wait; the oldest are dropped first. */
    private val maxQueuedPrefetch: Int = 16,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private val repositoryJob: Job? = scope.coroutineContext[Job]
    private val states = LinkedHashMap<ChatAssetKey, ChatAssetState>(maxEntries, .75f, true)
    private val listeners = HashMap<ChatAssetKey, MutableSet<() -> Unit>>()
    // Updated under the repository lock. Attaching a row must not scan the whole LRU per asset.
    private var observerCount = 0
    private var decodedCount = 0
    private val retryJobs = HashMap<ChatAssetKey, Job>()
    private val loadJobs = HashMap<ChatAssetKey, Job>()
    /** Loads that have acquired a permit and are inside the loader. */
    private val activeLoads = HashSet<ChatAssetKey>()
    private val loadPermits = Semaphore(maxConcurrentLoads.coerceAtLeast(1))
    private val bulkLoadPermits = Semaphore(maxConcurrentBulkLoads.coerceAtLeast(1))
    // A long animation backlog must never block tiny subscriber badges or first frames.
    private val badgePermits = Semaphore(4)
    private val previewPermits = Semaphore(4)

    private fun permits(key: ChatAssetKey) = when {
        isBulkAsset(key) -> bulkLoadPermits
        key.value.startsWith("https://static-cdn.jtvnw.net/badges/") ||
            key.value.startsWith("https://cdn.7tv.app/badge/") -> badgePermits
        key.isSevenTvPreview -> previewPermits
        else -> loadPermits
    }

    private val queuedPrefetch = LinkedHashSet<ChatAssetKey>()
    private val _changes = MutableStateFlow<ChatAssetKey?>(null)
    val changes: StateFlow<ChatAssetKey?> = _changes.asStateFlow()

    @Synchronized fun peek(key: ChatAssetKey): ChatAssetState = states[key] ?: ChatAssetState.Missing

    @Synchronized internal fun cachedStateCount(): Int = states.size
    @Synchronized internal fun observerCount(key: ChatAssetKey): Int = listeners[key]?.size ?: 0

    /** Warms shareable assets without attaching work to a transient RecyclerView row. */
    fun prefetch(keys: Iterable<ChatAssetKey>) {
        keys.asSequence().distinct().forEach { key ->
            val shouldRequest = synchronized(this) {
                if (states.containsKey(key)) {
                    false
                } else {
                    states[key] = ChatAssetState.Missing
                    trimCacheLocked()
                    updateDiagnosticsLocked()
                    true
                }
            }
            if (shouldRequest) {
                synchronized(this) { queuedPrefetch += key }
                request(key)
            }
        }
        dropStalePrefetch()
    }

    /** Fast scrolling must not leave a long queue of rows nobody can see anymore. */
    private fun dropStalePrefetch() {
        val dropped = ArrayList<Job>()
        synchronized(this) {
            val iterator = queuedPrefetch.iterator()
            while (iterator.hasNext()) {
                val key = iterator.next()
                if (states[key] != ChatAssetState.Loading || !listeners[key].isNullOrEmpty() || key in activeLoads) {
                    iterator.remove()
                }
            }
            val excess = queuedPrefetch.size - maxQueuedPrefetch
            if (excess > 0) {
                queuedPrefetch.take(excess).forEach { key ->
                    queuedPrefetch -= key
                    loadJobs.remove(key)?.let(dropped::add)
                    states.remove(key)
                }
                updateDiagnosticsLocked()
            }
        }
        dropped.forEach { it.cancel() }
    }

    fun observe(key: ChatAssetKey, listener: () -> Unit) {
        val readyImage = synchronized(this) {
            if (listeners.getOrPut(key) { LinkedHashSet() }.add(listener)) observerCount++
            val current = states[key]
            if (current == null) states[key] = ChatAssetState.Missing
            trimCacheLocked()
            updateDiagnosticsLocked()
            (current as? ChatAssetState.Ready)?.image
        }
        if (readyImage == null) return request(key)
        readyImage.intrinsicDimensions()?.let { dimensions ->
            ChatAssetDimensionsResolver.recordDecoded(key, dimensions.width, dimensions.height)
        }
    }

    fun removeObserver(key: ChatAssetKey, listener: () -> Unit) {
        var loadJob: Job? = null
        synchronized(this) {
            if (listeners[key]?.remove(listener) == true) observerCount--
            if (listeners[key].isNullOrEmpty()) {
                listeners.remove(key)
                retryJobs.remove(key)?.cancel()
                // RecyclerView can briefly recycle the last row using this asset while a
                // batched publication is being applied. Keep an already-started request alive
                // so the next bind can reuse its result; queued work is still canceled promptly.
                if (key !in activeLoads) {
                    loadJob = loadJobs.remove(key)
                    if (states[key] is ChatAssetState.Loading) states.remove(key)
                }
                if ((states[key] as? ChatAssetState.Ready)?.image?.evictWhenUnobserved() == true) {
                    if (states.remove(key).holdsDecodedHandle()) decodedCount--
                }
            }
            trimCacheLocked()
            updateDiagnosticsLocked()
        }
        loadJob?.cancel()
    }

    /** Catalog revisions can make a previous negative result valid again. */
    fun invalidate(keys: Set<ChatAssetKey>) {
        val interested = synchronized(this) {
            keys.forEach { key -> if (states[key] is ChatAssetState.Failed) states.remove(key) }
            trimCacheLocked()
            updateDiagnosticsLocked()
            keys.filter { !listeners[it].isNullOrEmpty() }
        }
        interested.forEach(::request)
    }

    private fun request(key: ChatAssetKey) {
        val now = nowMs()
        val loadJob = synchronized(this) {
            val attempt = when (val state = states[key]) {
                is ChatAssetState.Ready, ChatAssetState.Loading -> return
                is ChatAssetState.Failed if state.nextRetryAtMs > now -> {
                    scheduleRetry(key, state.nextRetryAtMs - now)
                    return
                }
                is ChatAssetState.Failed -> state.attempts + 1
                ChatAssetState.Missing, null -> 1
            }.also { states[key] = ChatAssetState.Loading }
            scope.launch(start = CoroutineStart.LAZY) {
                val currentJob = coroutineContext[Job]
                try {
                    var completedAt: Long
                    val state = try {
                        val loaded = permits(key).withPermit {
                            synchronized(this@ChatAssetRepository) { activeLoads += key }
                            try {
                                loader.load(key)
                            } finally {
                                synchronized(this@ChatAssetRepository) { activeLoads -= key }
                            }
                        }
                        loaded?.intrinsicDimensions()?.let { dimensions ->
                            ChatAssetDimensionsResolver.recordDecoded(key, dimensions.width, dimensions.height)
                        }
                        completedAt = nowMs()
                        loaded?.let(ChatAssetState::Ready)
                            ?: ChatAssetState.Failed(completedAt + retryDelay(attempt), attempt)
                    } catch (e: CancellationException) {
                        // A loader-local timeout is retryable while the repository is alive. A
                        // load canceled after its last observer disappears is discarded instead.
                        val stillObserved = synchronized(this@ChatAssetRepository) {
                            !listeners[key].isNullOrEmpty()
                        }
                        if (repositoryJob?.isActive == false) throw e
                        if (!stillObserved) {
                            synchronized(this@ChatAssetRepository) {
                                if (
                                    loadJobs[key] === currentJob &&
                                    listeners[key].isNullOrEmpty() &&
                                    states[key] is ChatAssetState.Loading
                                ) {
                                    states.remove(key)
                                }
                            }
                            return@launch
                        }
                        completedAt = nowMs()
                        ChatAssetState.Failed(completedAt + retryDelay(attempt), attempt)
                    } catch (e: ChatAssetLoadException) {
                        completedAt = nowMs()
                        if (e.statusCode == 400 || e.statusCode == 404 || e.statusCode == 410) {
                            ChatAssetState.Failed(completedAt + 5 * 60_000L, attempt, completedAt + 5 * 60_000L)
                        } else ChatAssetState.Failed(completedAt + retryDelay(attempt), attempt)
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        completedAt = nowMs()
                        ChatAssetState.Failed(completedAt + retryDelay(attempt), attempt)
                    }
                    val callbacks = synchronized(this@ChatAssetRepository) {
                        if (loadJobs[key] !== currentJob) null else {
                            val observers = listeners[key]?.toList().orEmpty()
                            if (
                                observers.isEmpty() &&
                                (state as? ChatAssetState.Ready)?.image?.evictWhenUnobserved() == true
                            ) {
                                // Do not retain a non-shareable decoded handle after a transient
                                // observer disappears while its request is completing.
                                states.remove(key)
                            } else {
                                states[key] = state
                                if (state.holdsDecodedHandle()) decodedCount++
                            }
                            retryJobs.remove(key)
                            trimCacheLocked()
                            updateDiagnosticsLocked()
                            observers
                        }
                    } ?: return@launch
                    _changes.value = key
                    callbacks.forEach { it() }
                    if (state is ChatAssetState.Failed) scheduleRetry(key, state.nextRetryAtMs - nowMs())
                } finally {
                    synchronized(this@ChatAssetRepository) {
                        if (loadJobs[key] === currentJob) {
                            loadJobs.remove(key)
                            updateDiagnosticsLocked()
                        }
                    }
                }
            }.also {
                loadJobs[key] = it
                updateDiagnosticsLocked()
            }
        }
        if (!loadJob.start()) {
            synchronized(this) {
                if (loadJobs[key] === loadJob) {
                    loadJobs.remove(key)
                    if (listeners[key].isNullOrEmpty() && states[key] is ChatAssetState.Loading) {
                        states.remove(key)
                    }
                    updateDiagnosticsLocked()
                }
            }
        }
    }

    /** Reopens a Ready state if Coil evicted the decoded value before this row needed a drawable. */
    internal fun retryIfDrawableUnavailable(key: ChatAssetKey) {
        val shouldRequest = synchronized(this) {
            if (listeners[key].isNullOrEmpty() || states[key] !is ChatAssetState.Ready) {
                false
            } else {
                if (states.put(key, ChatAssetState.Missing).holdsDecodedHandle()) decodedCount--
                updateDiagnosticsLocked()
                true
            }
        }
        if (shouldRequest) request(key)
    }

    private fun scheduleRetry(key: ChatAssetKey, delayMs: Long) {
        synchronized(this) {
            if (listeners[key].isNullOrEmpty() || retryJobs[key]?.isActive == true) return
            retryJobs[key] = scope.launch {
                wait(delayMs.coerceAtLeast(0L))
                request(key)
            }
        }
    }

    private fun retryDelay(attempt: Int): Long = when (attempt) {
        1 -> 1_000L
        2 -> 3_000L
        3 -> 10_000L
        4 -> 30_000L
        else -> 60_000L
    }

    private fun trimCacheLocked() {
        if (states.size <= maxEntries) return
        val iterator = states.entries.iterator()
        while (states.size > maxEntries && iterator.hasNext()) {
            val entry = iterator.next()
            if (listeners[entry.key].isNullOrEmpty() && entry.value !is ChatAssetState.Loading) {
                if (entry.value.holdsDecodedHandle()) decodedCount--
                iterator.remove()
            }
        }
    }

    private fun ChatAssetState?.holdsDecodedHandle() =
        BuildConfig.PERF_DIAGNOSTICS && (this as? ChatAssetState.Ready)?.image?.holdsDecodedImage() == true

    private fun updateDiagnosticsLocked() {
        if (!BuildConfig.PERF_DIAGNOSTICS) return
        ChatRenderDiagnostics.setAssetRepositoryState(
            activeObservers = observerCount,
            inFlightLoads = loadJobs.size,
            cachedStates = states.size,
            decodedHandles = decodedCount,
        )
    }
}
