package com.github.andreyasadchy.xtra.ui.chat

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import coil3.request.crossfade
import coil3.request.target
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogChannelPointsBinding
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.PollVoteState
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.model.chat.PredictionBetState
import com.github.andreyasadchy.xtra.model.ui.ChannelPoints
import com.github.andreyasadchy.xtra.model.ui.ChannelPointReward
import com.github.andreyasadchy.xtra.model.ui.ChannelPointRewardInput
import com.github.andreyasadchy.xtra.model.ui.ChannelPointRewardRedemption
import com.github.andreyasadchy.xtra.model.ui.WatchStreak
import com.github.andreyasadchy.xtra.model.ui.WatchStreakReward
import com.github.andreyasadchy.xtra.ui.view.GridAutofitLayoutManager
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.chat.PollState
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.github.andreyasadchy.xtra.util.chat.PredictionBetPolicy
import com.github.andreyasadchy.xtra.util.chat.PredictionHistory
import com.github.andreyasadchy.xtra.util.chat.PredictionShortcut
import com.github.andreyasadchy.xtra.util.chat.PredictionShortcuts
import com.github.andreyasadchy.xtra.util.chat.PredictionState
import com.google.android.material.card.MaterialCardView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import kotlin.math.max
import kotlin.math.roundToInt

class ChannelPointsDialog : DialogFragment() {

    interface Listener {
        fun channelPointsFlow(): StateFlow<ChannelPoints?>
        fun watchStreakFlow(): StateFlow<WatchStreak?>
        fun pollFlow(): StateFlow<Poll?>
        fun activePollFlow(): StateFlow<Poll?>
        fun pollSecondsLeftFlow(): StateFlow<Int?>
        fun predictionFlow(): StateFlow<Prediction?>
        fun ongoingPredictionFlow(): StateFlow<Prediction?>
        fun predictionSecondsLeftFlow(): StateFlow<Int?>
        fun pollVoteStateFlow(): StateFlow<PollVoteState>
        fun canVotePoll(): Boolean
        fun votePoll(choiceId: String)
        fun hidePoll(id: String)
        fun predictionBetStateFlow(): StateFlow<PredictionBetState>
        fun predictionChannelId(): String? = null
        fun canBetPrediction(): Boolean
        fun betPrediction(outcomeId: String, points: Int)
        fun channelName(): String?
        fun channelEmotePickerItems(): List<Emote>
        fun channelEmotePickerUpdates(): Flow<Unit>
        fun channelPointEmotePickerItems(): List<Emote>
        fun channelPointEmotePickerUpdates(): Flow<Unit>
        fun channelPointModifiedEmotePickerItems(): List<Emote>
        fun channelPointModifiedEmotePickerUpdates(): Flow<Unit>
        fun redeemChannelPointReward(reward: ChannelPointReward, textInput: String?, emoteId: String?)
        fun startChannelPointReward(reward: ChannelPointReward)
        fun startWatchStreakShare(streak: WatchStreak)
    }

    enum class Section { POLL, PREDICTION, REWARDS }

