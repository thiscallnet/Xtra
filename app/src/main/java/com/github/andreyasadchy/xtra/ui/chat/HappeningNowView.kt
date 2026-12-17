package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.format.DateUtils
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar

internal class HappeningNowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    data class RenderState(
        val gift: HappeningNowGift?,
        val activePrediction: Prediction?,
        val recentPredictionResult: Prediction?,
        val activePoll: Poll?,
        val canBetPrediction: Boolean,
        val canVotePoll: Boolean,
        val newIds: Set<String>,
        val dismissedIds: Set<String>,
    )

    private data class RenderActions(
        val onOpenChannelPoints: (ChannelPointsDialog.Section) -> Unit,
        val onOpenHistoricalPrediction: (Prediction) -> Unit,
        val onOpenGiftProfile: (HappeningNowGift) -> Unit,
        val onDismiss: (String) -> Unit,
        val onRestore: (String) -> Unit,
        val isPredictionTracked: (String) -> Boolean,
        val onTogglePredictionTracking: (Prediction) -> Unit,
    )

    private data class ExpandedCardsKey(
        val gift: HappeningNowGift?,
        val activePrediction: Prediction?,
        val recentPredictionResult: Prediction?,
        val activePoll: Poll?,
        val canBetPrediction: Boolean,
        val canVotePoll: Boolean,
        val dismissedIds: Set<String>,
        val activePredictionTracked: Boolean,
    )

    private val inflater = LayoutInflater.from(context)
    private val title: TextView
    private val chevron: ImageView
    private val newBadge: TextView
    private val cards: LinearLayout

    private var historyExpanded = false
    private var expanded = true
    private var expandedCardKey: String? = null
    private var visibleNewCount = 0
    private var latestPredictionSecondsLeft: Int? = null
    private var latestPollSecondsLeft: Int? = null
    private var activePredictionTimer: TextView? = null
    private var activePollTimer: TextView? = null
    private var compactMode = false
    private var expansionChangedByUser = false
    private var latestRenderState: RenderState? = null
    private var latestRenderActions: RenderActions? = null
    private var renderedExpandedCardsKey: ExpandedCardsKey? = null

    init {
        orientation = VERTICAL
        inflater.inflate(R.layout.view_happening_now, this, true)

        title = findViewById(R.id.happeningTitle)
        chevron = findViewById(R.id.happeningChevron)
        newBadge = findViewById(R.id.happeningNewBadge)
        cards = findViewById(R.id.happeningCards)

        val header = findViewById<View>(R.id.happeningHeader)
        header.setOnClickListener {
            expansionChangedByUser = true
            expanded = !expanded
            updateExpandedState()
            if (expanded) {
                cards.getChildAt(0)?.let { firstCard ->
                    (parent?.parent as? ChatTopOverlayScrollView)?.revealDescendant(
                        descendant = firstCard,
                        keepVisible = header,
                    )
                }
            }
        }

        visibility = GONE
    }

    internal fun setCompactMode(compact: Boolean) {
        if (compactMode == compact) return
        compactMode = compact
        if (!expansionChangedByUser) {
            expanded = !compact
            updateExpandedState()
        }
    }

    /**
     * Adds content-coordinate breakpoints for the scroll view's resting edge.
     * The header, new badge, and each activity card are all complete units;
     * the outer scroll view adds its own padding after these coordinates.
     */
    internal fun appendOverlayBreakpoints(top: Int, breakpoints: MutableList<Int>) {
        var childTop = paddingTop
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility != View.VISIBLE) continue

            val margins = child.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            childTop += margins?.topMargin ?: 0
            val childBottom = childTop + child.measuredHeight
            val bottomWithMargin = childBottom + (margins?.bottomMargin ?: 0)

            when (child.id) {
                R.id.happeningHeader -> breakpoints += top + bottomWithMargin

                R.id.happeningCards -> {
                    val cardContainer = child as? LinearLayout
                    if (cardContainer != null) {
                        var cardTop = cardContainer.paddingTop
                        for (cardIndex in 0 until cardContainer.childCount) {
                            val card = cardContainer.getChildAt(cardIndex)
                            if (card.visibility != View.VISIBLE) continue
                            val cardMargins = card.layoutParams as? android.view.ViewGroup.MarginLayoutParams
                            cardTop += cardMargins?.topMargin ?: 0
                            val cardBottom = cardTop + card.measuredHeight
                            breakpoints += top + childTop + cardBottom +
                                (cardMargins?.bottomMargin ?: 0)
                            cardTop = cardBottom + (cardMargins?.bottomMargin ?: 0)
                        }
                    }
                }
            }

            childTop = bottomWithMargin
        }

        breakpoints += top + childTop + paddingBottom
    }

    fun render(
        state: RenderState,
        onOpenChannelPoints: (ChannelPointsDialog.Section) -> Unit,
        onOpenHistoricalPrediction: (Prediction) -> Unit,
        onOpenGiftProfile: (HappeningNowGift) -> Unit,
        onDismiss: (String) -> Unit,
        onRestore: (String) -> Unit,
        isPredictionTracked: (String) -> Boolean = { false },
        onTogglePredictionTracking: (Prediction) -> Unit = {},
    ) {
        val overlayScrollView = parent?.parent as? ChatTopOverlayScrollView
        val previousScrollY = overlayScrollView?.scrollY ?: 0
        val previous = latestRenderState
        latestRenderState = state
        latestRenderActions = RenderActions(
            onOpenChannelPoints = onOpenChannelPoints,
            onOpenHistoricalPrediction = onOpenHistoricalPrediction,
            onOpenGiftProfile = onOpenGiftProfile,
            onDismiss = onDismiss,
            onRestore = onRestore,
            isPredictionTracked = isPredictionTracked,
            onTogglePredictionTracking = onTogglePredictionTracking,
        )
        val visibleKeys = mutableListOf<String>()
        var dismissal: Pair<String, String>? = null
        fun include(key: String, label: () -> String) {
            if (key !in state.dismissedIds) {
                visibleKeys += key
            } else if (previous != null && key !in previous.dismissedIds) {
                dismissal = key to label()
            }
        }

        state.gift?.let { gift ->
            include(HappeningNowKeys.gift(gift.stableId)) {
                val name = gift.gifterDisplayName?.takeUnless { gift.isAnonymous || it.isBlank() }
                    ?: context.getString(R.string.chat_event_anonymous)
                context.getString(R.string.happening_now_gifted_subs, name)
            }
        }
        state.activePrediction?.id?.takeIf { it.isNotBlank() }?.let {
            include(HappeningNowKeys.prediction(it)) { context.getString(R.string.happening_now_prediction) }
        }
        state.recentPredictionResult?.id?.takeIf { it.isNotBlank() && it != state.activePrediction?.id }?.let {
            include(HappeningNowKeys.predictionResult(it)) { context.getString(R.string.happening_now_prediction_result) }
        }
        state.activePoll?.id?.takeIf { it.isNotBlank() }?.let {
            include(HappeningNowKeys.poll(it)) { context.getString(R.string.happening_now_poll) }
        }

        // The last dismissal also hides the inline Undo controls.
        if (isShown && visibleKeys.isEmpty()) {
            dismissal?.let { (key, label) ->
                Snackbar.make(this, label, Snackbar.LENGTH_LONG)
                    .setAction(R.string.search_history_undo) { onRestore(key) }
                    .show()
            }
        }
        val count = visibleKeys.size
        if (expandedCardKey !in visibleKeys) {
            expandedCardKey = null
        }
        isVisible = count > 0

        if (count == 0) {
            historyExpanded = false
            visibleNewCount = 0
            updateExpandedState()
            overlayScrollView?.restoreScrollPosition(previousScrollY)
            return
        }

        title.text = context.getString(R.string.happening_now_title, count)

        visibleNewCount = visibleKeys.count { it in state.newIds }
        newBadge.text = resources.getQuantityString(
            R.plurals.happening_now_new_events,
            visibleNewCount,
            visibleNewCount,
        )

        updateExpandedState()
        overlayScrollView?.restoreScrollPosition(previousScrollY)
    }

    private fun renderExpandedCards() {
        if (!expanded || !isVisible) {
            if (cards.childCount > 0) cards.removeAllViews()
            clearActiveTimers()
            renderedExpandedCardsKey = null
            return
        }
        val state = latestRenderState ?: return
        val actions = latestRenderActions ?: return
        val activePredictionId = state.activePrediction?.id?.takeIf { it.isNotBlank() }
        val activePredictionTracked = activePredictionId?.let(actions.isPredictionTracked) == true
        val cardsKey = ExpandedCardsKey(
            gift = state.gift,
            activePrediction = state.activePrediction,
            recentPredictionResult = state.recentPredictionResult,
            activePoll = state.activePoll,
            canBetPrediction = state.canBetPrediction,
            canVotePoll = state.canVotePoll,
            dismissedIds = state.dismissedIds,
            activePredictionTracked = activePredictionTracked,
        )
        if (cardsKey == renderedExpandedCardsKey) {
            updateTimerView(activePredictionTimer, latestPredictionSecondsLeft)
            updateTimerView(activePollTimer, latestPollSecondsLeft)
            return
        }

        cards.removeAllViews()
        clearActiveTimers()

        state.activePrediction?.let { prediction ->
            val id = prediction.id?.takeIf { it.isNotBlank() }
            if (id != null) {
                val key = HappeningNowKeys.prediction(id)
                if (key !in state.dismissedIds) {
                    addPredictionCard(
                        prediction = prediction,
                        stableKey = key,
                        canBet = state.canBetPrediction,
                        historicalResult = false,
                        onOpenChannelPoints = actions.onOpenChannelPoints,
                        onOpenHistoricalPrediction = actions.onOpenHistoricalPrediction,
                        onDismiss = actions.onDismiss,
                        isTracked = activePredictionTracked,
                        onToggleTracking = actions.onTogglePredictionTracking,
                    )
                }
            }
        }

        state.activePoll?.let { poll ->
            val id = poll.id?.takeIf { it.isNotBlank() }
            if (id != null) {
                val key = HappeningNowKeys.poll(id)
                if (key !in state.dismissedIds) {
                    addPollCard(
                        poll = poll,
                        stableKey = key,
                        canVote = state.canVotePoll,
                        onOpenChannelPoints = actions.onOpenChannelPoints,
                        onDismiss = actions.onDismiss,
                    )
                }
            }
        }

        fun addRestore(key: String, label: Int) {
            if (key !in state.dismissedIds) return
            cards.addView(summaryButton().apply {
                text = context.getString(label) + "  \u00b7  " + context.getString(R.string.search_history_undo)
                setOnClickListener { actions.onRestore(key) }
            })
        }
        activePredictionId?.let { addRestore(HappeningNowKeys.prediction(it), R.string.happening_now_prediction) }
        state.activePoll?.id?.let { addRestore(HappeningNowKeys.poll(it), R.string.happening_now_poll) }
        val summaries = buildList {
            state.gift?.takeUnless { HappeningNowKeys.gift(it.stableId) in state.dismissedIds }?.let { gift ->
                val name = gift.gifterDisplayName?.takeUnless { gift.isAnonymous || it.isBlank() }
                    ?: context.getString(R.string.chat_event_anonymous)
                add(name + " " + context.getString(R.string.happening_now_gift_count, gift.count))
            }
            state.recentPredictionResult?.id?.takeIf { it.isNotBlank() && it != activePredictionId }?.let {
                val key = HappeningNowKeys.predictionResult(it)
                if (key in state.dismissedIds) addRestore(key, R.string.happening_now_prediction_result)
                else add(context.getString(R.string.happening_now_prediction_result))
            }
        }
        if (summaries.isEmpty()) {
            historyExpanded = false
        } else {
            cards.addView(summaryButton().apply {
                text = summaries.joinToString("  \u00b7  ")
                fun updateChevron() {
                    setIconResource(
                        if (historyExpanded) R.drawable.ic_happening_now_chevron_up
                        else R.drawable.ic_happening_now_chevron_down,
                    )
                }
                updateChevron()
                setOnClickListener {
                    historyExpanded = !historyExpanded
                    updateChevron()
                    val firstHistoryIndex = cards.indexOfChild(this) + 1
                    if (historyExpanded) {
                        addHistoryCards(state, actions)
                        val overlay = this@HappeningNowView.parent?.parent as? ChatTopOverlayScrollView
                        cards.getChildAt(firstHistoryIndex)?.let { overlay?.revealDescendant(it, this) }
                    } else {
                        cards.removeViews(firstHistoryIndex, cards.childCount - firstHistoryIndex)
                    }
                }
            })
        }
        if (historyExpanded) addHistoryCards(state, actions)
        renderedExpandedCardsKey = cardsKey
    }

    private fun summaryButton() =
        inflater.inflate(R.layout.view_happening_now_summary, cards, false) as MaterialButton

    private fun addHistoryCards(state: RenderState, actions: RenderActions) {
        state.gift?.let { gift ->
            val key = HappeningNowKeys.gift(gift.stableId)
            if (key !in state.dismissedIds) addGiftCard(gift, actions.onDismiss, actions.onOpenGiftProfile)
        }

        state.recentPredictionResult?.let { prediction ->
            val id = prediction.id?.takeIf { it.isNotBlank() }
            if (id != null && id != state.activePrediction?.id) {
                val key = HappeningNowKeys.predictionResult(id)
                if (key !in state.dismissedIds) {
                    addPredictionCard(
                        prediction = prediction,
                        stableKey = key,
                        canBet = false,
                        historicalResult = true,
                        onOpenChannelPoints = actions.onOpenChannelPoints,
                        onOpenHistoricalPrediction = actions.onOpenHistoricalPrediction,
                        onDismiss = actions.onDismiss,
                        isTracked = false,
                        onToggleTracking = {},
                    )
                }
            }
        }
    }

    private fun clearActiveTimers() {
        activePredictionTimer = null
        activePollTimer = null
    }

    fun updateTimers(
        predictionSecondsLeft: Int?,
        pollSecondsLeft: Int?,
    ) {
        latestPredictionSecondsLeft = predictionSecondsLeft
        latestPollSecondsLeft = pollSecondsLeft
        updateTimerView(
            timer = activePredictionTimer,
            secondsLeft = predictionSecondsLeft,
        )
        updateTimerView(
            timer = activePollTimer,
            secondsLeft = pollSecondsLeft,
        )
    }

    private fun updateExpandedState() {
        cards.isVisible = expanded
        newBadge.isVisible = expanded && visibleNewCount > 0
        renderExpandedCards()

        chevron.setImageResource(
            if (expanded) {
                R.drawable.ic_happening_now_chevron_up
            } else {
                R.drawable.ic_happening_now_chevron_down
            },
        )

        chevron.contentDescription = context.getString(
            if (expanded) {
                R.string.happening_now_collapse
            } else {
                R.string.happening_now_expand
            },
        )
    }

    private fun addGiftCard(
        gift: HappeningNowGift,
        onDismiss: (String) -> Unit,
        onOpenGiftProfile: (HappeningNowGift) -> Unit,
    ) {
        val view = inflater.inflate(
            R.layout.view_happening_now_gift_card,
            cards,
            false,
        )

        // Keep the overlay in the touch hierarchy even when the gift is anonymous.
        // Otherwise a tap can fall through to the chat row underneath it.
        view.setOnClickListener {
            onOpenGiftProfile(gift)
        }

        bindDismiss(view.findViewById(R.id.happeningMore), HappeningNowKeys.gift(gift.stableId), onDismiss)
        val giftText = view.findViewById<TextView>(R.id.happeningGiftText)
        val giftCount = view.findViewById<TextView>(R.id.happeningGiftCount)
        val gifterDisplayName = if (gift.isAnonymous) {
            context.getString(R.string.chat_event_anonymous)
        } else {
            gift.gifterDisplayName.orEmpty()
        }
        val text = context.getString(
            R.string.happening_now_gifted_subs,
            gifterDisplayName,
        )

        giftText.text = SpannableString(text).apply {
            setSpan(
                StyleSpan(Typeface.BOLD),
                0,
                gifterDisplayName.length.coerceAtMost(length),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        giftCount.text = context.getString(
            R.string.happening_now_gift_count,
            gift.count,
        )

        cards.addView(view)
    }

    private fun addPredictionCard(
        prediction: Prediction,
        stableKey: String,
        canBet: Boolean,
        historicalResult: Boolean,
        onOpenChannelPoints: (ChannelPointsDialog.Section) -> Unit,
        onOpenHistoricalPrediction: (Prediction) -> Unit,
        onDismiss: (String) -> Unit,
        isTracked: Boolean,
        onToggleTracking: (Prediction) -> Unit,
    ) {
        val view = inflater.inflate(
            R.layout.view_happening_now_activity_card,
            cards,
            false,
        )

        val kicker = view.findViewById<TextView>(R.id.happeningKicker)
        val cardTitle = view.findViewById<TextView>(R.id.happeningCardTitle)
        val subtitle = view.findViewById<TextView>(R.id.happeningSubtitle)
        val timer = view.findViewById<TextView>(R.id.happeningTimer)
        val action = view.findViewById<MaterialButton>(R.id.happeningAction)
        val more = view.findViewById<ImageButton>(R.id.happeningMore)
        val progress = view.findViewById<LinearLayout>(R.id.happeningProgress)
        val trackAction = view.findViewById<ImageButton>(R.id.predictionTrackAction)
        val outcomes = prediction.outcomes.orEmpty()

        if (historicalResult) {
            kicker.isVisible = false
            cardTitle.text = prediction.title
                ?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.happening_now_prediction_result)

            val winner = outcomes.firstOrNull {
                !prediction.winningOutcomeId.isNullOrBlank() &&
                    it.id == prediction.winningOutcomeId
            }
            if (winner != null) {
                val points = TwitchApiHelper.formatCount(
                    winner.totalPoints ?: 0,
                    compact = true,
                )
                subtitle.text = context.getString(
                    R.string.happening_now_go_to,
                    points,
                    winner.title.orEmpty(),
                )
                subtitle.isVisible = true
            } else {
                subtitle.isVisible = false
            }

            action.setText(R.string.happening_now_see_details)
            action.setOnClickListener { onOpenHistoricalPrediction(prediction) }
            progress.isVisible = false
        } else {
            trackAction.isVisible = true
            trackAction.contentDescription = context.getString(if (isTracked) R.string.prediction_untrack else R.string.prediction_track)
            trackAction.setImageResource(if (isTracked) R.drawable.ic_pref_star else R.drawable.ic_prediction_track_outline)
            trackAction.setColorFilter(themeColor(androidx.appcompat.R.attr.colorPrimary))
            trackAction.setOnClickListener {
                onToggleTracking(prediction)
                renderExpandedCards()
            }
            activePredictionTimer = timer
            kicker.setText(R.string.happening_now_prediction)

            val totals = happeningNowPredictionTotals(outcomes)
            cardTitle.text = prediction.title
                ?.takeIf { it.isNotBlank() }
                ?: totals
                ?: context.getString(R.string.happening_now_prediction)

            bindPredictionTotals(view, outcomes, subtitle)

            action.setText(
                if (canBet) {
                    R.string.happening_now_predict
                } else {
                    R.string.happening_now_see_details
                },
            )
            action.setOnClickListener { onOpenChannelPoints(ChannelPointsDialog.Section.PREDICTION) }
            bindProgress(progress, outcomes.map { it.totalPoints ?: 0 }) { index ->
                predictionColor(outcomes[index], index, outcomes.size)
            }
        }

        bindDismiss(more, stableKey, onDismiss)
        view.findViewById<View>(R.id.happeningCardContent).setOnClickListener {
            toggleExpandedTitle(stableKey, cardTitle, timer)
        }
        if (!historicalResult) {
            updateTimerView(timer, latestPredictionSecondsLeft)
        }
        applyExpandedState(stableKey, cardTitle, timer)
        cards.addView(view)
    }

    private fun addPollCard(
        poll: Poll,
        stableKey: String,
        canVote: Boolean,
        onOpenChannelPoints: (ChannelPointsDialog.Section) -> Unit,
        onDismiss: (String) -> Unit,
    ) {
        val view = inflater.inflate(
            R.layout.view_happening_now_activity_card,
            cards,
            false,
        )

        val kicker = view.findViewById<TextView>(R.id.happeningKicker)
        val cardTitle = view.findViewById<TextView>(R.id.happeningCardTitle)
        val subtitle = view.findViewById<TextView>(R.id.happeningSubtitle)
        val timer = view.findViewById<TextView>(R.id.happeningTimer)
        val action = view.findViewById<MaterialButton>(R.id.happeningAction)
        val more = view.findViewById<ImageButton>(R.id.happeningMore)
        val progress = view.findViewById<LinearLayout>(R.id.happeningProgress)

        kicker.setText(R.string.happening_now_poll)
        cardTitle.text = poll.title.orEmpty()
        subtitle.text = context.getString(
            R.string.happening_now_votes,
            TwitchApiHelper.formatCount(poll.totalVotes ?: 0, compact = true),
        )
        subtitle.isVisible = true
        action.setText(
            if (canVote) {
                R.string.happening_now_vote
            } else {
                R.string.happening_now_see_details
            },
        )
        action.setOnClickListener { onOpenChannelPoints(ChannelPointsDialog.Section.POLL) }
        activePollTimer = timer
        bindProgress(progress, poll.choices.orEmpty().map { it.totalVotes ?: 0 })
        bindDismiss(more, stableKey, onDismiss)
        view.findViewById<View>(R.id.happeningCardContent).setOnClickListener {
            toggleExpandedTitle(stableKey, cardTitle, timer)
        }
        updateTimerView(timer, latestPollSecondsLeft)
        applyExpandedState(stableKey, cardTitle, timer)
        cards.addView(view)
    }

    private fun bindPredictionTotals(
        view: View,
        outcomes: List<Prediction.PredictionOutcome>,
        subtitle: TextView,
    ) {
        val totals = view.findViewById<LinearLayout>(R.id.happeningPredictionTotals)
        totals.removeAllViews()
        subtitle.isVisible = false

        if (outcomes.size < 2) {
            totals.isVisible = false
            return
        }

        outcomes.take(2).forEachIndexed { index, outcome ->
            if (index > 0) {
                totals.addView(TextView(context).apply {
                    text = " vs "
                    setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    textSize = 13f
                })
            }

            totals.addView(TextView(context).apply {
                text = TwitchApiHelper.formatCount(outcome.totalPoints ?: 0, compact = true)
                setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
                textSize = 13f
                val dot = predictionColorDot(outcome, index, outcomes.size)
                dot.setBounds(0, 0, dp(8), dp(8))
                setCompoundDrawablesRelative(dot, null, null, null)
                compoundDrawablePadding = dp(4)
            })
        }

        totals.isVisible = true
    }

    private fun predictionColorDot(
        outcome: Prediction.PredictionOutcome,
        index: Int,
        outcomeCount: Int,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(predictionColor(outcome, index, outcomeCount))
        setSize(dp(8), dp(8))
    }

    private fun predictionColor(
        outcome: Prediction.PredictionOutcome,
        index: Int,
        outcomeCount: Int,
    ): Int = when {
        outcomeCount > 2 -> Color.rgb(70, 132, 255)
        outcome.color.equals("PINK", ignoreCase = true) -> Color.rgb(238, 23, 153)
        outcome.color.equals("BLUE", ignoreCase = true) -> Color.rgb(70, 132, 255)
        outcomeCount == 2 && index == 1 -> Color.rgb(238, 23, 153)
        else -> Color.rgb(70, 132, 255)
    }

    private fun toggleExpandedTitle(
        stableKey: String,
        title: TextView,
        timer: TextView,
    ) {
        expandedCardKey = if (expandedCardKey == stableKey) null else stableKey
        applyExpandedState(stableKey, title, timer)
    }

    private fun applyExpandedState(
        stableKey: String,
        title: TextView,
        timer: TextView,
    ) {
        val isExpanded = expandedCardKey == stableKey
        title.maxLines = if (isExpanded) Int.MAX_VALUE else 2
        title.ellipsize = if (isExpanded) null else android.text.TextUtils.TruncateAt.END
        timer.isVisible = !timer.text.isNullOrBlank()
    }

    private fun updateTimerView(timer: TextView?, secondsLeft: Int?) {
        timer ?: return
        val time = secondsLeft?.takeIf { it >= 0 }?.let { DateUtils.formatElapsedTime(it.toLong()) }.orEmpty()
        if (timer.text != time) timer.text = time
        timer.isVisible = time.isNotEmpty()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun bindProgress(container: LinearLayout, values: List<Int>, color: ((Int) -> Int)? = null) {
        container.removeAllViews()

        if (values.size < 2) {
            container.isVisible = false
            return
        }

        container.isVisible = true
        val allZero = values.all { it <= 0 }
        values.forEachIndexed { index, value ->
            val segment = View(context).apply {
                setBackgroundColor(
                    color?.invoke(index) ?: ContextCompat.getColor(
                        context,
                        if (index % 2 == 0) {
                            R.color.twitchPurpleLight
                        } else {
                            R.color.twitchPurpleDark
                        },
                    ),
                )
            }
            container.addView(
                segment,
                LayoutParams(
                    0,
                    LayoutParams.MATCH_PARENT,
                    if (allZero) 1f else value.coerceAtLeast(1).toFloat(),
                ),
            )
        }
    }

    private fun themeColor(attribute: Int): Int =
        MaterialColors.getColor(this, attribute)

    private fun bindDismiss(
        anchor: ImageButton,
        stableKey: String,
        onDismiss: (String) -> Unit,
    ) {
        anchor.setOnClickListener { onDismiss(stableKey) }
    }
}
