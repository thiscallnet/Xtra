package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.ShownNotificationsDao
import com.github.andreyasadchy.xtra.model.notificationEventFromStream
import com.github.andreyasadchy.xtra.model.ShownNotification
import com.github.andreyasadchy.xtra.model.ui.Stream
import kotlin.time.Instant

/**
 * Decides which live streams should become notifications and persists the decision.
 *
 * This deliberately sits between fetching and notification delivery so the decision can be
 * exercised without constructing the Android service or Twitch clients.
 */
internal class LiveNotificationDeduplicator(
    private val shownNotificationsDao: ShownNotificationsDao,
) {

    fun processStreams(streams: List<Stream>, enqueue: Boolean): List<Stream> {
        val liveStreams = streams.distinctBy { it.channelId ?: it.id }
        // Only skip committed IDs from this poll. Concurrent misses still compete in claim().
        val seen = if (liveStreams.size > 1) {
            liveStreams.asSequence()
                .mapNotNull { it.id?.takeIf(String::isNotBlank) }
                .chunked(900)
                .flatMap { shownNotificationsDao.seenStreamIds(it) }
                .toHashSet()
        } else {
            emptySet()
        }
        return liveStreams.mapNotNull { stream ->
            val channelId = stream.channelId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            // Live stream loaders reject incomplete payloads before this point. A Twitch stream
            // ID is required because channel/start time cannot safely identify a broadcast.
            val streamId = stream.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (streamId in seen) return@mapNotNull null
            val startedAt = stream.startedAtMillis() ?: return@mapNotNull null
            val item = ShownNotification(channelId = channelId, streamId = streamId, startedAt = startedAt)
            val event = if (enqueue) {
                notificationEventFromStream(stream, startedAt) ?: return@mapNotNull null
            } else null
            stream.takeIf { shownNotificationsDao.claim(item, event) }
        }
    }

    private fun Stream.startedAtMillis(): Long? = createdAt
        ?.takeIf { it.isNotBlank() }
        ?.let { Instant.parseOrNull(it)?.toEpochMilliseconds() }
        ?.takeIf { it > 0 }
}
