package com.github.andreyasadchy.xtra.ui.chat.v2.ui

import android.graphics.Color
import android.os.SystemClock
import android.os.Trace
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.ui.chat.ChatStripes
import com.github.andreyasadchy.xtra.ui.chat.ReplayMessageWindow
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGifInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatDecorationSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogState
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatColorResolver
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatMetadataSettlement
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationResolver
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationLabels
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.resolveChatEventPalette
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ActiveChatSession
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineDelta
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineStore
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ScrollbackPage
import com.github.andreyasadchy.xtra.ui.chat.v2.session.VersionedTimelineSnapshot
import com.github.andreyasadchy.xtra.ui.chat.ChatRenderStyle
import com.github.andreyasadchy.xtra.ui.chat.chatTextRelativeTwitchSmilieHeightPx
import com.github.andreyasadchy.xtra.ui.chat.resolveChatTranslationAppearance
import com.github.andreyasadchy.xtra.ui.chat.resolveChatHighlightSettings
import com.github.andreyasadchy.xtra.util.chat.legacyThreadParentId
import com.github.andreyasadchy.xtra.util.ChatBatchingPreferences
import com.github.andreyasadchy.xtra.util.ChatRenderDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationCatalog
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.google.android.material.color.MaterialColors

internal data class ChatThreadEntry(val message: ChatMessage, val row: ChatRowUiModel, val appended: Boolean)

internal fun countNewLiveMessages(
    previousIds: Set<ChatMessageId>?,
    previousTailId: ChatMessageId?,
    messages: List<com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage>,
): Int {
    if (previousIds == null || previousTailId == null) return 0
    val previousTailIndex = messages.indexOfFirst { it.id == previousTailId }
    if (previousTailIndex == -1) return 0
    return messages.asSequence()
        .drop(previousTailIndex + 1)
        .count { it.id !in previousIds }
}

