package com.github.andreyasadchy.xtra.ui.chat.v2.domain

import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class ChatUser(
    val id: String?,
    val login: String?,
    val displayName: String?,
    val color: Int?,
)

/** Structured subscription notice metadata shared by IRC and EventSub transports. */
@Serializable
data class ChatSubscription(
    val tier: String? = null,
    val months: Int? = null,
    val streakMonths: Int? = null,
    val recipientName: String? = null,
    val giftCount: Int? = null,
    val isCommunityGift: Boolean = false,
    /** Community gift identity attached to individual gifted-sub notices by EventSub. */
    val communityGiftId: String? = null,
    val isAnonymous: Boolean = false,
    val isUpgrade: Boolean = false,
)

/**
 * Twitch has several transport-specific names for the same subscription event family.
 * Keep that normalization in the domain boundary so presentation code does not duplicate
 * protocol strings or infer semantics from localized system text.
 */
object ChatSubscriptionNoticeTypes {
    private val names = setOf(
        "sub", "resub", "subgift", "submysterygift", "giftpaidupgrade", "anongiftpaidupgrade",
        "prime_paid_upgrade", "gift_paid_upgrade", "sub_gift", "community_sub_gift",
        "shared_chat_sub", "shared_chat_resub", "shared_chat_sub_gift",
        "shared_chat_community_sub_gift", "pay_it_forward", "shared_chat_gift_paid_upgrade",
        "shared_chat_prime_paid_upgrade", "shared_chat_pay_it_forward",
    )
    private val giftNames = setOf(
        "subgift", "submysterygift", "giftpaidupgrade", "anongiftpaidupgrade",
        "gift_paid_upgrade", "sub_gift", "community_sub_gift", "shared_chat_sub_gift",
        "shared_chat_community_sub_gift", "pay_it_forward", "shared_chat_gift_paid_upgrade",
        "shared_chat_prime_paid_upgrade", "shared_chat_pay_it_forward",
    )

    fun isSubscription(type: String?): Boolean = type?.lowercase() in names

    fun isGift(type: String?): Boolean = type?.lowercase() in giftNames

    fun isCommunityGift(type: String?): Boolean = type?.lowercase()?.let {
        it == "submysterygift" || it.endsWith("community_sub_gift")
    } == true

    fun isUpgrade(type: String?): Boolean = type?.lowercase()?.let {
        it.contains("paid_upgrade") || it.contains("pay_it_forward")
    } == true

    fun isAnonymous(type: String?): Boolean = type?.lowercase()?.startsWith("anon") == true
}

@Serializable
data class ChatBadgeRef(
    val setId: String,
    val versionId: String,
    val info: String? = null,
    val asset: ChatAssetSpec = ChatAssetSpec(
        key = ChatAssetKey("twitch-badge:$setId:$versionId"),
        sourceWidth = 18,
        sourceHeight = 18,
        targetHeight = 18,
    ),
) {
    val id: String get() = setId
    val version: String get() = versionId
    val catalogKey: String get() = "$setId:$versionId"
}

@Serializable
data class ChatAssetSpec(
    val key: ChatAssetKey,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val targetHeight: Int,
    val overlays: List<ChatAssetSpec> = emptyList(),
    /** False when these dimensions are only a fallback awaiting the decoded asset. */
    val dimensionsAreAuthoritative: Boolean = true,
    val compactUrl: String? = null,
    val previewKey: ChatAssetKey? = null,
    val effects: Int = 0,
) {
    val computedWidth: Int
        get() {
            val height = targetHeight.coerceAtLeast(1)
            val proportionalWidth = sourceWidth.toLong().coerceAtLeast(1) * height / sourceHeight.coerceAtLeast(1)
            // Provider metadata is untrusted. Keep an extreme aspect ratio from reserving a
            // span wider than the chat viewport and destabilizing TextView line layout.
            return proportionalWidth.coerceIn(
                ((height.toLong() + 1) / 2).coerceAtLeast(1),
                height.toLong() * 4,
            ).toInt()
        }
    val compositionKey: String
        get() = buildString {
            append(key.value).append(':').append(sourceWidth).append('x').append(sourceHeight).append('@').append(targetHeight)
            if (effects != 0) append("~").append(effects)
            overlays.forEach { append('+').append(it.compositionKey) }
        }
    val compositionWidth: Int
        get() = maxOf(displayWidth, overlays.maxOfOrNull(ChatAssetSpec::compositionWidth) ?: 0)
    val displayWidth: Int
        get() = when {
            effects and FfzEffects.SPIN != 0 && effects and FfzEffects.SLIDE == 0 -> minOf(computedWidth, targetHeight)
            effects and FfzEffects.WIDE != 0 -> minOf(computedWidth * 2, targetHeight * 4)
            else -> computedWidth
        }
    val compositionHeight: Int
        get() = maxOf(targetHeight, overlays.maxOfOrNull(ChatAssetSpec::compositionHeight) ?: 0)
    fun scaledTo(height: Int): ChatAssetSpec = copy(
        // Keep the original URL on the catalog/interaction for large views.
        // 29.5dp at up to 3x density. Limit enlargement of the 64px image to 1.5x.
        key = if (height <= 96 && compactUrl != null) ChatAssetKey(compactUrl) else key,
        targetHeight = height,
        overlays = overlays.map { it.scaledTo(height) },
    )
}