    companion object {
        private const val ARG_SECTION = "section"
        const val TAG = "channelPointsDialog"
        private const val ARG_PREDICTION_JSON = "predictionJson"
        private const val REWARD_COLUMNS = 3
        private const val MIN_PREDICTION_POINTS = PredictionShortcuts.MIN
        private const val MAX_PREDICTION_POINTS = PredictionShortcuts.MAX
        private val BLUE_PREDICTION_COLOR = Color.rgb(70, 132, 255)
        private val PINK_PREDICTION_COLOR = Color.rgb(238, 23, 153)

        fun newInstance(section: Section, prediction: Prediction? = null): ChannelPointsDialog =
            ChannelPointsDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_SECTION, section.name)
                    prediction?.let {
                        putString(ARG_PREDICTION_JSON, encodePrediction(it))
                    }
                }
            }

        private fun encodePrediction(prediction: Prediction): String = JSONObject().apply {
            putNullable("id", prediction.id)
            putNullable("createdAt", prediction.createdAt)
            putNullable("predictionWindowSeconds", prediction.predictionWindowSeconds)
            putNullable("status", prediction.status)
            putNullable("title", prediction.title)
            putNullable("winningOutcomeId", prediction.winningOutcomeId)
            putNullable("startedAt", prediction.startedAt)
            putNullable("locksAt", prediction.locksAt)
            putNullable("lockedAt", prediction.lockedAt)
            putNullable("endedAt", prediction.endedAt)
            putNullable("observedAt", prediction.observedAt)
            putNullable("broadcastId", prediction.broadcastId)
            put("outcomes", JSONArray().apply {
                prediction.outcomes.orEmpty().forEach { outcome ->
                    put(JSONObject().apply {
                        putNullable("id", outcome.id)
                        putNullable("title", outcome.title)
                        putNullable("totalPoints", outcome.totalPoints)
                        putNullable("totalUsers", outcome.totalUsers)
                        putNullable("color", outcome.color)
                        putNullable("badgeSetId", outcome.badgeSetId)
                        putNullable("badgeVersion", outcome.badgeVersion)
                        putNullable("badgeUrl", outcome.badgeUrl)
                    })
                }
            })
        }.toString()

        private fun JSONObject.putNullable(key: String, value: Any?) {
            put(key, value ?: JSONObject.NULL)
        }
    }

    private var _binding: DialogChannelPointsBinding? = null
    private val binding get() = _binding!!
    private lateinit var listener: Listener
    private val section by lazy {
        Section.entries.firstOrNull { it.name == arguments?.getString(ARG_SECTION) } ?: Section.REWARDS
    }
    private var historicalPrediction: Prediction? = null
    class PredictionDraft : androidx.lifecycle.ViewModel() {
        var id: String? = null
        var outcome: String? = null
        var amount = MIN_PREDICTION_POINTS.toString()
        var confirmed = 0
    }

    private val draft by lazy {
        androidx.lifecycle.ViewModelProvider(requireParentFragment())[PredictionDraft::class.java]
    }
    private var predictionAmountWatcher: TextWatcher? = null
    private var channelPointsBalanceAnimator: ChannelPointsBalanceAnimator? = null
    private var lastChannelPointsBalance: Int? = null
    private data class PollChoices(
        val poll: Poll,
        val active: Boolean,
        val canVote: Boolean,
        val vote: PollVoteState,
    )

    private data class PredictionContent(
        val prediction: Prediction,
        val bettingOpen: Boolean,
        val canBet: Boolean,
        val bet: PredictionBetState,
        val balance: Int?,
    )

    private var lastPredictionContent: PredictionContent? = null
    private var lastPollChoices: PollChoices? = null
    private var lastRewardCatalog: RewardCatalog? = null
    private var lastStreakContent: StreakContent? = null
    private var balanceIconBound = false
    private var lastBalanceIconUrl: String? = null
    private var lastBalanceIconTint = 0
    private var balanceIconRequest: Disposable? = null
    private val rewardImageRequests = mutableListOf<Disposable>()

    private data class RewardCatalog(val rewards: List<ChannelPointReward>, val iconUrl: String?)
    private data class StreakContent(val streak: WatchStreak?, val rewards: List<WatchStreakReward>)

    private data class RewardInputContent(
        val input: EditText,
        val view: View,
        val pickerUpdates: Flow<Unit>? = null,
        val refreshPicker: (() -> Unit)? = null,
        val selectedEmoteId: (() -> String?)? = null,
    )

    override fun onAttach(context: Context) {
        super.onAttach(context)
        listener = parentFragment as? Listener
            ?: error("ChannelPointsDialog must be shown by a ChannelPointsDialog.Listener")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        historicalPrediction = arguments
            ?.getString(ARG_PREDICTION_JSON)
            ?.let(::decodePrediction)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        _binding = DialogChannelPointsBinding.inflate(layoutInflater)
        channelPointsBalanceAnimator = ChannelPointsBalanceAnimator(
            binding.balanceIcon,
            binding.balance,
            binding.channelPointsDelta,
        )
        lastChannelPointsBalance = null
        binding.close.setOnClickListener { dismiss() }
        binding.rewardContent.isVisible = section == Section.REWARDS
        binding.streakRewards.isVisible = false
        binding.streakRewardsTitle.setOnClickListener {
            val expanded = !binding.streakRewards.isVisible
            binding.streakRewards.isVisible = expanded
            binding.streakRewardsTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, if (expanded) R.drawable.ic_happening_now_chevron_up else R.drawable.ic_happening_now_chevron_down, 0,
            )
        }
        predictionAmountWatcher = binding.predictionBetAmount.addTextChangedListener { text ->
            draft.amount = text?.toString().orEmpty()
            updatePredictionSubmit()
        }
        val dialog = if (section == Section.REWARDS) {
            requireContext().getAlertDialogBuilder().setView(binding.root).create()
        } else {
            com.google.android.material.bottomsheet.BottomSheetDialog(requireContext()).apply {
                setContentView(binding.root)
                behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val basicState = combine(
                    listener.channelPointsFlow(),
                    listener.watchStreakFlow(),
                    listener.pollFlow(),
                    listener.predictionFlow(),
                ) { channelPoints, watchStreak, poll, prediction ->
                    BasicDialogState(channelPoints, watchStreak, poll, prediction)
                }
                val activeTimingState = combine(
                    listener.activePollFlow(),
                    listener.ongoingPredictionFlow(),
                    listener.pollSecondsLeftFlow(),
                    listener.predictionSecondsLeftFlow(),
                ) { activePoll, ongoingPrediction, pollSeconds, predictionSeconds ->
                    ActiveTimingState(activePoll, ongoingPrediction, pollSeconds, predictionSeconds)
                }
                val activeState = combine(
                    activeTimingState,
                    listener.pollVoteStateFlow(),
                    listener.predictionBetStateFlow(),
                ) { timing, pollVoteState, predictionBetState ->
                    ActiveDialogState(
                        timing.activePoll,
                        timing.ongoingPrediction,
                        timing.pollSecondsLeft,
                        timing.predictionSecondsLeft,
                        pollVoteState,
                        predictionBetState,
                    )
                }
                combine(basicState, activeState) { basic, active ->
                    DialogState(
                        channelPoints = basic.channelPoints,
                        watchStreak = basic.watchStreak,
                        poll = basic.poll,
                        activePoll = active.activePoll,
                        pollSecondsLeft = active.pollSecondsLeft,
                        prediction = basic.prediction,
                        ongoingPrediction = active.ongoingPrediction,
                        predictionSecondsLeft = active.predictionSecondsLeft,
                        pollVoteState = active.pollVoteState,
                        predictionBetState = active.predictionBetState,
                    )
                }.collectLatest(::render)
            }
        }
        return dialog
    }

    override fun onStart() {
        super.onStart()
        if (section != Section.REWARDS) return
        dialog?.window?.let { window ->
            val density = resources.displayMetrics.density
            val maxWidth = (640 * density).roundToInt()
            val screenWidth = resources.displayMetrics.widthPixels
            val width = (screenWidth * 0.94f).roundToInt().coerceAtMost(maxWidth)
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun render(state: DialogState) {
        val numberFormat = NumberFormat.getInstance()
        val points = state.channelPoints
        binding.headerTitle.text = when (section) {
            Section.POLL -> getString(R.string.happening_now_poll)
            Section.PREDICTION -> getString(R.string.happening_now_prediction)
            Section.REWARDS -> listener.channelName()?.let { getString(R.string.channel_points_rewards_for, it) }
                ?: getString(R.string.channel_points_rewards)
        }
        binding.balanceRow.isVisible = points != null
        binding.balance.text = points?.let { numberFormat.format(it.balance) }
        binding.balance.contentDescription = points?.let {
            getString(R.string.channel_points_current_balance, numberFormat.format(it.balance))
        }
        binding.balanceUnavailable.isVisible = points == null && section != Section.POLL
        if (points != null) {
            channelPointsBalanceAnimator?.animate(
                previousBalance = lastChannelPointsBalance,
                currentBalance = points.balance,
            )
            lastChannelPointsBalance = points.balance
        } else {
            channelPointsBalanceAnimator?.cancel()
            lastChannelPointsBalance = null
        }
        val iconUrl = points?.iconUrl
        val iconTint = MaterialColors.getColor(binding.balanceIcon, androidx.appcompat.R.attr.colorControlNormal)
        if (!balanceIconBound || lastBalanceIconUrl != iconUrl || lastBalanceIconTint != iconTint) {
            balanceIconRequest?.dispose()
            balanceIconRequest = setChannelPointsIcon(binding.balanceIcon, iconUrl, iconTint)
            balanceIconBound = true
            lastBalanceIconUrl = iconUrl
            lastBalanceIconTint = iconTint
        }

        if (section != Section.POLL) {
            val prediction = historicalPrediction ?: state.ongoingPrediction ?: state.prediction
            bindEventVisibility(
                binding.predictionCard, binding.lastPrediction,
                available = prediction != null,
                resultId = prediction?.takeIf { state.ongoingPrediction == null }?.id,
            ) { getString(R.string.channel_points_prediction, prediction?.title.orEmpty()) }
            renderPrediction(
                prediction,
                state.ongoingPrediction.takeIf { historicalPrediction == null },
                state.predictionSecondsLeft.takeIf { historicalPrediction == null },
                state.predictionBetState, points, numberFormat,
            )
            if (section == Section.PREDICTION) {
                binding.activityUnavailable.isVisible = prediction == null
                binding.activityUnavailable.setText(R.string.channel_points_prediction_closed)
            }
        }
        if (section != Section.PREDICTION) {
            val poll = state.activePoll ?: state.poll
            bindEventVisibility(
                binding.pollCard, binding.lastPoll,
                available = poll != null,
                resultId = poll?.takeIf { state.activePoll == null }?.id,
            ) { getString(R.string.channel_points_last_poll, poll?.title.orEmpty()) }
            renderPoll(poll, state.activePoll, state.pollSecondsLeft, state.pollVoteState, numberFormat)
            if (section == Section.POLL) {
                binding.activityUnavailable.isVisible = poll == null
                binding.activityUnavailable.setText(R.string.channel_points_poll_status_unknown)
            }
        }
        if (section == Section.REWARDS) {
            renderWatchStreak(state.watchStreak, points, numberFormat)
            renderRewards(points, numberFormat)
        }
    }

    private inline fun bindEventVisibility(
        card: View,
        button: TextView,
        available: Boolean,
        resultId: String?,
        label: () -> String,
    ) {
        // Keep completed results folded in Rewards until the viewer expands that specific result.
        val foldedResult = section == Section.REWARDS && resultId != null
        button.isVisible = foldedResult
        if (button.tag != resultId) {
            button.tag = resultId
            button.isSelected = false
        }
        card.isVisible = available && (!foldedResult || button.isSelected)
        if (!foldedResult) return
        button.text = label()
        button.setOnClickListener {
            button.isSelected = !button.isSelected
            card.isVisible = button.isSelected
        }
    }

    private fun decodePrediction(encoded: String): Prediction? = runCatching {
        val json = JSONObject(encoded)
        val outcomes = json.optJSONArray("outcomes")?.let { array ->
            List(array.length()) { index ->
                val outcome = array.getJSONObject(index)
                Prediction.PredictionOutcome(
                    id = outcome.optNullableString("id"),
                    title = outcome.optNullableString("title"),
                    totalPoints = outcome.optNullableInt("totalPoints"),
                    totalUsers = outcome.optNullableInt("totalUsers"),
                    color = outcome.optNullableString("color"),
                    badgeSetId = outcome.optNullableString("badgeSetId"),
                    badgeVersion = outcome.optNullableString("badgeVersion"),
                    badgeUrl = outcome.optNullableString("badgeUrl"),
                )
            }
        }
        Prediction(
            id = json.optNullableString("id"),
            createdAt = json.optNullableLong("createdAt"),
            outcomes = outcomes,
            predictionWindowSeconds = json.optNullableInt("predictionWindowSeconds"),
            status = json.optNullableString("status"),
            title = json.optNullableString("title"),
            winningOutcomeId = json.optNullableString("winningOutcomeId"),
            startedAt = json.optNullableLong("startedAt"),
            locksAt = json.optNullableLong("locksAt"),
            lockedAt = json.optNullableLong("lockedAt"),
            endedAt = json.optNullableLong("endedAt"),
            observedAt = json.optNullableLong("observedAt"),
            broadcastId = json.optNullableString("broadcastId"),
        )
    }.getOrNull()

    private fun JSONObject.optNullableString(key: String): String? =
        takeIf { !isNull(key) }?.optString(key)?.takeIf { it.isNotBlank() }

    private fun JSONObject.optNullableInt(key: String): Int? =
        takeIf { !isNull(key) }?.optInt(key)

    private fun JSONObject.optNullableLong(key: String): Long? =
        takeIf { !isNull(key) }?.optLong(key)

    private fun renderWatchStreak(
        streak: WatchStreak?,
        points: ChannelPoints?,
        numberFormat: NumberFormat,
    ) {
        val streakRewards = points?.watchStreakRewards.orEmpty()
        lastStreakContent?.let {
            if (it.streak == streak && it.rewards == streakRewards) return
        }
        binding.streakSummary.isVisible = streak != null
        binding.streakLabel.isVisible = streak != null
        binding.streakProgressCard.isVisible = false
        binding.streakShare.isVisible = false
        binding.streakProgressValue.isVisible = true
        binding.streakEmpty.isVisible = streak == null

        if (streak != null) {
            binding.streakCount.text = numberFormat.format(streak.streakCount)
            val next = streak.nextMilestone?.takeIf { it > 0 }
            if (next != null) {
                binding.streakProgressCard.isVisible = true
                binding.streakProgressTitle.text = getString(
                    R.string.channel_points_streak_milestone,
                    next,
                )
                val canShare = streak.streakCount >= next &&
                        streak.shareStatus.equals(WatchStreak.SHARE_STATUS_CAN_SHARE, ignoreCase = true) &&
                        !streak.milestoneId.isNullOrBlank()
                binding.streakShare.isVisible = canShare
                binding.streakProgressValue.isVisible = !canShare
                if (canShare) {
                    binding.streakShare.setOnClickListener {
                        listener.startWatchStreakShare(streak)
                        dismiss()
                    }
                }
                binding.streakProgressValue.text = getString(
                    R.string.channel_points_streak_progress,
                    streak.streakCount.coerceAtMost(next),
                    next,
                )
                binding.streakProgress.max = 100
                binding.streakProgress.progress = ((streak.streakCount.toDouble() / next) * 100)
                    .roundToInt()
                    .coerceIn(0, 100)
                binding.streakDescription.text = streak.rewardPoints?.let {
                    getString(
                        R.string.channel_points_streak_description,
                        next,
                        numberFormat.format(it),
                    )
                } ?: getString(R.string.channel_points_streak_description_no_reward, next)
            }
        }

        binding.streakRewardsTitle.isVisible = streakRewards.isNotEmpty()
        if (streakRewards.isEmpty()) {
            binding.streakRewards.isVisible = false
            binding.streakRewardsTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, R.drawable.ic_happening_now_chevron_down, 0,
            )
        }
        binding.streakRewards.removeAllViews()
        val hasLaterMilestones = streakRewards.any { (it.streakLength ?: 0) > 5 }
        streakRewards.forEach { reward ->
            addRow(
                binding.streakRewards,
                reward.streakLength?.let {
                    getString(
                        R.string.channel_points_streak_reward,
                        if (it == 5 && !hasLaterMilestones) "5+" else numberFormat.format(it),
                        numberFormat.format(reward.points),
                    )
                } ?: getString(
                    R.string.channel_points_streak_reward_unknown,
                    numberFormat.format(reward.points),
                ),
            )
        }
        lastStreakContent = StreakContent(streak, streakRewards.toList())
    }

    private fun renderRewards(points: ChannelPoints?, numberFormat: NumberFormat) {
        val rewards = points?.rewards.orEmpty()
        lastRewardCatalog?.let {
            if (it.rewards == rewards && it.iconUrl == points?.iconUrl) return
        }
        rewardImageRequests.forEach(Disposable::dispose)
        rewardImageRequests.clear()
        binding.rewardsTitle.isVisible = rewards.isNotEmpty()
        binding.rewardsList.isVisible = rewards.isNotEmpty()
        binding.rewardsList.removeAllViews()
        rewards.forEachIndexed { index, reward ->
            addRewardCard(index, reward, numberFormat, points?.iconUrl)
        }
        lastRewardCatalog = RewardCatalog(rewards.toList(), points?.iconUrl)
    }

    private fun addRewardCard(
        index: Int,
        reward: ChannelPointReward,
        numberFormat: NumberFormat,
        pointsIconUrl: String?,
    ) {
        val density = resources.displayMetrics.density
        val card = MaterialCardView(requireContext()).apply {
            radius = 4 * density
            strokeWidth = 0
            setCardBackgroundColor(parseColor(reward.backgroundColor, R.color.channel_points_reward_default))
            alpha = if (reward.isAvailable) 1f else 0.55f
            contentDescription = if (reward.isAvailable) {
                reward.title
            } else {
                getString(R.string.channel_points_reward_unavailable_accessibility, reward.title)
            }
            setOnClickListener {
                if (!reward.isAvailable) return@setOnClickListener
                if (reward.inputType == ChannelPointRewardInput.TEXT) {
                    listener.startChannelPointReward(reward)
                    dismiss()
                } else {
                    showRewardRedemptionDialog(reward)
                }
            }
            isEnabled = reward.isAvailable
            isClickable = reward.isAvailable
            isFocusable = reward.isAvailable
        }
        val content = LinearLayout(requireContext()).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val image = ImageView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageResource(R.drawable.ic_channel_points_default)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
        }
        reward.imageUrl?.let { imageUrl ->
            image.imageTintList = null
            requireContext().imageLoader.enqueue(
                ImageRequest.Builder(requireContext())
                    .data(imageUrl)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .crossfade(true)
                    .target(image)
                    .build(),
            ).let(rewardImageRequests::add)
        }
        content.addView(image)
        content.addView(TextView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36),
            ).apply {
                topMargin = dp(2)
            }
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            text = reward.title
            textSize = 12f
        })
        val cost = LinearLayout(requireContext()).apply {
            background = ContextCompat.getDrawable(requireContext(), R.drawable.bg_channel_points_pill)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        cost.addView(ImageView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
            setChannelPointsIcon(this, pointsIconUrl, Color.WHITE)?.let(rewardImageRequests::add)
        })
        cost.addView(TextView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(3)
            }
            setTextColor(Color.WHITE)
            text = numberFormat.format(reward.cost)
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        content.addView(cost)
        card.addView(content)
        binding.rewardsList.addView(card, android.widget.GridLayout.LayoutParams().apply {
            width = 0
            height = dp(132)
            rowSpec = android.widget.GridLayout.spec(index / REWARD_COLUMNS)
            columnSpec = android.widget.GridLayout.spec(index % REWARD_COLUMNS, 1f)
            setMargins(dp(2), dp(2), dp(2), dp(2))
        })
    }

    private fun showRewardRedemptionDialog(reward: ChannelPointReward) {
        val inputContent = createRewardInputContent(reward)
        val dialog = requireContext().getAlertDialogBuilder()
            .setTitle(reward.title)
            .setMessage(reward.prompt ?: getString(R.string.channel_points_reward_confirm))
            .apply { inputContent?.let { setView(it.view) } }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.channel_points_reward_redeem) { _, _ ->
                val textInput = inputContent?.input?.text?.toString()
                    ?.takeIf { reward.inputType == ChannelPointRewardInput.TEXT }
                listener.redeemChannelPointReward(
                    reward,
                    textInput,
                    inputContent?.selectedEmoteId?.invoke(),
                )
            }
            .create()
        val pickerUpdatesJob: Job? = inputContent?.let { content ->
            content.pickerUpdates?.let { updates ->
                lifecycleScope.launch {
                    repeatOnLifecycle(Lifecycle.State.STARTED) {
                        updates.collectLatest { content.refreshPicker?.invoke() }
                    }
                }
            }
        }
        dialog.setOnDismissListener { pickerUpdatesJob?.cancel() }
        dialog.show()
        inputContent?.let { content ->
            val redeemButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            fun updateRedeemButton() {
                redeemButton.isEnabled = when (reward.inputType) {
                    ChannelPointRewardInput.NONE -> true
                    ChannelPointRewardInput.TEXT -> content.input.text.isNotBlank()
                    ChannelPointRewardInput.EMOTE -> content.selectedEmoteId?.invoke()?.isNotBlank() == true
                }
            }
            content.input.addTextChangedListener { updateRedeemButton() }
            updateRedeemButton()
        }
    }

    private fun createRewardInputContent(reward: ChannelPointReward): RewardInputContent? {
        return when (reward.inputType) {
            ChannelPointRewardInput.NONE -> null
            ChannelPointRewardInput.TEXT -> {
                val input = EditText(requireContext()).apply {
                    hint = getString(R.string.channel_points_reward_text_hint)
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 2
                    maxLines = 4
                    gravity = Gravity.TOP or Gravity.START
                }
                RewardInputContent(
                    input = input,
                    view = LinearLayout(requireContext()).apply {
                        setPadding(dp(24), 0, dp(24), 0)
                        addView(input, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ))
                    },
                )
            }
            ChannelPointRewardInput.EMOTE -> {
                var selectedEmoteId: String? = null
                val modified = reward.redemptionType == ChannelPointRewardRedemption.CHOSEN_MODIFIED_SUB_EMOTE
                val input = EditText(requireContext()).apply {
                    hint = getString(R.string.channel_points_reward_emote_hint)
                    inputType = InputType.TYPE_CLASS_TEXT
                    setSingleLine(true)
                }
                var allEmotes = if (modified) {
                    listener.channelPointModifiedEmotePickerItems()
                } else {
                    listener.channelPointEmotePickerItems()
                }
                val adapter = EmotesAdapter(
                    this,
                    { emote ->
                        selectedEmoteId = emote.id
                        input.setText(emote.name.orEmpty())
                        input.setSelection(input.text.length)
                    },
                    "4",
                    "0",
                )
                val picker = RecyclerView(requireContext()).apply {
                    itemAnimator = null
                    setPadding(dp(10), 0, dp(10), 0)
                    this.adapter = adapter
                    layoutManager = GridAutofitLayoutManager(requireContext(), dp(50))
                }
                fun updatePicker() {
                    val query = input.text.toString()
                    adapter.submitList(
                        allEmotes.filter { it.name.orEmpty().contains(query, ignoreCase = true) },
                    )
                }
                val refreshPicker: () -> Unit = {
                    allEmotes = if (modified) {
                        listener.channelPointModifiedEmotePickerItems()
                    } else {
                        listener.channelPointEmotePickerItems()
                    }
                    updatePicker()
                }
                input.addTextChangedListener { text ->
                    selectedEmoteId = allEmotes.firstOrNull {
                        it.name.equals(text?.toString(), ignoreCase = true)
                    }?.id
                    updatePicker()
                }
                updatePicker()
                RewardInputContent(
                    input = input,
                    view = LinearLayout(requireContext()).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(24), 0, dp(24), 0)
                        addView(input, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ))
                        addView(picker, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(180),
                        ).apply {
                            topMargin = dp(8)
                        })
                    },
                    pickerUpdates = if (modified) {
                        listener.channelPointModifiedEmotePickerUpdates()
                    } else {
                        listener.channelPointEmotePickerUpdates()
                    },
                    refreshPicker = refreshPicker,
                    selectedEmoteId = { selectedEmoteId },
                )
            }
        }
    }

    private fun setChannelPointsIcon(image: ImageView, imageUrl: String?, fallbackTint: Int): Disposable? {
        image.setImageResource(R.drawable.ic_channel_points_default)
        image.imageTintList = ColorStateList.valueOf(fallbackTint)
        return if (!imageUrl.isNullOrBlank()) {
            image.imageTintList = null
            requireContext().imageLoader.enqueue(
                ImageRequest.Builder(requireContext())
                    .data(imageUrl)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .crossfade(true)
                    .target(image)
                    .build(),
            )
        } else null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun parseColor(value: String?, fallback: Int): Int {
        return runCatching { Color.parseColor(value ?: "") }.getOrElse {
            ContextCompat.getColor(requireContext(), fallback)
        }
    }

    private fun renderPoll(
        poll: Poll?,
        activePoll: Poll?,
        pollSecondsLeft: Int?,
        pollVoteState: PollVoteState,
        numberFormat: NumberFormat,
    ) {
        if (poll == null) {
            lastPollChoices = null
            binding.pollChoices.removeAllViews()
            return
        }

        val pollId = poll.id
        val status = poll.status.orEmpty().uppercase()
        val isActive = activePoll?.id == pollId && pollId != null && PollState.isActive(poll)
        binding.pollDismiss.isVisible = isActive && section == Section.POLL
        binding.pollDismiss.setOnClickListener {
            pollId?.let(listener::hidePoll)
            dismiss()
        }
        binding.pollCardTitle.text = poll.title
        binding.pollCardTitle.isVisible = !poll.title.isNullOrBlank()
        val displayStatus = if (!isActive && status == "ACTIVE" && (poll.endsAt?.let { it <= System.currentTimeMillis() } == true || poll.remainingMilliseconds == 0L)) {
            "COMPLETED"
        } else status
        val totalVotes = (poll.totalVotes ?: poll.choices.orEmpty().sumOf { it.totalVotes ?: 0 }).coerceAtLeast(0)
        val voteStateMatches = pollId != null && pollVoteState.pollId == pollId
        val canVote = isActive && listener.canVotePoll() && voteStateMatches &&
                pollVoteState.pendingChoiceId == null && pollVoteState.selectedChoiceId == null
        val statusText = if (isActive) {
            getString(
                if (canVote) R.string.poll_tap_vote else R.string.channel_points_poll_active_with_time,
                pollSecondsLeft?.let { android.text.format.DateUtils.formatElapsedTime(it.toLong()) } ?: "—",
            )
        } else if (displayStatus.isBlank()) {
            getString(R.string.channel_points_poll_status_unknown)
        } else {
            getString(R.string.channel_points_poll_status, displayStatus)
        }
        val details = buildList {
            add(statusText)
            add(getString(R.string.channel_points_poll_total_votes, numberFormat.format(totalVotes)))
            poll.channelPointsPerVote?.let { add(getString(R.string.channel_points_poll_channel_points, numberFormat.format(it))) }
            poll.bitsPerVote?.let { add(getString(R.string.channel_points_poll_bits, numberFormat.format(it))) }
            poll.startedAt?.let { add(getString(R.string.channel_points_poll_started, TwitchApiHelper.formatDate(requireContext(), it))) }
            poll.endedAt?.let { add(getString(R.string.channel_points_poll_ended, TwitchApiHelper.formatDate(requireContext(), it))) }
            poll.durationSeconds?.let { add(getString(R.string.channel_points_poll_duration, android.text.format.DateUtils.formatElapsedTime(it.toLong()))) }
            pollVoteState.error?.takeIf { pollId != null && pollVoteState.pollId == pollId }?.let {
                add(getString(R.string.channel_points_poll_vote_error, it))
            }
        }
        binding.pollCardStatus.text = details.joinToString(" · ")
        val maxVotes = poll.choices.orEmpty().mapNotNull { it.totalVotes }.maxOrNull()
        val winners = poll.choices.orEmpty().filter { maxVotes != null && it.totalVotes == maxVotes }
        val choices = PollChoices(poll, isActive, canVote, pollVoteState)
        if (lastPollChoices == choices) return
        lastPollChoices = choices
        binding.pollChoices.removeAllViews()
        poll.choices.orEmpty().forEachIndexed { index, choice ->
            val choiceId = choice.id
            val percent = if (totalVotes > 0) {
                (((choice.totalVotes ?: 0).toLong() * 100.0) / totalVotes).roundToInt()
            } else 0
            val prefix = if (!isActive && maxVotes != null && maxVotes > 0 && winners.contains(choice)) "🏆 " else ""
            val voteDetails = buildList {
                add(numberFormat.format(choice.totalVotes ?: 0))
                choice.channelPointsVotes?.let { add("${numberFormat.format(it)} CP") }
                choice.bitsVotes?.let { add("${numberFormat.format(it)} bits") }
            }.joinToString(" · ")
            val choiceText = "$prefix${choice.title}  ·  $voteDetails  ·  $percent%"
            val selected = voteStateMatches && choiceId != null && pollVoteState.selectedChoiceId == choiceId
            val pending = voteStateMatches && choiceId != null && pollVoteState.pendingChoiceId == choiceId
            val showButton = isActive && choiceId != null &&
                    (canVote || (voteStateMatches && (pollVoteState.selectedChoiceId != null || pollVoteState.inFlight)))
            if (showButton) {
                binding.pollChoices.addView(
                    MaterialButton(requireContext()).apply {
                        this.text = when {
                            selected -> getString(R.string.channel_points_poll_choice_selected, choiceText)
                            pending -> getString(R.string.channel_points_poll_choice_pending, choiceText)
                            else -> choiceText
                        }
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
                        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
                        backgroundTintList = ColorStateList.valueOf(androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 26))
                        foreground = android.graphics.drawable.ClipDrawable(
                            GradientDrawable().apply {
                                cornerRadius = dp(20).toFloat()
                                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 44))
                            }, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL,
                        ).apply { level = percent.coerceIn(0, 100) * 100 }
                        isCheckable = true
                        isChecked = selected
                        isEnabled = canVote && !selected && !pending
                        if (selected) {
                            strokeWidth = dp(2)
                            strokeColor = ColorStateList.valueOf(
                                MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary),
                            )
                        }
                        setOnClickListener {
                            if (canVote && !selected && !pending) {
                                choiceId?.let { listener.votePoll(it) }
                            }
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            bottomMargin = dp(4)
                        }
                    },
                )
            } else {
                addRow(
                    binding.pollChoices,
                    if (selected) getString(R.string.channel_points_poll_choice_selected, choiceText) else choiceText,
                )
            }
        }
    }

    private fun renderPrediction(
        prediction: Prediction?,
        ongoingPrediction: Prediction?,
        predictionSecondsLeft: Int?,
        predictionBetState: PredictionBetState,
        channelPoints: ChannelPoints?,
        numberFormat: NumberFormat,
    ) {
        if (prediction == null) {
            lastPredictionContent = null
            binding.predictionOutcomes.removeAllViews()
            binding.predictionBetRow.isVisible = false
            binding.predictionBetHint.isVisible = false
            return
        }

        val status = PredictionState.status(prediction)
        val isBettingOpen = ongoingPrediction != null && ongoingPrediction.id == prediction.id && PredictionState.isBettingOpen(prediction)
        binding.predictionCardStatus.text = when {
            isBettingOpen -> predictionSecondsLeft?.let {
                getString(
                    R.string.channel_points_prediction_active_with_time,
                    android.text.format.DateUtils.formatElapsedTime(it.toLong()),
                )
            } ?: getString(R.string.channel_points_prediction_active)
            status == "CANCEL_PENDING" -> getString(R.string.channel_points_prediction_cancel_pending)
            PredictionState.isOngoing(prediction) -> getString(R.string.channel_points_prediction_locked)
            PredictionState.isFinal(prediction) && status in setOf("CANCELED", "CANCELLED", "REFUNDED") -> getString(R.string.channel_points_prediction_canceled)
            PredictionState.isFinal(prediction) -> getString(R.string.channel_points_prediction_resolved)
            else -> getString(R.string.channel_points_prediction_closed)
        }

        // A countdown tick must not replace the controls under a finger or accessibility focus.
        val canBetAvailable = listener.canBetPrediction()
        val content = PredictionContent(prediction, isBettingOpen, canBetAvailable, predictionBetState, channelPoints?.balance)
        if (lastPredictionContent == content) return
        lastPredictionContent = content
        binding.predictionCardTitle.text = prediction.title
        binding.predictionCardTitle.isVisible = !prediction.title.isNullOrBlank()
        binding.predictionOutcomes.removeAllViews()
        val outcomes = prediction.outcomes.orEmpty()
        val betStateMatches = predictionBetState.predictionId == prediction.id
        val selectedOutcomeId = predictionBetState.outcomeId.takeIf { betStateMatches }
        val confirmedViewerAmount = predictionBetState.amount
            .takeIf { betStateMatches }
            ?.takeIf { it > 0 }
        val confirmedOutcomeId = selectedOutcomeId.takeIf { confirmedViewerAmount != null }
        val betInFlight = betStateMatches && predictionBetState.inFlight
        val predictionBetError = predictionBetState.error.takeIf { betStateMatches }
        val totalPoints = outcomes.mapNotNull { it.totalPoints }.sum().takeIf { it > 0 }
        val totalUsers = outcomes.mapNotNull { it.totalUsers }.sum().takeIf { it > 0 }
        binding.predictionCardMeta.text = buildList {
            totalPoints?.let { add(getString(R.string.channel_points_prediction_total_points, numberFormat.format(it))) }
            totalUsers?.let { add(getString(R.string.channel_points_prediction_total_users, numberFormat.format(it))) }
            prediction.startedAt?.takeUnless { isBettingOpen }?.let {
                val relative = android.text.format.DateUtils.getRelativeTimeSpanString(
                    it,
                    System.currentTimeMillis(),
                    android.text.format.DateUtils.MINUTE_IN_MILLIS,
                    android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE,
                )
                add(getString(R.string.channel_points_prediction_started_ago, relative))
            }
            prediction.lockedAt?.let { add(getString(R.string.channel_points_prediction_locked_at, TwitchApiHelper.formatDate(requireContext(), it))) }
            prediction.endedAt?.let { add(getString(R.string.channel_points_prediction_ended, TwitchApiHelper.formatDate(requireContext(), it))) }
            prediction.startedAt?.let { started ->
                val end = prediction.endedAt ?: prediction.lockedAt
                if (end != null && end >= started) {
                    add(getString(R.string.channel_points_prediction_duration, android.text.format.DateUtils.formatElapsedTime(((end - started) / 1_000L).coerceAtLeast(0L))))
                }
            }
        }.joinToString(" · ")
        binding.predictionCardMeta.isVisible = binding.predictionCardMeta.text.isNotBlank()

        val compactPredictionLayout = outcomes.size == 2
        val wagerablePrediction = PredictionBetPolicy.isPredictionWagerable(outcomes.map { it.id })
        binding.predictionOutcomes.orientation = if (compactPredictionLayout) {
            LinearLayout.HORIZONTAL
        } else {
            LinearLayout.VERTICAL
        }
        outcomes.forEachIndexed { index, outcome ->
            addPredictionOutcome(
                container = binding.predictionOutcomes,
                outcome = outcome,
                index = index,
                outcomeCount = outcomes.size,
                totalPoints = totalPoints,
                numberFormat = numberFormat,
                winner = PredictionState.isFinal(prediction) && prediction.winningOutcomeId == outcome.id,
                tie = status == "RESOLVED" && prediction.winningOutcomeId.isNullOrBlank() &&
                    totalPoints != null && outcome.totalPoints == outcomes.mapNotNull { it.totalPoints }.maxOrNull(),
                viewerSelected = confirmedOutcomeId != null && confirmedOutcomeId == outcome.id,
            )
        }

        val canBet = isBettingOpen && wagerablePrediction && canBetAvailable &&
            (confirmedViewerAmount ?: 0) <= MAX_PREDICTION_POINTS - MIN_PREDICTION_POINTS
        if (binding.predictionBetRow.isVisible != canBet) {
            binding.predictionBetRow.isVisible = canBet
        }
        val hint = when {
            predictionBetError != null -> predictionBetError
            betInFlight -> getString(R.string.channel_points_prediction_bet_pending)
            confirmedOutcomeId != null -> getString(
                R.string.channel_points_prediction_bet_selected,
                numberFormat.format(confirmedViewerAmount),
            )
            isBettingOpen && !canBetAvailable -> getString(R.string.channel_points_prediction_bet_login)
            isBettingOpen && !wagerablePrediction -> getString(R.string.channel_points_prediction_bet_unavailable)
            isBettingOpen && channelPoints != null && channelPoints.balance < MIN_PREDICTION_POINTS -> getString(
                R.string.channel_points_prediction_bet_balance,
                numberFormat.format(channelPoints.balance),
            )
            else -> null
        }
        if (binding.predictionBetHint.isVisible != (hint != null)) {
            binding.predictionBetHint.isVisible = hint != null
        }
        binding.predictionBetHint.text = hint
        if (canBet) {
            binding.predictionBetAmount.apply {
                if (inputType != InputType.TYPE_CLASS_NUMBER) {
                    inputType = InputType.TYPE_CLASS_NUMBER
                }
                setSelectAllOnFocus(true)
            }
            bindPredictionDraft(content, confirmedViewerAmount ?: 0)
        }
        if (BuildConfig.DEBUG) {
            Log.d(
                "PredictionRender",
                "[DEBUG-PREDICTION] id=${prediction.id} modelOutcomes=${outcomes.size} " +
                    "resultRows=${binding.predictionOutcomes.childCount} " +
                    "betButtons=${binding.predictionOutcomes.childCount}",
            )
        }
    }

    private fun bindPredictionDraft(content: PredictionContent, confirmed: Int) = with(binding) {
        val prediction = content.prediction
        val bet = content.bet.takeIf { it.predictionId == prediction.id }
        if (draft.id != prediction.id || draft.confirmed != confirmed) {
            draft.id = prediction.id
            draft.confirmed = confirmed
            draft.outcome = bet?.outcomeId
            draft.amount = if (confirmed > 0) "" else MIN_PREDICTION_POINTS.toString()
        }
        if (confirmed > 0) draft.outcome = bet?.outcomeId
        val pending = bet?.inFlight == true
        predictionBetAmount.isEnabled = !pending
        if (predictionBetAmount.text.toString() != draft.amount) {
            predictionBetAmount.setText(draft.amount)
            predictionBetAmount.selectAll()
        }
        prediction.outcomes.orEmpty().forEachIndexed { index, outcome ->
            val card = predictionOutcomes.getChildAt(index)
            card.tag = outcome.id
            card.isFocusable = true
            card.setOnClickListener {
                draft.outcome = outcome.id
                updatePredictionSubmit()
            }
            card.isEnabled = PredictionBetPolicy.canBetOutcome(
                selectedOutcomeId = bet?.outcomeId,
                candidateOutcomeId = outcome.id,
                inFlight = pending,
                confirmedAmount = confirmed,
                minimumPoints = MIN_PREDICTION_POINTS,
                maximumPoints = MAX_PREDICTION_POINTS,
            )
        }
        bindShortcuts(content.balance, confirmed, pending)
        predictionSubmit.setOnClickListener {
            val current = listener.ongoingPredictionFlow().value ?: return@setOnClickListener
            val latest = listener.predictionBetStateFlow().value
            if (current.id != prediction.id || !PredictionState.isBettingOpen(current) ||
                !listener.canBetPrediction() || latest.inFlight ||
                (latest.predictionId == current.id && (latest.amount ?: 0) != confirmed) ||
                current.outcomes.orEmpty().none { it.id == draft.outcome }
            ) return@setOnClickListener
            placePredictionBet(predictionBetAmount, draft.outcome, confirmed)
        }
        updatePredictionSubmit()
    }

    private val predictionHistory by lazy {
        val context = requireContext()
        PredictionHistory.load(context, context.tokenPrefs().getString(C.USER_ID, null), listener.predictionChannelId())
    }

    private fun bindShortcuts(balance: Int?, confirmed: Int, pending: Boolean) = with(binding) {
        val options = PredictionShortcuts.suggest(balance, confirmed, draft.id, predictionHistory)
        val numbers = NumberFormat.getIntegerInstance()
        val percentages = NumberFormat.getPercentInstance()
        predictionPresets.isVisible = options.isNotEmpty()
        while (predictionPresets.childCount > options.size) predictionPresets.removeViewAt(options.size)
        options.forEachIndexed { index, option ->
            val button = predictionPresets.getChildAt(index) as? MaterialButton ?: MaterialButton(
                requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
            ).apply {
                minWidth = dp(48)
                minimumWidth = dp(48)
                textSize = 13f
                isAllCaps = false
                setPaddingRelative(dp(5), dp(3), dp(5), dp(3))
                setOnClickListener {
                    val shortcut = tag as PredictionShortcut
                    predictionBetAmount.setText(shortcut.points.toString())
                    predictionBetAmount.selectAll()
                }
                predictionPresets.addView(this, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ).apply { if (index > 0) marginStart = dp(4) })
            }
            button.isEnabled = !pending
            if (button.tag != option) {
                button.tag = option
                val amount = numbers.format(option.points)
                button.text = when {
                    option.maximum -> getString(R.string.prediction_max) + "\n" + amount
                    option.percent != null -> percentages.format(option.percent / 100.0) + "\n" + amount
                    else -> amount
                }
            }
        }
    }

    private fun updatePredictionSubmit() = with(binding) {
        val content = lastPredictionContent ?: return@with
        val format = NumberFormat.getInstance()
        val points = draft.amount.toIntOrNull()
        val limit = minOf(content.balance ?: MAX_PREDICTION_POINTS, MAX_PREDICTION_POINTS - draft.confirmed)
        val pending = content.bet.predictionId == draft.id && content.bet.inFlight
        val primary = MaterialColors.getColor(predictionCard, androidx.appcompat.R.attr.colorPrimary)
        var label: String? = null
        content.prediction.outcomes.orEmpty().forEachIndexed { index, outcome ->
            val card = predictionOutcomes.getChildAt(index) ?: return@forEachIndexed
            val selected = outcome.id != null && outcome.id == draft.outcome
            card.isSelected = selected
            (card.background as? GradientDrawable)?.setStroke(if (selected) dp(2) else 0, primary)
            if (selected && card.isEnabled) {
                label = predictionOutcomeLabel(outcome, index, predictionOutcomes.childCount)
            }
        }
        val valid = points != null && points in MIN_PREDICTION_POINTS..limit
        predictionRemaining.text = when {
            limit < MIN_PREDICTION_POINTS -> getString(R.string.channel_points_prediction_bet_unavailable)
            draft.amount.isEmpty() -> getString(R.string.channel_points_prediction_bet_limit, format.format(limit))
            !valid -> getString(R.string.channel_points_prediction_bet_range, MIN_PREDICTION_POINTS, limit)
            content.balance == null -> ""
            else -> getString(R.string.prediction_left, format.format(content.balance - points!!))
        }
        if (draft.confirmed > 0 && !pending && content.bet.error == null) {
            val current = format.format(draft.confirmed)
            val total = if (valid) "$current → ${format.format(draft.confirmed + points!!)}" else current
            predictionBetHint.text = getString(R.string.channel_points_prediction_bet_selected, total)
        }
        predictionSubmit.isEnabled = !pending && valid && label != null
        predictionSubmit.text = when {
            pending -> getString(R.string.channel_points_prediction_bet_pending)
            label == null -> getString(R.string.prediction_choose)
            points == null -> getString(R.string.prediction_add_points)
            else -> getString(if (draft.confirmed > 0) R.string.prediction_increase else R.string.prediction_commit,
                format.format(points), label)
        }
    }

    private fun addPredictionOutcome(
        container: LinearLayout,
        outcome: Prediction.PredictionOutcome,
        index: Int,
        outcomeCount: Int,
        totalPoints: Int?,
        numberFormat: NumberFormat,
        winner: Boolean,
        tie: Boolean,
        viewerSelected: Boolean,
    ) {
        val color = if (outcomeCount > 2) {
            BLUE_PREDICTION_COLOR
        } else {
            when {
                outcome.color.equals("PINK", true) -> PINK_PREDICTION_COLOR
                outcome.color.equals("BLUE", true) -> BLUE_PREDICTION_COLOR
                outcomeCount == 2 && index == 1 -> PINK_PREDICTION_COLOR
                else -> BLUE_PREDICTION_COLOR
            }
        }
        val percent = if (totalPoints != null && totalPoints > 0 && outcome.totalPoints != null) {
            ((outcome.totalPoints.toLong() * 100.0) / totalPoints).roundToInt().coerceIn(0, 100)
        } else null
        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.TRANSPARENT)
                if (viewerSelected) {
                    setStroke(
                        dp(2),
                        MaterialColors.getColor(this@ChannelPointsDialog.binding.predictionCard, androidx.appcompat.R.attr.colorPrimary),
                    )
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                if (outcomeCount == 2) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (outcomeCount == 2) weight = 1f
                bottomMargin = dp(4)
            }
        }
        content.contentDescription = outcomeDescription(outcome, index, outcomeCount)
        val titleRow = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        if (outcomeCount > 2 && !outcome.badgeUrl.isNullOrBlank()) {
            val badge = ImageView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    rightMargin = dp(4)
                }
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            requireContext().imageLoader.enqueue(
                ImageRequest.Builder(requireContext())
                    .data(outcome.badgeUrl)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .crossfade(true)
                    .target(badge)
                    .build(),
            )
            titleRow.addView(badge)
        }
        titleRow.addView(TextView(requireContext()).apply {
            text = predictionOutcomeLabel(outcome, index, outcomeCount)
            gravity = Gravity.CENTER
            maxLines = 2
            setHorizontallyScrolling(false)
            setTextColor(color)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { weight = 1f }
        })
        content.addView(titleRow)
        if (winner || tie) {
            content.addView(TextView(requireContext()).apply {
                text = getString(if (winner) R.string.channel_points_prediction_winner else R.string.channel_points_prediction_tie)
                gravity = Gravity.CENTER
                setTextColor(MaterialColors.getColor(binding.predictionCard, androidx.appcompat.R.attr.colorControlNormal))
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        }
        content.addView(TextView(requireContext()).apply {
            text = percent?.let { "$it%" } ?: "—"
            gravity = Gravity.CENTER
            setTextColor(color)
            textSize = 24f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        if (outcomeCount == 2) {
            val meter = FrameLayout(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(8),
                ).apply { topMargin = dp(2) }
            }
            percent?.let { value ->
                val fill = View(requireContext()).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(4).toFloat()
                        setColor(color)
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        0,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ).apply {
                        gravity = if (index == 0) Gravity.END else Gravity.START
                    }
                }
                meter.addView(fill)
                meter.doOnLayout {
                    (fill.layoutParams as FrameLayout.LayoutParams).width =
                        (meter.width * (value / 100f)).roundToInt()
                    fill.requestLayout()
                }
            }
            content.addView(meter)
        } else {
            content.addView(ProgressBar(requireContext(), null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = percent ?: 0
                progressTintList = ColorStateList.valueOf(color)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(8),
                ).apply { topMargin = dp(2) }
            })
        }
        content.addView(TextView(requireContext()).apply {
            text = buildList {
                outcome.totalPoints?.let { add(getString(R.string.channel_points_prediction_total_points, numberFormat.format(it))) }
                outcome.totalUsers?.let { add(getString(R.string.channel_points_prediction_total_users, numberFormat.format(it))) }
            }.ifEmpty { listOf(getString(R.string.channel_points_prediction_no_votes)) }.joinToString(" · ")
            gravity = Gravity.CENTER
            setTextColor(MaterialColors.getColor(binding.predictionCard, androidx.appcompat.R.attr.colorControlNormal))
            textSize = 12f
        })
        container.addView(content)
    }

    private fun outcomeDescription(
        outcome: Prediction.PredictionOutcome,
        index: Int,
        outcomeCount: Int,
    ): String? = if (outcomeCount > 2) {
        getString(
            R.string.channel_points_prediction_outcome_description,
            predictionOutcomeOrdinal(outcome, index),
            outcomeCount,
            outcome.title.orEmpty(),
        )
    } else {
        null
    }

    private fun placePredictionBet(
        input: EditText,
        outcomeId: String?,
        confirmedAmount: Int,
    ) {
        val points = input.text.toString().toIntOrNull()
        val balance = listener.channelPointsFlow().value?.balance
        val remaining = PredictionBetPolicy.remainingPoints(
            previousAmount = confirmedAmount,
            maximumPoints = MAX_PREDICTION_POINTS,
        )
        when {
            outcomeId.isNullOrBlank() -> input.error = getString(R.string.channel_points_prediction_bet_unavailable)
            points == null || !PredictionBetPolicy.canAddPoints(
                previousAmount = confirmedAmount,
                additionalPoints = points,
                minimumPoints = MIN_PREDICTION_POINTS,
                maximumPoints = MAX_PREDICTION_POINTS,
            ) -> input.error = if (remaining < MIN_PREDICTION_POINTS) {
                getString(
                    R.string.channel_points_prediction_bet_limit,
                    NumberFormat.getInstance().format(remaining),
                )
            } else {
                getString(
                    R.string.channel_points_prediction_bet_range,
                    MIN_PREDICTION_POINTS,
                    remaining,
                )
            }
            balance != null && points > balance -> input.error = getString(
                R.string.channel_points_prediction_bet_balance,
                NumberFormat.getInstance().format(balance),
            )
            else -> {
                input.error = null
                listener.betPrediction(outcomeId, points)
            }
        }
    }

    private fun addRow(container: LinearLayout, text: CharSequence) {
        val density = resources.displayMetrics.density
        val padding = (12 * density).roundToInt()
        val bottomMargin = (4 * density).roundToInt()
        container.addView(TextView(requireContext()).apply {
            this.text = text
            setPadding(padding, padding, padding, padding)
            setBackgroundResource(R.drawable.bg_channel_points_row)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                this.bottomMargin = bottomMargin
            }
        })
    }

    override fun onDestroyView() {
        rewardImageRequests.forEach(Disposable::dispose)
        rewardImageRequests.clear()
        balanceIconRequest?.dispose()
        balanceIconRequest = null
        balanceIconBound = false
        lastBalanceIconUrl = null
        lastPredictionContent = null
        lastPollChoices = null
        lastRewardCatalog = null
        lastStreakContent = null
        predictionAmountWatcher?.let { binding.predictionBetAmount.removeTextChangedListener(it) }
        predictionAmountWatcher = null
        channelPointsBalanceAnimator?.cancel()
        channelPointsBalanceAnimator = null
        lastChannelPointsBalance = null
        super.onDestroyView()
        _binding = null
    }

    private data class DialogState(
        val channelPoints: ChannelPoints?,
        val watchStreak: WatchStreak?,
        val poll: Poll?,
        val activePoll: Poll?,
        val pollSecondsLeft: Int?,
        val prediction: Prediction?,
        val ongoingPrediction: Prediction?,
        val predictionSecondsLeft: Int?,
        val pollVoteState: PollVoteState,
        val predictionBetState: PredictionBetState,
    )

    private data class BasicDialogState(
        val channelPoints: ChannelPoints?,
        val watchStreak: WatchStreak?,
        val poll: Poll?,
        val prediction: Prediction?,
    )

    private data class ActiveDialogState(
        val activePoll: Poll?,
        val ongoingPrediction: Prediction?,
        val pollSecondsLeft: Int?,
        val predictionSecondsLeft: Int?,
        val pollVoteState: PollVoteState,
        val predictionBetState: PredictionBetState,
    )

    private data class ActiveTimingState(
        val activePoll: Poll?,
        val ongoingPrediction: Prediction?,
        val pollSecondsLeft: Int?,
        val predictionSecondsLeft: Int?,
    )

}
