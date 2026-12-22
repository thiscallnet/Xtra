package com.github.andreyasadchy.xtra.ui.main

import android.content.Context
import android.content.SharedPreferences
import com.github.andreyasadchy.xtra.repository.NotificationsRepository
import android.util.Log
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.HelixRateLimit
import com.github.andreyasadchy.xtra.repository.NotificationUserSyncResult
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val LIVE_NOTIFICATION_FOLLOW_SYNC_INTERVAL_MS = 6 * 60 * 60 * 1000L
internal const val LIVE_NOTIFICATION_FOLLOW_SYNC_RETRY_INTERVAL_MS = 30 * 60 * 1000L

/**
 * Runs one notification reconciliation against the durable Room-backed queue.
 *
 * Both WorkManager and the opportunistic EventSub engine use this class so they cannot
 * race while updating the live-state and pending-event tables.
 */
class LiveNotificationMonitor(
    context: Context,
    private val repository: NotificationsRepository = (context.applicationContext as XtraApp).xtraModule.notificationsRepository,
    private val prefs: SharedPreferences = context.applicationContext.prefs(),
) {

    private val context = context.applicationContext
    private val notifier = LiveNotificationNotifier(this.context)
    private val watchStreakNotifier = WatchStreakReminderNotifier(this.context)
    private val xtraApp = this.context as XtraApp

    // Only positive, fresh observations enter here. A page is never a full offline snapshot.
    internal suspend fun observed(streams: List<Stream>) = deliveryMutex.withLock {
        if (!prefs.getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false) ||
            !prefs.getBoolean(C.LIVE_NOTIFICATION_BASELINE_INITIALIZED, false) ||
            LiveNotificationScheduler.normalizeMode(prefs.getString(C.LIVE_NOTIFICATIONS_MODE, null)) ==
                C.LIVE_NOTIFICATIONS_MODE_BATTERY || !notifier.canPostNotifications()
        ) return@withLock
        repository.enqueueObservedStreams(streams)
        if (prefs.getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false)) notifier.deliverPending(repository)
    }

    suspend fun poll(
        baselineOnly: Boolean = false,
        skipIds: Set<String> = emptySet(),
        onHelixRateLimit: ((HelixRateLimit) -> Unit)? = null,
    ): PollResult = pollMutex.withLock {
        val liveNotificationsEnabled = prefs.getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false)
        val watchStreakProtectionEnabled = prefs.getBoolean(C.WATCH_STREAK_PROTECTION_ENABLED, false)
        if (!liveNotificationsEnabled && !watchStreakProtectionEnabled) {
            repository.clearPendingNotificationEvents()
            notifier.cancelLiveNotifications()
            return@withLock PollResult(0, 0, "notifications_disabled")
        }
        val liveNotificationsAllowed = liveNotificationsEnabled && notifier.canPostNotifications()
        val watchStreakProtectionAllowed = watchStreakProtectionEnabled && watchStreakNotifier.canPostNotifications()
        if (!liveNotificationsAllowed && !watchStreakProtectionAllowed) {
            if (liveNotificationsEnabled) {
                repository.clearPendingNotificationEvents()
                notifier.cancelLiveNotifications()
            }
            return@withLock PollResult(0, 0, "notifications_blocked")
        }

        val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(context, true)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(context)
        var delivered = 0
        var channelCount = 0
        var apiUsed = "none"

        if (liveNotificationsAllowed) {
            val useLocalFollows = (prefs.getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0) != 0
            if (!useLocalFollows && shouldSyncNotificationUsers()) {
                prefs.edit { putLong(C.LIVE_NOTIFICATION_LAST_SYNC_ATTEMPT, System.currentTimeMillis()) }
                try {
                    val syncResult = repository.syncNotificationUsers(
                        networkLibrary = networkLibrary,
                        gqlHeaders = gqlHeaders,
                        helixHeaders = helixHeaders,
                        userId = context.tokenPrefs().getString(C.USER_ID, null),
                    )
                    if (syncResult == NotificationUserSyncResult.SUCCESS) {
                        prefs.edit { putLong(C.LIVE_NOTIFICATION_LAST_SYNC_SUCCESS, System.currentTimeMillis()) }
                    } else {
                        Log.w(TAG, "Notification preference enrichment was transient; retained previous channel IDs")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Notification preference sync failed; retaining the previous channel IDs", e)
                }
            }

            val effectiveBaselineOnly = baselineOnly &&
                !prefs.getBoolean(C.LIVE_NOTIFICATION_BASELINE_INITIALIZED, false)
            val lookupFailure = try {
                repository.getNewStreams(
                    networkLibrary = networkLibrary,
                    gqlHeaders = gqlHeaders,
                    helixHeaders = helixHeaders,
                    includeFollowedStreams = false,
                    skipIds = skipIds,
                    preferHelix = gqlHeaders[C.HEADER_TOKEN].isNullOrBlank(),
                    enqueueNotificationEvents = !effectiveBaselineOnly,
                    onHelixRateLimit = onHelixRateLimit,
                    onApiUsed = { apiUsed = it },
                )
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed lookup must not strand previously committed or partially loaded alerts.
                e
            }
            deliveryMutex.withLock {
                if (!prefs.getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false) || !notifier.canPostNotifications()) {
                    repository.clearPendingNotificationEvents()
                    notifier.cancelLiveNotifications()
                } else {
                    delivered = notifier.deliverPending(repository)
                    if (lookupFailure == null && apiUsed != "none" &&
                        !prefs.getBoolean(C.LIVE_NOTIFICATION_BASELINE_INITIALIZED, false)
                    ) {
                        prefs.edit { putBoolean(C.LIVE_NOTIFICATION_BASELINE_INITIALIZED, true) }
                    }
                }
            }
            lookupFailure?.let { throw it }
            channelCount = repository.getNotificationUserIds().size
            prefs.edit { putInt(C.LIVE_NOTIFICATION_CACHED_CHANNEL_COUNT, channelCount) }
        }

        var streakDelivered = 0
        if (watchStreakProtectionAllowed) {
            val minimumStreak = prefs.getString(C.WATCH_STREAK_MINIMUM, null)?.toIntOrNull()
                ?: runCatching { prefs.getInt(C.WATCH_STREAK_MINIMUM, 1) }.getOrDefault(1)
            try {
                val reminders = xtraApp.xtraModule.watchStreakReminderRepository.poll(minimumStreak)
                streakDelivered = watchStreakNotifier.deliver(reminders.reminders)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Watch streak protection poll failed; live notifications remain available", e)
            }
        }
        PollResult(delivered, channelCount, apiUsed, streakDelivered)
    }

    internal fun nextNotificationUserSyncDelayMs(now: Long = System.currentTimeMillis()): Long {
        val useLocalFollows = (prefs.getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0) != 0
        if (useLocalFollows) return NO_CHANNELS_RECONCILE_INTERVAL_MS
        return nextNotificationUserSyncDelayMs(
            lastSuccessMs = prefs.getLong(C.LIVE_NOTIFICATION_LAST_SYNC_SUCCESS, 0L),
            lastAttemptMs = prefs.getLong(C.LIVE_NOTIFICATION_LAST_SYNC_ATTEMPT, 0L),
            nowMs = now,
        )
    }

    private fun shouldSyncNotificationUsers(): Boolean = shouldSyncNotificationUsers(System.currentTimeMillis())

    private fun shouldSyncNotificationUsers(now: Long): Boolean {
        val lastSuccess = prefs.getLong(C.LIVE_NOTIFICATION_LAST_SYNC_SUCCESS, 0L)
        val lastAttempt = prefs.getLong(C.LIVE_NOTIFICATION_LAST_SYNC_ATTEMPT, 0L)
        return nextNotificationUserSyncDelayMs(lastSuccess, lastAttempt, now) == 0L
    }

    data class PollResult(
        val delivered: Int,
        val channelCount: Int,
        val api: String,
        val streakDelivered: Int = 0,
    )

    companion object {
        private const val TAG = "LiveNotificationMonitor"
        // A slow network poll must never delay an independent live observation.
        private val pollMutex = Mutex()
        private val deliveryMutex = Mutex()
    }
}

internal fun nextNotificationUserSyncDelayMs(
    lastSuccessMs: Long,
    lastAttemptMs: Long,
    nowMs: Long,
): Long {
    val successDeadline = if (lastSuccessMs > 0L) {
        lastSuccessMs + LIVE_NOTIFICATION_FOLLOW_SYNC_INTERVAL_MS
    } else {
        nowMs
    }
    val attemptDeadline = if (lastAttemptMs > 0L) {
        lastAttemptMs + LIVE_NOTIFICATION_FOLLOW_SYNC_RETRY_INTERVAL_MS
    } else {
        nowMs
    }
    return (maxOf(nowMs, successDeadline, attemptDeadline) - nowMs).coerceAtLeast(0L)
}
