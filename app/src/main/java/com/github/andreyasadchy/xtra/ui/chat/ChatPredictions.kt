package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.util.Log
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.model.chat.PredictionBetState
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.chat.GqlPredictionParser
import com.github.andreyasadchy.xtra.util.chat.GqlPredictionSnapshot
import com.github.andreyasadchy.xtra.util.chat.PredictionCache
import com.github.andreyasadchy.xtra.util.chat.PredictionDismissalPolicy
import com.github.andreyasadchy.xtra.util.chat.PredictionState
import com.github.andreyasadchy.xtra.util.chat.PredictionStateStore
import com.github.andreyasadchy.xtra.util.chat.PubSubUtils
import com.github.andreyasadchy.xtra.util.chat.ViewerParticipationCache
import com.github.andreyasadchy.xtra.util.chat.chooseGqlPredictionSnapshot
import com.github.andreyasadchy.xtra.util.chat.hasUsableOutcomeSet
import com.github.andreyasadchy.xtra.util.chat.shouldLoadAnonymousPredictionSnapshot
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class ChatPredictions(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
    private val scope: CoroutineScope,
    private val channelId: () -> String?,
    private val channelLogin: () -> String?,
    private val sessionToken: () -> Long,
    private val broadcastId: () -> String?,
    private val markHappeningNowNew: (String) -> Unit,
    private val recordHappeningNowPredictionResult: (Prediction) -> Unit,
) {
    private val activeChannelId get() = channelId()
    private val activeChannelLogin get() = channelLogin()
    private val predictionSessionToken get() = sessionToken()
    private val streamId get() = broadcastId()

    private var predictionSnapshotJob: Job? = null
    private var predictionTimeoutJob: Job? = null
    private var predictionTimeoutPredictionId: String? = null
    val prediction = MutableStateFlow<Prediction?>(null)
    /** The latest prediction that is still ongoing, including LOCKED. */
    val ongoingPrediction = MutableStateFlow<Prediction?>(null)
    /** The ongoing prediction only while its betting window is open. */
    val bettablePrediction = MutableStateFlow<Prediction?>(null)
    private val predictionStateStore = PredictionStateStore()
    private val predictionCountdown = ChatPredictionCountdown(
        scope, predictionStateStore, ::transitionPredictionToLocked,
    )
    val predictionSecondsLeft = predictionCountdown.predictionSecondsLeft
    val betState = MutableStateFlow(PredictionBetState())

    fun cancelSnapshot() {
        predictionSnapshotJob?.cancel()
        predictionSnapshotJob = null
    }

    fun restore(cached: Prediction) = predictionStateStore.restore(cached, ::publishPrediction)

    fun reset() = predictionStateStore.reset(::clearPredictionState)

    fun updatePrediction(
        value: Prediction,
        sourceChannelId: String? = activeChannelId,
        sourceChannelLogin: String? = null,
        sourceSessionToken: Long? = null,
    ) {
        predictionStateStore.withLock {
            if ((sourceChannelId != null && sourceChannelId != activeChannelId) ||
                (sourceChannelLogin != null && sourceChannelLogin != activeChannelLogin) ||
                (sourceSessionToken != null && sourceSessionToken != predictionSessionToken)
            ) return@withLock
            predictionStateStore.update(
                incoming = value,
                normalize = PredictionState::normalizeLive,
                apply = ::publishPrediction,
            )
        }
    }

    private fun publishPrediction(value: Prediction) {
        val previousBettableId = bettablePrediction.value?.id

        restorePredictionBetState(value)
        prediction.value = value
        val ongoing = value.takeIf { PredictionState.isOngoing(it) }
        ongoingPrediction.value = ongoing
        bettablePrediction.value = value.takeIf { PredictionState.isBettingOpen(it) }

        val openId = bettablePrediction.value?.id?.takeIf { it.isNotBlank() }
        if (openId != null && openId != previousBettableId) {
            markHappeningNowNew(HappeningNowKeys.prediction(openId))
        }

        predictionCountdown.update(value)
        activeChannelId?.let { channelId ->
            PredictionCache.save(
                preferences = applicationContext.prefs(),
                channelId = channelId,
                prediction = value,
                broadcastId = streamId,
            )
        }
        if (PredictionState.isFinal(value)) {
            recordHappeningNowPredictionResult(value)
            schedulePredictionDismissal(value)
        } else {
            predictionTimeoutJob?.cancel()
            predictionTimeoutJob = null
            predictionTimeoutPredictionId = null
        }
    }

    private fun clearPredictionState() {
        betState.value = PredictionBetState()
        prediction.value = null
        ongoingPrediction.value = null
        bettablePrediction.value = null
        predictionCountdown.clear()
        predictionTimeoutJob?.cancel()
        predictionTimeoutJob = null
        predictionTimeoutPredictionId = null
    }

    fun predictionResultDurationMillis(): Long =
        PredictionDismissalPolicy.graceMillis(
            applicationContext.prefs().getString(C.CHAT_PREDICTIONS_RESULT_DURATION, null),
        )

    fun predictionResultEligibilityMillis(): Long =
        PredictionDismissalPolicy.eligibilityMillis(predictionResultDurationMillis())

    fun reschedulePredictionDismissal() {
        predictionStateStore.rescheduleFinal(
            cancel = {
                predictionTimeoutJob?.cancel()
                predictionTimeoutJob = null
                predictionTimeoutPredictionId = null
            },
            schedule = ::schedulePredictionDismissal,
        )
    }

    private fun schedulePredictionDismissal(value: Prediction) {
        val predictionId = value.id
        if (predictionId.isNullOrBlank()) return
        if (predictionTimeoutPredictionId == predictionId && predictionTimeoutJob?.isActive == true) return
        predictionTimeoutJob?.cancel()
        predictionTimeoutJob = null
        predictionTimeoutPredictionId = null
        val displayDurationMillis = predictionResultDurationMillis()
        val remaining = PredictionDismissalPolicy.dismissalDelayMillis(
            value.endedAt,
            graceMillis = displayDurationMillis,
        ) ?: return
        predictionTimeoutPredictionId = predictionId
        predictionTimeoutJob = scope.launch {
            delay(remaining)
            if (predictionResultDurationMillis() != displayDurationMillis) return@launch
            val cleared = predictionStateStore.clearIf(
                { current -> PredictionDismissalPolicy.shouldDismiss(current, predictionId) },
                ::clearPredictionState,
            )
            if (cleared) {
                val channelId = activeChannelId
                if (!channelId.isNullOrBlank()) {
                    PredictionCache.clear(applicationContext.prefs(), channelId)
                }
            }
        }
    }

    private fun restorePredictionBetState(prediction: Prediction) {
        if (!prediction.id.isNullOrBlank() && betState.value.predictionId == prediction.id) return
        val channelId = activeChannelId
        val userId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
        val stored = channelId?.let {
            ViewerParticipationCache.loadPredictionBet(
                preferences = applicationContext.prefs(),
                channelId = it,
                userId = userId,
                broadcastId = streamId,
            )
        }
        val restored = stored?.takeIf { it.predictionId == prediction.id }
        if (stored != null && restored == null && !channelId.isNullOrBlank()) {
            ViewerParticipationCache.clearPredictionBet(applicationContext.prefs(), channelId)
        }
        betState.value = restored?.let {
            PredictionBetState(
                predictionId = prediction.id,
                outcomeId = it.outcomeId,
                amount = it.amount,
            )
        } ?: PredictionBetState(predictionId = prediction.id)
    }

    private fun transitionPredictionToLocked(current: Prediction?) {
        current ?: return
        if (!PredictionState.isOngoing(current) || PredictionState.status(current) != "ACTIVE") return
        updatePrediction(
            current.copy(
                status = "LOCKED",
                observedAt = System.currentTimeMillis(),
            ),
        )
    }

    fun loadLatestPrediction(
        networkLibrary: String?,
        headers: Map<String, String>,
        channelId: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val body = helixRepository.getPredictions(networkLibrary, headers, channelId)
                val event = body?.let { response ->
                    JSONObject(response).optJSONArray("data")?.optJSONObject(0)
                }
                val current = event?.let { PubSubUtils.onPredictionUpdate(JSONObject().put("event", it)) }
                if (current != null && activeChannelId == channelId) {
                    updatePrediction(current, sourceChannelId = channelId)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Hermes remains the live path; a snapshot failure is harmless.
            }
        }
    }

    fun loadCurrentPredictionSnapshot(
        networkLibrary: String?,
        channelLogin: String,
        channelId: String?,
        sessionToken: Long,
    ) {
        if (sessionToken != predictionSessionToken || activeChannelLogin != channelLogin) return
        predictionSnapshotJob?.cancel()
        val authenticatedHeaders = TwitchApiHelper.getWebGQLHeaders(applicationContext, includeToken = true)
        predictionSnapshotJob = scope.launch(Dispatchers.IO) {
            try {
                val snapshotRequestedAt = System.currentTimeMillis()
                val resultEligibilityMillis = predictionResultEligibilityMillis()
                val authenticatedSnapshot = GqlPredictionParser.parse(
                    graphQLRepository.loadChannelPointsPredictionContext(
                        networkLibrary,
                        authenticatedHeaders,
                        channelLogin,
                    ),
                    snapshotRequestedAt,
                    resultEligibilityMillis,
                )
                logPredictionSnapshot("gql-authenticated", authenticatedSnapshot)
                var snapshot = authenticatedSnapshot
                val shouldTryAnonymous = shouldLoadAnonymousPredictionSnapshot(authenticatedSnapshot)
                if (shouldTryAnonymous &&
                    !authenticatedHeaders[C.HEADER_TOKEN].isNullOrBlank()
                ) {
                    val anonymousSnapshot = GqlPredictionParser.parse(
                        graphQLRepository.loadChannelPointsPredictionContext(
                            networkLibrary,
                            TwitchApiHelper.getWebGQLHeaders(applicationContext, includeToken = false),
                            channelLogin,
                        ),
                        snapshotRequestedAt,
                        resultEligibilityMillis,
                    )
                    logPredictionSnapshot("gql-anonymous", anonymousSnapshot)
                    snapshot = chooseGqlPredictionSnapshot(authenticatedSnapshot, anonymousSnapshot)
                }
                logPredictionSnapshot("gql-selected", snapshot)
                if (sessionToken != predictionSessionToken || activeChannelLogin != channelLogin || snapshot == null) {
                    return@launch
                }
                val prediction = snapshot.prediction
                if (prediction != null && snapshot.hasUsableOutcomeSet()) {
                    updatePrediction(
                        prediction,
                        sourceChannelId = channelId,
                        sourceChannelLogin = channelLogin,
                        sourceSessionToken = sessionToken,
                    )
                }
                if (snapshot.authoritative && !snapshot.hasActiveOrLockedPrediction) {
                    clearStalePrediction(channelId, channelLogin, sessionToken, snapshotRequestedAt)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Hermes remains the primary live path; a snapshot failure is harmless.
            }
        }
    }

    private fun logPredictionSnapshot(source: String, snapshot: GqlPredictionSnapshot?) {
        if (!BuildConfig.DEBUG) return
        val prediction = snapshot?.prediction
        val outcomes = prediction?.outcomes
        val outcomeDetails = outcomes?.joinToString(prefix = "[", postfix = "]") { outcome ->
            "{id=${outcome.id},color=${outcome.color},badge=${outcome.badgeSetId}/${outcome.badgeVersion}}"
        } ?: "unknown"
        Log.d(
            "PredictionSnapshot",
            "[DEBUG-PREDICTION] source=$source id=${prediction?.id} status=${prediction?.status} " +
                "outcomeCount=${outcomes?.size ?: "unknown"} authoritative=${snapshot?.authoritative} " +
                "activeOrLocked=${snapshot?.hasActiveOrLockedPrediction} outcomes=$outcomeDetails",
        )
    }

    private fun clearStalePrediction(
        channelId: String?,
        channelLogin: String,
        sessionToken: Long,
        notAfter: Long,
    ) {
        val resultDurationMillis = predictionResultDurationMillis()
        val cleared = predictionStateStore.clearIf(
            {
                sessionToken == predictionSessionToken &&
                        channelLogin == activeChannelLogin &&
                        ((PredictionState.isOngoing(it) &&
                                (it.observedAt == null || it.observedAt <= notAfter)) ||
                                PredictionState.isFinal(it) &&
                                    !PredictionDismissalPolicy.isNever(resultDurationMillis) &&
                                    !PredictionState.isFreshFinalForDisplay(it, graceMillis = resultDurationMillis))
            },
            ::clearPredictionState,
        )
        if (cleared && !channelId.isNullOrBlank() && activeChannelId == channelId) {
            PredictionCache.clear(applicationContext.prefs(), channelId)
        }
    }
}
