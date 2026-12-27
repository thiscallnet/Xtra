package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.Duration.Companion.milliseconds

class ChatReplayManagerLocal(
    private val createdAt: Long?,
    private var getCurrentPosition: () -> Long?,
    private var getCurrentSpeed: () -> Float?,
    private val coroutineScope: CoroutineScope,
    private val listener: ChatReplayManager.Listener,
) {
    private var liveMessages: List<ChatMessage>? = null
    private var messages: List<VideoChatMessage>? = null
    private var startTime = 0L
    private var index: ReplayIndex? = null
    private var next = 0
    private var pendingPosition = 0L
    private var started = false
    private var loadGeneration = 0L
    private var loadJob: Job? = null
    private var messageJob: Job? = null
    private var lastCheckedPosition = 0L
    private var playbackSpeed: Float? = null
    var isActive = true

    fun setMessages(newLiveMessages: List<ChatMessage>, newMessages: List<VideoChatMessage>, newStartTime: Long) {
        index = null
        liveMessages = newLiveMessages.takeIf { it.isNotEmpty() }
        messages = newMessages
        startTime = if (liveMessages != null) {
            createdAt?.let { newStartTime - it } ?: 0L
        } else newStartTime
        if (started) {
            start()
        }
    }

    fun startLoad() {
        if (!started) {
            started = true
            if (!liveMessages.isNullOrEmpty() || !messages.isNullOrEmpty()) {
                start()
            }
        }
    }

    fun start() {
        if (!isActive) return
        loadJob?.cancel()
        messageJob?.cancel()
        val currentPosition = getCurrentPosition() ?: 0
        lastCheckedPosition = currentPosition
        playbackSpeed = getCurrentSpeed()
        load(currentPosition + startTime)
    }

    fun stop() {
        loadGeneration++
        loadJob?.cancel()
        messageJob?.cancel()
        isActive = false
    }

    private fun load(position: Long) {
        if (!isActive) return
        pendingPosition = position
        if (index == null && loadJob?.isActive == true) return
        loadJob?.cancel()
        messageJob?.cancel()
        val generation = ++loadGeneration
        val live = liveMessages
        val replay = messages.orEmpty()
        loadJob = coroutineScope.launch {
            listener.clearMessages()
            val offsets = index ?: withContext(Dispatchers.Default) {
                ReplayIndex(live?.size ?: replay.size) { i ->
                    if (live != null) {
                        createdAt?.let { live[i].timestamp?.minus(it) }
                    } else replay[i].playbackOffsetMs(createdAt)
                }
            }
            if (generation != loadGeneration) return@launch
            index = offsets
            next = if (pendingPosition == 0L) 0 else offsets.contextStart(pendingPosition)
            startJob()
        }
    }

    private fun startJob() {
        val offsets = index ?: return
        messageJob = coroutineScope.launch {
            while (isActive && next < offsets.size) {
                val position = getCurrentPosition() ?: lastCheckedPosition
                lastCheckedPosition = position
                val wait = offsets.time(next) - (position + startTime)
                if (wait > 0) {
                    delay((wait / (playbackSpeed ?: 1f)).toLong().coerceAtLeast(1).milliseconds)
                    continue
                }
                val row = offsets.row(next)
                listener.onReplayMessage(
                    liveMessages?.get(row) ?: messages!!.get(row).asReplayMessage(createdAt),
                    offsets.time(next) - startTime,
                )
                currentCoroutineContext().ensureActive()
                next++
            }
        }
    }

    fun updatePosition(position: Long) {
        if (isActive && started && (!liveMessages.isNullOrEmpty() || !messages.isNullOrEmpty()) && lastCheckedPosition != position) {
            val destination = position + startTime
            val offsets = index
            if (offsets == null || position - lastCheckedPosition !in 0..20000 || offsets.contextStart(destination) > next) {
                load(destination)
            } else {
                messageJob?.cancel()
                startJob()
            }
            lastCheckedPosition = position
        }
    }

    fun updateSpeed(speed: Float) {
        if (isActive && started && (!liveMessages.isNullOrEmpty() || !messages.isNullOrEmpty()) && playbackSpeed != speed) {
            playbackSpeed = speed
            messageJob?.cancel()
            startJob()
        }
    }

    fun rebindPositionProviders(
        getCurrentPosition: () -> Long?,
        getCurrentSpeed: () -> Float?,
    ) {
        this.getCurrentPosition = getCurrentPosition
        this.getCurrentSpeed = getCurrentSpeed
        if (started && isActive) {
            messageJob?.cancel()
            startJob()
        }
    }
}

/** Parse timestamps once per file. Keep original order for messages with the same offset. */
internal class ReplayIndex(count: Int, offset: (Int) -> Long?) {
    private val times = LongArray(count) { offset(it) ?: Long.MAX_VALUE }
    private val order: IntArray?
    val size: Int

    init {
        var previous = Long.MIN_VALUE
        var playable = 0
        var inverted = false
        var hasGaps = false
        for (i in times.indices) {
            val time = times[i]
            if (time == Long.MAX_VALUE) continue
            if (i != playable) hasGaps = true
            if (time < previous) inverted = true
            previous = time
            playable++
        }
        size = playable
        order = when {
            inverted -> times.indices.sortedBy { times[it] }.toIntArray()
            hasGaps -> {
                // Untimed reply rows sort last. Preserve file order in both groups.
                val rows = IntArray(count)
                var timed = 0
                var missing = size
                for (i in times.indices) {
                    if (times[i] == Long.MAX_VALUE) rows[missing++] = i else rows[timed++] = i
                }
                rows
            }
            else -> null
        }
    }

    fun row(i: Int) = order?.get(i) ?: i
    fun time(i: Int) = times[row(i)]

    fun contextStart(position: Long): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (time(mid) <= position) low = mid + 1 else high = mid
        }
        return (low - REPLAY_CONTEXT_ROWS).coerceAtLeast(0)
    }
}
