package com.github.andreyasadchy.xtra.ui.chat.v2.catalog

import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward

enum class ChatAssetProvider { TWITCH, SEVEN_TV, BTTV, FFZ, UNICODE_EMOJI }

enum class ChatEmoteScope { GLOBAL, CHANNEL, PERSONAL, LEGACY_COMBINED }

/**
 * Keeps provider scopes independent. The effective map is only a lookup projection;
 * it must never be used as the provider's persisted state because aliases can collide.
 */
data class ScopedEmoteCatalog(
    val global: Map<String, ChatCatalogEmote> = emptyMap(),
    val channel: Map<String, ChatCatalogEmote> = emptyMap(),
    /** Personal emotes keyed by the 7TV set owned by the message sender. */
    val personal: Map<String, Map<String, ChatCatalogEmote>> = emptyMap(),
    /** Live 7TV set updates whose ownership is not known yet. Never used for chat lookup. */
    val pending: Map<String, Map<String, ChatCatalogEmote>> = emptyMap(),
    /** Entries from the pre-v2 combined cache, whose original scope is unknown. */
    val legacyCombined: Map<String, ChatCatalogEmote> = emptyMap(),
    /** 7TV personal sets actually entitled to the logged-in viewer. */
    val viewerPersonalSetIds: Set<String> = emptySet(),
) {
    private val personalProjection: Map<String, ChatCatalogEmote> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildMap {
            personal.values.forEach { putAll(it) }
        }
    }
    private val effectiveProjection: Map<String, ChatCatalogEmote> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        legacyCombined + global + personalProjection + channel
    }

    /** Channel wins over personal, which wins over global, matching legacy precedence. */
    val effective: Map<String, ChatCatalogEmote>
        get() = effectiveProjection

    operator fun get(name: String): ChatCatalogEmote? = channel[name] ?: global[name] ?: legacyCombined[name]

    fun lookup(name: String, personalSetId: String? = null): ChatCatalogEmote? =
        channel[name] ?: personalSetId?.takeIf { it.isNotBlank() }?.let { personal[it]?.get(name) }
            ?: global[name] ?: legacyCombined[name]

    operator fun contains(name: String): Boolean = get(name) != null

    val values: Collection<ChatCatalogEmote>
        get() = effectiveValues()

    /** Builds the merged projection once for consumers such as the picker. */
    fun effectiveValues(): Collection<ChatCatalogEmote> =
        effectiveProjection.values

    fun viewerPersonalValues(): Collection<ChatCatalogEmote> =
        viewerPersonalSetIds.asSequence().flatMap { personal[it].orEmpty().values.asSequence() }.toList()

    /** Other senders' personal sets and unresolved sets never change the viewer's picker. */
    fun hasSameSendableValuesAs(other: ScopedEmoteCatalog): Boolean =
        global === other.global && channel === other.channel && legacyCombined === other.legacyCombined &&
            viewerPersonalSetIds == other.viewerPersonalSetIds &&
            viewerPersonalSetIds.all { personal[it] === other.personal[it] }

    /**
     * The viewer-sendable name projection. The first entry wins because chat sends a textual
     * token, so exposing more than one entry for a name would not preserve the selected ID.
     */
    fun sendableValues(): Collection<ChatCatalogEmote> = buildList {
        addAll(channel.values)
        addAll(viewerPersonalSetIds.asSequence().sorted().flatMap { personal[it].orEmpty().values.asSequence() })
        global.values.filterTo(this) { it.viewerCanUse }
        addAll(legacyCombined.values)
    }.distinctBy(ChatCatalogEmote::name)

    fun isEmpty(): Boolean =
        global.isEmpty() && channel.isEmpty() && personal.isEmpty() && pending.isEmpty() && legacyCombined.isEmpty()

    companion object {
        fun fromEffective(emotes: Map<String, ChatCatalogEmote>): ScopedEmoteCatalog {
            val scopes = emotes.entries.groupBy { it.value.scope }
            return ScopedEmoteCatalog(
                global = scopes[ChatEmoteScope.GLOBAL].orEmpty().associate { it.toPair() },
                channel = scopes[ChatEmoteScope.CHANNEL].orEmpty().associate { it.toPair() },
                // The old value-only form has no sender/set association. Keep it available to
                // pickers under an empty synthetic set, but never resolve it for chat messages.
                personal = scopes[ChatEmoteScope.PERSONAL].orEmpty().associate { it.toPair() }
                    .takeIf { it.isNotEmpty() }?.let { mapOf("" to it) }.orEmpty(),
                legacyCombined = scopes[ChatEmoteScope.LEGACY_COMBINED].orEmpty().associate { it.toPair() },
            )
        }
    }
}

data class ChatCatalogEmote(
    val name: String,
    val asset: ChatAssetSpec,
    val provider: ChatAssetProvider,
    val animated: Boolean,
    val zeroWidth: Boolean = false,
    val id: String = name,
    val scope: ChatEmoteScope = ChatEmoteScope.GLOBAL,
    /** Twitch's availability restriction; null for other providers and older caches. */
    val twitchRestrictionType: String? = null,
    /** Ownership in this channel's catalog, independent of where the emote can be used. */
    val twitchOwnedByChannel: Boolean? = null,
    val ffzModifierFlags: Int = 0,
    val ffzUsers: Set<String>? = null,
    val viewerCanUse: Boolean = true,
)