/**
 * Bridges a playback-owned v2 session to one disposable RecyclerView renderer.
 *
 * The collector is lifecycle-owned by the Fragment view. The session, timeline,
 * and asset repository are not. When the view is absent this class has no active
 * collection, no snapshot materialization, and no drawable callbacks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatV2RendererController(
    private val recyclerView: RecyclerView,
    private val activeSessions: Flow<ActiveChatSession?>,
    private val assets: ChatAssetRepository,
    private val expectedChannelId: String,
    private val expectedChannelLogin: String,
    private val initialState: ChatViewportState = ChatViewportState(),
    emoteHeightPx: Int = 28,
    badgeHeightPx: Int = 18,
    messageTextSizeSp: Float = 14f,
    animateGifs: Boolean = true,
    gifDisplayMode: com.github.andreyasadchy.xtra.ui.chat.ChatGifDisplayMode = com.github.andreyasadchy.xtra.ui.chat.ChatGifDisplayMode.LARGE,
    showBadges: Boolean = true,
    enableOverlayEmotes: Boolean = true,
    firstMessageVisibility: Int = 0,
    boldNames: Boolean = false,
    private val nameDisplay: String = "0",
    private val randomUsernameColors: Boolean = false,
    private val showSystemMessageEmotes: Boolean = true,
    private val showNamePaints: Boolean = true,
    private val showThirdPartyBadges: Boolean = true,
    private val showPersonalEmotes: Boolean = true,
    private val translation: (ChatMessage) -> String? = { null },
    private val onTranslateMessage: (ChatMessage) -> Unit = {},
    translateAllMessages: Boolean = false,
    timestampFormat: String? = "0",
    showTimestamps: Boolean = false,
    private val readableUsernameColors: Boolean = true,
    private val backgroundColor: Int = 0xFF101010.toInt(),
    private val rowBackgroundColor: Int = backgroundColor,
    timelineSurface: Int? = null,
    private val messageTextColor: Int? = null,
    private val secondaryTextColor: Int? = null,
    private val presentationLabels: ChatPresentationLabels = ChatPresentationLabels(),
    private val onStateChanged: (ChatViewportState) -> Unit = {},
    private val onMessageLongClick: (ChatMessage) -> Unit = {},
    private val onReplyClick: (ChatMessage) -> Unit = {},
    private val rewardCatalog: Flow<ChatRewardCatalog> = flowOf(ChatRewardCatalog()),
    private val rewardCatalogSettled: Flow<Boolean> = flowOf(true),
    private val decorationCatalog: Flow<ChatDecorationSnapshot> = flowOf(ChatDecorationSnapshot()),
    private val onEmoteClick: (ChatEmoteInteraction) -> Unit = {},
    private val onGifClick: (ChatGifInteraction) -> Unit = {},
    private val swipeReplyAction: ((ChatMessage) -> (() -> Unit)?)? = null,
    private val onThreadWindowChanged: (appendedCount: Int) -> Unit = {},
    private val onPublicationChanged: (List<ChatMessage>, List<ChatRowUiModel>, Int?, Int?) -> Unit = { _, _, _, _ -> },
    // Message cards follow the visible window, even while the live tail keeps advancing.
    private val onDisplayedRowsChanged: (List<ChatMessage>, List<ChatRowUiModel>) -> Unit = { _, _ -> },
    private val onTranslationSession: (ChatSessionKey) -> Unit = {},
) {
    private var effectiveRowBackgroundColor = rowBackgroundColor
    private var translationAppearance = resolveChatTranslationAppearance(recyclerView.context)
    private var renderStyle = ChatRenderStyle(
        textSizeSp = messageTextSizeSp,
        emoteHeightPx = emoteHeightPx,
        twitchSmilieHeightPx = chatTextRelativeTwitchSmilieHeightPx(recyclerView.context, messageTextSizeSp),
        badgeHeightPx = badgeHeightPx,
        animateGifs = animateGifs,
        showBadges = showBadges,
        enableOverlayEmotes = enableOverlayEmotes,
        firstMessageVisibility = firstMessageVisibility,
        boldNames = boldNames,
        showTimestamps = showTimestamps,
            timestampFormat = timestampFormat,
            gifDisplayMode = gifDisplayMode,
    )
    internal val stripes = ChatStripes(recyclerView)
    private val adapter = ChatTimelineAdapter(
        assets,
        renderStyle.textSizeSp,
        renderStyle.animateGifs,
        timelineSurface = timelineSurface,
        onMessageLongClick = { id ->
            displayedMessages().firstOrNull { it.id == id }?.let(onMessageLongClick)
        },
        onMessageClick = { id ->
            displayedMessages().firstOrNull { it.id == id }?.let(onMessageLongClick)
        },
        onReplyClick = { id ->
            displayedMessages().firstOrNull { it.id == id }?.let(onReplyClick)
        },
        onEmoteClick = onEmoteClick,
        onGifClick = onGifClick,
        useGesturePreferences = true,
        swipeReplyAction = swipeReplyAction?.let { resolve ->
            { id -> displayedMessages().lastOrNull { it.id == id }?.let(resolve) }
        },
        messageTextColor = messageTextColor,
        edgePaddingDp = renderStyle.edgePaddingDp,
        lineHeightPx = renderStyle.emoteHeightPx,
    )
    private val viewport = ChatViewportController(recyclerView, initialState)
    private var highlightSettings = resolveChatHighlightSettings(recyclerView.context)
    private val presentation = createPresentation(readableUsernameColors, backgroundColor, renderStyle)
    private var collectionJob: Job? = null
    private var styleRefreshJob: Job? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var currentKey: ChatSessionKey? = null
    private val previousIds = HashSet<ChatMessageId>()
    private var hasPreviousIds = false
    private var previousTailId: ChatMessageId? = null
    private val latestMessages = ArrayDeque<ChatMessage>()
    private val latestRows = ArrayDeque<ChatRowUiModel>()
    private var latestPublication: PresentationPublication? = null
    private var committedPublication: PresentationPublication? = null
    private val reuseIndex = ChatPresentationReuseIndex()
    private val presentationSnapshot = ChatPresentationSnapshot()
    private val rendererVisible = MutableStateFlow(true)
    private var translateAllMessages = translateAllMessages
    private val requestedTranslationIds = HashSet<ChatMessageId>()
    private val pendingTranslations = linkedSetOf<String>()
    private var targetChanged = false
    private var updatingRows = 0
    private var translationPosted = false
    private val translationUpdate = Runnable {
        translationPosted = false
        if (updatingRows == 0 && rendererVisible.value && lifecycleOwner != null) {
            if (recyclerView.isComputingLayout) scheduleTranslations() else applyTranslations()
        }
    }
    private var externalMessages: List<ChatMessage>? = null
    private var externalCatalog = ChatCatalogSnapshot(revision = 0L)
    private var externalTimelineVersion = 0L
    private var externalTimelineDelta: ChatTimelineDelta = ChatTimelineDelta.Full

    private var historyPage: ScrollbackPage? = null
    private var historyJob: Job? = null
    private val historyScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy != 0) maybePage(dy < 0)
        }
    }

    init {
        recyclerView.itemAnimator = null
        // Its bounds come from the chat viewport, never from the number/height of rows.
        recyclerView.setHasFixedSize(true)
        recyclerView.layoutManager = LinearLayoutManager(recyclerView.context).apply {
            stackFromEnd = true
        }
        recyclerView.adapter = adapter
        recyclerView.addOnScrollListener(historyScrollListener)
        adapter.stripes = stripes
        stripes.refresh()
    }

    val state: ChatViewportState
        get() {
            val state = viewport.state
            if (state.followMode == FollowMode.FOLLOWING_BOTTOM) return state
            return state.copy(anchor = viewport.captureAnchor(adapter) ?: state.anchor)
        }

    private fun displayedMessages(): List<ChatMessage> = historyPage?.messages ?: latestMessages

    // A scrollback page can overlap the live window. Keep chronological order and
    // prefer the live copy of an overlapping message and its compiled row.
    internal fun replyThread(root: String, appendedCount: Int = 0): List<ChatThreadEntry> {
        val entries = linkedMapOf<ChatMessageId, ChatThreadEntry>()
        fun collect(messages: List<ChatMessage>, rows: List<ChatRowUiModel>, appended: Int) {
            messages.forEachIndexed { index, message ->
                if (message.id.value == root || message.reply?.legacyThreadParentId() == root) {
                    val row = rows.getOrNull(index) ?: return@forEachIndexed
                    if (row.id == message.id) {
                        entries[message.id] = ChatThreadEntry(message, row, index >= messages.size - appended)
                    }
                }
            }
        }
        historyPage?.let { collect(it.messages, adapter.currentList, 0) }
        collect(latestMessages, latestRows, appendedCount)
        return entries.values.toList()
    }

    internal fun messagesBelow(lastVisible: Int): Long {
        val page = historyPage
        val archiveEnd = committedPublication?.store?.archiveEnd ?: 0L
        return countBelow(lastVisible, adapter.itemCount, page?.firstPosition, archiveEnd, latestMessages.size)
    }

    internal fun currentMessages(): List<ChatMessage> = displayedMessages().toList()
    internal fun currentRows(): List<ChatRowUiModel> = adapter.currentList

    // The live renderer keeps consuming deltas while the reader is on an older page.
    // Overlapping windows leave room for a fling to continue during background compilation.
    private fun maybePage(older: Boolean) {
        val store = committedPublication?.store ?: return
        if (!store.hasOlder || historyJob?.isActive == true ||
            viewport.state.followMode != FollowMode.USER_SCROLLED_UP
        ) return
        val layout = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val first = layout.findFirstVisibleItemPosition()
        if (first < 0) return
        val margin = store.windowSize / 5
        if (older) {
            if (first > margin || historyPage?.hasOlder == false) return
        } else if (historyPage == null || layout.findLastVisibleItemPosition() < adapter.itemCount - margin) return
        loadHistory(store.windowSize / 2)
    }

    private fun loadHistory(before: Int, restore: ChatViewportAnchor? = null) {
        val publication = committedPublication ?: return
        val store = publication.store ?: return
        val anchor = restore ?: viewport.captureAnchor(adapter) ?: viewport.state.anchor ?: return
        historyJob?.cancel()
        historyJob = lifecycleOwner?.launchRowUpdate {
            val (resolvedAnchor, page) = store.readWindow(anchor.messageId, before, historyPage)
            val compiler = presentation.snapshot()
            val rows = page?.let {
                withContext(Dispatchers.Default) {
                    it.messages.map { message -> compiler.resolve(message, publication.catalog).translated(message) }
                }
            }
            if (committedPublication?.store !== store || !presentation.isCurrent(compiler) ||
                viewport.state.followMode != FollowMode.USER_SCROLLED_UP
            ) return@launchRowUpdate
            if (page == null && historyPage == null) return@launchRowUpdate
            val current = restore ?: viewport.captureAnchor(adapter) ?: anchor
            val next = rows ?: latestRows
            if (next.none { it.id == current.messageId } && current.messageId != anchor.messageId) {
                recyclerView.post { maybePage(before >= store.windowSize / 2) }
                return@launchRowUpdate
            }
            val target = if (current.messageId == anchor.messageId) current.copy(messageId = resolvedAnchor) else current
            historyPage = page
            adapter.replaceAll(next)
            onDisplayedRowsChanged(displayedMessages(), adapter.currentList)
            // Archive moderation can replace only this page, with no change to the live tail.
            onThreadWindowChanged(0)
            viewport.onSnapshotCommitted(target, next, 0)
            onStateChanged(viewport.state)
        }
    }

    private fun resetHistory() {
        historyJob?.cancel()
        historyJob = null
        historyPage = null
    }

    internal fun replayPreview(message: ChatMessage, timestamp: String): ChatMessageTextView {
        val row = compileForInteraction(message)
        return ChatMessageTextView(recyclerView.context, assets, displayOnly = true).apply {
            timelineLineHeightPx = renderStyle.emoteHeightPx
            setEdgePaddingDp(0)
            setMessageTextSizeSp(renderStyle.textSizeSp)
            setAnimateGifs(renderStyle.animateGifs)
            messageTextColor?.let(::setTextColor)
            bind(row.copy(
                timestampText = timestamp,
                timestampColor = secondaryTextColor ?: row.timestampColor,
                accessibilityText = "$timestamp ${row.accessibilityText}",
                background = Color.TRANSPARENT,
            ))
        }
    }

    /** Compiles an interaction-only row with the renderer's current style and catalog. */
    internal fun compileForInteraction(message: ChatMessage): ChatRowUiModel = presentation.resolve(
        message,
        latestPublication?.catalog ?: externalCatalog,
    ).translated(message)

    /** Publishes a non-session timeline, such as recorded VOD chat, through the v2 renderer. */
    internal suspend fun replaceExternalMessages(
        messages: List<ChatMessage>,
        catalog: ChatCatalogSnapshot = ChatCatalogSnapshot(revision = 0L),
    ) {
        publishReplay(ReplayMessageWindow.Update(messages.toList()), catalog)
    }

    internal suspend fun publishReplay(update: ReplayMessageWindow.Update, catalog: ChatCatalogSnapshot) {
        externalTimelineDelta = update.deltaFor(externalMessages)
        externalMessages = update.messages
        externalCatalog = catalog
        externalTimelineVersion++
        publishExternalMessagesIfVisible()
    }

    private suspend fun publishExternalMessagesIfVisible() {
        if (!rendererVisible.value || externalMessages == null) return
        val messages = externalMessages.orEmpty()
        val catalog = externalCatalog
        val timelineDelta = externalTimelineDelta
        val timelineVersion = externalTimelineVersion
        publish(
            PresentationPublication(
                key = ChatSessionKey(
                    expectedChannelId,
                    EXTERNAL_SESSION_GENERATION,
                ),
                messages = messages,
                fullSnapshot = { VersionedTimelineSnapshot(timelineVersion, messages) },
                timelineVersion = timelineVersion,
                timelineDelta = timelineDelta,
                baseVersion = (timelineVersion - 1).takeIf { timelineDelta is ChatTimelineDelta.Append },
                metadataSettlement = ChatMetadataSettlement(
                    structuralSettled = true,
                    badgesSettled = true,
                    rewardsSettled = true,
                ),
                forceRefreshRevision = catalog.revision,
                catalog = catalog,
            ),
        )
        externalTimelineDelta = ChatTimelineDelta.Full
    }

    fun attach(owner: LifecycleOwner) {
        collectionJob?.cancel()
        lifecycleOwner = owner
        collectionJob = owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                updateRenderingActive(rendererVisible.value)
                try {
                    rendererVisible
                        .flatMapLatest { visible ->
                            if (!visible) {
                                emptyFlow()
                            } else {
                                activeSessions.flatMapLatest { active ->
                                    if (active == null ||
                                        active.spec.channelId != expectedChannelId ||
                                        !active.spec.channelLogin.equals(expectedChannelLogin, ignoreCase = true)
                                    ) {
                                        emptyFlow()
                                    } else {
                                        active.presentationFlow()
                                    }
                                }
                            }
                        }
                        .collect { publication -> publish(publication) }
                } finally {
                    updateRenderingActive(false)
                }
            }
        }
    }

    /** Hides only rendering; the playback-owned session and canonical timeline continue. */
    fun setVisible(visible: Boolean) {
        if (rendererVisible.value == visible) return
        rendererVisible.value = visible
        updateRenderingActive(visible && lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true)
        if (visible) {
            scheduleTranslations()
            lifecycleOwner?.lifecycleScope?.launch {
                publishExternalMessagesIfVisible()
            }
        }
    }

    internal fun setReplayAnimationsPaused(paused: Boolean) {
        adapter.setReplayAnimationsPaused(recyclerView, paused)
    }

    private fun updateRenderingActive(active: Boolean) {
        adapter.renderingActive = active
        for (index in 0 until recyclerView.childCount) {
            (recyclerView.getChildAt(index) as? ChatMessageTextView)?.setRenderingActive(active)
        }
    }

    fun detach() {
        collectionJob?.cancel()
        collectionJob = null
        styleRefreshJob?.cancel()
        styleRefreshJob = null
        lifecycleOwner = null
        rendererVisible.value = false
        for (index in 0 until recyclerView.childCount) {
            (recyclerView.getChildAt(index) as? ChatMessageTextView)?.setRenderingActive(false)
        }
        resetHistory()
        recyclerView.removeOnScrollListener(historyScrollListener)
        stripes.detach()
        recyclerView.adapter = null
        adapter.dispose()
        latestMessages.clear()
        latestRows.clear()
        committedPublication = null
        previousIds.clear()
        hasPreviousIds = false
        previousTailId = null
        currentKey = null
        reuseIndex.clear()
        presentationSnapshot.clear()
        requestedTranslationIds.clear()
        recyclerView.removeCallbacks(translationUpdate)
        translationPosted = false
        pendingTranslations.clear()
        targetChanged = false
        externalMessages = null
        externalTimelineDelta = ChatTimelineDelta.Full
    }

    fun onUserScrollEnded() {
        if (historyPage != null) {
            maybePage(!recyclerView.canScrollVertically(-1))
            return
        }
        viewport.onUserScrollEnded()
        maybePage(true)
        onStateChanged(viewport.state)
    }

    fun onUserScrollStarted() {
        viewport.onUserScrollStarted()
        onStateChanged(viewport.state)
    }

    internal fun refreshStyle(style: ChatRenderStyle) {
        val nextHighlightSettings = resolveChatHighlightSettings(recyclerView.context)
        val nextTranslationAppearance = resolveChatTranslationAppearance(recyclerView.context)
        if (style == renderStyle && nextHighlightSettings == highlightSettings && nextTranslationAppearance == translationAppearance) return
        renderStyle = style
        highlightSettings = nextHighlightSettings
        translationAppearance = nextTranslationAppearance
        presentation.replaceCompiler(createPresentationCompiler(style))
        adapter.updateStyle(style.textSizeSp, style.animateGifs, style.edgePaddingDp, style.emoteHeightPx)
        for (index in 0 until recyclerView.childCount) {
            (recyclerView.getChildAt(index) as? ChatMessageTextView)?.apply {
                timelineLineHeightPx = style.emoteHeightPx
                setEdgePaddingDp(style.edgePaddingDp)
                setMessageTextSizeSp(style.textSizeSp)
                setAnimateGifs(adapter.animationsEnabled)
            }
        }
        if (latestPublication == null || lifecycleOwner == null) return
        invalidatePresentation()
    }

    internal fun setOverlayBackgroundOpacityEnabled(enabled: Boolean) {
        val nextRowBackgroundColor = if (enabled) Color.TRANSPARENT else rowBackgroundColor
        if (effectiveRowBackgroundColor == nextRowBackgroundColor) return
        effectiveRowBackgroundColor = nextRowBackgroundColor
        presentation.replaceCompiler(createPresentationCompiler(renderStyle))
        invalidatePresentation()
    }

    fun setTranslateAllMessages(enabled: Boolean) {
        if (translateAllMessages == enabled) return
        translateAllMessages = enabled
        if (enabled) requestTranslations(latestMessages)
    }

    internal fun invalidateTranslation(id: String) {
        pendingTranslations.add(id)
        scheduleTranslations()
    }

    internal fun resetTranslations() {
        requestedTranslationIds.clear()
        targetChanged = true
        scheduleTranslations()
    }

    // Keep resolver entries independent of mutable translations. A late result
    // only replaces the suffix of each matching row, including duplicate IDs.
    private fun ChatRowUiModel.translated(message: ChatMessage) =
        withTranslation(translation(message), translationAppearance.italic)

    private fun scheduleTranslations() {
        if (updatingRows != 0 || translationPosted || !rendererVisible.value || lifecycleOwner == null) return
        if (!targetChanged && pendingTranslations.isEmpty()) return
        translationPosted = recyclerView.post(translationUpdate)
    }

    private fun applyTranslations() {
        val reset = targetChanged
        targetChanged = false
        if (reset) requestTranslations(latestMessages)
        val anchor = viewport.captureAnchor(adapter)
        var liveChanged = false
        var displayedChanged = false
        fun update(index: Int) {
            val message = latestMessages[index]
            val old = latestRows[index]
            val row = old.translated(message)
            if (old === row) return
            latestRows[index] = row
            reuseIndex.updateRow(message, row)
            liveChanged = true
            if (historyPage == null) {
                adapter.replaceRow(index, row)
                displayedChanged = true
            }
        }
        if (reset) latestMessages.indices.forEach(::update)
        else reuseIndex.forEachPosition(pendingTranslations, ::update)
        historyPage?.messages?.forEachIndexed { index, message ->
            if (reset || message.id.value in pendingTranslations) {
                val old = adapter.currentList[index]
                val row = old.translated(message)
                if (old !== row) {
                    adapter.replaceRow(index, row)
                    displayedChanged = true
                }
            }
        }
        pendingTranslations.clear()
        if (displayedChanged) onDisplayedRowsChanged(displayedMessages(), adapter.currentList)
        if (liveChanged || displayedChanged) onThreadWindowChanged(0)
        if (displayedChanged) {
            viewport.onSnapshotCommitted(anchor, adapter.currentList, 0, positionsUnchanged = true)
            onStateChanged(viewport.state)
        }
    }

    // Background compiles read the reuse index. Defer patches until those rows
    // have committed, so neither an append nor a history read can undo a result.
    private suspend inline fun updatingSnapshot(block: () -> Unit) {
        updatingRows++
        try {
            block()
        } finally {
            updatingRows--
            // A continuous stream of appends may always be compiling when a posted
            // callback runs. Drain between publications instead of waiting for idle.
            if (updatingRows == 0 && (targetChanged || pendingTranslations.isNotEmpty())) {
                if (translationPosted) recyclerView.removeCallbacks(translationUpdate)
                translationUpdate.run()
            }
        }
    }

    private fun LifecycleOwner.launchRowUpdate(block: suspend () -> Unit) =
        lifecycleScope.launch { updatingSnapshot { block() } }

    /** Recompiles the current snapshot after an external presentation-only update. */
    fun invalidatePresentation() {
        val publication = latestPublication ?: return
        val owner = lifecycleOwner ?: return
        presentation.invalidate()
        if (historyPage != null) {
            val layout = recyclerView.layoutManager as? LinearLayoutManager
            loadHistory(layout?.findFirstVisibleItemPosition()?.coerceAtLeast(0) ?: 0)
        }
        val currentMessages = latestMessages.toList()
        styleRefreshJob?.cancel()
        styleRefreshJob = owner.launchRowUpdate {
            val compiled = compileCurrent(publication, fullMessages = currentMessages)
            val rows = compiled.result.rows
            withContext(Dispatchers.Main.immediate) {
                if (!rendererVisible.value || latestPublication !== publication) return@withContext
                val uiChanged = !sameRows(latestRows, rows)
                latestRows.clear()
                latestRows.addAll(rows)
                reuseIndex.replace(currentMessages, rows)
                ChatRenderDiagnostics.recordReuseIndexUpdate(incremental = false)
                ChatRenderDiagnostics.recordPublication(
                    messageCount = currentMessages.size,
                    changed = compiled.result.messagesChanged,
                    compiled = compiled.result.rowsCompiled,
                    reused = compiled.result.rowsReused,
                    visited = compiled.result.rowsVisited,
                    allocated = compiled.result.rowsAllocated,
                    compileNanos = compiled.durationNanos,
                    fullRebuild = compiled.fullRebuild,
                    uiChanged = uiChanged,
                )
                if (uiChanged) {
                    onPublicationChanged(currentMessages, rows, null, null)
                    onThreadWindowChanged(0)
                    if (historyPage != null) return@withContext
                    onDisplayedRowsChanged(currentMessages, rows)
                    val anchor = viewport.captureAnchor(adapter)
                    adapter.replaceAll(rows)
                    viewport.onSnapshotCommitted(anchor, rows, 0)
                    onStateChanged(viewport.state)
                }
            }
        }
    }

    fun jumpToNewest() {
        if (recyclerView.isComputingLayout) {
            recyclerView.post { jumpToNewest() }
            return
        }
        val wasBrowsing = historyPage != null
        resetHistory()
        if (wasBrowsing) {
            adapter.replaceAll(latestRows)
            onDisplayedRowsChanged(latestMessages, latestRows)
            onThreadWindowChanged(0)
        }
        viewport.jumpToNewest(latestRows)
        onStateChanged(viewport.state)
    }

    private suspend fun publish(publication: PresentationPublication) =
        updatingSnapshot { publishSnapshot(publication) }

    private suspend fun publishSnapshot(publication: PresentationPublication) {
        if (!rendererVisible.value) return
        if (currentKey != publication.key) {
            requestedTranslationIds.clear()
            pendingTranslations.clear()
            targetChanged = false
            onTranslationSession(publication.key)
        }
        val committed = committedPublication
        if (styleRefreshJob?.isActive != true && committed != null && committed.key == publication.key &&
            committed.timelineVersion == publication.timelineVersion &&
            committed.forceRefreshRevision == publication.forceRefreshRevision &&
            committed.metadataSettlement == publication.metadataSettlement &&
            publication.metadataSettlement.let { it.structuralSettled && it.badgesSettled && it.rewardsSettled }
        ) {
            // Settled rows deliberately freeze their metadata. A new 7TV entitlement
            // affects future messages, so it must not rescan the entire visible history.
            latestPublication = publication
            committedPublication = publication
            return
        }
        val previousPublication = committedPublication
        val previousRows = latestRows
        val previousMessageCount = latestMessages.size
        withContext(Dispatchers.Main.immediate) {
            if (!rendererVisible.value) return@withContext
            latestPublication = publication
        }
        styleRefreshJob?.cancel()
        var preparedPublication = materializeFullPublicationIfNeeded(
            publication = publication,
            previousPublication = previousPublication,
            previousRows = previousRows,
            previousMessageCount = previousMessageCount,
        )
        var fullMessages = preparedPublication.messages.takeIf {
            preparedPublication.timelineDelta !is ChatTimelineDelta.Append
        }
        var compiled = compileCurrent(
            publication = preparedPublication,
            previousPublication = previousPublication,
            previousRows = previousRows,
            previousMessageCount = previousMessageCount,
            fullMessages = fullMessages,
        )
        if (fullMessages == null && compiled.appendInfo == null) {
            preparedPublication = materializeFullPublication(preparedPublication)
            fullMessages = preparedPublication.messages
            compiled = compileCurrent(
                publication = preparedPublication,
                previousPublication = previousPublication,
                previousRows = previousRows,
                previousMessageCount = previousMessageCount,
                fullMessages = fullMessages,
            )
        }
        val rows = compiled.result.rows
        if (!rendererVisible.value) return
        withContext(Dispatchers.Main.immediate) {
            if (!rendererVisible.value) return@withContext
            if (latestPublication !== publication) return@withContext
            latestPublication = preparedPublication
            val sessionChanged = currentKey != preparedPublication.key
            val leavingHistory = sessionChanged && historyPage != null
            if (sessionChanged) {
                resetHistory()
                if (currentKey != null) viewport.resetForNewSession()
                currentKey = preparedPublication.key
                hasPreviousIds = false
                previousIds.clear()
                previousTailId = null
                reuseIndex.clear()
            }
            val delta = compiled.appendInfo?.let {
                preparedPublication.timelineDelta as? ChatTimelineDelta.Append
            }
            val currentMessages = fullMessages
            requestTranslations(delta?.messages ?: currentMessages.orEmpty())
            val oldIds = previousIds
            val previousAnchor = if (!hasPreviousIds) null else viewport.captureAnchor(adapter)
            // Reconciliation can insert older messages into the middle/front of the timeline.
            // Only messages newer than the previous tail are live appends.
            val appendInfo = compiled.appendInfo ?: previousPublication
                ?.takeIf { it.key == preparedPublication.key }
                ?.let { currentMessages?.let { messages -> findChatAppendInfo(latestMessages, messages) } }
            val appendedCount = compiled.appendInfo?.appendedCount ?: countNewLiveMessages(
                oldIds.takeIf { hasPreviousIds },
                previousTailId,
                currentMessages.orEmpty(),
            )
            if (appendInfo != null && hasPreviousIds) {
                repeat(appendInfo.evictedCount) {
                    latestMessages.getOrNull(it)?.id?.let(previousIds::remove)
                }
                (delta?.messages ?: currentMessages.orEmpty().takeLast(appendInfo.appendedCount))
                    .forEach { previousIds += it.id }
            } else {
                previousIds.clear()
                currentMessages.orEmpty().forEach { previousIds += it.id }
            }
            hasPreviousIds = true
            val incrementallyUpdated = if (delta != null) {
                reuseIndex.appendDelta(
                    appendedMessages = delta.messages,
                    appendedRows = rows,
                    evictedCount = delta.evictedCount,
                    expectedSize = delta.resultingSize,
                )
            } else {
                appendInfo?.let {
                    reuseIndex.append(
                        messages = requireNotNull(currentMessages),
                        rows = rows,
                        appendedCount = it.appendedCount,
                        evictedCount = it.evictedCount,
                    )
                } == true
            }
            if (!incrementallyUpdated) reuseIndex.replace(requireNotNull(currentMessages), rows)
            ChatRenderDiagnostics.recordReuseIndexUpdate(incrementallyUpdated)
            val uiChanged: Boolean
            if (delta != null) {
                repeat(delta.evictedCount) { latestRows.removeFirst() }
                latestRows.addAll(rows)
                uiChanged = delta.evictedCount > 0 || rows.isNotEmpty()
            } else {
                // The adapter still shows the old archive page even if both live tails match.
                uiChanged = leavingHistory || !sameRows(previousRows, rows)
                latestRows.clear()
                latestRows.addAll(rows)
            }
            if (delta != null) {
                repeat(delta.evictedCount) { latestMessages.removeFirst() }
                latestMessages.addAll(delta.messages)
            } else {
                latestMessages.clear()
                latestMessages.addAll(requireNotNull(currentMessages))
            }
            previousTailId = latestMessages.lastOrNull()?.id
            committedPublication = preparedPublication
            ChatRenderDiagnostics.recordPublication(
                messageCount = latestMessages.size,
                changed = compiled.result.messagesChanged,
                compiled = compiled.result.rowsCompiled,
                reused = compiled.result.rowsReused,
                visited = compiled.result.rowsVisited,
                allocated = compiled.result.rowsAllocated,
                compileNanos = compiled.durationNanos,
                fullRebuild = compiled.fullRebuild,
                uiChanged = uiChanged,
            )
            val store = preparedPublication.store
            val restore = if (previousPublication == null && store?.hasOlder == true &&
                viewport.state.followMode == FollowMode.USER_SCROLLED_UP
            ) viewport.state.anchor?.takeIf { it.messageId !in previousIds } else null
            if (historyPage != null || historyJob?.isActive == true) {
                if (delta == null) {
                    val layout = recyclerView.layoutManager as? LinearLayoutManager
                    loadHistory(layout?.findFirstVisibleItemPosition()?.coerceAtLeast(0) ?: 0)
                }
                val page = historyPage
                if (page != null) {
                    val expired = ((store?.discarded ?: 0L) - page.firstPosition)
                        .coerceIn(0, page.messages.size.toLong()).toInt()
                    if (expired > 0) {
                        val retained = page.messages.subList(expired, page.messages.size)
                        historyPage = ScrollbackPage(retained, false, page.firstPosition + expired)
                        adapter.appendDelta(emptyList(), expired, retained.size)
                        onDisplayedRowsChanged(retained, adapter.currentList)
                        if (store != null && retained.size < store.windowSize / 2 && historyJob?.isActive != true) {
                            loadHistory(store.windowSize / 2)
                        }
                    }
                    if (uiChanged) onPublicationChanged(latestMessages, latestRows, delta?.evictedCount, delta?.messages?.size)
                    if (uiChanged || expired > 0) onThreadWindowChanged(appendedCount)
                    viewport.onSnapshotCommitted(previousAnchor, adapter.currentList, appendedCount,
                        retainedGeometryUnchanged = true, removedAtHead = expired)
                    onStateChanged(viewport.state)
                    return@withContext
                }
            }
            if (uiChanged) {
                if (adapter.renderingActive && viewport.state.followMode == FollowMode.FOLLOWING_BOTTOM) {
                    // Start decoding before RecyclerView measures the new rows. Never warm
                    // the backlog while the reader is scrolled up, or fetch offscreen GIFs.
                    val keys = recentEmoteKeys(rows)
                    if (keys.isNotEmpty()) assets.prefetch(keys)
                }
                onPublicationChanged(latestMessages, latestRows, delta?.evictedCount, delta?.messages?.size)
                onDisplayedRowsChanged(latestMessages, latestRows)
                onThreadWindowChanged(appendedCount)
                // Apply incoming rows during drags and flings too. The viewport owns
                // auto-follow; range notifications preserve the user's visible rows.
                val appliedIncrementally = if (delta != null) {
                    adapter.appendDelta(
                        appendedRows = rows,
                        evictedHeadCount = delta.evictedCount,
                        expectedSize = delta.resultingSize,
                    )
                } else {
                    appendInfo?.let {
                        adapter.append(
                            newRows = rows,
                            evictedHeadCount = it.evictedCount,
                            appendedCount = it.appendedCount,
                        )
                    } == true
                }
                if (appliedIncrementally) {
                    viewport.onSnapshotCommitted(previousAnchor, latestRows, appendedCount,
                        retainedGeometryUnchanged = true, removedAtHead = appendInfo?.evictedCount ?: 0)
                    onStateChanged(viewport.state)
                } else {
                    adapter.replaceAll(latestRows) {
                        viewport.onSnapshotCommitted(previousAnchor, latestRows, appendedCount)
                        onStateChanged(viewport.state)
                    }
                }
                if (restore != null && store != null) loadHistory(store.windowSize / 2, restore)
                else if (store?.hasOlder == true && viewport.state.followMode == FollowMode.USER_SCROLLED_UP) {
                    recyclerView.post { maybePage(true) }
                }
            }
        }
    }

    private suspend fun materializeFullPublicationIfNeeded(
        publication: PresentationPublication,
        previousPublication: PresentationPublication?,
        previousRows: List<ChatRowUiModel>,
        previousMessageCount: Int,
    ): PresentationPublication {
        if (publication.timelineDelta !is ChatTimelineDelta.Append ||
            canApplyTimelineAppend(publication, previousPublication, previousRows, previousMessageCount)
        ) {
            return publication
        }
        return materializeFullPublication(publication)
    }

    private suspend fun materializeFullPublication(publication: PresentationPublication): PresentationPublication {
        // The actor may have advanced since this publication. Keep its actual version with
        // the fetched window so the next delta cannot append rows already in that window.
        val snapshot = publication.fullSnapshot()
        return publication.copy(
            messages = snapshot.messages,
            timelineVersion = snapshot.version,
            timelineDelta = ChatTimelineDelta.Full,
            baseVersion = null,
        )
    }

    private fun canApplyTimelineAppend(
        publication: PresentationPublication,
        previousPublication: PresentationPublication?,
        previousRows: List<ChatRowUiModel>,
        previousMessageCount: Int,
    ): Boolean {
        val delta = publication.timelineDelta as? ChatTimelineDelta.Append ?: return false
        val forceCatalogUpgrade = previousPublication?.let { previous ->
            publication.forceRefreshRevision != previous.forceRefreshRevision
        } == true
        val metadataSettlementChanged = previousPublication?.metadataSettlement !=
            publication.metadataSettlement
        return previousPublication != null &&
            previousPublication.key == publication.key &&
            publication.timelineVersion > previousPublication.timelineVersion &&
            publication.baseVersion == previousPublication.timelineVersion &&
            !forceCatalogUpgrade &&
            !metadataSettlementChanged &&
            previousRows.size == previousMessageCount &&
            reuseIndex.size == previousMessageCount &&
            delta.evictedCount <= previousMessageCount &&
            delta.resultingSize == previousMessageCount - delta.evictedCount + delta.messages.size
    }

    private data class CompiledRows(
        val result: ChatRowCompileResult,
        val durationNanos: Long,
        val fullRebuild: Boolean,
        val appendInfo: ChatAppendInfo? = null,
    )

    private suspend fun compileCurrent(
        publication: PresentationPublication,
        previousPublication: PresentationPublication? = null,
        previousRows: List<ChatRowUiModel> = latestRows,
        previousMessageCount: Int = latestMessages.size,
        fullMessages: List<ChatMessage>? = publication.messages,
    ): CompiledRows {
        val startedAt = SystemClock.elapsedRealtimeNanos()
        while (true) {
            val compiler = presentation.snapshot()
            val forceCatalogUpgrade = previousPublication?.let { previous ->
                publication.forceRefreshRevision != previous.forceRefreshRevision
            } == true
            val metadataSettlementChanged = previousPublication?.metadataSettlement !=
                    publication.metadataSettlement
            val reusablePublication = previousPublication?.takeIf {
                !forceCatalogUpgrade &&
                        !metadataSettlementChanged &&
                        it.key == publication.key
            }
            val timelineAppend = publication.timelineDelta as? ChatTimelineDelta.Append
            val appendInfo = timelineAppend
                ?.takeIf { delta ->
                    canApplyTimelineAppend(
                        publication = publication,
                        previousPublication = previousPublication,
                        previousRows = previousRows,
                        previousMessageCount = previousMessageCount,
                    ) && delta.resultingSize == previousMessageCount - delta.evictedCount + delta.messages.size
                }
                ?.let { delta -> ChatAppendInfo(delta.messages.size, delta.evictedCount) }
            val appendCatalogs = appendInfo?.let {
                val delta = requireNotNull(timelineAppend)
                if (delta.messages.isEmpty() && delta.evictedCount == 0) {
                    emptyList()
                } else {
                    presentationSnapshot.catalogsForAppend(
                        key = publication.key,
                        appendedMessages = delta.messages,
                        evictedCount = delta.evictedCount,
                        newMessageCount = delta.resultingSize,
                        catalog = publication.catalog,
                        captureBadges = renderStyle.showBadges,
                        structuralSettled = publication.metadataSettlement.structuralSettled,
                        badgesSettled = publication.metadataSettlement.badgesSettled,
                        rewardsSettled = publication.metadataSettlement.rewardsSettled,
                    )
                }
            }
            val rows = withContext(Dispatchers.Default) {
                if (BuildConfig.PERF_DIAGNOSTICS) Trace.beginSection("Xtra.ChatV2.compileCurrent")
                try {
                    if (appendInfo != null && appendCatalogs != null) {
                        val delta = requireNotNull(timelineAppend)
                        val startIndex = delta.resultingSize - delta.messages.size
                        compileChatRowAppend(
                            messages = delta.messages,
                            startIndex = startIndex,
                            retainedRows = previousRows.size - delta.evictedCount,
                            resolve = { message, index -> compiler.resolve(message, appendCatalogs[index - startIndex]).translated(message) },
                        )
                    } else {
                        val messages = requireNotNull(fullMessages)
                        val catalogs = presentationSnapshot.catalogsFor(
                            publication.key,
                            messages,
                            publication.catalog,
                            captureBadges = renderStyle.showBadges,
                            structuralSettled = publication.metadataSettlement.structuralSettled,
                            badgesSettled = publication.metadataSettlement.badgesSettled,
                            rewardsSettled = publication.metadataSettlement.rewardsSettled,
                            forceUpgrade = forceCatalogUpgrade,
                        )
                        compileChatRows(
                            messages = messages,
                            reuseIndex = reuseIndex.takeIf { reusablePublication != null },
                            resolve = { message, index -> compiler.resolve(message, catalogs[index]).translated(message) },
                        )
                    }
                } finally {
                    if (BuildConfig.PERF_DIAGNOSTICS) Trace.endSection()
                }
            }
            if (presentation.isCurrent(compiler)) {
                return CompiledRows(
                    result = rows,
                    durationNanos = SystemClock.elapsedRealtimeNanos() - startedAt,
                    fullRebuild = appendInfo == null && reusablePublication == null,
                    appendInfo = appendInfo?.takeIf { appendCatalogs != null },
                )
            }
        }
    }

    private fun requestTranslations(messages: List<ChatMessage>) {
        if (!translateAllMessages) return
        messages.forEach { message ->
            if (translation(message).isNullOrBlank() && requestedTranslationIds.add(message.id)) {
                onTranslateMessage(message)
            }
        }
    }

    private fun sameRows(previous: List<ChatRowUiModel>, current: List<ChatRowUiModel>): Boolean {
        if (previous === current) return true
        if (previous.size != current.size) return false
        return previous.indices.all { index ->
            val before = previous[index]
            val after = current[index]
            before === after || before == after
        }
    }

    private fun createPresentation(readable: Boolean, background: Int, style: ChatRenderStyle) =
        ChatPresentationResolver(createPresentationCompiler(style, readable, background))

    private fun createPresentationCompiler(style: ChatRenderStyle, readable: Boolean = readableUsernameColors, background: Int = backgroundColor) =
        ChatRowCompiler(
            colors = ChatColorResolver(
                readable = readable,
                randomFallback = randomUsernameColors,
                neutralFallback = !randomUsernameColors,
                background = background,
                customSecondaryTextColor = secondaryTextColor,
            ),
            emoteHeightPx = style.emoteHeightPx,
            twitchSmilieHeightPx = style.twitchSmilieHeightPx,
            badgeHeightPx = style.badgeHeightPx,
            showBadges = style.showBadges,
            enableOverlayEmotes = style.enableOverlayEmotes,
            firstMessageVisibility = style.firstMessageVisibility,
            boldNames = style.boldNames,
            nameDisplay = nameDisplay,
            showSystemMessageEmotes = showSystemMessageEmotes,
            showNamePaints = showNamePaints,
            showThirdPartyBadges = showThirdPartyBadges,
            showPersonalEmotes = showPersonalEmotes,
            translationTextColor = translationAppearance.textColor,
            timestampText = if (style.showTimestamps) {
                { timestamp -> com.github.andreyasadchy.xtra.util.TwitchApiHelper.getTimestamp(timestamp, style.timestampFormat) }
            } else {
                { null }
            },
            background = { effectiveRowBackgroundColor },
            readabilityBackground = { background },
            eventPalette = { kind, baseColor ->
                resolveChatEventPalette(kind, baseColor) { attribute ->
                    MaterialColors.getColor(recyclerView, attribute)
                }
            },
            labels = presentationLabels,
            gifDisplayMode = style.gifDisplayMode,
            highlightSettings = highlightSettings,
        )

    private fun ActiveChatSession.presentationFlow() = flow {
        val presentationCatalog = ChatPresentationCatalog()
        emitAll(combine(
            session.attachUi(
                batchIntervalMsFlow = ChatBatchingPreferences.intervalMs(recyclerView.context),
            ),
            catalog.state,
            rewardCatalog,
            rewardCatalogSettled,
            decorationCatalog,
        ) { snapshot, catalogState, rewards, rewardsSettled, decorations ->
            if (!isReadyForChatPublication(
                    catalogState = catalogState,
                    showBadges = renderStyle.showBadges,
                    messages = snapshot.messages,
                    rewardCatalogSettled = rewardsSettled,
                )
            ) {
                null
            } else {
                PresentationPublication(
                    key,
                    snapshot.messages,
                    fullSnapshot = session.timeline::versionedSnapshot,
                    store = session.timeline,
                    timelineVersion = snapshot.version,
                    timelineDelta = snapshot.delta,
                    baseVersion = snapshot.baseVersion,
                    metadataSettlement = ChatMetadataSettlement(
                        structuralSettled = catalogState.structuralCatalogSettled,
                        badgesSettled = !renderStyle.showBadges || catalogState.badgesSettled,
                        rewardsSettled = rewardsSettled,
                    ),
                    forceRefreshRevision = catalogState.forceRefreshRevision,
                    presentationCatalog.resolve(catalogState.snapshot, rewards, decorations),
                )
            }
        }.filter { it != null }.map { it!! })
    }

    private data class PresentationPublication(
        val key: ChatSessionKey,
        val messages: List<com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage>,
        val fullSnapshot: suspend () -> VersionedTimelineSnapshot,
        val store: ChatTimelineStore? = null,
        val timelineVersion: Long,
        val timelineDelta: ChatTimelineDelta?,
        val baseVersion: Long?,
        val metadataSettlement: ChatMetadataSettlement,
        val forceRefreshRevision: Long,
        val catalog: com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot,
    )

    private companion object {
        private const val EXTERNAL_SESSION_GENERATION = Long.MIN_VALUE
    }
}

internal fun recentEmoteKeys(rows: List<ChatRowUiModel>): Set<ChatAssetKey> {
    val keys = linkedSetOf<ChatAssetKey>()
    fun collect(spec: ChatAssetSpec) {
        if (keys.size >= 8) return
        keys += spec.key
        for (overlay in spec.overlays) collect(overlay)
    }
    for (index in rows.lastIndex downTo (rows.size - 4).coerceAtLeast(0)) {
        for (piece in rows[index].pieces) {
            if (piece is ChatPiece.Emote) collect(piece.asset)
            if (keys.size >= 8) return keys
        }
    }
    return keys
}

internal fun isReadyForChatPublication(
    catalogState: ChatCatalogState,
    showBadges: Boolean,
    messages: List<ChatMessage>,
    rewardCatalogSettled: Boolean,
): Boolean = catalogState.hydrated
