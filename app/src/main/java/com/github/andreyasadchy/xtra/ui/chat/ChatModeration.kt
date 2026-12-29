package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.util.Log
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.auth.AuthSessionStore
import com.github.andreyasadchy.xtra.repository.loadChatViewerRole
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val MODERATOR_ROLE_MAX_AGE_MS = 60_000L
private const val MODERATOR_ROLE_PROBE_RETRY_DELAY_MS = 5_000L
private const val MODERATOR_REASON_MAX_LENGTH = 500
private val MODERATOR_TIMEOUT_DURATIONS = setOf("10s", "1m", "10m", "1h", "1d")

internal class ChatModeration(
    private val applicationContext: Context,
    private val graphQLRepository: GraphQLRepository,
    private val scope: CoroutineScope,
    private val isWritableLiveChat: () -> Boolean,
) {
    private data class ModeratorRoleContext(
        val channelId: String,
        val channelLogin: String,
        val viewerId: String,
        val viewerLogin: String,
        val generation: Long,
    )

    private val authSessionStore = AuthSessionStore(applicationContext.prefs(), applicationContext.tokenPrefs())
    private val _viewerRoleInChannel = MutableStateFlow(ChatViewerRoleSnapshot())
    val viewerRoleInChannel: StateFlow<ChatViewerRoleSnapshot> = _viewerRoleInChannel
    private val moderatorRoleProbeMutex = Mutex()
    private var moderatorRoleProbeJob: Job? = null
    private var moderatorRoleExpiryJob: Job? = null
    private var moderatorRoleLastAttemptAtMs = 0L
    private var moderatorRoleContext: ModeratorRoleContext? = null
    private var moderatorRoleContextGeneration = 0L

    fun requestCurrentChatViewerRoleVerification(
        channelId: String?,
        channelLogin: String?,
        moderationAllowed: Boolean,
        force: Boolean = false,
    ) {
        val context = resolveModeratorRoleContext(channelId, channelLogin, moderationAllowed) ?: return
        val snapshot = _viewerRoleInChannel.value
        val age = System.currentTimeMillis() - snapshot.observedAtMs
        val isFresh = snapshot.channelId == context.channelId &&
            snapshot.channelLogin == context.channelLogin && snapshot.viewerId == context.viewerId &&
            snapshot.viewerLogin == context.viewerLogin && snapshot.sessionGeneration == context.generation &&
            age in 0..MODERATOR_ROLE_MAX_AGE_MS && snapshot.role != ChatViewerRole.UNKNOWN
        if (!force && isFresh) return
        if (moderatorRoleProbeJob?.isActive == true) return
        if (!force && System.currentTimeMillis() - moderatorRoleLastAttemptAtMs < MODERATOR_ROLE_PROBE_RETRY_DELAY_MS) return
        _viewerRoleInChannel.value = _viewerRoleInChannel.value.copy(
            observedAtMs = System.currentTimeMillis(),
            verificationInProgress = true,
            verificationFailed = false,
        )
        moderatorRoleProbeJob = scope.launch {
            verifyCurrentChatViewerRole(context, force)
        }
    }

    private fun resolveModeratorRoleContext(
        channelId: String?,
        channelLogin: String?,
        moderationAllowed: Boolean,
    ): ModeratorRoleContext? {
        if (!moderationAllowed || !isWritableLiveChat()) {
            if (moderatorRoleContext != null) resetViewerRoleForSessionChange()
            return null
        }
        val expectedChannelId = channelId?.takeIf(String::isNotBlank) ?: return null
        val expectedChannelLogin = channelLogin?.trim()?.takeIf(String::isNotBlank) ?: return null
        val viewerId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
            ?.takeIf(String::isNotBlank) ?: return null
        val viewerLogin = applicationContext.tokenPrefs().getString(C.USERNAME, null)
            ?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return null
        if (authSessionStore.readPrivateGqlCredential()?.userId != viewerId ||
            TwitchApiHelper.getWebGQLHeaders(applicationContext, includeToken = true)[C.HEADER_TOKEN].isNullOrBlank()
        ) return null

        val current = moderatorRoleContext
        if (current != null && current.channelId == expectedChannelId &&
            current.channelLogin.equals(expectedChannelLogin, ignoreCase = true) &&
            current.viewerId == viewerId && current.viewerLogin == viewerLogin
        ) return current

        moderatorRoleProbeJob?.cancel()
        moderatorRoleProbeJob = null
        moderatorRoleExpiryJob?.cancel()
        moderatorRoleExpiryJob = null
        moderatorRoleLastAttemptAtMs = 0L
        val context = ModeratorRoleContext(
            channelId = expectedChannelId,
            channelLogin = expectedChannelLogin,
            viewerId = viewerId,
            viewerLogin = viewerLogin,
            generation = ++moderatorRoleContextGeneration,
        )
        moderatorRoleContext = context
        _viewerRoleInChannel.value = ChatViewerRoleSnapshot(
            channelId = context.channelId,
            channelLogin = context.channelLogin,
            viewerId = context.viewerId,
            viewerLogin = context.viewerLogin,
            sessionGeneration = context.generation,
            verificationInProgress = false,
        )
        return context
    }

    private suspend fun verifyCurrentChatViewerRole(
        context: ModeratorRoleContext,
        force: Boolean,
    ): ChatViewerRole? = moderatorRoleProbeMutex.withLock {
        if (!moderatorRoleContextStillCurrent(context)) return@withLock null
        val previous = _viewerRoleInChannel.value
        val previousAge = System.currentTimeMillis() - previous.observedAtMs
        val previousIsFresh = previous.channelId == context.channelId &&
            previous.channelLogin == context.channelLogin && previous.viewerId == context.viewerId &&
            previous.viewerLogin == context.viewerLogin && previous.sessionGeneration == context.generation &&
            previousAge in 0..MODERATOR_ROLE_MAX_AGE_MS && previous.role != ChatViewerRole.UNKNOWN
        if (!force && previousIsFresh) return@withLock previous.role

        moderatorRoleLastAttemptAtMs = System.currentTimeMillis()
        try {
            val roleData = graphQLRepository.loadChatViewerRole(
                networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                headers = TwitchApiHelper.getWebGQLHeaders(applicationContext, includeToken = true),
                viewerId = context.viewerId,
                channelId = context.channelId,
                channelLogin = context.channelLogin,
            )
            if (!moderatorRoleContextStillCurrent(context)) return@withLock null
            val role = when {
                roleData.isBroadcaster -> ChatViewerRole.BROADCASTER
                roleData.isModerator -> ChatViewerRole.MODERATOR
                else -> ChatViewerRole.VIEWER
            }
            if (BuildConfig.DEBUG) Log.d("ModeratorRole", "Channel role verified: $role")
            publishVerifiedViewerRole(context, role)
            role
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            markViewerRoleVerificationFailed(context)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (error: Exception) {
            Log.w("ModeratorRole", "Channel role lookup failed (${error.javaClass.simpleName})")
            markViewerRoleVerificationFailed(context)
            null
        }
    }

    private fun moderatorRoleContextStillCurrent(context: ModeratorRoleContext): Boolean =
        isWritableLiveChat() && moderatorRoleContext == context &&
            applicationContext.tokenPrefs().getString(C.USER_ID, null) == context.viewerId &&
            applicationContext.tokenPrefs().getString(C.USERNAME, null)?.trim()
                ?.equals(context.viewerLogin, ignoreCase = true) == true &&
            authSessionStore.readPrivateGqlCredential()?.userId == context.viewerId &&
            !TwitchApiHelper.getWebGQLHeaders(applicationContext, includeToken = true)[C.HEADER_TOKEN].isNullOrBlank()

    private fun publishVerifiedViewerRole(context: ModeratorRoleContext, role: ChatViewerRole) {
        val snapshot = ChatViewerRoleSnapshot(
            channelId = context.channelId,
            channelLogin = context.channelLogin,
            viewerId = context.viewerId,
            viewerLogin = context.viewerLogin,
            role = role,
            observedAtMs = System.currentTimeMillis(),
            sessionGeneration = context.generation,
        )
        _viewerRoleInChannel.value = snapshot
        moderatorRoleExpiryJob?.cancel()
        moderatorRoleExpiryJob = scope.launch {
            delay(MODERATOR_ROLE_MAX_AGE_MS)
            if (_viewerRoleInChannel.value == snapshot) clearViewerRole()
        }
    }

    private fun markViewerRoleVerificationFailed(context: ModeratorRoleContext) {
        if (!moderatorRoleContextStillCurrent(context)) return
        moderatorRoleExpiryJob?.cancel()
        moderatorRoleExpiryJob = null
        _viewerRoleInChannel.value = ChatViewerRoleSnapshot(
            channelId = context.channelId,
            channelLogin = context.channelLogin,
            viewerId = context.viewerId,
            viewerLogin = context.viewerLogin,
            observedAtMs = System.currentTimeMillis(),
            sessionGeneration = context.generation,
            verificationInProgress = false,
            verificationFailed = true,
        )
    }

    private fun clearViewerRole() {
        moderatorRoleExpiryJob?.cancel()
        moderatorRoleExpiryJob = null
        _viewerRoleInChannel.value = ChatViewerRoleSnapshot()
    }

    fun resetViewerRoleForSessionChange() {
        moderatorRoleProbeJob?.cancel()
        moderatorRoleProbeJob = null
        moderatorRoleLastAttemptAtMs = 0L
        moderatorRoleContext = null
        moderatorRoleContextGeneration++
        clearViewerRole()
    }

    fun hasCurrentModeratorRole(channelId: String?, channelLogin: String?, moderationAllowed: Boolean): Boolean {
        val context = resolveModeratorRoleContext(channelId, channelLogin, moderationAllowed) ?: return false
        val channel = currentModeratorChannelId(context)
        if (channel == null) requestCurrentChatViewerRoleVerification(channelId, channelLogin, moderationAllowed)
        return channel != null
    }

    private fun currentModeratorChannelId(context: ModeratorRoleContext): String? {
        if (!moderatorRoleContextStillCurrent(context)) return null
        val role = _viewerRoleInChannel.value
        val age = System.currentTimeMillis() - role.observedAtMs
        if (role.channelId != context.channelId || role.channelLogin != context.channelLogin ||
            role.viewerId != context.viewerId || role.viewerLogin != context.viewerLogin ||
            role.sessionGeneration != context.generation || age !in 0..MODERATOR_ROLE_MAX_AGE_MS ||
            role.role !in setOf(ChatViewerRole.MODERATOR, ChatViewerRole.BROADCASTER)
        ) return null
        return context.channelId
    }

    suspend fun performModeratorAction(
        request: ChatModeratorActionRequest,
        channelId: String?,
        channelLogin: String?,
        moderationAllowed: Boolean,
    ): ChatModeratorActionResult {
        val context = resolveModeratorRoleContext(channelId, channelLogin, moderationAllowed)
            ?: return ChatModeratorActionResult.Failure(
                applicationContext.getString(R.string.chat_command_moderator_required),
            )
        val verifiedRole = verifyCurrentChatViewerRole(context, force = true)
        if (verifiedRole !in setOf(ChatViewerRole.MODERATOR, ChatViewerRole.BROADCASTER)) {
            return ChatModeratorActionResult.Failure(
                applicationContext.getString(R.string.chat_command_moderator_required),
            )
        }
        val verifiedChannelId = currentModeratorChannelId(context)
            ?: return ChatModeratorActionResult.Failure(
                applicationContext.getString(R.string.chat_command_moderator_required),
            )
        val targetLogin = request.targetLogin.trim().removePrefix("@").lowercase(Locale.ROOT)
        if (!targetLogin.matches(Regex("[a-z0-9_]{1,25}"))) {
            return ChatModeratorActionResult.Failure("Enter a valid Twitch username.")
        }
        val duration = request.duration?.takeIf { it in MODERATOR_TIMEOUT_DURATIONS }
        if (request.action == ChatModeratorAction.TIMEOUT && duration == null) {
            return ChatModeratorActionResult.Failure("Choose a supported timeout duration.")
        }
        val reason = request.reason?.trim()?.takeIf(String::isNotEmpty)
        if (reason != null && reason.length > MODERATOR_REASON_MAX_LENGTH) {
            return ChatModeratorActionResult.Failure("Reason must be 500 characters or fewer.")
        }
        if (currentModeratorChannelId(context) != verifiedChannelId) {
            return ChatModeratorActionResult.Failure(
                applicationContext.getString(R.string.chat_command_moderator_required),
            )
        }
        val headers = TwitchApiHelper.getWebGQLHeaders(applicationContext, includeToken = true)
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
            return ChatModeratorActionResult.Failure("Sign in to Twitch in Xtra before using moderator tools.")
        }
        return try {
            val response = when (request.action) {
                ChatModeratorAction.BAN -> graphQLRepository.banUser(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    verifiedChannelId,
                    targetLogin,
                    reason = reason,
                )
                ChatModeratorAction.TIMEOUT -> graphQLRepository.banUser(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    verifiedChannelId,
                    targetLogin,
                    duration = duration,
                    reason = reason,
                )
                ChatModeratorAction.REMOVE -> graphQLRepository.unbanUser(
                    applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    verifiedChannelId,
                    targetLogin,
                )
            }
            val gqlErrors = response.errors.orEmpty()
            if (gqlErrors.isEmpty()) {
                ChatModeratorActionResult.Success
            } else {
                val message = gqlErrors
                    .mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
                    .joinToString(" ")
                    .take(500)
                    .takeIf(String::isNotBlank)
                    ?: applicationContext.getString(R.string.moderator_action_rejected)
                ChatModeratorActionResult.Failure(message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ChatModeratorActionResult.Failure("Twitch could not complete the moderator action. Try again.")
        }
    }
}
