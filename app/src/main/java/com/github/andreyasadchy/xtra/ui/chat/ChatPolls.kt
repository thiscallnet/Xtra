package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.PollVoteState
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.ui.chat.ChatViewModel.PollVoteResult
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.chat.PollCache
import com.github.andreyasadchy.xtra.util.chat.PollState
import com.github.andreyasadchy.xtra.util.chat.ViewerParticipationCache
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class ChatPolls(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val scope: CoroutineScope,
    private val channelIdProvider: () -> String?,
    private val markHappeningNowNew: (String) -> Unit,
) {
    private val activeChannelId: String? get() = channelIdProvider()
    private var latestPoll: Poll? = null
    private var pollTimerJob: Job? = null
    private var pollTimeoutJob: Job? = null
    private var pollTimeoutPollId: String? = null
    private var pollVoteJob: Job? = null
    val poll = MutableStateFlow<Poll?>(null)
    val activePoll = MutableStateFlow<Poll?>(null)
    val pollSecondsLeft = MutableStateFlow<Int?>(null)
    private val _pollVoteState = MutableStateFlow(PollVoteState())
    val pollVoteState: StateFlow<PollVoteState> = _pollVoteState
    private val pollVoteEvents = Channel<PollVoteResult>(Channel.BUFFERED)
    val pollVoteResults: Flow<PollVoteResult> = pollVoteEvents.receiveAsFlow()

    fun restore(channelId: String) {
        PollCache.load(applicationContext.prefs(), channelId)?.let { cached ->
            latestPoll = cached
            val dismissed = PollCache.isDismissed(applicationContext.prefs(), channelId, cached.id)
            restorePollVoteState(cached, restoreConfirmed = !dismissed && PollState.isActive(cached))
            if (!dismissed && PollState.isActive(cached)) {
                poll.value = cached
                activePoll.value = cached
                updatePollTimer(cached)
            } else if (dismissed) {
                clearPollParticipation(cached.id)
            }
        }
    }

    fun reset() {
        clearPollPresentation()
        latestPoll = null
        pollTimeoutJob?.cancel()
        pollTimeoutJob = null
        pollTimeoutPollId = null
        pollVoteJob?.cancel()
        pollVoteJob = null
        _pollVoteState.value = PollVoteState()
    }

    fun updatePoll(value: Poll) {
        val previousId = latestPoll?.id
        val merged = PollState.merge(latestPoll, value) ?: return
        latestPoll = merged
        if (PollState.isActive(merged) &&
            !merged.id.isNullOrBlank() &&
            merged.id != previousId
        ) {
            markHappeningNowNew(HappeningNowKeys.poll(merged.id!!))
        }
        if (merged.id != previousId) {
            restorePollVoteState(merged, restoreConfirmed = PollState.isActive(merged))
            pollTimeoutJob?.cancel()
            pollTimeoutJob = null
            pollTimeoutPollId = null
        }
        activeChannelId?.let { channelId ->
            PollCache.save(applicationContext.prefs(), channelId, merged)
        }
        if (activeChannelId?.let { channelId -> PollCache.isDismissed(applicationContext.prefs(), channelId, merged.id) } == true) {
            clearPollParticipation(merged.id)
            clearPollPresentation()
            return
        }
        if (PollState.isActive(merged)) {
            poll.value = merged
            activePoll.value = merged
            pollTimeoutJob?.cancel()
            pollTimeoutJob = null
            pollTimeoutPollId = null
            updatePollTimer(merged)
        } else if (PollState.isTerminal(merged)) {
            poll.value = merged
            activePoll.value = null
            pollSecondsLeft.value = null
            pollTimerJob?.cancel()
            pollTimerJob = null
            schedulePollDismissal(merged.id)
        } else {
            clearPollPresentation()
        }
    }

    private fun updatePollTimer(value: Poll) {
        pollTimerJob?.cancel()
        pollTimerJob = null
        val remaining = when {
            value.endsAt != null -> (value.endsAt - System.currentTimeMillis()).coerceAtLeast(0L)
            else -> value.remainingMilliseconds
        }
        if (remaining == null) {
            pollSecondsLeft.value = null
            return
        }
        if (!PollState.isActive(value)) {
            if (latestPoll?.id == value.id) {
                clearPollPresentation()
            }
            return
        }
        val pollId = value.id
        val seconds = (remaining / 1000L).toInt().coerceAtLeast(0)
        pollSecondsLeft.value = seconds
        if (seconds > 0 && !pollId.isNullOrBlank()) {
            pollTimerJob = scope.launch {
                var current = seconds
                while (isActive && latestPoll?.id == pollId) {
                    if (current <= 0 || !PollState.isActive(latestPoll)) {
                        if (latestPoll?.id == pollId) {
                            clearPollPresentation()
                        }
                        return@launch
                    }
                    pollSecondsLeft.value = current
                    delay(1_000L)
                    current = (current - 1).coerceAtLeast(0)
                }
            }
        } else {
            clearPollPresentation()
        }
    }

    private fun clearPollPresentation() {
        pollTimerJob?.cancel()
        pollTimerJob = null
        poll.value = null
        activePoll.value = null
        pollSecondsLeft.value = null
    }

    private fun restorePollVoteState(poll: Poll, restoreConfirmed: Boolean) {
        val channelId = activeChannelId
        val userId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
        val stored = channelId?.let {
            ViewerParticipationCache.loadPollVote(
                preferences = applicationContext.prefs(),
                channelId = it,
                userId = userId,
            )
        }
        val restored = stored?.takeIf { restoreConfirmed && it.pollId == poll.id }
        if (stored != null && restored == null && !channelId.isNullOrBlank()) {
            ViewerParticipationCache.clearPollVote(applicationContext.prefs(), channelId)
        }
        _pollVoteState.value = restored?.let {
            PollVoteState(
                pollId = poll.id,
                selectedChoiceId = it.choiceId,
            )
        } ?: PollVoteState(pollId = poll.id)
    }

    private fun clearPollParticipation(pollId: String?) {
        val channelId = activeChannelId
        if (!channelId.isNullOrBlank()) {
            ViewerParticipationCache.clearPollVote(applicationContext.prefs(), channelId)
        }
        if (_pollVoteState.value.pollId == pollId) {
            _pollVoteState.value = PollVoteState()
        }
    }

    fun canVotePoll(): Boolean {
        val current = activePoll.value ?: return false
        val pollId = current.id
        val userId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
        val token = TwitchApiHelper.getGQLHeaders(applicationContext, true)[C.HEADER_TOKEN]
        val state = _pollVoteState.value
        return PollState.isActive(current) &&
                !pollId.isNullOrBlank() &&
                !userId.isNullOrBlank() &&
                !token.isNullOrBlank() &&
                state.pollId == pollId &&
                !state.inFlight &&
                state.selectedChoiceId.isNullOrBlank()
    }

    fun votePoll(choiceId: String) {
        val current = activePoll.value ?: return
        val pollId = current.id
        val userId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
        if (!PollState.isActive(current) ||
            pollId.isNullOrBlank() ||
            userId.isNullOrBlank() ||
            choiceId.isBlank() ||
            current.choices.orEmpty().none { it.id == choiceId } ||
            !canVotePoll()
        ) {
            return
        }

        val channelId = activeChannelId
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val headers = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        _pollVoteState.value = PollVoteState(
            pollId = pollId,
            pendingChoiceId = choiceId,
            inFlight = true,
        )
        pollVoteJob?.cancel()
        pollVoteJob = scope.launch(Dispatchers.IO) {
            try {
                val response = graphQLRepository.voteInPoll(
                    networkLibrary = networkLibrary,
                    headers = headers,
                    pollId = pollId,
                    choiceId = choiceId,
                    userId = userId,
                )
                val errorMessage = response.errors?.firstOrNull()?.let {
                    it.message ?: it.code()
                } ?: response.data?.errorCode()
                val success = response.errors.isNullOrEmpty() &&
                        response.data?.hasPayload() == true &&
                        response.data.hasError() == false
                if (activeChannelId == channelId && _pollVoteState.value.pollId == pollId) {
                    _pollVoteState.value = if (success) {
                        channelId?.let { currentChannelId ->
                            ViewerParticipationCache.savePollVote(
                                preferences = applicationContext.prefs(),
                                channelId = currentChannelId,
                                pollId = pollId,
                                choiceId = choiceId,
                                userId = userId,
                            )
                        }
                        PollVoteState(
                            pollId = pollId,
                            selectedChoiceId = choiceId,
                        )
                    } else {
                        _pollVoteState.value.copy(
                            pendingChoiceId = null,
                            inFlight = false,
                            error = errorMessage ?: "Twitch rejected the poll vote",
                        )
                    }
                    pollVoteEvents.send(
                        PollVoteResult(
                            success = success,
                            message = if (success) null else errorMessage ?: "Twitch rejected the poll vote",
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeChannelId == channelId && _pollVoteState.value.pollId == pollId) {
                    val message = e.message ?: "Poll vote request failed"
                    _pollVoteState.value = _pollVoteState.value.copy(
                        pendingChoiceId = null,
                        inFlight = false,
                        error = message,
                    )
                    pollVoteEvents.send(PollVoteResult(success = false, message = message))
                }
            }
        }
    }

    private fun schedulePollDismissal(pollId: String?) {
        if (pollId.isNullOrBlank()) return
        if (pollTimeoutPollId == pollId && pollTimeoutJob?.isActive == true) return
        pollTimeoutJob?.cancel()
        pollTimeoutPollId = pollId
        pollTimeoutJob = scope.launch {
            delay(20_000L)
            if (latestPoll?.id == pollId && PollState.isTerminal(latestPoll)) {
                dismissPoll()
            }
        }
    }

    fun dismissPoll() {
        val pollId = latestPoll?.id ?: poll.value?.id
        val channelId = activeChannelId
        if (!pollId.isNullOrBlank() && !channelId.isNullOrBlank()) {
            PollCache.dismiss(applicationContext.prefs(), channelId, pollId)
            ViewerParticipationCache.clearPollVote(applicationContext.prefs(), channelId)
        }
        pollTimeoutJob?.cancel()
        pollTimeoutJob = null
        pollTimeoutPollId = null
        _pollVoteState.value = PollVoteState()
        clearPollPresentation()
    }
}
