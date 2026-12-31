package com.github.andreyasadchy.xtra.ui.chat.v2.presentation

import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.ChatHighlightSettings
import com.github.andreyasadchy.xtra.ui.chat.shouldHighlightV2ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAutoModStatus
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModeration
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSubscriptionNoticeTypes
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUserClearReason
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.FfzEffects
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatBadgeRef
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.TwitchChatMessageType
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogCheermote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ScopedEmoteCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowBackground
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewLink
import com.github.andreyasadchy.xtra.ui.chat.ChatGifDisplayMode
import java.text.NumberFormat

data class ChatPresentationLabels(
    val firstChatter: String = "First Time Chatter",
    val redeemed: (String) -> String = { "Redeemed $it" },
    val highlightTitle: String = "Highlight My Message",
    val highlightRedeemed: (String) -> String = { "Redeemed $it" },
    val watchStreakReached: String = "Watch Streak Reached",
    val watchStreakStatus: (String, Int) -> String = { user, count -> "$user reached a $count-stream streak" },
    val reply: (String, String) -> String = { user, message -> "Replying to $user: $message" },
    val sharedChat: (String) -> String = { "Shared chat from $it" },
    val moderationSuffix: (ChatModeration) -> String = { moderation ->
        when (moderation.reason) {
            ChatUserClearReason.TIMEOUT ->
                "(${moderation.timeoutSeconds ?: 0}s Timeout)"
            ChatUserClearReason.BAN -> "(Ban)"
            ChatUserClearReason.MESSAGES_CLEARED -> "(Messages cleared)"
            ChatUserClearReason.MESSAGE_DELETED -> "(Message deleted)"
        }
    },
    val announcement: String = "Announcement",
    val raid: String = "Raid",
    val notice: String = "Notice",
    val autoModHeld: String = "Held for review. Not sent yet.",
    val autoModApproved: String = "Approved by a moderator",
    val autoModDenied: String = "Denied by a moderator",
    val autoModInvalid: String = "Message status unknown",
    val anonymous: String = "Anonymous",
    val viewer: String = "Viewer",
    val reward: String = "Channel points reward",
    val userRedeemed: (String) -> String = { "redeemed $it" },
    val subscriptionPrime: String = "subscribed with Prime Gaming",
    val subscriptionPaid: (String) -> String = { "subscribed at $it" },
    val subscriptionUpgrade: (String) -> String = { "upgraded to a paid $it Sub" },
    val subscriptionGift: (String, String) -> String = { tier, recipient ->
        "gifted a $tier Sub to $recipient"
    },
    val subscriptionCommunityGift: (Int?, String) -> String = { count, tier ->
        count?.takeIf { it > 0 }?.let { "gifted $it $tier ${if (it == 1) "Sub" else "Subs"} to the community" }
            ?: "gifted $tier subscriptions to the community"
    },
    val communityGiftAccessibility: (String, Int, String) -> String = { actor, count, tier ->
        "$actor gifted $count $tier ${if (count == 1) "subscription" else "subscriptions"} to the community."
    },
    val subscriptionMonths: (Int) -> String = { months ->
        "$months ${if (months == 1) "month" else "months"}"
    },
    val subscriptionStreak: (Int) -> String = { months ->
        "$months ${if (months == 1) "month" else "months"} streak"
    },
    val subscriptionAccessibilityMonths: (Int) -> String = { months ->
        "They've been subscribed for $months ${if (months == 1) "month" else "months"}"
    },
)