@Serializable
data class ChatEmoteInteraction(
    val id: String?,
    val name: String,
    val url: String?,
    val animated: Boolean,
    val provider: ChatAssetProvider,
    val scope: ChatEmoteScope?,
)

@Serializable
data class ChatGifInteraction(
    val id: String,
    val description: String,
    val url: String,
)

@Serializable
data class ChatReply(
    val parentMessageId: ChatMessageId,
    val parentMessageBody: String?,
    val parentUserId: String?,
    val parentUserName: String?,
    val parentUserLogin: String?,
    val threadMessageId: ChatMessageId?,
    val threadUserId: String?,
    val threadUserName: String?,
    val threadUserLogin: String?,
) {
    val parentId: ChatMessageId get() = parentMessageId
    val parentText: String? get() = parentMessageBody
}

@Serializable
data class SharedChatSource(
    val broadcasterId: String,
    val broadcasterLogin: String?,
    val broadcasterName: String?,
    val messageId: ChatMessageId?,
    val badges: List<ChatBadgeRef>,
    val sourceOnly: Boolean,
)

@Serializable
sealed interface ChatSegment {
    @Serializable
    data class Text(val text: String) : ChatSegment
    @Serializable
    data class Mention(val text: String, val userId: String?, val login: String?) : ChatSegment
    @Serializable
    data class Emote(
        val asset: ChatAssetSpec,
        val fallbackText: String,
        val animated: Boolean,
        val interaction: ChatEmoteInteraction? = null,
    ) : ChatSegment
    @Serializable
    data class Gif(
        val gifId: String,
        val url: String,
        val fallbackText: String,
        val interaction: ChatGifInteraction = ChatGifInteraction(gifId, fallbackText, url),
    ) : ChatSegment
    @Serializable
    data class Cheermote(
        val asset: ChatAssetSpec,
        val text: String,
        val bits: Int,
        val color: Int?,
        val prefix: String? = null,
    ) : ChatSegment
}

@Serializable
sealed interface TwitchChatMessageType {
    @Serializable
    data object Text : TwitchChatMessageType
    @Serializable
    data object Highlighted : TwitchChatMessageType
    @Serializable
    data object SubscriberOnly : TwitchChatMessageType
    @Serializable
    data object UserIntro : TwitchChatMessageType
    @Serializable
    data object MessageEffect : TwitchChatMessageType
    @Serializable
    data object GigantifiedEmote : TwitchChatMessageType
    @Serializable
    data class Unknown(val raw: String) : TwitchChatMessageType
}

enum class ChatMessageKind { CHAT, ACTION, NOTICE, REWARD, SYSTEM, RAID, ANNOUNCEMENT }

/** Sender-only status for a message held by Twitch AutoMod. */
enum class ChatAutoModStatus { HELD, APPROVED, DENIED, INVALID }

@Serializable
data class ChatMessage(
    val id: ChatMessageId,
    val channelId: String,
    val timestampMs: Long,
    val user: ChatUser?,
    val badges: List<ChatBadgeRef>,
    val segments: List<ChatSegment>,
    /** The exact plain-text body supplied by Twitch, including GIF message text. */
    val rawText: String? = null,
    val kind: ChatMessageKind,
    /** Present only on the sender's local AutoMod EventSub message. */
    val autoModStatus: ChatAutoModStatus? = null,
    val reply: ChatReply? = null,
    val source: SharedChatSource? = null,
    val rewardId: String? = null,
    val rewardTitle: String? = null,
    val rewardCost: Int? = null,
    val rewardImageUrl: String? = null,
    /** Redemption identity from PubSub/EventSub when the message is synthetic. */
    val rewardRedemptionId: String? = null,
    /** Both the input chat row and its supplemental redemption notice have been paired. */
    val rewardSourcesMerged: Boolean = false,
    val isFirst: Boolean = false,
    val bits: Int? = null,
    val watchStreakCount: Int? = null,
    val watchStreakPoints: Int? = null,
    val twitchType: TwitchChatMessageType = TwitchChatMessageType.Text,
    val systemText: String? = null,
    val moderation: ChatModeration? = null,
    val noticeType: String? = null,
    /** Twitch reports Prime and paid subscription notices differently. */
    val subscriptionPlan: String? = null,
    val subscriptionTier: String? = null,
    val isPrimeSubscription: Boolean? = null,
    val subscription: ChatSubscription? = null,
    /** Match a local send response to EventSub without exposing the draft as a public chat body. */
    @Transient val autoModSubmission: String? = null,
) {
    // Twitch distinguishes the IRC hold (msg_rejected) from a final rejection (msg_rejected_mandatory).
    val isAutoModHoldNotice: Boolean
        get() = kind == ChatMessageKind.NOTICE &&
            (noticeType.equals("automod_held", ignoreCase = true) || noticeType.equals("msg_rejected", ignoreCase = true))
}
