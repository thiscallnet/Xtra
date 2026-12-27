package com.github.andreyasadchy.xtra.ui.chat.v2.catalog

import android.content.Context
import android.graphics.Color
import android.os.Trace
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchBadge
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensionsResolver
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.FfzEffects
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.LinkedHashMap
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Unknown Twitch restriction metadata is kept global: without a reliable restriction we cannot
 * safely split usage by channel. Helix uses `channelpoints`; GraphQL may expose `CHANNEL_POINTS`.
 */
internal fun twitchEmoteScope(restrictionType: String?): ChatEmoteScope {
    val normalized = restrictionType.orEmpty().replace("_", "").replace("-", "")
    return if (normalized.equals("follower", ignoreCase = true) ||
        normalized.equals("channelpoints", ignoreCase = true)
    ) {
        ChatEmoteScope.CHANNEL
    } else {
        ChatEmoteScope.GLOBAL
    }
}

/**
 * Bridges the already-used catalog endpoints into the immutable v2 catalog.
 * Each provider is independently best-effort: a failed provider is omitted
 * from the result so ChatCatalogRepository keeps its last-good map.
 */
class TwitchChatCatalogSource(
    context: Context,
    private val playerRepository: PlayerRepository,
    private val channelId: String,
    private val channelLogin: String,
) : ChatCatalogSource {
    private val context = context.applicationContext
    private val globalCatalogCache = GlobalCatalogCacheRegistry.get(context)

    override val hasIndependentBadgeProvider: Boolean = true

    override fun isCacheUsable(snapshot: ChatCatalogSnapshot): Boolean =
        context.tokenPrefs().getString(C.USER_ID, null).isNullOrBlank() ||
            (snapshot.twitch.isNotEmpty() && snapshot.twitch.values.all { it.twitchOwnedByChannel != null })

    override val catalogConfigFingerprint: String
        get() = listOf(
            context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
            context.prefs().getBoolean(C.CHAT_ENABLE_STV, true),
            context.prefs().getBoolean(C.CHAT_ENABLE_BTTV, true),
            context.prefs().getBoolean(C.CHAT_ENABLE_FFZ, true),
            context.prefs().getBoolean(C.ANIMATED_EMOTES, true),
            context.tokenPrefs().getString(C.USER_ID, null),
        ).joinToString("|")

    suspend fun loadPersonalEmoteSet(setId: String): Map<String, ChatCatalogEmote> {
        return PersonalEmoteSetCache.get(setId) {
            val network = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
            emoteMap(
                playerRepository.loadSTVPersonalEmotes(
                    playerRepository.loadSTVEmoteSetResponse(network, setId, throwOnHttpError = true),
                    useWebp = true,
                ).second,
                ChatAssetProvider.SEVEN_TV,
                ChatEmoteScope.PERSONAL,
            )
        }
    }

    override suspend fun load(): ChatCatalogLoadResult = load(force = false)

    override suspend fun load(force: Boolean): ChatCatalogLoadResult = load(force, null)

    override suspend fun load(force: Boolean, previousAttempt: ChatCatalogLoadResult?): ChatCatalogLoadResult = withContext(Dispatchers.IO) {
        val previous = previousAttempt.takeUnless { force }
        val network = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val helix = TwitchApiHelper.getHelixHeaders(context)
        val gql = TwitchApiHelper.getGQLHeaders(context, true)
        val useWebp = true
        supervisorScope {
            val sevenTv = async { if (context.prefs().getBoolean(C.CHAT_ENABLE_STV, true)) previous?.sevenTv?.takeUnless { it.hasFailedScope } ?: loadSevenTv(network, useWebp, force, previous?.sevenTv) else emptyProviderUpdate() }
            val bttv = async { if (context.prefs().getBoolean(C.CHAT_ENABLE_BTTV, true)) previous?.bttv?.takeUnless { it.hasFailedScope } ?: loadBttv(network, useWebp, force, previous?.bttv) else emptyProviderUpdate() }
            val ffz = async { if (context.prefs().getBoolean(C.CHAT_ENABLE_FFZ, true)) previous?.ffz?.takeUnless { it.hasFailedScope } ?: loadFfz(network, force, previous?.ffz) else emptyProviderUpdate() }
            val twitch = async<ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>>?> {
                previous?.twitch?.let { return@async it }
                val viewerId = context.tokenPrefs().getString(C.USER_ID, null)
                if (viewerId.isNullOrBlank()) return@async ChatCatalogProviderUpdate(emptyMap())
                try {
                    val emotes = playerRepository.loadUserEmotes(
                        network,
                        helix,
                        gql,
                        channelId,
                        viewerId,
                        animateGifs = context.prefs().getBoolean(C.ANIMATED_EMOTES, true),
                    )
                    val mapped = twitchEmoteMap(emotes)
                    // Signed-in viewers always have global Twitch emotes. An empty
                    // response must stay retryable and must not erase a good catalog.
                    check(mapped.isNotEmpty()) { "Twitch user emotes are unavailable" }
                    ChatCatalogProviderUpdate(mapped)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
            val cheermotes = async { previous?.cheermotes ?: provider {
                playerRepository.loadCheerEmotes(
                    network,
                    helix,
                    gql,
                    channelId,
                    channelLogin,
                    animateGifs = context.prefs().getBoolean(C.ANIMATED_EMOTES, true),
                ).mapNotNull { it.toCatalog() }.toMap()
            } }
            ChatCatalogLoadResult(
                twitch = twitch.await(),
                sevenTv = sevenTv.await(),
                bttv = bttv.await(),
                ffz = ffz.await(),
                cheermotes = cheermotes.await(),
            )
        }
    }

    override suspend fun loadBadges(): ChatCatalogProviderUpdate<Map<String, ChatCatalogBadge>>? = loadBadges(force = false)

    override suspend fun loadBadges(force: Boolean): ChatCatalogProviderUpdate<Map<String, ChatCatalogBadge>>? = withContext(Dispatchers.IO) {
        val network = context.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val helix = TwitchApiHelper.getHelixHeaders(context)
        val gql = TwitchApiHelper.getGQLHeaders(context, true)
        provider {
            val global = GlobalBadgeCache.get(GlobalCatalogKey.TWITCH_BADGES, force = force) {
                playerRepository.loadGlobalBadges(network, helix, gql, "4")
            }
            val channel = playerRepository.loadChannelBadges(network, helix, gql, channelId, channelLogin, "4")
            (global + channel).associateBy { "${it.setId}:${it.version}" }.mapValues { (_, badge) -> badge.toCatalog() }
        }
    }

    private suspend fun loadSevenTv(
        network: String?,
        useWebp: Boolean,
        force: Boolean,
        previous: ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>>? = null,
    ): ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>> {
        var channelSetId: String? = previous?.channelSetId
        val (global, channelResult) = supervisorScope {
            val global = async {
                previous?.global?.takeIf { it is ScopeUpdate.Success } ?: scopeUpdate(channel = false) {
                    val response = globalCatalogCache.get(GlobalCatalogKey.SEVEN_TV, force) {
                        playerRepository.loadGlobalSTVEmoteSetResponse(network).also {
                            playerRepository.loadSTVEmoteSet(it, useWebp, true)
                        }
                    }
                    playerRepository.loadSTVEmoteSet(response, useWebp, true).second
                }.map { emoteMap(it, ChatAssetProvider.SEVEN_TV, ChatEmoteScope.GLOBAL) }
            }
            val channel = async {
                var loadedSetId = previous?.channelSetId
                val result = previous?.channel?.takeIf { it is ScopeUpdate.Success } ?: scopeUpdate(
                    channel = true,
                    emptyValue = emptyList(),
                ) {
                    val user = playerRepository.loadSTVUser(
                        playerRepository.loadSTVUserResponse(network, channelId, throwOnHttpError = true),
                        useWebp,
                    )
                    loadedSetId = user.first
                    user.second ?: if (!user.first.isNullOrBlank()) {
                        playerRepository.loadSTVEmoteSet(
                            playerRepository.loadSTVEmoteSetResponse(network, user.first!!, throwOnHttpError = true),
                            useWebp,
                            false,
                        ).second
                    } else emptyList()
                }.map { emoteMap(it, ChatAssetProvider.SEVEN_TV, ChatEmoteScope.CHANNEL) }
                result to loadedSetId
            }
            global.await() to channel.await()
        }
        channelSetId = channelResult.second ?: channelSetId
        val channel = channelResult.first
        var viewerPersonalSetIds = previous?.viewerPersonalSetIds.orEmpty()
        val personal = previous?.personal?.takeIf { it is ScopeUpdate.Success } ?: context.tokenPrefs().getString(C.USER_ID, null)?.let { accountId ->
            // Personal emotes are optional. A missing entitlement query must not make the
            // channel catalog retry forever or hide the global/channel scopes.
            scopeUpdate(channel = true, emptyValue = emptyMap()) {
                val entitledSetIds = playerRepository.loadSTVEntitledEmoteSetIds(network, accountId)
                viewerPersonalSetIds = entitledSetIds.toSet()
                entitledSetIds.associateWith { setId ->
                    try {
                        emoteMap(
                            playerRepository.loadSTVPersonalEmotes(
                                playerRepository.loadSTVEmoteSetResponse(
                                    network,
                                    setId,
                                    throwOnHttpError = true,
                                ),
                                useWebp,
                            ).second,
                            ChatAssetProvider.SEVEN_TV,
                            ChatEmoteScope.PERSONAL,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        emptyMap()
                    }
                }
            }
        } ?: ScopeUpdate.Success(emptyMap())
        return scopedProviderUpdate(
            global = global,
            channel = channel,
            personal = personal,
            channelSetId = channelSetId,
            viewerPersonalSetIds = viewerPersonalSetIds,
        )
    }

    private suspend fun loadBttv(
        network: String?,
        useWebp: Boolean,
        force: Boolean,
        previous: ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>>? = null,
    ): ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>> {
        val global = previous?.global?.takeIf { it is ScopeUpdate.Success } ?: scopeUpdate(channel = false) {
            val response = globalCatalogCache.get(GlobalCatalogKey.BTTV, force) {
                playerRepository.loadGlobalBTTVEmotesResponse(network).also {
                    playerRepository.loadGlobalBTTVEmotes(it, useWebp)
                }
            }
            playerRepository.loadGlobalBTTVEmotes(response, useWebp)
        }.map { emoteMap(it, ChatAssetProvider.BTTV, ChatEmoteScope.GLOBAL) }
        val channel = previous?.channel?.takeIf { it is ScopeUpdate.Success } ?: scopeUpdate(channel = true, emptyValue = emptyList()) {
            playerRepository.loadBTTVEmotes(
                playerRepository.loadBTTVEmotesResponse(
                    network,
                    channelId,
                    throwOnHttpError = true,
                ),
                useWebp,
            )
        }.map { emoteMap(it, ChatAssetProvider.BTTV, ChatEmoteScope.CHANNEL) }
        return scopedProviderUpdate(global, channel)
    }

    private suspend fun loadFfz(
        network: String?,
        force: Boolean,
        previous: ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>>? = null,
    ): ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>> {
        val global = previous?.global?.takeIf { it is ScopeUpdate.Success } ?: scopeUpdate(channel = false) {
            val response = globalCatalogCache.get(GlobalCatalogKey.FFZ, force) {
                playerRepository.loadGlobalFFZEmotesResponse(network).also {
                    playerRepository.loadGlobalFFZEmotes(it)
                }
            }
            playerRepository.loadGlobalFFZEmotes(response, includeSubscriberEffects = true)
        }.map { emoteMap(it, ChatAssetProvider.FFZ, ChatEmoteScope.GLOBAL) }
        val channel = previous?.channel?.takeIf { it is ScopeUpdate.Success } ?: scopeUpdate(channel = true, emptyValue = emptyList()) {
            playerRepository.loadFFZEmotes(
                playerRepository.loadFFZEmotesResponse(
                    network,
                    channelId,
                    throwOnHttpError = true,
                ),
            )
        }.map { emoteMap(it, ChatAssetProvider.FFZ, ChatEmoteScope.CHANNEL) }
        return scopedProviderUpdate(global, channel)
    }

    private fun emoteMap(emotes: List<Emote>, provider: ChatAssetProvider, scope: ChatEmoteScope): Map<String, ChatCatalogEmote> =
        catalogEmotes(emotes, provider, scope, context::canUseFfzEffect)

    private fun twitchEmoteMap(emotes: List<TwitchEmote>): Map<String, ChatCatalogEmote> = buildMap {
        emotes.forEach { emote ->
            val name = emote.name?.takeIf { it.isNotBlank() } ?: return@forEach
            val id = emote.id?.takeIf { it.isNotBlank() } ?: return@forEach
            if (name in this) return@forEach
            val url = emote.url4x ?: emote.url3x ?: emote.url2x ?: emote.url1x ?: return@forEach
            val key = ChatAssetKey(url)
            val dimensions = ChatAssetDimensionsResolver.resolve(key)
            put(
                name,
                ChatCatalogEmote(
                    name = name,
                    id = id,
                    asset = ChatAssetSpec(
                        key = key,
                        sourceWidth = dimensions.width,
                        sourceHeight = dimensions.height,
                        targetHeight = 28,
                        dimensionsAreAuthoritative = false,
                    ),
                    provider = ChatAssetProvider.TWITCH,
                    animated = emote.isAnimated,
                    scope = twitchEmoteScope(emote.restrictionType),
                    twitchRestrictionType = emote.restrictionType,
                    twitchOwnedByChannel = emote.isOwnedBy(channelId),
                ),
            )
        }
    }

    private fun TwitchBadge.toCatalog(): ChatCatalogBadge {
        val url = url4x ?: url3x ?: url2x ?: url1x
        return ChatCatalogBadge(
            name = "$setId:$version",
            asset = ChatAssetSpec(
                key = ChatAssetKey(
                    url?.takeIf { it.isNotBlank() }
                        ?: "twitch-badge:$setId:$version",
                ),
                sourceWidth = 18,
                sourceHeight = 18,
                targetHeight = 18,
            ),
            provider = ChatAssetProvider.TWITCH,
            setId = setId,
            versionId = version,
            info = title,
        )
    }

    private suspend fun <T> scopeUpdate(
        channel: Boolean,
        emptyValue: T? = null,
        block: suspend () -> T,
    ): ScopeUpdate<T> = try {
        ScopeUpdate.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (channel && isExpectedMissingChannel(e) && emptyValue != null) {
            ScopeUpdate.Success(emptyValue)
        } else {
            ScopeUpdate.Failed
        }
    }

    private fun <T, R> ScopeUpdate<T>.map(transform: (T) -> R): ScopeUpdate<R> = when (this) {
        is ScopeUpdate.Success -> ScopeUpdate.Success(transform(value))
        ScopeUpdate.Failed -> ScopeUpdate.Failed
    }

    private fun scopedProviderUpdate(
        global: ScopeUpdate<Map<String, ChatCatalogEmote>>,
        channel: ScopeUpdate<Map<String, ChatCatalogEmote>>,
        personal: ScopeUpdate<Map<String, Map<String, ChatCatalogEmote>>>? = null,
        channelSetId: String? = null,
        viewerPersonalSetIds: Set<String> = emptySet(),
    ): ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>> {
        val value = buildMap {
            if (global is ScopeUpdate.Success) putAll(global.value)
            if (channel is ScopeUpdate.Success) putAll(channel.value)
            if (personal is ScopeUpdate.Success) personal.value.values.forEach { putAll(it) }
        }
        return ChatCatalogProviderUpdate(
            value = value,
            global = global,
            channel = channel,
            personal = personal,
            viewerPersonalSetIds = viewerPersonalSetIds,
            channelSetId = channelSetId,
        )
    }

    private fun emptyProviderUpdate(): ChatCatalogProviderUpdate<Map<String, ChatCatalogEmote>> =
        ChatCatalogProviderUpdate(
            value = emptyMap(),
            global = ScopeUpdate.Success(emptyMap()),
            channel = ScopeUpdate.Success(emptyMap()),
            personal = ScopeUpdate.Success(emptyMap()),
        )

    private fun isExpectedMissingChannel(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any {
            (it as? NetworkUtils.HttpStatusException)?.statusCode == 404
        }

    private suspend fun <T> provider(block: suspend () -> T): ChatCatalogProviderUpdate<T>? = try {
        ChatCatalogProviderUpdate(block())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

internal fun CheerEmote.toCatalog(): Pair<String, ChatCatalogCheermote>? {
    val url = url4x ?: url3x ?: url2x ?: url1x ?: return null
    val key = "twitch-cheer:$name:$minBits"
    val color = color?.let { value -> runCatching { Color.parseColor(value) }.getOrNull() }
    return key to ChatCatalogCheermote(
        asset = ChatAssetSpec(
            key = ChatAssetKey(url),
            sourceWidth = 28,
            sourceHeight = 28,
            targetHeight = 28,
        ),
        color = color,
        animated = isAnimated,
        prefix = name,
        minBits = minBits,
    )
}

private enum class GlobalCatalogKey {
    SEVEN_TV,
    BTTV,
    FFZ,
    TWITCH_BADGES,
}

private class CatalogFlights<K, V : Any> {
    // A null result asks surviving callers to repeat lookup with their own force flag.
    private val pending = mutableMapOf<K, CompletableDeferred<V?>>()

    suspend fun get(
        key: K,
        cached: (loading: Boolean) -> V?,
        load: suspend () -> V,
        store: (V) -> Unit,
    ): V {
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            var owner = false
            val flight = synchronized(pending) {
                val existing = pending[key]
                cached(existing != null)?.let { return it }
                existing ?: CompletableDeferred<V?>().also {
                    pending[key] = it
                    owner = true
                }
            }
            if (!owner) return flight.await() ?: continue

            // Only bookkeeping holds the lock. Cleanup cannot suspend in a cancelled job.
            val value = try {
                val result = load()
                synchronized(pending) {
                    context.ensureActive()
                    if (pending[key] === flight) {
                        store(result)
                        pending.remove(key)
                    }
                }
                result
            } catch (error: Throwable) {
                synchronized(pending) {
                    if (pending[key] === flight) pending.remove(key)
                }
                if (error is CancellationException) flight.complete(null)
                else flight.completeExceptionally(error)
                throw error
            }
            flight.complete(value)
            return value
        }
    }
}

/** Process-scoped single-flight cache for provider data shared by every live chat session. */
internal class ExpiringSingleFlightCache<K>(
    private val ttlMs: Long = 5 * 60 * 1000L,
    private val maxSize: Int = 128,
) {
    init {
        require(ttlMs > 0L) { "Cache TTL must be positive" }
        require(maxSize > 0) { "Cache size must be positive" }
    }

    private val entries = LinkedHashMap<K, Entry>(0, 0.75f, true)
    private val flights = CatalogFlights<K, Any>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> get(key: K, force: Boolean = false, loader: suspend () -> T): T =
        flights.get(
            key,
            cached = {
                val now = System.currentTimeMillis()
                val iterator = entries.entries.iterator()
                while (iterator.hasNext()) {
                    if (now - iterator.next().value.createdAtMs >= ttlMs) iterator.remove()
                }
                entries[key]?.takeUnless { force }?.value
            },
            load = loader,
            store = { value ->
                entries[key] = Entry(System.currentTimeMillis(), value)
                while (entries.size > maxSize) {
                    entries.entries.iterator().apply { next(); remove() }
                }
            },
        ) as T

    private data class Entry(val createdAtMs: Long, val value: Any)
}

private val GlobalBadgeCache = ExpiringSingleFlightCache<GlobalCatalogKey>()
private val PersonalEmoteSetCache = ExpiringSingleFlightCache<String>(maxSize = 128)

private object GlobalCatalogCacheRegistry {
    @Volatile
    private var cache: PersistentStringSingleFlightCache<GlobalCatalogKey>? = null

    @Synchronized
    fun get(context: Context): PersistentStringSingleFlightCache<GlobalCatalogKey> =
        cache ?: PersistentStringSingleFlightCache<GlobalCatalogKey>(
            directory = File(context.applicationContext.filesDir, "chat-v2/global"),
            ttlMs = 12 * 60 * 60 * 1000L,
            fileName = { key: GlobalCatalogKey -> "${key.name.lowercase()}.json" },
        ).also { cache = it }
}

/** Persistent L1/L2 cache for provider responses shared by all channel sessions. */
internal class PersistentStringSingleFlightCache<K>(
    private val directory: File,
    private val ttlMs: Long,
    private val fileName: (K) -> String,
) {
    private data class Entry(val fetchedAtMs: Long, val value: String)
    private val entries = mutableMapOf<K, Entry>()
    private val flights = CatalogFlights<K, Entry>()

    suspend fun get(key: K, force: Boolean = false, loader: suspend () -> String): String {
        var persist = false
        val entry = flights.get(
            key,
            cached = { loading ->
                if (loading || force) null else entries[key]?.takeIf { isFresh(it.fetchedAtMs) }
            },
            load = {
                val disk = if (force) null else readDisk(key)
                disk?.takeIf { isFresh(it.fetchedAtMs) } ?: run {
                    val value = loader()
                    persist = true
                    Entry(System.currentTimeMillis(), value)
                }
            },
            store = { entries[key] = it },
        )
        // Persistence is best effort and must never settle a newer refresh.
        if (persist) writeDisk(key, entry.fetchedAtMs, entry.value)
        return entry.value
    }

    private fun isFresh(fetchedAtMs: Long): Boolean =
        fetchedAtMs > 0L && System.currentTimeMillis() - fetchedAtMs in 0 until ttlMs

    private suspend fun readDisk(key: K): Entry? = withContext(Dispatchers.IO) {
        val file = File(directory, fileName(key))
        if (!file.isFile) return@withContext null
        runCatching {
            val root = JSONObject(file.readText())
            Entry(root.optLong("fetchedAt", 0L), root.getString("payload"))
        }.getOrNull()
    }

    private suspend fun writeDisk(key: K, fetchedAtMs: Long, value: String) = withContext(Dispatchers.IO) {
        runCatching {
            directory.mkdirs()
            val file = File(directory, fileName(key))
            val temp = File(directory, "${file.name}.tmp")
            temp.writeText(JSONObject().apply {
                put("fetchedAt", fetchedAtMs)
                put("payload", value)
            }.toString())
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) temp.delete()
            }
        }
    }
}

/** One disk read for the selected channel. No provider traffic or chat session until chat opens. */
internal class SelectedChatCatalog(private val context: Context, private val scope: CoroutineScope) {
    private class Pending(val channelId: String, val read: Deferred<TwitchChatCatalogCache.Prepared>)
    private var pending: Pending? = null
    private var expiry: kotlinx.coroutines.Job? = null

    @Synchronized
    fun prepare(channelId: String) {
        if (pending?.channelId == channelId) return
        expiry?.cancel()
        pending?.read?.cancel()
        val next = Pending(channelId, scope.async(Dispatchers.IO) {
            TwitchChatCatalogCache(context, channelId).prepare()
        })
        pending = next
        expiry = scope.launch {
            delay(5_000)
            synchronized(this@SelectedChatCatalog) {
                if (pending === next) {
                    pending = null
                    next.read.cancel()
                }
            }
        }
    }

    @Synchronized
    fun take(channelId: String): TwitchChatCatalogCache {
        val cache = TwitchChatCatalogCache(context, channelId)
        pending?.takeIf { it.channelId == channelId }?.let {
            expiry?.cancel()
            expiry = null
            pending = null
            cache.prepared = it.read
        }
        return cache
    }
}

private fun Context.canUseFfzEffect(users: Set<String>?): Boolean =
    users == null || tokenPrefs().getString(C.USERNAME, null)?.lowercase()?.let(users::contains) == true

/** Structured, versioned last-good catalog storage for one playback channel. */
class TwitchChatCatalogCache(
    context: Context,
    channelId: String,
) : ChatCatalogCache {
    private val context = context.applicationContext
    private val writeMutex = Mutex()
    private var encodedSnapshot: ChatCatalogSnapshot? = null
    private var encodedPayload: String? = null
    private var encodedEmoteMaps = IdentityHashMap<Map<String, ChatCatalogEmote>, String>()
    private var encodedBadgesPayload = "[]"
    private val file = File(
        File(context.filesDir, "chat-v2/catalog"),
        channelId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json",
    )

    /**
     * Keeps the migration reader backwards-compatible for callers that explicitly inspect an
     * old cache. The repository uses [readEntry], which only accepts grouping-ready caches.
     */
    override suspend fun read(): ChatCatalogSnapshot? = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        runCatching { decode(JSONObject(file.readText())) }.getOrNull()
    }

    internal class Prepared(val modified: Long, val compact: Boolean, val entry: ChatCatalogCacheEntry?)
    internal var prepared: Deferred<Prepared>? = null

    private fun compactGroups() = context.prefs().getBoolean(C.CHAT_COMPACT_TWITCH_EMOTE_GROUPS, false)

    internal fun prepare(): Prepared {
        val modified = file.lastModified()
        val compact = compactGroups()
        return Prepared(modified, compact, readDisk(compact))
    }

    override suspend fun readEntry(): ChatCatalogCacheEntry? = withContext(Dispatchers.IO) {
        val early = prepared
        prepared = null
        if (early != null) {
            val result = try {
                early.await()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (result != null && result.modified == file.lastModified() && result.compact == compactGroups()) {
                if (BuildConfig.DEBUG) android.util.Log.d("ChatCatalog", "Selected channel cache hit=${result.entry != null}")
                return@withContext result.entry
            }
        }
        try {
            readDisk(compactGroups())
        } catch (_: java.io.IOException) {
            null
        }
    }

    private fun readDisk(compact: Boolean): ChatCatalogCacheEntry? {
        if (!file.isFile) return null
        val text = file.readText()
        return runCatching {
            val root = JSONObject(text)
            val snapshot = decode(root)
            // Keep the established flat picker's last-good cache behavior. Compact mode needs
            // fresh restriction metadata before it can present labeled groups, so it opts out of
            // incomplete caches and lets the normal provider refresh repopulate Twitch.
            if (compact) {
                check(root.optInt("schemaVersion") >= 9)
                check(snapshot.twitch.values.all { !it.twitchRestrictionType.isNullOrBlank() })
            }
            ChatCatalogCacheEntry(
                snapshot = snapshot,
                fetchedAtMs = root.optLong("fetchedAt", 0L),
                badgesFetchedAtMs = root.optLong("badgesFetchedAt", 0L),
                catalogConfigFingerprint = root.optString("catalogConfigFingerprint").takeIf { it.isNotBlank() },
                badgeConfigFingerprint = root.optString("badgeConfigFingerprint").takeIf { it.isNotBlank() },
            )
        }.getOrNull()
    }

    override suspend fun write(snapshot: ChatCatalogSnapshot) = write(snapshot, System.currentTimeMillis())

    override suspend fun write(snapshot: ChatCatalogSnapshot, fetchedAtMs: Long) = withContext(Dispatchers.IO) {
        write(snapshot, fetchedAtMs, 0L, null, null)
    }

    override suspend fun write(
        snapshot: ChatCatalogSnapshot,
        fetchedAtMs: Long,
        badgesFetchedAtMs: Long,
        catalogConfigFingerprint: String?,
        badgeConfigFingerprint: String?,
    ) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            val metadata = encode(
                snapshot,
                fetchedAtMs,
                badgesFetchedAtMs,
                catalogConfigFingerprint,
                badgeConfigFingerprint,
            )
            val payload = requireNotNull(encodedPayload)
            // Write the cached payload directly. Joining it to freshness metadata copies the
            // entire catalog several times, even when none of its emotes changed.
            temp.bufferedWriter().use { writer ->
                writer.write(metadata, 0, metadata.length - 1)
                writer.write(",")
                writer.write(payload, 1, payload.length - 1)
            }
            if (!temp.renameTo(file)) {
                file.delete()
                check(temp.renameTo(file)) { "Unable to publish chat catalog cache" }
            }
        }
    }

    private fun encode(
        snapshot: ChatCatalogSnapshot,
        fetchedAtMs: Long,
        badgesFetchedAtMs: Long,
        catalogConfigFingerprint: String?,
        badgeConfigFingerprint: String?,
    ): String {
        val previous = encodedSnapshot
        if (previous == null || previous.twitch != snapshot.twitch ||
            previous.sevenTv != snapshot.sevenTv || previous.sevenTvChannelSetId != snapshot.sevenTvChannelSetId ||
            previous.bttv != snapshot.bttv || previous.ffz != snapshot.ffz || previous.badges != snapshot.badges
        ) {
            if (BuildConfig.PERF_DIAGNOSTICS) Trace.beginSection("Xtra.ChatV2.catalogEncode")
            try {
                val nextMaps = IdentityHashMap<Map<String, ChatCatalogEmote>, String>()
                if (previous == null || previous.badges != snapshot.badges) {
                    encodedBadgesPayload = encodeBadges(snapshot.badges).toString()
                }
                encodedPayload = buildString {
                    append("{\"twitch\":").append(encodedEmotes(snapshot.twitch, nextMaps))
                    append(",\"sevenTv\":").append(encodeScopedEmotes(snapshot.sevenTv, nextMaps))
                    snapshot.sevenTvChannelSetId?.let {
                        append(",\"sevenTvChannelSetId\":").append(JSONObject.quote(it))
                    }
                    append(",\"bttv\":").append(encodeScopedEmotes(snapshot.bttv, nextMaps))
                    append(",\"ffz\":").append(encodeScopedEmotes(snapshot.ffz, nextMaps))
                    append(",\"badges\":").append(encodedBadgesPayload).append('}')
                }
                // Retain only maps in this snapshot, including each independent personal set.
                encodedEmoteMaps = nextMaps
            } finally {
                if (BuildConfig.PERF_DIAGNOSTICS) Trace.endSection()
            }
        } else if (BuildConfig.PERF_DIAGNOSTICS) {
            Trace.beginSection("Xtra.ChatV2.catalogEncodeReuse")
            Trace.endSection()
        }
        encodedSnapshot = snapshot
        val metadata = JSONObject().apply {
            put("schemaVersion", 9)
            put("revision", snapshot.revision)
            put("provider", "combined")
            put("fetchedAt", fetchedAtMs)
            put("badgesFetchedAt", badgesFetchedAtMs)
            putOpt("catalogConfigFingerprint", catalogConfigFingerprint)
            putOpt("badgeConfigFingerprint", badgeConfigFingerprint)
        }.toString()
        // Only freshness/revision metadata changes on an unchanged catalog write. Preserve
        // the schema and atomic file publish without serializing thousands of emotes again.
        return metadata
    }

    private fun encodeEmotes(map: Map<String, ChatCatalogEmote>) = JSONArray().apply {
        // Store the shared subscriber list once per set in this array.
        val audiences = IdentityHashMap<Set<String>, Int>()
        map.values.forEach { emote ->
            put(JSONObject().apply {
                put("name", emote.name)
                put("id", emote.id)
                put("scope", emote.scope.name)
                put("provider", emote.provider.name)
                put("animated", emote.animated)
                put("zeroWidth", emote.zeroWidth)
                if (emote.provider == ChatAssetProvider.FFZ) put("ffzModifierFlags", emote.ffzModifierFlags)
                emote.ffzUsers?.let { users ->
                    val index = audiences.getOrPut(users) {
                        put("ffzUsers", JSONArray(users))
                        audiences.size
                    }
                    put("ffzAudience", index)
                }
                putOpt("previewUrl", emote.asset.previewKey?.value)
                putOpt("compactUrl", emote.asset.compactUrl)
                putOpt("twitchRestrictionType", emote.twitchRestrictionType)
                putOpt("twitchOwnedByChannel", emote.twitchOwnedByChannel)
                put("asset", encodeSpec(emote.asset))
            })
        }
    }

    private fun encodedEmotes(
        map: Map<String, ChatCatalogEmote>,
        nextMaps: IdentityHashMap<Map<String, ChatCatalogEmote>, String>,
    ): String = (nextMaps[map] ?: encodedEmoteMaps[map] ?: encodeEmotes(map).toString()).also { nextMaps[map] = it }

    private fun encodeScopedEmotes(
        scoped: ScopedEmoteCatalog,
        nextMaps: IdentityHashMap<Map<String, ChatCatalogEmote>, String>,
    ): String = buildString {
        fun appendSets(sets: Map<String, Map<String, ChatCatalogEmote>>) {
            append('{')
            sets.entries.forEachIndexed { index, (setId, emotes) ->
                if (index > 0) append(',')
                append(JSONObject.quote(setId)).append(':').append(encodedEmotes(emotes, nextMaps))
            }
            append('}')
        }
        append("{\"global\":").append(encodedEmotes(scoped.global, nextMaps))
        append(",\"channel\":").append(encodedEmotes(scoped.channel, nextMaps))
        append(",\"personal\":")
        appendSets(scoped.personal)
        append(",\"legacyCombined\":").append(encodedEmotes(scoped.legacyCombined, nextMaps))
        append(",\"pending\":")
        appendSets(scoped.pending)
        append(",\"viewerPersonalSetIds\":").append(JSONArray(scoped.viewerPersonalSetIds.toList()))
        append('}')
    }

    private fun encodeBadges(map: Map<String, ChatCatalogBadge>) = JSONArray().apply {
        map.values.forEach { badge ->
            put(JSONObject().apply {
                put("name", badge.name)
                put("provider", badge.provider.name)
                put("setId", badge.setId)
                put("versionId", badge.versionId)
                putOpt("info", badge.info)
                put("asset", encodeSpec(badge.asset))
            })
        }
    }

    private fun encodeSpec(spec: ChatAssetSpec): JSONObject = JSONObject().apply {
        put("key", spec.key.value)
        put("sourceWidth", spec.sourceWidth)
        put("sourceHeight", spec.sourceHeight)
        put("targetHeight", spec.targetHeight)
        put("dimensionsAreAuthoritative", spec.dimensionsAreAuthoritative)
        val encodedOverlays = JSONArray()
        spec.overlays.forEach { overlay -> encodedOverlays.put(encodeSpec(overlay)) }
        put("overlays", encodedOverlays)
    }

    private fun decode(root: JSONObject): ChatCatalogSnapshot {
        val schemaVersion = root.optInt("schemaVersion")
        check(schemaVersion in 1..9)
        fun emoteArray(
            array: JSONArray?,
            legacyCombined: Boolean = false,
        ): Map<String, ChatCatalogEmote> = buildMap {
            array ?: return@buildMap
            val audiences = mutableMapOf<Int, Set<String>>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val emoteName = item.optString("name").takeIf { it.isNotBlank() } ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() }
                    ?: emoteName.takeIf { schemaVersion == 1 }
                    ?: continue
                val provider = runCatching { ChatAssetProvider.valueOf(item.optString("provider")) }.getOrNull() ?: continue
                val storedScope = item.optString("scope").takeIf { it.isNotBlank() }
                val users = if (item.has("ffzAudience")) {
                    val index = item.getInt("ffzAudience")
                    audiences.getOrPut(index) {
                        val logins = item.getJSONArray("ffzUsers")
                        (0 until logins.length()).mapTo(HashSet()) { logins.getString(it) }
                    }
                } else null
                put(emoteName, ChatCatalogEmote(
                    name = emoteName,
                    asset = decodeSpec(
                        item.optJSONObject("asset"),
                        dimensionsAreAuthoritative = provider != ChatAssetProvider.TWITCH,
                        forceNonAuthoritative = schemaVersion < 8,
                    ).copy(
                        compactUrl = item.optString("compactUrl").takeIf { it.isNotBlank() },
                        previewKey = item.optString("previewUrl").takeIf { it.isNotBlank() }?.let(::ChatAssetKey),
                    ),
                    provider = provider,
                    animated = item.optBoolean("animated"),
                    zeroWidth = item.optBoolean("zeroWidth"),
                    ffzUsers = users,
                    viewerCanUse = context.canUseFfzEffect(users),
                    ffzModifierFlags = if (provider == ChatAssetProvider.FFZ && !item.has("ffzModifierFlags")) {
                        FfzEffects.legacyFlags(id)
                    } else item.optInt("ffzModifierFlags"),
                    id = id,
                    twitchOwnedByChannel = item.opt("twitchOwnedByChannel") as? Boolean,
                    twitchRestrictionType = item.optString("twitchRestrictionType")
                        .takeIf { it.isNotBlank() },
                    scope = if (legacyCombined || schemaVersion == 1 && storedScope == null) {
                        ChatEmoteScope.LEGACY_COMBINED
                    } else {
                        runCatching { ChatEmoteScope.valueOf(storedScope.orEmpty()) }
                            .getOrDefault(ChatEmoteScope.GLOBAL)
                    },
                ))
            }
        }
        fun emotes(name: String): ScopedEmoteCatalog {
            val value = root.opt(name)
            if (value is JSONObject) {
                val personal = value.opt("personal")
                return ScopedEmoteCatalog(
                    global = emoteArray(value.optJSONArray("global")),
                    channel = emoteArray(value.optJSONArray("channel")),
                    personal = if (personal is JSONObject) buildMap {
                        personal.keys().forEach { setId ->
                            put(setId, emoteArray(personal.optJSONArray(setId)))
                        }
                    } else emptyMap(),
                    legacyCombined = emoteArray(value.optJSONArray("legacyCombined")),
                    pending = (value.opt("pending") as? JSONObject)?.let { pending ->
                        buildMap {
                            pending.keys().forEach { setId ->
                                put(setId, emoteArray(pending.optJSONArray(setId)))
                            }
                        }
                    }.orEmpty(),
                    viewerPersonalSetIds = value.optJSONArray("viewerPersonalSetIds")?.let { ids ->
                        buildSet {
                            for (index in 0 until ids.length()) {
                                ids.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }.orEmpty(),
                )
            }
            // Schema 1/2 used one array per provider. Schema 1 had no stable provider
            // identity, so retain those records as legacy combined entries and synthesize
            // the emote name as their only available identity.
            return if (schemaVersion == 1) {
                ScopedEmoteCatalog(
                    legacyCombined = emoteArray(root.optJSONArray(name), legacyCombined = true),
                )
            } else {
                ScopedEmoteCatalog.fromEffective(emoteArray(root.optJSONArray(name)))
            }
        }
        val badges = buildMap {
            val array = root.optJSONArray("badges") ?: JSONArray()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val key = "${item.optString("setId")}:${item.optString("versionId")}"
                put(key, ChatCatalogBadge(
                    item.optString("name"),
                    decodeSpec(item.optJSONObject("asset")),
                    ChatAssetProvider.TWITCH,
                    item.optString("setId"),
                    item.optString("versionId"),
                    item.optString("info").takeIf { it.isNotBlank() },
                ))
            }
        }
        return ChatCatalogSnapshot(
            revision = root.optLong("revision", 0L),
            twitch = emoteArray(root.optJSONArray("twitch"), legacyCombined = schemaVersion == 1),
            sevenTv = emotes("sevenTv"),
            sevenTvChannelSetId = root.optString("sevenTvChannelSetId").takeIf { it.isNotBlank() },
            bttv = emotes("bttv"),
            ffz = emotes("ffz"),
            badges = badges,
        )
    }

    private fun decodeSpec(
        value: JSONObject?,
        dimensionsAreAuthoritative: Boolean = true,
        forceNonAuthoritative: Boolean = false,
    ): ChatAssetSpec {
        requireNotNull(value)
        val overlays = value.optJSONArray("overlays")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { overlay ->
                    decodeSpec(overlay, dimensionsAreAuthoritative, forceNonAuthoritative)
                }
            }
        }.orEmpty()
        return ChatAssetSpec(
            key = ChatAssetKey(value.optString("key")),
            sourceWidth = value.optInt("sourceWidth", 56),
            sourceHeight = value.optInt("sourceHeight", 56),
            targetHeight = value.optInt("targetHeight", 28),
            overlays = overlays,
            dimensionsAreAuthoritative = if (forceNonAuthoritative) {
                false
            } else if (value.has("dimensionsAreAuthoritative")) {
                value.optBoolean("dimensionsAreAuthoritative")
            } else {
                dimensionsAreAuthoritative
            },
        )
    }
}

