package com.github.andreyasadchy.xtra.ui.chat.v2

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.core.view.isVisible
import com.github.andreyasadchy.xtra.model.chat.Poll
import com.github.andreyasadchy.xtra.model.chat.Prediction
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.databinding.ViewPinnedChatMessageBinding
import com.github.andreyasadchy.xtra.ui.chat.ChannelPointsDialog
import com.github.andreyasadchy.xtra.ui.chat.HappeningNowKeys
import com.github.andreyasadchy.xtra.ui.chat.HappeningNowGift
import com.github.andreyasadchy.xtra.ui.chat.HappeningNowView
import com.github.andreyasadchy.xtra.ui.chat.renderPinnedExpansion
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatCommunityGift
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatBadgeRef
import com.github.andreyasadchy.xtra.ui.settings.ChatSampleLine
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogBadge
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatUserDecoration
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatNamePaint
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGiftSource
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSubscription
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSessionKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.TwitchChatMessageType
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.resolveChatEventPalette
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.util.chat.ChatUtils
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatTransport
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatTransportConfig
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ViewerChatNotices
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ViewerChatRestriction
import com.github.andreyasadchy.xtra.ui.chat.renderViewerTimeout
import com.github.andreyasadchy.xtra.databinding.FragmentChatBinding
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.noticeText
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatEventProcessor
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatTimelineStore
import com.github.andreyasadchy.xtra.ui.chat.v2.session.TimelineOperation
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ModerationNoticeCoalescer
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.color.MaterialColors
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import java.time.Instant
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Debug-only deterministic fixture for reviewing the event family as one screen. */
class ChatEventFixtureActivity : AppCompatActivity() {
    private val rows = ArrayList<ChatMessageTextView>()
    private val fixtureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var contentRoot: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        val themeName = intent.getStringExtra(EXTRA_THEME)?.lowercase()
        setTheme(themeFor(themeName))
        super.onCreate(savedInstanceState)