class ChatRowCompiler(
    private val colors: ChatColorResolver = ChatColorResolver(),
    private val emoteHeightPx: Int = 28,
    private val badgeHeightPx: Int = 18,
    private val showBadges: Boolean = true,
    private val enableOverlayEmotes: Boolean = true,
    private val firstMessageVisibility: Int = 0,
    private val boldNames: Boolean = false,
    private val nameDisplay: String = "0",
    private val showSystemMessageEmotes: Boolean = true,
    private val showNamePaints: Boolean = true,
    private val showThirdPartyBadges: Boolean = true,
    private val showPersonalEmotes: Boolean = true,
    private val translation: (ChatMessage) -> String? = { null },
    private val translationItalic: Boolean = false,
    private val translationTextColor: Int? = null,
    private val timestampText: (Long) -> String? = { null },
    private val background: (ChatMessage) -> Int = { 0 },
    private val readabilityBackground: (ChatMessage) -> Int = background,
    private val labels: ChatPresentationLabels = ChatPresentationLabels(),
    private val gifDisplayMode: ChatGifDisplayMode = ChatGifDisplayMode.LARGE,
    private val highlightSettings: ChatHighlightSettings = ChatHighlightSettings(),
    private val eventPalette: ((ChatEventKind, Int) -> ChatEventPalette)? = null,
    private val twitchSmilieHeightPx: Int = emoteHeightPx,
) {
    fun compile(message: ChatMessage, catalog: ChatCatalogSnapshot = ChatCatalogSnapshot(0)): ChatRowUiModel {
        val isWatchStreak = message.noticeType.equals("watch_streak", ignoreCase = true) ||
            (message.noticeType.equals("viewermilestone", ignoreCase = true) && message.watchStreakCount != null)
        val noticeType = message.noticeType?.lowercase()
        val isSubscription = ChatSubscriptionNoticeTypes.isSubscription(noticeType)
        val isPrimeSubscription = isSubscription && (
            message.isPrimeSubscription == true ||
                message.subscriptionPlan?.contains("prime", ignoreCase = true) == true ||
                message.subscription?.tier?.contains("prime", ignoreCase = true) == true
            )
        val reward = ChatRewardCatalog(
            byId = catalog.channelPointRewards,
            automaticByType = catalog.automaticChannelPointRewards,
        ).rewardFor(message)
        val hasSemanticBody = message.segments.any {
            it !is ChatSegment.Text || it.text.isNotBlank()
        }
        val isChatJoin = message.kind == ChatMessageKind.SYSTEM && noticeType == "chat_join"
        val eventKind = if (isChatJoin) null else eventKindFor(
            message = message,
            noticeType = noticeType,
            isSubscription = isSubscription,
            isWatchStreak = isWatchStreak,
        )
        if (eventKind != null) {
            return compileEventRow(
                message = message,
                catalog = catalog,
                eventKind = eventKind,
                reward = reward,
                isPrimeSubscription = isPrimeSubscription,
                hasSemanticBody = hasSemanticBody,
            )
        }
        val resolvedSegments = resolveSegments(
            message.segments,
            catalog,
            senderLogin = message.user?.login,
            personalEmoteSetId = messagePersonalEmoteSetId(message, catalog),
        )
        val targetHeight = emoteTargetHeight(message)
        val moderationSuffix = message.moderation?.let(labels.moderationSuffix)
        val clipPreviews = extractClipPreviews(message)
        val isFirstChatterMessage = message.isFirst || message.twitchType == TwitchChatMessageType.UserIntro
        val hasFirstChatterTint = isFirstChatterMessage && firstMessageVisibility == 1
        val hasRewardBackground = message.rewardId != null && firstMessageVisibility < 2
        val hasNoticeBackground = !isChatJoin && (message.kind != ChatMessageKind.CHAT ||
            !noticeType.isNullOrBlank() ||
            !message.systemText.isNullOrBlank())
        val hasSpecialBackground =
            (isFirstChatterMessage && firstMessageVisibility in 0..1) ||
                hasRewardBackground ||
                hasNoticeBackground
        val isPersonalHighlight = shouldHighlightV2ChatMessage(message, highlightSettings) && !hasSpecialBackground
        val baseBackground = background(message)
        val baseReadabilityBackground = readabilityBackground(message)
        val rowReadabilityBackground = if (isPersonalHighlight) {
            compositeColors(highlightSettings.color, baseReadabilityBackground)
        } else {
            baseReadabilityBackground
        }
        val mutedColor = colors.mutedTextColor(rowReadabilityBackground)
        var moderationPieceRange: IntRange? = null
        val pieces = buildList {
            message.reply?.let { reply ->
                val user = reply.parentUserName ?: reply.parentUserLogin ?: ""
                val body = reply.parentMessageBody.orEmpty()
                add(ChatPiece.Icon(R.drawable.ic_chat_thread, tint = mutedColor, sizeDp = 15))
                val replyUser = user
                add(
                    ChatPiece.Reply(
                        value = " ${labels.reply(replyUser, body)}",
                        color = mutedColor,
                        parentUser = replyUser.takeIf { it.isNotBlank() },
                        parentMessage = body,
                    ),
                )
                add(ChatPiece.Text("\n", color = mutedColor))
            }
            addUserBadges(message, catalog)
            message.source?.let { source ->
                val sourceName = source.broadcasterName ?: source.broadcasterLogin ?: source.broadcasterId
                add(ChatPiece.Source(sourceName, colors.mutedTextColor(rowReadabilityBackground)))
                add(ChatPiece.Text(" "))
            }
            val moderationStart = message.moderation?.let { size }
            message.user?.let { user ->
                val name = user.displayName(nameDisplay)
                name?.let {
                    add(ChatPiece.Username(
                        it,
                        colors.resolve(user.color?.let(::colorToHex), user.id ?: user.login ?: it, rowReadabilityBackground),
                        bold = boldNames,
                        paint = if (showNamePaints) {
                            user.id?.let(catalog.userDecorations::get)?.paintId?.let(catalog.namePaints::get)
                        } else null,
                    ))
                }
            }
            if (isChatJoin) {
                message.systemText?.trim()?.takeIf { it.isNotBlank() }?.let {
                    add(ChatPiece.Text(it, color = mutedColor))
                }
            }
            addAll(renderSegments(resolvedSegments, catalog, targetHeight, twitchSmilieTargetHeight(message)))
            moderationStart?.let { moderationPieceRange = it until size }
            moderationSuffix?.let { suffix ->
                add(ChatPiece.Text(" $suffix", color = colors.brightTextColor(rowReadabilityBackground)))
            }
        }
        return ChatRowUiModel(
            id = message.id,
            channelId = message.channelId,
            timestampText = timestampText(message.timestampMs),
            timestampColor = colors.timestampTextColor(rowReadabilityBackground),
            translationColor = translationTextColor ?: mutedColor,
            pieces = pieces,
            background = if (isPersonalHighlight) highlightSettings.color else baseBackground,
            backgroundStyle = when {
                isPersonalHighlight -> ChatRowBackground.PERSONAL_HIGHLIGHT
                hasFirstChatterTint -> ChatRowBackground.FIRST_CHATTER_TINT
                hasRewardBackground -> ChatRowBackground.REWARD
                hasNoticeBackground -> ChatRowBackground.NOTICE
                else -> ChatRowBackground.NORMAL
            },
            reply = message.reply,
            moderation = message.moderation,
            moderationColor = message.moderation?.let { mutedColor },
            moderationPieceRange = moderationPieceRange,
            source = message.source,
            isAction = message.kind == com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind.ACTION,
            twitchType = message.twitchType,
            clipPreviews = clipPreviews,
            accessibilityText = buildString {
                message.user?.let { user ->
                    user.displayName(nameDisplay)?.let { append(it).append(": ") }
                }
                resolvedSegments.forEach { segment ->
                    when (segment) {
                        is ChatSegment.Text -> append(segment.text)
                        is ChatSegment.Mention -> append(segment.text)
                        is ChatSegment.Emote -> append(segment.fallbackText)
                        is ChatSegment.Gif -> append(segment.fallbackText)
                        is ChatSegment.Cheermote -> append(segment.bits).append(" Bits")
                    }
                }
                if (isChatJoin) {
                    message.systemText?.trim()?.takeIf { it.isNotBlank() }?.let {
                        append(it)
                    }
                }
                moderationSuffix?.let { append(" ").append(it) }
            },
        ).withTranslation(translation(message), translationItalic)
    }

    private fun emoteTargetHeight(message: ChatMessage): Int =
        emoteHeightPx * if (message.twitchType == TwitchChatMessageType.GigantifiedEmote) 2 else 1

    private fun twitchSmilieTargetHeight(message: ChatMessage): Int =
        twitchSmilieHeightPx * if (message.twitchType == TwitchChatMessageType.GigantifiedEmote) 2 else 1

    private fun eventKindFor(
        message: ChatMessage,
        noticeType: String?,
        isSubscription: Boolean,
        isWatchStreak: Boolean,
    ): ChatEventKind? {
        val isFirstChatterMessage = message.isFirst || message.twitchType == TwitchChatMessageType.UserIntro
        val isFirstChatter = isFirstChatterMessage &&
            firstMessageVisibility == 0
        val isSuppressedReward = message.rewardId != null && firstMessageVisibility >= 2
        val isSuppressedFirstChatter = isFirstChatterMessage && firstMessageVisibility != 0
        return when {
            message.autoModStatus != null || message.isAutoModHoldNotice -> ChatEventKind.MODERATION
            message.twitchType == TwitchChatMessageType.Highlighted -> ChatEventKind.HIGHLIGHT
            isWatchStreak -> ChatEventKind.WATCH_STREAK
            isSubscription -> ChatEventKind.SUBSCRIPTION
            isFirstChatter -> ChatEventKind.FIRST_CHATTER
            message.rewardId != null && firstMessageVisibility < 2 -> ChatEventKind.CHANNEL_POINTS
            !isSuppressedFirstChatter && message.kind == ChatMessageKind.ANNOUNCEMENT -> ChatEventKind.ANNOUNCEMENT
            !isSuppressedFirstChatter && message.kind == ChatMessageKind.RAID -> ChatEventKind.RAID
            !isSuppressedReward && !isSuppressedFirstChatter &&
                noticeType == "moderator_action" -> ChatEventKind.MODERATION
            !isSuppressedReward && !isSuppressedFirstChatter && (
                message.kind == ChatMessageKind.NOTICE ||
                    message.kind == ChatMessageKind.SYSTEM ||
                    !noticeType.isNullOrBlank() ||
                    !message.systemText.isNullOrBlank()
                ) -> ChatEventKind.NOTICE
            else -> null
        }
    }

    private fun compileEventRow(
        message: ChatMessage,
        catalog: ChatCatalogSnapshot,
        eventKind: ChatEventKind,
        reward: com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward?,
        isPrimeSubscription: Boolean,
        hasSemanticBody: Boolean,
    ): ChatRowUiModel {
        val baseBackground = background(message)
        val baseReadabilityBackground = readabilityBackground(message)
        val palette = eventPalette?.invoke(eventKind, baseReadabilityBackground)
        val eventBackground = palette?.surfaceColor ?: baseReadabilityBackground
        val mutedColor = colors.mutedTextColor(eventBackground)
        val systemEvent = eventKind == ChatEventKind.ANNOUNCEMENT ||
            eventKind == ChatEventKind.RAID ||
            eventKind == ChatEventKind.NOTICE ||
            eventKind == ChatEventKind.MODERATION
        val resolvedSegments = resolveSegments(
            message.segments,
            catalog,
            resolveThirdParty = !systemEvent || showSystemMessageEmotes,
            senderLogin = message.user?.login,
            personalEmoteSetId = messagePersonalEmoteSetId(message, catalog),
        )
        val targetHeight = emoteTargetHeight(message)
        val bodyPieces = if (hasSemanticBody) {
            messageBodyPieces(message, resolvedSegments, catalog, targetHeight, eventBackground)
        } else {
            emptyList()
        }
        val presentation = buildEventPresentation(
            message = message,
            eventKind = eventKind,
            catalog = catalog,
            reward = reward,
            isPrimeSubscription = isPrimeSubscription,
            resolvedSegments = resolvedSegments,
            bodyPieces = bodyPieces,
            baseBackground = eventBackground,
            mutedColor = mutedColor,
            eventHeadingColor = palette?.accentColor,
        )
        // A subscription or redemption already credits the chatter in the heading.
        // Keep the original author, badges and click target exactly once.
        val event = if (bodyPieces.isNotEmpty() && presentation.titlePieces.any { it is ChatPiece.Username }) {
            presentation.copy(bodyPieces = bodyPieces.dropWhile { it is ChatPiece.Badge || it is ChatPiece.Username })
        } else presentation
        var moderationStart: Int? = null
        var moderationEnd: Int? = null
        val pieces = buildList {
            message.reply?.let { reply ->
                val user = reply.parentUserName ?: reply.parentUserLogin ?: ""
                val body = reply.parentMessageBody.orEmpty()
                add(ChatPiece.Icon(R.drawable.ic_chat_thread, tint = mutedColor, sizeDp = 15))
                val replyUser = user
                add(
                    ChatPiece.Reply(
                        value = " ${labels.reply(replyUser, body)}",
                        color = mutedColor,
                        parentUser = replyUser.takeIf { it.isNotBlank() },
                        parentMessage = body,
                    ),
                )
                add(ChatPiece.Text("\n", color = mutedColor))
            }
            addAll(event.flatten())
            if (message.moderation != null && event.bodyPieces.isNotEmpty()) {
                moderationStart = size - event.bodyPieces.size
                moderationEnd = size
            }
            message.moderation?.let { add(ChatPiece.Text(" ${labels.moderationSuffix(it)}", color = colors.brightTextColor(eventBackground))) }
        }
        val accessibility = buildString {
            append(event.accessibilityText)
            message.moderation?.let { append(" ").append(labels.moderationSuffix(it)) }
        }
        return ChatRowUiModel(
            id = message.id,
            channelId = message.channelId,
            timestampText = timestampText(message.timestampMs),
            timestampColor = colors.timestampTextColor(eventBackground),
            translationColor = translationTextColor ?: mutedColor,
            pieces = pieces,
            background = baseBackground,
            backgroundStyle = ChatRowBackground.EVENT,
            eventPresentation = event,
            accessibilityText = accessibility,
            moderation = message.moderation,
            moderationColor = message.moderation?.let { mutedColor },
            moderationPieceRange = moderationStart?.let { start ->
                moderationEnd?.let { end -> start until end }
            },
            reply = message.reply,
            source = message.source,
            isAction = message.kind == ChatMessageKind.ACTION,
            twitchType = message.twitchType,
            clipPreviews = extractClipPreviews(message),
        ).withTranslation(translation(message), translationItalic)
    }

    private fun buildEventPresentation(
        message: ChatMessage,
        catalog: ChatCatalogSnapshot,
        eventKind: ChatEventKind,
        reward: com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward?,
        isPrimeSubscription: Boolean,
        resolvedSegments: List<ChatSegment>,
        bodyPieces: List<ChatPiece>,
        baseBackground: Int,
        mutedColor: Int,
        eventHeadingColor: Int? = null,
    ): ChatEventPresentation {
        val headingColor = colors.brightTextColor(baseBackground)
        val accentColor = eventHeadingColor ?: headingColor
        val actorName = message.user?.displayName(nameDisplay)
        val messageText = segmentsAccessibilityText(resolvedSegments)
        val bodyAccessibility = messageText.takeIf { it.isNotBlank() }?.let { " Message: $it." }.orEmpty()
        val sourcePieces = message.source?.let { source ->
            val sourceName = source.broadcasterName ?: source.broadcasterLogin ?: source.broadcasterId
            listOf<ChatPiece>(ChatPiece.Source(sourceName, mutedColor), ChatPiece.Text(" "))
        }.orEmpty()
        fun withSource(pieces: List<ChatPiece>): List<ChatPiece> = sourcePieces + pieces
        fun actorPieces(name: String? = actorName, anonymous: Boolean = false): List<ChatPiece> {
            val value = if (anonymous) labels.anonymous else name ?: return emptyList()
            val color = if (anonymous || message.user == null) {
                headingColor
            } else {
                colors.resolve(
                    message.user.color?.let(::colorToHex),
                    message.user.id ?: message.user.login ?: value,
                    baseBackground,
                )
            }
            if (anonymous || message.user == null || name != actorName) {
                return listOf(ChatPiece.Text(value, color = color, bold = true))
            }
            return buildList {
                addUserBadges(message, catalog)
                add(ChatPiece.Username(
                    value = value,
                    color = color,
                    bold = true,
                    paint = if (showNamePaints) {
                        message.user.id?.let(catalog.userDecorations::get)?.paintId?.let(catalog.namePaints::get)
                    } else null,
                    separator = "",
                ))
            }
        }
        fun actorTitle(description: String, anonymous: Boolean = false, name: String? = actorName): List<ChatPiece> =
            buildList {
                val actor = actorPieces(name, anonymous)
                if (actor.isNotEmpty()) {
                    addAll(actor)
                    add(ChatPiece.Text(" "))
                }
                add(ChatPiece.Text(description, color = mutedColor, bold = eventKind == ChatEventKind.HIGHLIGHT))
            }
        fun accessibilityActor(anonymous: Boolean = false): String =
            if (anonymous) labels.anonymous else actorName ?: labels.viewer
        fun messageAccessibility(prefix: String): String = buildString {
            append(prefix).append('.')
            actorName?.let { append(' ').append(it).append(':') }
            if (messageText.isNotBlank()) append(' ').append(messageText).append('.')
        }

        if (message.autoModStatus != null || message.isAutoModHoldNotice) {
            val status = message.autoModStatus ?: ChatAutoModStatus.HELD
            val (icon, label) = when (status) {
                ChatAutoModStatus.HELD -> R.drawable.ic_chat_held to labels.autoModHeld
                ChatAutoModStatus.APPROVED -> R.drawable.ic_chat_approved to labels.autoModApproved
                ChatAutoModStatus.DENIED -> R.drawable.ic_chat_denied to labels.autoModDenied
                ChatAutoModStatus.INVALID -> R.drawable.ic_chat_unknown to labels.autoModInvalid
            }
            val accent = colors.autoModAccent(status, baseBackground)
            return ChatEventPresentation(
                kind = ChatEventKind.MODERATION,
                visualStyle = ChatEventVisualStyle.NOTICE,
                icon = ChatPiece.Icon(icon, tint = accent, sizeDp = 17),
                titlePieces = listOf(
                    ChatPiece.Text("AutoMod", color = accent, bold = true),
                    ChatPiece.Text(" · $label", color = headingColor),
                ),
                metadataPieces = withSource(emptyList()),
                bodyPieces = bodyPieces,
                accessibilityText = listOfNotNull("AutoMod", label, actorName, messageText.takeIf { it.isNotBlank() })
                    .joinToString(" "),
                leadingEdgeColor = accent,
            )
        }

        return when (eventKind) {
            ChatEventKind.WATCH_STREAK -> {
                val statusMarker = "\uE000"
                val status = message.watchStreakCount?.let { labels.watchStreakStatus(statusMarker, it) }
                val statusPieces = status?.let {
                    localizedStatusPieces(it, statusMarker, actorPieces().ifEmpty { listOf(ChatPiece.Text(labels.viewer)) }, mutedColor)
                }.orEmpty()
                val title = buildList {
                    if (statusPieces.isEmpty()) addAll(actorTitle(labels.watchStreakReached))
                    else addAll(statusPieces)
                    message.watchStreakPoints?.let { points ->
                        add(ChatPiece.Text("  "))
                        add(ChatPiece.Icon(R.drawable.ic_chat_channel_points, tint = accentColor, sizeDp = ChatEventVisualTokens.pointsIconSizeDp))
                        add(ChatPiece.Text("\u00a0+${formatNumber(points)}", color = headingColor, bold = true))
                    }
                }
                val metadata = withSource(emptyList())
                val count = message.watchStreakCount
                val earned = message.watchStreakPoints
                val statusAccessibility = when {
                    count != null -> "${accessibilityActor()} reached a $count-stream streak"
                    else -> null
                }
                val accessibility = buildString {
                    append(labels.watchStreakReached)
                    statusAccessibility?.let { append(". ").append(it) }
                    earned?.let { append(" and earned ").append(formatNumber(it)).append(" channel points") }
                    append('.').append(bodyAccessibility)
                }
                ChatEventPresentation(
                    kind = eventKind,
                    visualStyle = ChatEventVisualStyle.STREAK,
                    icon = ChatPiece.Icon(R.drawable.ic_watch_streak, sizeDp = ChatEventVisualTokens.iconSizeDp),
                    titlePieces = title,
                    metadataPieces = metadata,
                    bodyPieces = bodyPieces,
                    accessibilityText = accessibility,
                )
            }
            ChatEventKind.SUBSCRIPTION -> {
                val details = message.subscription
                val noticeType = message.noticeType?.lowercase().orEmpty()
                val communityGift = details?.isCommunityGift == true || ChatSubscriptionNoticeTypes.isCommunityGift(noticeType)
                val gift = communityGift || details?.recipientName != null || ChatSubscriptionNoticeTypes.isGift(noticeType)
                val upgrade = details?.isUpgrade == true || ChatSubscriptionNoticeTypes.isUpgrade(noticeType)
                val primeVisual = isPrimeSubscription && !upgrade
                val tier = subscriptionTierLabel(details?.tier ?: message.subscriptionTier ?: message.subscriptionPlan)
                val legacyActor = actorName ?: legacySystemActor(message.systemText)
                val anonymous = details?.isAnonymous == true || ChatSubscriptionNoticeTypes.isAnonymous(noticeType)
                val description = when {
                    communityGift && tier != null -> labels.subscriptionCommunityGift(details?.giftCount?.takeIf { it > 0 }, tier)
                    gift && tier != null && details?.recipientName != null -> labels.subscriptionGift(tier, details.recipientName)
                    upgrade && tier != null -> labels.subscriptionUpgrade(tier)
                    primeVisual -> labels.subscriptionPrime
                    tier != null -> labels.subscriptionPaid(tier)
                    else -> null
                }
                val title = if (description != null) {
                    actorTitle(description, anonymous, legacyActor)
                } else {
                    fallbackSystemTitle(message.systemText, legacyActor, anonymous, headingColor, baseBackground, actorPieces(legacyActor, anonymous))
                }
                val metadata = withSource(buildList {
                    details?.months?.let { add(ChatPiece.Text(labels.subscriptionMonths(it), color = mutedColor)) }
                    details?.streakMonths?.let {
                        if (isNotEmpty()) add(ChatPiece.Text(" · ", color = mutedColor))
                        add(ChatPiece.Text(labels.subscriptionStreak(it), color = mutedColor))
                    }
                })
                val actorAccessibility = if (anonymous) labels.anonymous else legacyActor ?: labels.viewer
                val semanticAccessibility = when {
                    communityGift && tier != null -> details?.giftCount?.takeIf { it > 0 }?.let {
                        labels.communityGiftAccessibility(actorAccessibility, it, tier)
                    } ?: "$actorAccessibility ${labels.subscriptionCommunityGift(null, tier)}."
                    gift && tier != null && details?.recipientName != null -> "$actorAccessibility gifted a $tier subscription to ${details.recipientName}."
                    upgrade && tier != null -> "$actorAccessibility upgraded to a paid $tier subscription."
                    primeVisual -> "$actorAccessibility ${labels.subscriptionPrime}."
                    tier != null -> "$actorAccessibility ${labels.subscriptionPaid(tier)}."
                    !message.systemText.isNullOrBlank() -> message.systemText.trim()
                    else -> "$actorAccessibility subscribed."
                }
                val accessibility = buildString {
                    append(semanticAccessibility)
                    details?.months?.let { append(" ").append(labels.subscriptionAccessibilityMonths(it)).append('.') }
                    append(bodyAccessibility)
                }
                ChatEventPresentation(
                    kind = eventKind,
                    visualStyle = ChatEventVisualStyle.SUPPORT,
                    icon = ChatPiece.Icon(
                        if (primeVisual) R.drawable.ic_chat_subscription else R.drawable.ic_chat_subscription_gift,
                        tint = accentColor,
                        sizeDp = ChatEventVisualTokens.iconSizeDp,
                    ),
                    titlePieces = title,
                    metadataPieces = metadata,
                    bodyPieces = bodyPieces,
                    accessibilityText = accessibility,
                )
            }
            ChatEventKind.CHANNEL_POINTS,
            ChatEventKind.HIGHLIGHT,
            -> {
                val isHighlight = eventKind == ChatEventKind.HIGHLIGHT
                val rewardTitle = if (isHighlight) labels.highlightTitle else reward?.title ?: message.rewardTitle ?: labels.reward
                val description = labels.userRedeemed(rewardTitle)
                val title = actorTitle(description, name = actorName)
                val cost = reward?.cost ?: message.rewardCost
                val metadata = withSource(buildList {
                    cost?.let {
                        add(ChatPiece.Icon(R.drawable.ic_chat_channel_points, tint = accentColor, sizeDp = ChatEventVisualTokens.pointsIconSizeDp))
                        add(ChatPiece.Text("\u00a0", color = mutedColor))
                        add(ChatPiece.Text(formatNumber(it), color = headingColor, bold = true))
                    }
                })
                val icon = rewardEventIcon(reward, message.rewardImageUrl, accentColor)
                    .takeUnless { cost != null && it is ChatPiece.Icon }
                val actor = accessibilityActor()
                val accessibility = buildString {
                    append(actor).append(' ').append(description)
                    cost?.let { append(" for ").append(formatNumber(it)).append(" channel points") }
                    append('.').append(bodyAccessibility)
                }
                ChatEventPresentation(
                    kind = eventKind,
                    visualStyle = ChatEventVisualStyle.REWARD,
                    icon = icon,
                    titlePieces = title,
                    metadataPieces = metadata,
                    bodyPieces = bodyPieces,
                    accessibilityText = accessibility,
                )
            }
            ChatEventKind.FIRST_CHATTER -> ChatEventPresentation(
                kind = eventKind,
                visualStyle = ChatEventVisualStyle.INTRO,
                icon = ChatPiece.Icon(R.drawable.ic_chat_first_chatter, tint = accentColor, sizeDp = ChatEventVisualTokens.iconSizeDp),
                titlePieces = listOf(ChatPiece.Text(labels.firstChatter, color = mutedColor)),
                metadataPieces = withSource(emptyList()),
                bodyPieces = bodyPieces,
                accessibilityText = messageAccessibility(labels.firstChatter),
            )
            ChatEventKind.ANNOUNCEMENT,
            ChatEventKind.RAID,
            ChatEventKind.MODERATION,
            ChatEventKind.NOTICE,
            -> {
                val title = when (eventKind) {
                    ChatEventKind.ANNOUNCEMENT -> labels.announcement
                    ChatEventKind.RAID -> labels.raid
                    else -> message.systemText?.trim()?.takeIf { it.isNotBlank() } ?: labels.notice
                }
                val systemDetail = if (
                    eventKind == ChatEventKind.NOTICE || eventKind == ChatEventKind.MODERATION
                ) emptyList() else {
                    message.systemText?.trim()?.takeIf { it.isNotBlank() }?.let {
                        listOf<ChatPiece>(ChatPiece.Text(it, color = mutedColor))
                    }.orEmpty()
                }
                val accessibility = buildString {
                    append(title).append('.')
                    if (systemDetail.isNotEmpty()) append(' ').append(message.systemText?.trim())
                    append(bodyAccessibility)
                }
                ChatEventPresentation(
                    kind = eventKind,
                    visualStyle = ChatEventVisualStyle.NOTICE,
                    icon = if (eventKind == ChatEventKind.MODERATION) {
                        ChatPiece.Icon(
                            drawableRes = R.drawable.ic_chat_moderation,
                            tint = accentColor,
                            sizeDp = ChatEventVisualTokens.iconSizeDp,
                        )
                    } else {
                        null
                    },
                    titlePieces = listOf(ChatPiece.Text(title, color = headingColor)),
                    metadataPieces = withSource(systemDetail),
                    bodyPieces = bodyPieces,
                    accessibilityText = accessibility,
                )
            }
        }
    }

    private fun MutableList<ChatPiece>.addUserBadges(message: ChatMessage, catalog: ChatCatalogSnapshot) {
        if (showBadges) for (badge in message.badges) {
            if (badge.setId.isNotBlank() && badge.versionId.isNotBlank()) badgePiece(badge, catalog)?.let(::add)
        }
        if (showThirdPartyBadges) {
            message.user?.id?.let(catalog.userDecorations::get)?.badgeId?.let { badgeId ->
                catalog.sevenTvBadges[badgeId]?.let { badge ->
                    add(
                        ChatPiece.Badge(
                            badge.asset.scaledTo(badgeHeightPx),
                            ChatEmoteInteraction(
                                id = badgeId,
                                name = badge.info ?: badge.name,
                                url = badge.asset.key.value,
                                animated = true,
                                provider = com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider.SEVEN_TV,
                                scope = null,
                            ),
                        )
                    )
                }
            }
        }
    }

    private fun messageBodyPieces(
        message: ChatMessage,
        segments: List<ChatSegment>,
        catalog: ChatCatalogSnapshot,
        targetHeight: Int,
        rowBackground: Int,
    ): List<ChatPiece> = buildList {
        addUserBadges(message, catalog)
        message.user?.let { user ->
            user.displayName(nameDisplay)?.let { name ->
                add(
                    ChatPiece.Username(
                        value = name,
                        color = colors.resolve(user.color?.let(::colorToHex), user.id ?: user.login ?: name, rowBackground),
                        bold = true,
                        paint = if (showNamePaints) {
                            user.id?.let(catalog.userDecorations::get)?.paintId?.let(catalog.namePaints::get)
                        } else null,
                    ),
                )
            }
        }
        addAll(renderSegments(segments, catalog, targetHeight, twitchSmilieTargetHeight(message)))
    }

    private fun renderSegments(
        segments: List<ChatSegment>,
        catalog: ChatCatalogSnapshot,
        targetHeight: Int,
        twitchSmilieTargetHeight: Int,
    ): List<ChatPiece> = buildList {
        segments.forEach { segment ->
            when (segment) {
                is ChatSegment.Text -> add(ChatPiece.Text(segment.text))
                is ChatSegment.Mention -> add(ChatPiece.Mention(segment.text, segment.userId, segment.login))
                is ChatSegment.Emote -> {
                    val height = if (segment.isTwitchSmilie()) twitchSmilieTargetHeight else targetHeight
                    add(ChatPiece.Emote(segment.asset.scaledTo(height), segment.fallbackText, segment.animated, segment.interaction))
                }
                is ChatSegment.Gif -> when (gifDisplayMode) {
                    ChatGifDisplayMode.LINK -> add(ChatPiece.Text(segment.url))
                    ChatGifDisplayMode.EMOTE -> add(
                        ChatPiece.Gif(
                            ChatAssetSpec(ChatAssetKey(segment.url), 16, 9, emoteHeightPx),
                            segment.url,
                            segment.fallbackText,
                            segment.interaction,
                        ),
                    )
                    ChatGifDisplayMode.LARGE -> {
                        if (lastOrNull() !is ChatPiece.Text || !(last() as ChatPiece.Text).value.endsWith("\n")) {
                            add(ChatPiece.Text("\n"))
                        }
                        add(
                            ChatPiece.Gif(
                                ChatAssetSpec(ChatAssetKey(segment.url), 16, 9, 180),
                                segment.url,
                                segment.fallbackText,
                                segment.interaction,
                            ),
                        )
                        add(ChatPiece.Text("\n"))
                    }
                }
                is ChatSegment.Cheermote -> {
                    val catalogCheermote = resolveCheermote(segment, catalog)
                    if (catalogCheermote == null && segment.prefix != null) {
                        add(ChatPiece.Text(segment.text))
                    } else {
                        val asset = catalogCheermote?.asset ?: segment.asset
                        add(
                            ChatPiece.Cheermote(
                                asset = asset.scaledTo(targetHeight),
                                value = segment.text,
                                bits = segment.bits,
                                color = segment.color ?: catalogCheermote?.color,
                                interaction = ChatEmoteInteraction(
                                    id = segment.asset.key.value,
                                    name = segment.text,
                                    url = catalogCheermote?.asset?.key?.value ?: segment.asset.key.value,
                                    animated = catalogCheermote?.animated == true,
                                    provider = com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider.TWITCH,
                                    scope = null,
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun resolveCheermote(
        segment: ChatSegment.Cheermote,
        catalog: ChatCatalogSnapshot,
    ): ChatCatalogCheermote? {
        catalog.cheermotes[segment.asset.key.value]?.let { return it }
        val prefix = segment.prefix ?: return null
        return catalog.cheermotes.values.asSequence()
            .filter { it.prefix.equals(prefix, ignoreCase = true) && (it.minBits ?: Int.MAX_VALUE) <= segment.bits }
            .maxByOrNull { it.minBits ?: Int.MIN_VALUE }
    }

    private fun localizedStatusPieces(
        status: String,
        marker: String,
        actor: List<ChatPiece>,
        mutedColor: Int,
    ): List<ChatPiece> {
        val markerStart = status.indexOf(marker)
        if (markerStart < 0 || actor.isEmpty()) return listOf(ChatPiece.Text(status, color = mutedColor))
        return buildList {
            status.substring(0, markerStart).takeIf { it.isNotEmpty() }?.let {
                add(ChatPiece.Text(it, color = mutedColor))
            }
            addAll(actor)
            add(ChatPiece.Text(status.substring(markerStart + marker.length), color = mutedColor))
        }
    }

    private fun fallbackSystemTitle(
        systemText: String?,
        actorName: String?,
        anonymous: Boolean,
        headingColor: Int,
        rowBackground: Int,
        actorPieces: List<ChatPiece>,
    ): List<ChatPiece> {
        val text = systemText?.trim()?.takeIf { it.isNotBlank() } ?: labels.subscriptionPaid("subscription")
        if (anonymous) return listOf(ChatPiece.Text(text, color = headingColor, bold = true))
        val actor = actorName?.takeIf { text.startsWith(it, ignoreCase = true) }
        if (actor == null) return listOf(ChatPiece.Text(text, color = headingColor, bold = true))
        val titleActor = actorPieces.takeIf { pieces -> pieces.any { it is ChatPiece.Username } }
            ?: listOf(ChatPiece.Text(actor, color = colors.resolve(null, actor, rowBackground), bold = true))
        return titleActor + ChatPiece.Text(text.substring(actor.length), color = headingColor, bold = true)
    }

    private fun legacySystemActor(systemText: String?): String? = systemText
        ?.trim()
        ?.substringBefore(' ')
        ?.takeIf { it.isNotBlank() && it.lowercase() !in LEGACY_SYSTEM_ACTOR_EXCLUSIONS }

    private fun rewardEventIcon(
        reward: com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward?,
        fallbackImageUrl: String?,
        tint: Int,
    ): ChatPiece = reward?.imageUrl?.takeIf { it.isNotBlank() }?.let { imageUrl ->
        ChatPiece.RewardIcon(
            asset = ChatAssetSpec(
                key = ChatAssetKey(imageUrl),
                sourceWidth = 1,
                sourceHeight = 1,
                targetHeight = badgeHeightPx,
            ),
            fallback = reward.title,
        )
    } ?: fallbackImageUrl?.takeIf { it.isNotBlank() }?.let { imageUrl ->
        ChatPiece.RewardIcon(
            asset = ChatAssetSpec(
                key = ChatAssetKey(imageUrl),
                sourceWidth = 1,
                sourceHeight = 1,
                targetHeight = badgeHeightPx,
            ),
            fallback = reward?.title ?: "reward",
        )
    } ?: ChatPiece.Icon(R.drawable.ic_chat_channel_points, tint = tint, sizeDp = ChatEventVisualTokens.iconSizeDp)

    private fun subscriptionTierLabel(value: String?): String? = value?.trim()?.takeIf { it.isNotBlank() }?.let { tier ->
        when (tier.lowercase()) {
            "1000", "tier 1", "tier1" -> "Tier 1"
            "2000", "tier 2", "tier2" -> "Tier 2"
            "3000", "tier 3", "tier3" -> "Tier 3"
            "prime" -> null
            else -> tier
        }
    }

    private fun formatNumber(value: Int): String = NumberFormat.getInstance().format(value)

    private fun segmentsAccessibilityText(segments: List<ChatSegment>): String = buildString {
        segments.forEach { segment ->
            when (segment) {
                is ChatSegment.Text -> append(segment.text)
                is ChatSegment.Mention -> append(segment.text)
                is ChatSegment.Emote -> append(segment.fallbackText)
                is ChatSegment.Gif -> append(segment.fallbackText)
                is ChatSegment.Cheermote -> append(segment.bits).append(" Bits")
            }
        }
    }.trim()

    private fun badgePiece(badge: ChatBadgeRef, catalog: ChatCatalogSnapshot): ChatPiece.Badge? {
        val definition = catalog.badges[badge.catalogKey] ?: return null
        val assetKey = definition.asset.key.value
        if (!assetKey.startsWith("http://", ignoreCase = true) &&
            !assetKey.startsWith("https://", ignoreCase = true)
        ) return null

        return ChatPiece.Badge(
            asset = definition.asset.scaledTo(badgeHeightPx),
            interaction = ChatEmoteInteraction(
                id = badge.versionId,
                name = definition.info ?: badge.info ?: badge.setId,
                url = definition.asset.key.value,
                animated = false,
                provider = com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider.TWITCH,
                scope = null,
            ),
        )
    }

    private fun resolveSegments(
        segments: List<ChatSegment>,
        catalog: ChatCatalogSnapshot,
        senderLogin: String?,
        resolveThirdParty: Boolean = true,
        personalEmoteSetId: String? = null,
    ): List<ChatSegment> {
        if (!resolveThirdParty || (catalog.sevenTv.isEmpty() && catalog.bttv.isEmpty() && catalog.ffz.isEmpty())) {
            return segments
        }
        val resolved = ArrayList<ChatSegment>(segments.size)
        segments.forEach { segment ->
            if (segment is ChatSegment.Text) {
                tokenizeThirdPartyText(segment.text, catalog, resolved, personalEmoteSetId, senderLogin)
            } else {
                resolved += segment
            }
        }
        return resolved
    }

    private fun tokenizeThirdPartyText(
        text: String,
        catalog: ChatCatalogSnapshot,
        output: MutableList<ChatSegment>,
        personalEmoteSetId: String?,
        senderLogin: String?,
    ) {
        // Keep plain runs intact. Only emotes need their own segment and styled piece.
        val words = TEXT_TOKENS.matcher(text)
        var plainStart = 0
        var previousWordEnd = 0
        while (words.find()) {
            val token = words.group()
            val definition = if (token.first().isWhitespace()) null
                else catalog.lookupThirdParty(token, showPersonalEmotes, personalEmoteSetId)
            val overlay = definition != null && enableOverlayEmotes && definition.zeroWidth
            val plainEnd = if (overlay) previousWordEnd else words.start()
            previousWordEnd = words.end()
            if (definition == null) continue
            val users = definition.ffzUsers
            if (users != null && senderLogin?.lowercase()?.let(users::contains) != true) continue
            val effects = if (enableOverlayEmotes && definition.provider == ChatAssetProvider.FFZ &&
                definition.ffzModifierFlags and FfzEffects.HIDDEN != 0
            ) definition.ffzModifierFlags and FfzEffects.SUPPORTED else 0
            if (effects != 0 && text.regionMatchesSpaces(plainStart, words.start()) &&
                applyEffects(output, effects)
            ) {
                plainStart = words.end()
                continue
            }
            if (plainEnd > plainStart) output += ChatSegment.Text(text.substring(plainStart, plainEnd))
            plainStart = words.end()
            if (overlay && composeOverlay(output, definition)) continue
            output += ChatSegment.Emote(
                asset = definition.asset,
                fallbackText = token,
                animated = definition.animated,
                interaction = ChatEmoteInteraction(
                    id = definition.id,
                    name = definition.name,
                    url = definition.asset.key.value,
                    animated = definition.animated,
                    provider = definition.provider,
                    scope = definition.scope,
                ),
            )
        }
        if (plainStart < text.length) output += ChatSegment.Text(text.substring(plainStart))
    }

    private fun String.regionMatchesSpaces(start: Int, end: Int): Boolean =
        (start until end).all { this[it] == ' ' }

    private fun applyEffects(output: MutableList<ChatSegment>, effects: Int): Boolean {
        var index = output.lastIndex
        while (index >= 0) {
            val text = (output[index] as? ChatSegment.Text)?.text ?: break
            if (!text.regionMatchesSpaces(0, text.length)) return false
            index--
        }
        val base = output.getOrNull(index) as? ChatSegment.Emote ?: return false
        while (output.lastIndex > index) output.removeAt(output.lastIndex)
        output[index] = base.copy(asset = base.asset.copy(effects = base.asset.effects or effects))
        return true
    }

    private fun composeOverlay(output: MutableList<ChatSegment>, modifier: ChatCatalogEmote): Boolean {
        while ((output.lastOrNull() as? ChatSegment.Text)?.text?.isBlank() == true) {
            output.removeAt(output.lastIndex)
        }
        val previous = output.lastOrNull() as? ChatSegment.Emote ?: return false
        output[output.lastIndex] = previous.copy(
            asset = previous.asset.copy(overlays = previous.asset.overlays + modifier.asset),
            animated = previous.animated || modifier.animated,
        )
        return true
    }

    private fun colorToHex(color: Int): String = "#" + Integer.toHexString(color or 0xFF000000.toInt()).substring(2)

    private fun ChatSegment.Emote.isTwitchSmilie(): Boolean {
        val provider = interaction?.provider
        val isTwitchAsset = if (provider == null) {
            asset.key.value.startsWith(TWITCH_EMOTE_CDN_PREFIX)
        } else {
            provider == ChatAssetProvider.TWITCH
        }
        return isTwitchAsset && TWITCH_SMILIE_TOKEN.matches(fallbackText.trim())
    }

    private fun extractClipPreviews(message: ChatMessage): List<ChatClipPreviewLink> {
        val body = message.rawText ?: message.segments.joinToString("") { segment ->
            when (segment) {
                is ChatSegment.Text -> segment.text
                is ChatSegment.Mention -> segment.text
                is ChatSegment.Emote -> segment.fallbackText
                is ChatSegment.Gif -> segment.fallbackText
                is ChatSegment.Cheermote -> segment.text
            }
        }
        return if (body.contains("twitch.tv/", ignoreCase = true)) ChatClipPreviewLink.parse(body) else emptyList()
    }

    private companion object {
        val TEXT_TOKENS = java.util.regex.Pattern.compile("\\S+")
        val TWITCH_SMILIE_TOKEN = Regex("""(?i)(?:[:;=8b][\-^']?[)(/\\|DPoO3SZ>]|>[=:;]?[)(/\\|DPoO3SZ>]|D:|<3|T_T|O_o|o_O|O_O|o_o)""")
        const val TWITCH_EMOTE_CDN_PREFIX = "https://static-cdn.jtvnw.net/emoticons/"
        val LEGACY_SYSTEM_ACTOR_EXCLUSIONS = setOf("an", "a", "the", "someone")
    }

    private fun compositeColors(foreground: Int, background: Int): Int {
        val foregroundAlpha = foreground ushr 24 and 0xff
        val backgroundAlpha = background ushr 24 and 0xff
        val outputAlpha = 255 - ((255 - foregroundAlpha) * (255 - backgroundAlpha) / 255)
        if (outputAlpha == 0) return 0

        fun compositeComponent(foregroundComponent: Int, backgroundComponent: Int): Int =
            (foregroundComponent * foregroundAlpha * 255 +
                backgroundComponent * backgroundAlpha * (255 - foregroundAlpha)) /
                (outputAlpha * 255)

        return (outputAlpha shl 24) or
            (compositeComponent(foreground ushr 16 and 0xff, background ushr 16 and 0xff) shl 16) or
            (compositeComponent(foreground ushr 8 and 0xff, background ushr 8 and 0xff) shl 8) or
            compositeComponent(foreground and 0xff, background and 0xff)
    }
}

private fun ChatCatalogSnapshot.lookupThirdParty(
    token: String,
    includePersonal: Boolean,
    personalEmoteSetId: String?,
): ChatCatalogEmote? {
    fun ScopedEmoteCatalog.lookup(): ChatCatalogEmote? =
        lookup(token, personalEmoteSetId.takeIf { includePersonal })
    return sevenTv.lookup() ?: bttv.lookup() ?: ffz.lookup()
}

private fun messagePersonalEmoteSetId(
    message: ChatMessage,
    catalog: ChatCatalogSnapshot,
): String? = message.user?.id?.let(catalog.userDecorations::get)?.personalEmoteSetId

private fun com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser.displayName(mode: String): String? {
    val display = displayName?.takeIf { it.isNotBlank() }
    val loginName = login?.takeIf { it.isNotBlank() }
    return when {
        display == null -> loginName
        loginName == null || display.equals(loginName, ignoreCase = true) -> display
        mode == "0" -> "$display($loginName)"
        mode == "1" -> display
        else -> loginName
    }
}