internal fun catalogEmotes(
    emotes: List<Emote>,
    provider: ChatAssetProvider,
    scope: ChatEmoteScope,
    canUseEffect: (Set<String>?) -> Boolean,
): Map<String, ChatCatalogEmote> = buildMap {
    // Provider response order is stable; first alias wins within a provider.
    emotes.forEach { emote ->
        val name = emote.name?.takeIf { it.isNotBlank() } ?: return@forEach
        if (name in this) return@forEach
        val url = emote.url4x ?: emote.url3x ?: emote.url2x ?: emote.url1x ?: return@forEach
        val hasProviderDimensions = emote.width?.let { it > 0 } == true &&
            emote.height?.let { it > 0 } == true
        val dimensions = ChatAssetDimensionsResolver.resolve(
            ChatAssetKey(url), emote.width, emote.height,
        )
        put(name, ChatCatalogEmote(
            id = emote.id?.takeIf { it.isNotBlank() } ?: return@forEach,
            name = name,
            asset = ChatAssetSpec(
                key = ChatAssetKey(url),
                sourceWidth = dimensions.width,
                sourceHeight = dimensions.height,
                targetHeight = 28,
                dimensionsAreAuthoritative = hasProviderDimensions,
                compactUrl = emote.url2x.takeIf { provider == ChatAssetProvider.SEVEN_TV },
                previewKey = emote.previewUrl?.let(::ChatAssetKey),
            ),
            provider = provider,
            animated = emote.isAnimated,
            scope = scope,
            zeroWidth = emote.isOverlayEmote,
            ffzModifierFlags = emote.ffzModifierFlags,
            ffzUsers = emote.ffzUsers,
            viewerCanUse = canUseEffect(emote.ffzUsers),
        ))
    }
}