data class ChatCatalogBadge(
    val name: String,
    val asset: ChatAssetSpec,
    val provider: ChatAssetProvider,
    val setId: String = name,
    val versionId: String = "default",
    val info: String? = null,
)

data class ChatCatalogCheermote(
    val asset: ChatAssetSpec,
    val color: Int?,
    val animated: Boolean = false,
    val prefix: String? = null,
    val minBits: Int? = null,
)

data class ChatNamePaint(
    val colors: List<Int> = emptyList(),
    val imageUrl: String? = null,
    val colorPositions: List<Float> = emptyList(),
    val type: String? = null,
    val angle: Int? = null,
    val repeat: Boolean = false,
    val shadows: List<ChatNamePaintShadow> = emptyList(),
)

data class ChatNamePaintShadow(
    val xOffset: Float,
    val yOffset: Float,
    val radius: Float,
    val color: Int,
)

data class ChatUserDecoration(
    val paintId: String? = null,
    val badgeId: String? = null,
    val personalEmoteSetId: String? = null,
)

data class ChatDecorationSnapshot(
    val users: Map<String, ChatUserDecoration> = emptyMap(),
    val paints: Map<String, ChatNamePaint> = emptyMap(),
    val badges: Map<String, ChatCatalogBadge> = emptyMap(),
)

sealed interface ChatDecorationUpdate {
    data class EmoteSet(
        val setId: String,
        val added: Map<String, ChatCatalogEmote> = emptyMap(),
        val removedNames: Set<String> = emptySet(),
    ) : ChatDecorationUpdate
    data class Paint(val id: String, val paint: ChatNamePaint) : ChatDecorationUpdate
    data class Badge(val id: String, val badge: ChatCatalogBadge) : ChatDecorationUpdate
    data class User(
        val userId: String,
        val paintId: String? = null,
        val badgeId: String? = null,
        val personalEmoteSetId: String? = null,
    ) : ChatDecorationUpdate
}

data class ChatCatalogSnapshot(
    val revision: Long,
    val twitch: Map<String, ChatCatalogEmote> = emptyMap(),
    val sevenTv: ScopedEmoteCatalog = ScopedEmoteCatalog(),
    /** The actual 7TV channel set ID, needed to route live set mutations safely. */
    val sevenTvChannelSetId: String? = null,
    val bttv: ScopedEmoteCatalog = ScopedEmoteCatalog(),
    val ffz: ScopedEmoteCatalog = ScopedEmoteCatalog(),
    val badges: Map<String, ChatCatalogBadge> = emptyMap(),
    val cheermotes: Map<String, ChatCatalogCheermote> = emptyMap(),
    val userDecorations: Map<String, ChatUserDecoration> = emptyMap(),
    val namePaints: Map<String, ChatNamePaint> = emptyMap(),
    val sevenTvBadges: Map<String, ChatCatalogBadge> = emptyMap(),
    /** Runtime channel-point metadata; intentionally not persisted with emote catalogs. */
    val channelPointRewards: Map<String, ChatReward> = emptyMap(),
    /** Built-in rewards keyed by upper-cased GQL type (e.g. SEND_HIGHLIGHTED_MESSAGE). */
    val automaticChannelPointRewards: Map<String, ChatReward> = emptyMap(),
    /** Changes when runtime reward metadata changes without a provider catalog refresh. */
    val channelPointRewardsRevision: Int = 0,
) {
    // Keep the index with this immutable snapshot. A copy with updated scopes
    // or viewer entitlements must resolve names against its own catalog.
    internal val sendableByName by lazy {
        buildMap<String, ChatCatalogEmote> {
            fun include(emotes: Collection<ChatCatalogEmote>) {
                for (emote in emotes) {
                    if (emote.name.isNotBlank() && emote.id.isNotBlank() && emote.name !in this) {
                        put(emote.name, emote)
                    }
                }
            }
            include(twitch.values)
            include(sevenTv.sendableValues())
            include(bttv.sendableValues())
            include(ffz.sendableValues())
        }
    }
}

/**
 * Resolves viewer-sendable textual names in the same order as successful chat sends:
 * Twitch, then 7TV, BTTV, and FFZ. Each provider projection already applies its
 * channel > viewer-personal > global > legacy precedence.
 */
fun ChatCatalogSnapshot.viewerSendableValues(): List<ChatCatalogEmote> = sendableByName.values.toList()

/**
 * The catalog and its local-cache hydration status are one observable state transition.
 * Consumers must not combine independent flows for these values: that could expose a hydrated
 * flag alongside the previous, still-empty catalog for one emission.
 */
data class ChatCatalogState(
    val snapshot: ChatCatalogSnapshot,
    val hydrated: Boolean,
    val badgesSettled: Boolean = false,
    /** True after the first aggregate structural-catalog attempt returns. */
    val structuralCatalogSettled: Boolean = false,
    val refreshFailed: Boolean = false,
    val thirdPartyRefreshFailed: Boolean = false,
    /** Monotonic marker for explicit refresh results published to the renderer. */
    val forceRefreshRevision: Long = 0L,
    val twitchRefreshFailed: Boolean = false,
)

internal fun ChatCatalogState.isReadyForChatPublication(showBadges: Boolean): Boolean =
    hydrated && structuralCatalogSettled && (!showBadges || badgesSettled)
