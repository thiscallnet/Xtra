package com.github.andreyasadchy.xtra.ui.chat.v2

import androidx.fragment.app.Fragment
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.PollVoteState
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.model.chat.PredictionBetState
import com.github.andreyasadchy.xtra.model.ui.ChannelPointReward
import com.github.andreyasadchy.xtra.model.ui.ChannelPoints
import com.github.andreyasadchy.xtra.model.ui.WatchStreak
import com.github.andreyasadchy.xtra.model.ui.WatchStreakReward
import com.github.andreyasadchy.xtra.ui.chat.ChannelPointsDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/** In-memory events only. No account or network operations in the debug preview. */
class PointsFixtureHost : Fragment(), ChannelPointsDialog.Listener {
    private val data by lazy { (requireActivity() as ChatEventFixtureActivity).fixtureHappeningNowState() }
    private val vote = MutableStateFlow(PollVoteState(pollId = "fixture-poll"))
    private val bet = MutableStateFlow(PredictionBetState(predictionId = "fixture-prediction-active"))
    var hide: (String) -> Unit = {}

    fun open(section: ChannelPointsDialog.Section, prediction: Prediction? = null) {
        ChannelPointsDialog.newInstance(section, prediction).show(childFragmentManager, ChannelPointsDialog.TAG)
    }

    private val wallet = MutableStateFlow(
        ChannelPoints(
            1_000_000,
            rewards = listOf(
                ChannelPointReward("1", "Hydrate", 420, backgroundColor = "#008b85"),
                ChannelPointReward("2", "Highlight My Message", 2000, backgroundColor = "#9147ff"),
                ChannelPointReward("3", "Choose an emote", 900, backgroundColor = "#d24b71"),
                ChannelPointReward("4", "Stretch", 500, backgroundColor = "#327ad6"),
            ),
            watchStreakRewards = listOf(WatchStreakReward(5, 500), WatchStreakReward(10, 1000)),
        ),
    )
    override fun channelPointsFlow() = wallet
    override fun watchStreakFlow() = MutableStateFlow(WatchStreak(7, 10, 1000))
    override fun pollFlow() = MutableStateFlow(data.activePoll)
    override fun activePollFlow() = pollFlow()
    override fun pollSecondsLeftFlow() = MutableStateFlow(90)
    private val prediction by lazy { MutableStateFlow(data.activePrediction) }
    private val ongoing by lazy { MutableStateFlow(data.activePrediction) }
    override fun predictionFlow() = prediction
    override fun ongoingPredictionFlow() = ongoing

    fun finishPrediction() {
        prediction.value = prediction.value?.copy(status = "RESOLVED", winningOutcomeId = "yes")
        ongoing.value = null
    }

    override fun predictionSecondsLeftFlow() = MutableStateFlow(72)
    override fun pollVoteStateFlow() = vote
    override fun predictionBetStateFlow() = bet
    override fun canVotePoll() = true
    override fun canBetPrediction() = true
    override fun votePoll(choiceId: String) { vote.value = vote.value.copy(selectedChoiceId = choiceId) }
    override fun hidePoll(id: String) = hide(id)
    override fun betPrediction(outcomeId: String, points: Int) {
        wallet.value = wallet.value.copy(balance = wallet.value.balance - points)
        bet.value = bet.value.copy(outcomeId = outcomeId, amount = (bet.value.amount ?: 0) + points)
    }
    override fun channelName() = "Mira"
    override fun channelEmotePickerItems() = emptyList<Emote>()
    override fun channelEmotePickerUpdates() = emptyFlow<Unit>()
    override fun channelPointEmotePickerItems() = emptyList<Emote>()
    override fun channelPointEmotePickerUpdates() = emptyFlow<Unit>()
    override fun channelPointModifiedEmotePickerItems() = emptyList<Emote>()
    override fun channelPointModifiedEmotePickerUpdates() = emptyFlow<Unit>()
    override fun redeemChannelPointReward(reward: ChannelPointReward, textInput: String?, emoteId: String?) {}
    override fun startChannelPointReward(reward: ChannelPointReward) {}
    override fun startWatchStreakShare(streak: WatchStreak) {}
}