        val scale = intent.getFloatExtra(EXTRA_SCALE, 1f).coerceIn(0.75f, 1.75f)
        val moderationFixture = intent.getBooleanExtra(EXTRA_MODERATION_FIXTURE, false)
        val autoModFixture = intent.getBooleanExtra(EXTRA_AUTOMOD_FIXTURE, false)
        val duplicateRewardFixture = intent.getBooleanExtra(EXTRA_DUPLICATE_REWARD_FIXTURE, false)
        val giftCompressionFixture = intent.getBooleanExtra(EXTRA_GIFT_COMPRESSION_FIXTURE, false)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentRoot = root
        val surface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorSurface)
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        ViewCompat.setOnApplyWindowInsetsListener(screen) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(view.paddingLeft, bars.top, view.paddingRight, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(screen)
        window.statusBarColor = surface
        window.navigationBarColor = surface
        if (themeName == "light") {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        }
        val scroll = ScrollView(this).apply { addView(root) }
        screen.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(screen)
        val width = intent.getIntExtra("width_dp", 0)
        if (width > 0) screen.layoutParams = screen.layoutParams.apply { this.width = dp(width) }

        val catalog = ChatCatalogSnapshot(
            revision = 1,
            channelPointRewards = mapOf("hydrate" to ChatReward("Hydrate", 420)),
            automaticChannelPointRewards = mapOf(
                com.github.andreyasadchy.xtra.ui.chat.v2.domain.HIGHLIGHTED_MESSAGE_REWARD_TYPE to
                    ChatReward("Highlight My Message", 2_000),
            ),
        )
        if (intent.getBooleanExtra("viewer_restrictions", false)) {
            val composer = FragmentChatBinding.inflate(layoutInflater)
            composer.messageView.visibility = android.view.View.VISIBLE
            composer.editText.setText("Draft")
            composer.send.visibility = android.view.View.VISIBLE
            composer.chatViewportFrame.visibility = android.view.View.GONE
            screen.addView(composer.root, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            lifecycleScope.launch {
                renderRows(viewerRestrictionMessages(), catalog)
                var status: ViewerChatRestriction = ViewerChatRestriction.Timeout(10)
                val notices = ViewerChatNotices("42", { status }, { it.noticeText(this@ChatEventFixtureActivity) })
                notices.notice()
                status = ViewerChatRestriction.Unrestricted
                composer.viewerTimeout.setOnClickListener { lifecycleScope.launch { notices.recheckTimeout() } }
                notices.timeoutSeconds.collect { seconds ->
                    composer.renderViewerTimeout(seconds)
                    composer.send.isEnabled = seconds == 0
                }
            }
            return
        }
        val happeningNow = HappeningNowView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }
        }
        val host = supportFragmentManager.findFragmentByTag("points") as? PointsFixtureHost
            ?: PointsFixtureHost().also { supportFragmentManager.beginTransaction().add(it, "points").commitNow() }
        var state = fixtureHappeningNowState()
        if (intent.getBooleanExtra("poll_only", false)) {
            state = state.copy(gift = null, activePrediction = null, recentPredictionResult = null)
        }
        if (intent.getBooleanExtra("gift_only", false)) {
            state = state.copy(activePrediction = null, recentPredictionResult = null, activePoll = null)
        }
        var tracked = false
        fun refresh() {
            happeningNow.render(
                state = state,
                onOpenChannelPoints = { host.open(it) },
                onOpenHistoricalPrediction = { host.open(ChannelPointsDialog.Section.PREDICTION, it) },
                onOpenGiftProfile = {},
                onDismiss = {
                    state = state.copy(dismissedIds = state.dismissedIds + it)
                    refresh()
                },
                onRestore = {
                    state = state.copy(dismissedIds = state.dismissedIds - it)
                    refresh()
                },
                isPredictionTracked = { tracked },
                onTogglePredictionTracking = { tracked = !tracked },
            )
        }
        host.hide = {
            state = state.copy(dismissedIds = state.dismissedIds + HappeningNowKeys.poll(it))
            refresh()
        }
        refresh()
        happeningNow.updateTimers(72, 90)
        val pinnedMessage = ViewPinnedChatMessageBinding.inflate(layoutInflater, root, false).apply {
            pinnedMessageOverlay.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }
            pinnedMessageOverlay.isVisible = true
            pinnedMessageBy.text = "PinnedViewer"
            pinnedMessageText.text = "Community game night starts in ten minutes!"
            pinnedMessageSender.text = "Broadcaster"
            pinnedMessageSentAt.text = "7:41 PM"
            if (intent.getBooleanExtra("narrow_pin", false)) {
                pinnedMessageOverlay.layoutParams.width = dp(240)
                pinnedMessageSender.text = "VeryLongBroadcasterName"
                repeat(4) {
                    val badge = android.widget.ImageView(this@ChatEventFixtureActivity).apply {
                        setImageResource(R.drawable.ic_verified_partner)
                    }
                    pinnedMessageSenderBadges.addView(badge, dp(21), dp(18))
                }
            }
            renderPinnedExpansion(minimized = false)
            pinnedMessageMinimize.setOnClickListener {
                renderPinnedExpansion(minimized = pinnedMessageText.isVisible)
            }
            pinnedMessageSeen.setOnClickListener { pinnedMessageOverlay.isVisible = false }
            pinnedMessageSentAt.isVisible = true
            pinnedMessageSeen.setImageResource(android.R.drawable.ic_menu_view)
            pinnedMessageSeen.imageTintList = ColorStateList.valueOf(
                MaterialColors.getColor(
                    pinnedMessageSeen,
                    com.google.android.material.R.attr.colorOnSurfaceVariant,
                ),
            )
            pinnedMessageProgress.progress = 620
            pinnedMessageProgress.isVisible = true
        }
        if (!moderationFixture && !autoModFixture && !duplicateRewardFixture && !giftCompressionFixture && !intent.getBooleanExtra("badges_fixture", false)) {
            root.addView(pinnedMessage.root)
            root.addView(happeningNow)
            screen.addView(androidx.appcompat.widget.AppCompatImageButton(this).apply {
                id = R.id.channelPoints
                contentDescription = getString(R.string.channel_points)
                setImageResource(R.drawable.ic_channel_points_default)
                setColorFilter(MaterialColors.getColor(root, androidx.appcompat.R.attr.colorControlNormal))
                setBackgroundResource(android.R.color.transparent)
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                    gravity = android.view.Gravity.END
                }
                setOnClickListener { host.open(ChannelPointsDialog.Section.REWARDS) }
            })
        }

        if (moderationFixture) {
            lifecycleScope.launch { renderRows(moderationActionFixtureMessages(), ChatCatalogSnapshot(revision = 1)) }
        } else if (autoModFixture) {
            lifecycleScope.launch { renderRows(autoModFixtureMessages(), ChatCatalogSnapshot(revision = 1)) }
        } else if (duplicateRewardFixture) {
            lifecycleScope.launch { renderRows(duplicateRewardFixtureMessages(), catalog) }
        } else if (giftCompressionFixture) {
            lifecycleScope.launch {
                val compress = applicationContext.prefs()
                    .getBoolean(C.CHAT_COMPRESS_COMMUNITY_GIFT_RECIPIENTS, false)
                val header = android.widget.TextView(this@ChatEventFixtureActivity).apply {
                    text = "20 gifted subs · compression ${if (compress) "on" else "off"}"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setPadding(dp(12), dp(12), dp(12), dp(8))
                }
                root.addView(header)
                renderRows(giftCompressionFixtureMessages(compress), catalog)
            }
        } else {
            renderRows(if (intent.getBooleanExtra("mixed_chat", false)) mixedChat() else fixtureMessages(), catalog)
        }
    }

    private fun renderRows(messages: List<ChatMessage>, catalog: ChatCatalogSnapshot) {
        val root = contentRoot
        val scale = intent.getFloatExtra(EXTRA_SCALE, 1f).coerceIn(0.75f, 1.75f)
        val surface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorSurface)
        val badgesFixture = intent.getBooleanExtra("badges_fixture", false)
        val showBadges = intent.getBooleanExtra("show_badges", true)
        val compiler = ChatRowCompiler(
            labels = com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationLabels(
                watchStreakStatus = { user, count -> getString(R.string.chat_watch_streak_status, user, count) },
                autoModHeld = getString(R.string.chat_automod_held),
                autoModDenied = getString(R.string.chat_automod_denied),
                autoModApproved = getString(R.string.chat_automod_approved),
                autoModInvalid = getString(R.string.chat_automod_invalid),
            ),
            showBadges = showBadges,
            showThirdPartyBadges = intent.getBooleanExtra("show_third_party_badges", true),
            showNamePaints = intent.getBooleanExtra("show_name_paints", true),
            badgeHeightPx = dp(18),
            background = { surface },
            eventPalette = { kind, baseColor ->
                resolveChatEventPalette(kind, baseColor) { attribute ->
                    MaterialColors.getColor(root, attribute)
                }
            },
        )
        val fixtureBadge = ChatCatalogBadge(
            name = "Fixture badge",
            asset = ChatAssetSpec(
                ChatAssetKey(ChatSampleLine.MODERATOR_BADGE),
                72, 72, dp(18),
            ),
            provider = ChatAssetProvider.TWITCH,
        )
        val fixtureMessages = if (badgesFixture) messages + listOf(
            message("legacy-sub", "LegacyViewer", "", kind = ChatMessageKind.NOTICE,
                noticeType = "resub", systemText = "LegacyViewer subscribed again."),
            message("anonymous-gift", "HiddenGifter", "", kind = ChatMessageKind.NOTICE,
                noticeType = "subgift", subscription = ChatSubscription(
                    tier = "1000", recipientName = "Recipient", isAnonymous = true,
                )),
            message("unknown-user-sub", "LegacyOnlyViewer", "", kind = ChatMessageKind.NOTICE,
                noticeType = "resub", systemText = "LegacyOnlyViewer subscribed again.").copy(user = null),
        ) else messages
        val rowCatalog = if (badgesFixture) catalog.copy(
            badges = mapOf(ChatBadgeRef("subscriber", "1").catalogKey to fixtureBadge),
            sevenTvBadges = mapOf("fixture-badge" to fixtureBadge.copy(provider = ChatAssetProvider.SEVEN_TV)),
            userDecorations = fixtureMessages.mapNotNull { it.user?.id }.associateWith {
                ChatUserDecoration(badgeId = "fixture-badge", paintId = "fixture-paint")
            },
            namePaints = mapOf("fixture-paint" to ChatNamePaint(colors = listOf(Color.CYAN, Color.MAGENTA))),
        ) else if (intent.getBooleanExtra("mixed_chat", false)) {
            catalog.copy(badges = catalog.badges + mapOf(
                ChatBadgeRef("moderator", "1").catalogKey to fixtureBadge.copy(name = "Moderator"),
                ChatBadgeRef("partner", "1").catalogKey to fixtureBadge.copy(
                    name = "Verified", asset = ChatAssetSpec(ChatAssetKey(ChatSampleLine.VERIFIED_BADGE), 72, 72, dp(18)),
                ),
            ))
        } else catalog
        fixtureMessages.forEach { original ->
            val message = if (badgesFixture) original.copy(badges = listOf(ChatBadgeRef("subscriber", "1"))) else original
            ChatMessageTextView(this, (application as XtraApp).xtraModule.chatAssetRepository).also { view ->
                view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * scale)
                view.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                view.bind(compiler.compile(message, rowCatalog))
                root.addView(view)
                rows += view
            }
        }
    }

    override fun onDestroy() {
        rows.forEach(ChatMessageTextView::recycle)
        rows.clear()
        fixtureScope.cancel()
        super.onDestroy()
    }

    /** A repeatable mix of normal chat, short notices and multi-part events. */
    private fun mixedChat(): List<ChatMessage> {
        val events = fixtureMessages().associateBy { it.id.value }
        fun line(name: String, text: String, color: Int): ChatMessage {
            val row = message(text, name, text)
            val moderator = name == "MiraLoops"
            val sevenTv = !moderator && prefs().getBoolean(C.CHAT_ENABLE_STV, true)
            val url = if (sevenTv) ChatSampleLine.PEEPO_HAPPY else ChatSampleLine.KAPPA
            val emote = ChatSegment.Emote(ChatAssetSpec(ChatAssetKey(url), 96, 96, dp(24)),
                if (sevenTv) "peepoHappy" else "Kappa", animated = false)
            return row.copy(
                user = row.user?.copy(color = color),
                badges = listOf(ChatBadgeRef(if (moderator) "moderator" else "partner", "1")),
                segments = listOf(ChatSegment.Text("$text "), emote),
            )
        }
        val mint = Color.rgb(38, 190, 155)
        val coral = Color.rgb(246, 122, 91)
        val blue = Color.rgb(89, 160, 247)
        return listOf(
            line("PixelMochi", "that save was wild", mint),
            line("MiraLoops", "one more run?", coral),
            events.getValue("paid"),
            line("FoxOnCooldown", "welcome back!", blue),
            events.getValue("streak"),
            line("PixelMochi", "seven already?", mint),
            events.getValue("reward"),
            line("MiraLoops", "water break everyone", coral),
            events.getValue("prime"),
            events.getValue("gift"),
            line("FoxOnCooldown", "thank you for the gift!", blue),
            events.getValue("first"),
            line("PixelMochi", "hey welcome in", mint),
            events.getValue("highlight"),
            events.getValue("announcement"),
            communityGiftFixtureMessage(),
            events.getValue("raid"),
            line("MiraLoops", "hi raiders!", coral),
            events.getValue("notice").copy(user = null),
            message("moderation", "System", "", ChatMessageKind.SYSTEM, noticeType = "moderator_action",
                systemText = "A moderator timed out River for 10 minutes.").copy(user = null),
            message("timeout", "System", "", ChatMessageKind.SYSTEM,
                systemText = "You are timed out in this channel. You can chat again in 30m.").copy(user = null),
        )
    }

    private fun fixtureMessages(): List<ChatMessage> = listOf(
        message("normal-1", "ChatViewer", "Normal chat line"),
        message(
            id = "prime",
            userName = "PrimeViewer",
            text = "Happy to be here!",
            kind = ChatMessageKind.NOTICE,
            noticeType = "sub",
            subscriptionPlan = "Prime",
            isPrimeSubscription = true,
            subscription = ChatSubscription(tier = "Prime"),
            systemText = "PrimeViewer subscribed with Prime Gaming.",
        ),
        message(
            id = "paid",
            userName = "PaidViewer",
            text = "Thanks for the welcome",
            kind = ChatMessageKind.NOTICE,
            noticeType = "resub",
            subscriptionPlan = "1000",
            subscription = ChatSubscription(tier = "1000", months = 6, streakMonths = 4),
            systemText = "PaidViewer subscribed at Tier 1.",
        ),
        message(
            id = "gift",
            userName = "Gifter",
            text = "",
            kind = ChatMessageKind.NOTICE,
            noticeType = "sub_gift",
            subscription = ChatSubscription(tier = "1000", recipientName = "Recipient"),
        ),
        communityGiftFixtureMessage(),
        message(
            id = "reward",
            userName = "RewardViewer",
            text = "drink up",
            kind = ChatMessageKind.REWARD,
            rewardId = "hydrate",
        ),
        message(
            id = "highlight",
            userName = "HighlightViewer",
            text = "Lock them up!",
            kind = ChatMessageKind.NOTICE,
            twitchType = TwitchChatMessageType.Highlighted,
        ),
        message(
            id = "streak",
            userName = "StreakViewer",
            text = "I will keep watching",
            kind = ChatMessageKind.NOTICE,
            noticeType = "watch_streak",
            watchStreakCount = 7,
            watchStreakPoints = 700,
        ),
        message(
            id = "first",
            userName = "NewViewer",
            text = "Hello chat",
            isFirst = true,
        ),
        message(
            id = "announcement",
            userName = "Broadcaster",
            text = "Community game night starts in ten minutes.",
            kind = ChatMessageKind.ANNOUNCEMENT,
            systemText = "Community announcement",
        ),
        message(
            id = "raid",
            userName = "RaidLeader",
            text = "Welcome raiders!",
            kind = ChatMessageKind.RAID,
            systemText = "Raid incoming",
        ),
        message(
            id = "notice",
            userName = "System",
            text = "Chat is in slow mode.",
            kind = ChatMessageKind.NOTICE,
            systemText = "Channel notice",
        ),
        message("normal-2", "ChatViewer", "Another normal chat line"),
    )

    private fun communityGiftFixtureMessage(): ChatMessage {
        val event = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage(
                "@display-name=CommunityGifter;id=community-gift-irc;login=communitygifter;msg-id=submysterygift;msg-param-mass-gift-count=5;msg-param-sub-plan=1000;user-id=fixture-gifter :communitygifter!communitygifter@communitygifter.tmi.twitch.tv USERNOTICE #fixture",
            ),
            "fixture-channel",
        ) as ChatEvent.Message
        return event.message
    }

    /** Replays one parsed 20-sub IRC bundle and all recipient notices through the production filter. */
    private suspend fun giftCompressionFixtureMessages(compress: Boolean): List<ChatMessage> {
        val occurredAt = 1_700_000_000_000L
        val store = ChatTimelineStore(fixtureScope, maxSize = 64)
        val processor = ChatEventProcessor(
            scope = fixtureScope,
            store = store,
            compressCommunityGiftRecipients = { compress },
        )
        val key = ChatSessionKey("fixture-channel", 1)
        val summary = TwitchChatEventParser.fromIrc(
            ChatUtils.parseIRCMessage(
                "@display-name=CommunityGifter;id=fixture-community-gift;login=communitygifter;user-id=fixture-gifter;msg-id=submysterygift;msg-param-mass-gift-count=20;msg-param-sub-plan=1000;tmi-sent-ts=$occurredAt :communitygifter!communitygifter@communitygifter.tmi.twitch.tv USERNOTICE #fixture :CommunityGifter gifted 20 Tier 1 subs!",
            ),
            key.channelId,
        ) as ChatEvent.Message
        processor.activate(key)
        processor.submit(
            key,
            ChatEvent.CommunityGift(
                ChatCommunityGift(
                    stableId = "fixture-community-gift",
                    occurredAt = occurredAt,
                    gifterDisplayName = "CommunityGifter",
                    gifterUserId = "fixture-gifter",
                    gifterLogin = "communitygifter",
                    isAnonymous = false,
                    count = 20,
                    source = ChatGiftSource.IRC,
                ),
            ),
        )
        processor.submit(key, summary)
        repeat(20) { index ->
            val recipientNumber = index + 1
            val recipient = "GiftRecipient${recipientNumber.toString().padStart(2, '0')}"
            val event = TwitchChatEventParser.fromIrc(
                ChatUtils.parseIRCMessage(
                    "@display-name=CommunityGifter;id=fixture-recipient-$recipientNumber;login=communitygifter;user-id=fixture-gifter;msg-id=subgift;msg-param-recipient-display-name=$recipient;msg-param-recipient-id=fixture-recipient-id-$recipientNumber;msg-param-sub-plan=1000;tmi-sent-ts=${occurredAt + recipientNumber} :communitygifter!communitygifter@communitygifter.tmi.twitch.tv USERNOTICE #fixture :CommunityGifter gifted a Tier 1 sub to $recipient!",
                ),
                key.channelId,
            ) as ChatEvent.Message
            processor.submit(key, event)
        }
        processor.reconcile(key, emptyList())
        return store.snapshot()
    }

    /** Renders an ID-less redemption notice followed by its matching IRC chat row. */
    private suspend fun duplicateRewardFixtureMessages(): List<ChatMessage> {
        val userId = "fixture-viewer"
        val messageText = "A local duplicate redemption fixture."
        val timestamp = 1_000L
        val rewardId = "fixture-peach-reward"
        val chatColor = Color.rgb(232, 113, 42)
        val synthetic = message(
            id = "synthetic-redemption",
            userName = "SixteenBitNinja",
            text = messageText,
            kind = ChatMessageKind.REWARD,
            noticeType = "channel_points_custom_reward_redemption",
            rewardId = rewardId,
        ).copy(
            timestampMs = timestamp,
            user = ChatUser(userId, "sixteenbitninja", "SixteenBitNinja", Color.rgb(145, 71, 255)),
            rawText = messageText,
            rewardTitle = "🍑 Ask Goku TTS",
            rewardCost = 1_500,
        )
        val chat = message(
            id = "irc-chat-message",
            userName = "SixteenBitNinja",
            text = messageText,
            rewardId = rewardId,
        ).copy(
            timestampMs = timestamp,
            user = ChatUser(userId, "sixteenbitninja", "SixteenBitNinja", chatColor),
            rawText = messageText,
        )
        val timeline = ChatTimelineStore(fixtureScope)
        timeline.apply(TimelineOperation.Append(listOf(synthetic, chat)))
        return timeline.snapshot()
    }

    /** Debug-only Twitch-format fixture; it exercises the production EventSub parser and row factory. */
    private suspend fun viewerRestrictionMessages(): List<ChatMessage> {
        val session = ChatSessionKey("fixture-channel", generation = 1L)
        val transport = TwitchChatTransport(
            config = TwitchChatTransportConfig(
                channelId = "fixture-channel", channelLogin = "fixture", useEventSub = false,
                showClearChat = false,
                viewerNotices = ViewerChatNotices("42", { null }, { it.noticeText(this) }),
            ),
            trustManager = (application as XtraApp).xtraModule.trustManager,
        )
        return listOf("ban-duration=1800;", "").mapIndexed { index, duration ->
            val irc = ChatUtils.parseIRCMessage(
                "@${duration}target-user-id=42;tmi-sent-ts=${1000 + index} :tmi.twitch.tv CLEARCHAT #fixture :viewer",
            )
            val event = TwitchChatEventParser.fromIrc(irc, "fixture-channel") as ChatEvent.ClearUser
            requireNotNull(transport.viewerSystemMessage(session, event)).message
        }
    }

    private suspend fun moderationActionFixtureMessages(): List<ChatMessage> {
        val transport = TwitchChatTransport(
            config = TwitchChatTransportConfig(
                channelId = "fixture-channel",
                channelLogin = "amy19b",
                useEventSub = true,
                enableModerationActionNotices = true,
                showClearChat = true,
                moderatorBanMessage = { moderator, target ->
                    getString(R.string.chat_mod_action_ban).format(moderator, target)
                },
                moderatorTimeoutMessage = { moderator, target, _ ->
                    getString(R.string.chat_mod_action_timeout).format(moderator, target, "1 minute")
                },
                moderatorUnbanMessage = { moderator, target ->
                    getString(R.string.chat_mod_action_unban).format(moderator, target)
                },
                moderatorActionReason = { reason ->
                    getString(R.string.chat_mod_action_reason).format(reason)
                },
            ),
            trustManager = (application as XtraApp).xtraModule.trustManager,
        )
        val session = ChatSessionKey("fixture-channel", generation = 1L)
        val now = "2026-09-23T10:00:00Z"
        val timeout = requireNotNull(TwitchChatEventParser.fromEventSubBan(
            JSONObject(
                """
                {
                  "user_id":"viewer-17",
                  "user_login":"cool_user",
                  "user_name":"Cool_User",
                  "moderator_user_id":"mod-4",
                  "moderator_user_login":"mod_user",
                  "moderator_user_name":"Mod_User",
                  "reason":"Offensive language",
                  "banned_at":"2026-09-23T10:00:00Z",
                  "ends_at":"2026-09-23T10:01:00Z",
                  "is_permanent":false
                }
                """.trimIndent(),
            ),
            timestamp = now,
            notificationId = "fixture-timeout-1",
        ))
        val ban = requireNotNull(TwitchChatEventParser.fromEventSubBan(
            JSONObject(
                """
                {
                  "user_id":"viewer-21",
                  "user_login":"repeat_user",
                  "user_name":"Repeat_User",
                  "moderator_user_id":"mod-4",
                  "moderator_user_name":"Mod_User",
                  "reason":"Repeated spam",
                  "banned_at":"2026-09-23T10:01:00Z",
                  "ends_at":null,
                  "is_permanent":true
                }
                """.trimIndent(),
            ),
            timestamp = "2026-09-23T10:01:00Z",
            notificationId = "fixture-ban-1",
        ))
        val unban = requireNotNull(TwitchChatEventParser.fromEventSubUnban(
            JSONObject(
                """
                {
                  "user_id":"viewer-33",
                  "user_login":"returning_user",
                  "user_name":"Returning_User",
                  "moderator_user_id":"mod-4",
                  "moderator_user_name":"Mod_User"
                }
                """.trimIndent(),
            ),
            timestamp = "2026-09-23T10:02:00Z",
            notificationId = "fixture-unban-1",
        ))

        val timeline = ChatTimelineStore(fixtureScope)
        val processor = ChatEventProcessor(fixtureScope, timeline)
        processor.activate(session)
        val clearAt = timeout.occurredAtMs
        val chatter = ChatMessage(
            id = ChatMessageId("fixture-cleared-message"),
            channelId = session.channelId,
            timestampMs = clearAt - 100L,
            user = ChatUser(id = timeout.targetId, login = timeout.targetLogin, displayName = timeout.target, color = null),
            badges = emptyList(),
            segments = listOf(ChatSegment.Text("Spam message removed by the timeout")),
            rawText = "Spam message removed by the timeout",
            kind = ChatMessageKind.CHAT,
        )
        processor.submit(session, ChatEvent.Message(chatter))
        awaitTimeline(timeline) { messages -> messages.any { it.id == chatter.id } }

        val clearEvent = ChatEvent.ClearUser(
            userId = timeout.targetId,
            userLogin = timeout.targetLogin,
            userName = timeout.target,
            eventId = "fixture-clear-1",
            receivedAtMs = clearAt,
            timeoutSeconds = 60,
            displayMode = com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode.HIDE,
        )
        val noticeCoalescer = ModerationNoticeCoalescer(fixtureScope)
        noticeCoalescer.clear(
            event = clearEvent,
            emitClear = { processor.submit(session, clearEvent) },
            emitFallback = {
                transport.moderationSystemMessage(session, clearEvent)?.let { processor.submit(session, it) }
            },
        )
        awaitTimeline(timeline) { messages -> messages.none { it.id == chatter.id } }

        val timeoutMessage = requireNotNull(transport.moderatorActionSystemMessage(session, timeout))
        noticeCoalescer.action(timeout) {
            processor.submit(session, timeoutMessage)
        }
        requireNotNull(transport.moderatorActionSystemMessage(session, ban)).let { processor.submit(session, it) }
        requireNotNull(transport.moderatorActionSystemMessage(session, unban)).let { processor.submit(session, it) }
        delay(1_100L)
        return awaitTimeline(timeline) { messages -> messages.size >= 3 }
    }

    /** Exercises the sender-only hold, decision, and public approval paths without a live send. */
    private suspend fun autoModFixtureMessages(): List<ChatMessage> {
        val timeline = ChatTimelineStore(fixtureScope)
        val processor = ChatEventProcessor(fixtureScope, timeline)
        val session = ChatSessionKey("fixture-channel", generation = 2L)
        val timestamp = "2026-12-03T12:00:00Z"
        val timestampMs = Instant.parse(timestamp).toEpochMilli()
        processor.activate(session)

        fun event(id: String, text: String, status: String? = null) = JSONObject(
            buildString {
                append(
                    """
                    {
                      "broadcaster_user_id":"fixture-channel",
                      "user_id":"fixture-viewer",
                      "user_login":"fixtureviewer",
                      "user_name":"FixtureViewer",
                      "message_id":"$id",
                      "message":{"text":"$text","fragments":[{"type":"text","text":"$text"}]}
                    """.trimIndent(),
                )
                status?.let { append(",\"status\":\"$it\"") }
                append("}")
            },
        )

        val held = requireNotNull(
            TwitchChatEventParser.fromEventSubAutoModHold(
                event("automod-held", "Could you explain that a bit more?"),
                timestamp,
            ),
        )
        val denied = requireNotNull(
            TwitchChatEventParser.fromEventSubAutoModUpdate(
                event("automod-denied", "That came out wrong", "denied"),
                timestamp,
            ),
        )
        val approvedHold = requireNotNull(
            TwitchChatEventParser.fromEventSubAutoModHold(
                event("automod-approved", "Thanks for clarifying!"),
                timestamp,
            ),
        )
        val approved = requireNotNull(
            TwitchChatEventParser.fromEventSubAutoModUpdate(
                event("automod-approved", "Thanks for clarifying!", "approved"),
                timestamp,
            ),
        )
        val publicMessage = TwitchChatEventParser.fromEventSub(
            JSONObject(
                """
                {
                  "broadcaster_user_id":"fixture-channel",
                  "chatter_user_id":"fixture-viewer",
                  "chatter_user_login":"fixtureviewer",
                  "chatter_user_name":"FixtureViewer",
                  "message_id":"automod-approved",
                  "message":{"text":"Thanks for clarifying!","fragments":[{"type":"text","text":"Thanks for clarifying!"}]},
                  "message_type":"text"
                }
                """.trimIndent(),
            ),
            timestamp,
        )

        val localFallbackNotice = ChatMessage(
            id = ChatMessageId("local-automod-fallback"),
            channelId = "fixture-channel",
            timestampMs = timestampMs,
            user = null,
            badges = emptyList(),
            segments = emptyList(),
            kind = ChatMessageKind.NOTICE,
            systemText = getString(R.string.chat_automod_held),
            noticeType = "automod_held",
            autoModSubmission = held.message.rawText,
        )
        processor.submit(
            session,
            ChatEvent.Notice(localFallbackNotice, localFallbackNotice.id.value, timestampMs),
        )
        processor.submit(session, held)
        val lateFallbackNotice = localFallbackNotice.copy(
            id = ChatMessageId("local-automod-fallback-late"),
            timestampMs = timestampMs + 1_000,
        )
        processor.submit(
            session,
            ChatEvent.Notice(lateFallbackNotice, lateFallbackNotice.id.value, lateFallbackNotice.timestampMs),
        )
        processor.submit(session, denied)
        processor.submit(session, approvedHold)
        processor.submit(session, approved)
        processor.submit(session, publicMessage)
        processor.submit(session, requireNotNull(TwitchChatEventParser.fromEventSubAutoModUpdate(
            event("automod-invalid", "Did that go through?", "invalid"),
            timestamp,
        )))
        val standalone = localFallbackNotice.copy(
            id = ChatMessageId("local-automod-standalone"),
            timestampMs = timestampMs + 2_000,
            autoModSubmission = "A different submission",
        )
        processor.submit(session, ChatEvent.Notice(standalone, standalone.id.value, standalone.timestampMs))
        return awaitTimeline(timeline) { messages ->
            messages.size == 5 && messages.any { it.id == standalone.id }
        }
    }

    private suspend fun awaitTimeline(
        timeline: ChatTimelineStore,
        predicate: (List<ChatMessage>) -> Boolean,
    ): List<ChatMessage> {
        repeat(100) {
            val messages = timeline.snapshot()
            if (predicate(messages)) return messages
            delay(10L)
        }
        error("Moderator action fixture did not reach its expected timeline state")
    }

    internal fun fixtureHappeningNowState() = HappeningNowView.RenderState(
        gift = HappeningNowGift(
            stableId = "fixture-gift",
            occurredAt = 0L,
            gifterDisplayName = "GiftViewer",
            gifterUserId = "gift-viewer",
            gifterLogin = "giftviewer",
            isAnonymous = false,
            count = 5,
            source = ChatGiftSource.EVENTSUB,
        ),
        activePrediction = Prediction(
            id = "fixture-prediction-active",
            createdAt = System.currentTimeMillis() - 48_000L,
            outcomes = listOf(
                Prediction.PredictionOutcome("yes", "Yes", 1_240, 18, "BLUE"),
                Prediction.PredictionOutcome("no", "No", 860, 12, "PINK"),
            ),
            predictionWindowSeconds = 120,
            status = "ACTIVE",
            title = "Will the next play be a win?",
            winningOutcomeId = null,
        ),
        recentPredictionResult = Prediction(
            id = "fixture-prediction-result",
            createdAt = 0L,
            outcomes = listOf(
                Prediction.PredictionOutcome("yes", "Yes", 2_800, 30, "BLUE"),
                Prediction.PredictionOutcome("no", "No", 1_100, 14, "PINK"),
            ),
            predictionWindowSeconds = 120,
            status = "RESOLVED",
            title = "Did chat call the clutch play?",
            winningOutcomeId = "yes",
        ),
        activePoll = Poll(
            id = "fixture-poll",
            title = "Which emote should chat use next?",
            status = "ACTIVE",
            choices = listOf(
                Poll.PollChoice("pog", "Pog", 42),
                Poll.PollChoice("hype", "Hype", 27),
                Poll.PollChoice("gg", "GG", 18),
            ),
            totalVotes = 87,
            remainingMilliseconds = 90_000L,
        ),
        canBetPrediction = true,
        canVotePoll = true,
        newIds = setOf(
            "gift:fixture-gift",
            "prediction:fixture-prediction-active",
            "prediction-result:fixture-prediction-result",
            "poll:fixture-poll",
        ),
        dismissedIds = emptySet(),
    )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun message(
        id: String,
        userName: String,
        text: String,
        kind: ChatMessageKind = ChatMessageKind.CHAT,
        noticeType: String? = null,
        subscriptionPlan: String? = null,
        isPrimeSubscription: Boolean? = null,
        subscription: ChatSubscription? = null,
        systemText: String? = null,
        rewardId: String? = null,
        isFirst: Boolean = false,
        twitchType: TwitchChatMessageType = TwitchChatMessageType.Text,
        watchStreakCount: Int? = null,
        watchStreakPoints: Int? = null,
    ) = ChatMessage(
        id = ChatMessageId(id),
        channelId = "fixture",
        timestampMs = 0,
        user = ChatUser(id, userName.lowercase(), userName, Color.rgb(0x91, 0x47, 0xFF)),
        badges = emptyList(),
        segments = text.takeIf(String::isNotEmpty)?.let { listOf(ChatSegment.Text(it)) }.orEmpty(),
        kind = kind,
        noticeType = noticeType,
        subscriptionPlan = subscriptionPlan,
        isPrimeSubscription = isPrimeSubscription,
        subscription = subscription,
        systemText = systemText,
        rewardId = rewardId,
        isFirst = isFirst,
        twitchType = twitchType,
        watchStreakCount = watchStreakCount,
        watchStreakPoints = watchStreakPoints,
    )

    private fun themeFor(name: String?): Int = when (name?.lowercase()) {
        "light" -> R.style.LightTheme
        "amoled" -> R.style.AmoledTheme
        "modern" -> R.style.ModernTheme
        "modern_amoled" -> R.style.ModernAmoledTheme
        "blue" -> R.style.BlueTheme
        else -> R.style.DarkTheme
    }

    companion object {
        const val EXTRA_THEME = "event_theme"
        const val EXTRA_SCALE = "event_scale"
        const val EXTRA_MODERATION_FIXTURE = "moderation_fixture"
        const val EXTRA_AUTOMOD_FIXTURE = "automod_fixture"
        const val EXTRA_DUPLICATE_REWARD_FIXTURE = "duplicate_reward_fixture"
        const val EXTRA_GIFT_COMPRESSION_FIXTURE = "gift_compression_fixture"
    }
}
