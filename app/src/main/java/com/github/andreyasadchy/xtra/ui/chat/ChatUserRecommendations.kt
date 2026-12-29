package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage as V2ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.ChatUserSuggestion
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.ChatUserSuggestionAggregator
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class ChatUserRecommendations(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val avatarLoader: ChatAvatarLoader,
    private val viewModelScope: CoroutineScope,
    private val activeChannelId: () -> String?,
    private val activeChannelLogin: () -> String?,
    private val isStarted: () -> Boolean,
) {
    private var chatUsernameRecommendationsEnabled = applicationContext.prefs().getBoolean(
        C.CHAT_USERNAME_RECOMMENDATIONS,
        true,
    )
    private val _chatUserSuggestions = MutableStateFlow<List<ChatUserSuggestion>>(emptyList())
    val chatUserSuggestions: StateFlow<List<ChatUserSuggestion>> = _chatUserSuggestions.asStateFlow()
    private val chatUserRecords = LinkedHashMap<String, ChatUserSuggestion>()
    private val recordedChatUserMessageIds = HashSet<String>()
    private val chatUserAvatarCache = mutableMapOf<String, String?>()
    private val chatUserSuggestionAggregator = ChatUserSuggestionAggregator()
    private var chatUserAvatarLoadJob: Job? = null
    private var chatUserPresenceRefreshJob: Job? = null
    private var chatUserPresenceAutocompleteActive = false
    private var requestedChatUserAvatarKeys = emptySet<String>()
    private var chatUserPresence = emptyList<ChatUserSuggestion>()
    private var chatUserPresenceLoadedAtMillis = 0L
    private var latestV2ChatMessages = emptyList<V2ChatMessage>()
    private var hasV2ChatUserTimeline = false
    private var chatUserAvatarGeneration = 0L
    private var chatUserSequence = 0L

    fun recordChatUsers(messages: List<ChatMessage>) {
        if (!chatUsernameRecommendationsEnabled) return
        var changed = false
        synchronized(chatUserRecords) {
            messages.forEach { message ->
                if (message.type != ChatMessage.USER_MESSAGE) return@forEach
                val login = message.userLogin
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?: return@forEach
                val messageId = message.id?.takeIf(String::isNotBlank)
                if (messageId != null && !recordedChatUserMessageIds.add(messageId)) return@forEach
                val key = login.lowercase(Locale.ROOT)
                val previous = chatUserRecords[key]
                val next = ChatUserSuggestion(
                    userId = message.userId ?: previous?.userId,
                    login = login,
                    displayName = message.userName?.takeIf(String::isNotBlank)
                        ?: previous?.displayName
                        ?: login,
                    profileImageUrl = previous?.profileImageUrl
                        ?: chatUserAvatarCache["login:$key"],
                    messageCount = (previous?.messageCount ?: 0) + 1,
                    lastSeenAt = maxOf(previous?.lastSeenAt ?: 0L, message.timestamp ?: 0L, ++chatUserSequence),
                )
                if (next != previous) {
                    chatUserRecords[key] = next
                    changed = true
                }
            }
            if (changed) {
                chatUserAvatarGeneration++
                _chatUserSuggestions.value = chatUserRecords.values.toList()
            }
        }
        if (changed) scheduleChatUserAvatarLoad()
    }

    fun reconcileV2ChatUsers(
        messages: List<V2ChatMessage>,
        evictedHeadCount: Int? = null,
        appendedCount: Int? = null,
    ) {
        // The bounded timeline can be large; its user index is only consumed while typing a mention.
        if (!chatUsernameRecommendationsEnabled || !chatUserPresenceAutocompleteActive) return
        hasV2ChatUserTimeline = true
        latestV2ChatMessages = messages
        var changed = false
        synchronized(chatUserRecords) {
            val next = chatUserSuggestionAggregator.reconcile(
                messages = messages,
                previous = chatUserRecords,
                presence = chatUserPresence,
                avatarFor = { userId, login -> cachedChatUserAvatar(userId, login) },
                evictedHeadCount = evictedHeadCount,
                appendedCount = appendedCount,
            )
            if (chatUserAvatarCache.isNotEmpty()) {
                val activeAvatarKeys = activeChatUserAvatarKeys(next)
                chatUserAvatarCache.keys.retainAll(activeAvatarKeys)
            }
            val previousUsers = chatUserRecords.values.iterator()
            changed = next.size != chatUserRecords.size || next.any { it != previousUsers.next() }
            if (changed) {
                chatUserRecords.clear()
                next.forEach { user -> chatUserRecords[user.login.lowercase(Locale.ROOT)] = user }
                recordedChatUserMessageIds.clear()
                chatUserAvatarGeneration++
                _chatUserSuggestions.value = next
            }
        }
        if (changed) scheduleChatUserAvatarLoad()
    }

    fun stopPresenceRefresh() {
        chatUserPresenceRefreshJob?.cancel()
        chatUserPresenceRefreshJob = null
    }

    fun startChatUserPresenceRefresh() {
        stopPresenceRefresh()
        val autocompleteNeedsPresence = chatUsernameRecommendationsEnabled && chatUserPresenceAutocompleteActive
        if (!autocompleteNeedsPresence) return
        val expectedChannelId = activeChannelId() ?: return
        val expectedChannelLogin = activeChannelLogin()?.takeIf(String::isNotBlank) ?: return
        val presenceLoadStillCurrent = { chatUserPresenceLoadStillCurrent(expectedChannelId, expectedChannelLogin) }
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val cacheAge = System.currentTimeMillis() - chatUserPresenceLoadedAtMillis
        val initialDelay = if (chatUserPresenceLoadedAtMillis > 0L &&
            cacheAge < CHAT_USER_PRESENCE_CACHE_TTL_MILLIS
        ) {
            CHAT_USER_PRESENCE_CACHE_TTL_MILLIS - cacheAge
        } else {
            0L
        }
        lateinit var refreshJob: Job
        refreshJob = viewModelScope.launch {
            try {
                if (initialDelay > 0L) delay(initialDelay)
                while (isActive && presenceLoadStillCurrent() &&
                    chatUsernameRecommendationsEnabled && chatUserPresenceAutocompleteActive
                ) {
                    val presence = loadChatUserPresence(networkLibrary, expectedChannelLogin)
                    if (presenceLoadStillCurrent()) {
                        if (presence != null && chatUsernameRecommendationsEnabled && chatUserPresenceAutocompleteActive) {
                            applyChatUserPresence(presence)
                        }
                    }
                    delay(if (chatUserPresenceLoadedAtMillis > 0L) {
                            CHAT_USER_PRESENCE_CACHE_TTL_MILLIS
                        } else CHAT_USER_PRESENCE_REFRESH_INTERVAL_MILLIS)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (chatUserPresenceRefreshJob === refreshJob) {
                    chatUserPresenceRefreshJob = null
                }
            }
        }
        chatUserPresenceRefreshJob = refreshJob
    }

    private suspend fun loadChatUserPresence(
        networkLibrary: String?,
        channelLogin: String,
    ): ChatUserPresenceSnapshot? = try {
        val response = graphQLRepository.loadQueryUserChatters(
            networkLibrary = networkLibrary,
            headers = TwitchApiHelper.getGQLHeaders(applicationContext, includeToken = true),
            login = channelLogin,
        )
        val chatters = if (response.errors.isNullOrEmpty()) {
            response.data?.user?.channel?.chatters
        } else {
            null
        } ?: return null
        val users = LinkedHashMap<String, ChatUserSuggestion>()
        fun <T> logins(values: List<T>?, login: (T) -> String?): Set<String> = values.orEmpty()
            .mapNotNull { login(it)?.trim()?.takeIf(String::isNotBlank)?.lowercase(Locale.ROOT) }
            .toSet()
        fun add(login: String?) {
            val normalized = login?.trim()?.takeIf(String::isNotBlank) ?: return
            val key = normalized.lowercase(Locale.ROOT)
            users.putIfAbsent(
                key,
                ChatUserSuggestion(
                    userId = null,
                    login = normalized,
                    displayName = normalized,
                ),
            )
        }
        chatters.broadcasters?.forEach { add(it.login) }
        chatters.moderators?.forEach { add(it.login) }
        chatters.vips?.forEach { add(it.login) }
        chatters.viewers?.forEach { add(it.login) }
        ChatUserPresenceSnapshot(
            broadcasters = logins(chatters.broadcasters) { it.login },
            moderators = logins(chatters.moderators) { it.login },
            vips = logins(chatters.vips) { it.login },
            viewers = logins(chatters.viewers) { it.login },
            suggestions = users.values.toList(),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun applyChatUserPresence(presence: ChatUserPresenceSnapshot) {
        if (!chatUsernameRecommendationsEnabled || !chatUserPresenceAutocompleteActive) return
        val suggestions = presence.suggestions
        chatUserPresence = suggestions
        chatUserPresenceLoadedAtMillis = System.currentTimeMillis()
        if (hasV2ChatUserTimeline) {
            reconcileV2ChatUsers(latestV2ChatMessages)
            return
        }
        val presenceKeys = suggestions.mapTo(HashSet()) { it.login.lowercase(Locale.ROOT) }
        var changed = false
        synchronized(chatUserRecords) {
            val iterator = chatUserRecords.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.messageCount == 0 && entry.key !in presenceKeys) {
                    iterator.remove()
                    changed = true
                }
            }
            suggestions.forEach { presentUser ->
                val key = presentUser.login.lowercase(Locale.ROOT)
                val current = chatUserRecords[key]
                val next = current?.copy(
                    userId = current.userId ?: presentUser.userId,
                    displayName = current.displayName.takeIf(String::isNotBlank) ?: presentUser.displayName,
                    profileImageUrl = current.profileImageUrl ?: presentUser.profileImageUrl,
                ) ?: presentUser.copy(profileImageUrl = cachedChatUserAvatar(null, presentUser.login))
                if (next != current) {
                    chatUserRecords[key] = next
                    changed = true
                }
            }
            if (changed) {
                chatUserAvatarGeneration++
                _chatUserSuggestions.value = chatUserRecords.values.toList()
            }
        }
        if (changed) scheduleChatUserAvatarLoad()
    }
    private fun chatUserPresenceLoadStillCurrent(
        expectedChannelId: String,
        expectedChannelLogin: String,
    ): Boolean = activeChannelId() == expectedChannelId &&
            activeChannelLogin().equals(expectedChannelLogin, ignoreCase = true) &&
            chatUsernameRecommendationsEnabled

    private fun scheduleChatUserAvatarLoad() {
        if (!chatUsernameRecommendationsEnabled || !chatUserPresenceAutocompleteActive) return
        if (chatUserAvatarLoadJob?.isActive == true) return
        if (synchronized(chatUserRecords) {
                chatUserRecords.values.none {
                    chatUserAvatarKey(it) in requestedChatUserAvatarKeys &&
                            it.profileImageUrl.isNullOrBlank() &&
                            !chatUserAvatarCache.containsKey(chatUserAvatarKey(it))
                }
            }) return
        val expectedChannelId = activeChannelId() ?: return
        val expectedChannelLogin = activeChannelLogin()
        val expectedGeneration = synchronized(chatUserRecords) { chatUserAvatarGeneration }
        chatUserAvatarLoadJob = viewModelScope.launch {
            try {
                delay(200L)
                val users = synchronized(chatUserRecords) {
                    chatUserRecords.values
                        .filter { chatUserAvatarKey(it) in requestedChatUserAvatarKeys }
                        .sortedWith(compareByDescending<ChatUserSuggestion> { it.messageCount }.thenByDescending { it.lastSeenAt })
                        .filterNot {
                            it.profileImageUrl?.isNotBlank() == true ||
                                    chatUserAvatarCache.containsKey(chatUserAvatarKey(it))
                        }
                        .take(MAX_CHAT_USER_AVATARS)
                }
                if (users.isEmpty() || !chatUserAvatarLoadStillCurrent(expectedChannelId, expectedChannelLogin)) return@launch
                val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                val headers = TwitchApiHelper.getHelixHeaders(applicationContext)
                users.filter { !it.userId.isNullOrBlank() }
                    .chunked(100)
                    .forEach { batch ->
                        if (!chatUserAvatarLoadStillCurrent(expectedChannelId, expectedChannelLogin)) return@launch
                        val response = avatarLoader.load(networkLibrary, headers, ids = batch.mapNotNull { it.userId })
                        if (response != null) {
                            if (!chatUserAvatarLoadStillCurrent(expectedChannelId, expectedChannelLogin)) return@launch
                            updateChatUserAvatars(response.data)
                            markMissingChatUserAvatars(batch, response.data)
                        }
                    }
                users.filter { it.userId.isNullOrBlank() }
                    .chunked(100)
                    .forEach { batch ->
                        if (!chatUserAvatarLoadStillCurrent(expectedChannelId, expectedChannelLogin)) return@launch
                        val response = avatarLoader.load(networkLibrary, headers, logins = batch.map { it.login })
                        if (response != null) {
                            if (!chatUserAvatarLoadStillCurrent(expectedChannelId, expectedChannelLogin)) return@launch
                            updateChatUserAvatars(response.data)
                            markMissingChatUserAvatars(batch, response.data)
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (chatUserAvatarLoadJob === coroutineContext[Job]) {
                    chatUserAvatarLoadJob = null
                    if (chatUserAvatarGeneration != expectedGeneration) {
                        scheduleChatUserAvatarLoad()
                    }
                }
            }
        }
    }

    private fun chatUserAvatarLoadStillCurrent(
        expectedChannelId: String,
        expectedChannelLogin: String?,
    ): Boolean = activeChannelId() == expectedChannelId &&
            activeChannelLogin().equals(expectedChannelLogin, ignoreCase = true) &&
            chatUsernameRecommendationsEnabled && chatUserPresenceAutocompleteActive

    private fun markMissingChatUserAvatars(
        requested: List<ChatUserSuggestion>,
        resolved: List<com.github.andreyasadchy.xtra.model.helix.user.User>,
    ) {
        val resolvedIds = resolved.mapNotNull { it.id?.takeIf(String::isNotBlank) }.toSet()
        val resolvedLogins = resolved.mapNotNull { it.login?.trim()?.lowercase(Locale.ROOT) }.toSet()
        synchronized(chatUserRecords) {
            requested.filter { it.login.lowercase(Locale.ROOT) in chatUserRecords }.forEach { user ->
                val resolvedUser = if (!user.userId.isNullOrBlank()) {
                    user.userId in resolvedIds
                } else {
                    user.login.lowercase(Locale.ROOT) in resolvedLogins
                }
                if (!resolvedUser) chatUserAvatarCache.putIfAbsent(chatUserAvatarKey(user), null)
            }
        }
    }

    private fun updateChatUserAvatars(users: List<com.github.andreyasadchy.xtra.model.helix.user.User>) {
        var changed = false
        synchronized(chatUserRecords) {
            val activeAvatarKeys = activeChatUserAvatarKeys(chatUserRecords.values)
            users.forEach { user ->
                val loginKey = user.login?.trim()?.lowercase(Locale.ROOT)
                val imageUrl = user.profileImageURL?.takeIf(String::isNotBlank)
                user.id?.takeIf(String::isNotBlank)?.let { id ->
                    if ("id:$id" in activeAvatarKeys) chatUserAvatarCache["id:$id"] = imageUrl
                }
                loginKey?.let { login ->
                    if ("login:$login" in activeAvatarKeys) chatUserAvatarCache["login:$login"] = imageUrl
                }
            }
            chatUserRecords.forEach { (key, current) ->
                val imageUrl = chatUserAvatarCache[chatUserAvatarKey(current)] ?: return@forEach
                if (imageUrl != current.profileImageUrl) {
                    chatUserRecords[key] = current.copy(profileImageUrl = imageUrl)
                    changed = true
                }
            }
            if (changed) _chatUserSuggestions.value = chatUserRecords.values.toList()
        }
    }

    private fun chatUserAvatarKey(user: ChatUserSuggestion): String =
        user.userId?.takeIf(String::isNotBlank)?.let { "id:$it" }
            ?: "login:${user.login.lowercase(Locale.ROOT)}"

    private fun cachedChatUserAvatar(userId: String?, login: String): String? =
        userId?.takeIf(String::isNotBlank)?.let { chatUserAvatarCache["id:$it"] }
            ?: chatUserAvatarCache["login:${login.lowercase(Locale.ROOT)}"]

    private fun activeChatUserAvatarKeys(users: Collection<ChatUserSuggestion>): Set<String> =
        buildSet(users.size * 2) {
            users.forEach { user ->
                user.userId?.takeIf(String::isNotBlank)?.let { add("id:$it") }
                add("login:${user.login.lowercase(Locale.ROOT)}")
            }
        }

    fun clearChatUserSuggestions() {
        chatUserAvatarLoadJob?.cancel()
        chatUserAvatarLoadJob = null
        synchronized(chatUserRecords) {
            chatUserRecords.clear()
            chatUserSuggestionAggregator.clear()
            recordedChatUserMessageIds.clear()
            chatUserAvatarCache.clear()
            chatUserPresence = emptyList()
            requestedChatUserAvatarKeys = emptySet()
            chatUserPresenceLoadedAtMillis = 0L
            latestV2ChatMessages = emptyList()
            hasV2ChatUserTimeline = false
            chatUserAvatarGeneration++
            chatUserSequence = 0L
            _chatUserSuggestions.value = emptyList()
        }
    }

    fun setChatUsernameRecommendationsEnabled(enabled: Boolean) {
        if (chatUsernameRecommendationsEnabled == enabled) return
        chatUsernameRecommendationsEnabled = enabled
        if (enabled) {
            if (chatUserPresenceAutocompleteActive) startChatUserPresenceRefresh()
        } else {
            clearChatUserSuggestions()
            if (isStarted()) startChatUserPresenceRefresh()
        }
    }

    fun setChatUsernameAutocompleteActive(active: Boolean, visibleUsers: List<ChatUserSuggestion> = emptyList()) {
        val requested = if (active) visibleUsers.mapTo(HashSet(), ::chatUserAvatarKey) else emptySet()
        synchronized(chatUserRecords) {
            if (requestedChatUserAvatarKeys != requested) {
                requestedChatUserAvatarKeys = requested
                chatUserAvatarGeneration++
            }
        }
        if (chatUserPresenceAutocompleteActive == active) {
            if (active && chatUserPresenceRefreshJob?.isActive != true) {
                startChatUserPresenceRefresh()
            }
            if (active) scheduleChatUserAvatarLoad()
            return
        }
        chatUserPresenceAutocompleteActive = active
        if (active) {
            startChatUserPresenceRefresh()
            scheduleChatUserAvatarLoad()
        } else {
            chatUserAvatarLoadJob?.cancel()
            chatUserAvatarLoadJob = null
        }
    }

    private companion object {
        private const val MAX_CHAT_USER_AVATARS = 100
        private const val CHAT_USER_PRESENCE_CACHE_TTL_MILLIS = 5 * 60_000L
        private const val CHAT_USER_PRESENCE_REFRESH_INTERVAL_MILLIS = 60_000L
    }
}
