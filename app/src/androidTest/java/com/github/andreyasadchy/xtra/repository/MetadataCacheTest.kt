package com.github.andreyasadchy.xtra.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.gql.Error
import com.github.andreyasadchy.xtra.model.gql.stream.StreamsResponse
import com.github.andreyasadchy.xtra.model.helix.channel.ChannelInformation
import com.github.andreyasadchy.xtra.model.helix.chat.ChatSettings
import com.github.andreyasadchy.xtra.model.helix.user.BlockedUser
import com.github.andreyasadchy.xtra.model.helix.user.User as HelixUser
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.Tag
import com.github.andreyasadchy.xtra.model.ui.UpcomingStream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchNotification
import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchNotificationAction
import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchUserSummary
import com.github.andreyasadchy.xtra.model.twitchinbox.WhisperThread
import com.github.andreyasadchy.xtra.model.twitchinbox.WhisperThreadPage
import com.github.andreyasadchy.xtra.model.twitchinbox.TwitchNotificationPage
import java.time.Instant
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MetadataCacheTest {

    private val database = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext,
        AppDatabase::class.java,
    ).build()
    private val cache = MetadataCache(database, Json { ignoreUnknownKeys = true })

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun replacementsSkipPointReadsButAppendsStillLoadTheirPage() = runBlocking {
        val reads = AtomicInteger()
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).setQueryCallback({ sql, _ ->
            if (sql.startsWith("SELECT * FROM metadata_cache WHERE kind = ? AND cacheKey = ?")) {
                reads.incrementAndGet()
            }
        }, Executor { it.run() }).build()
        try {
            val store = MetadataCache(db, Json { ignoreUnknownKeys = true })
            val notifications = TwitchNotificationPage(emptyList(), null, false, 0)
            val whispers = WhisperThreadPage(emptyList(), null, false, 0)
            val menu = RecommendationResult(
                listOf(Stream(channelId = "42")), RecommendationSource.FALLBACK, RecommendationAuthMode.ANONYMOUS,
            )
            suspend fun replaceAll(index: Int) {
                store.writeTeam("team", TeamMetadataCacheSnapshot("Team", null, null, null, index, null, null))
                store.writeMenuRecommendations("menu", menu)
                store.writeNotifications("account", notifications)
                store.writeWhisperThreads("account", whispers)
                store.writeDrops("account", DropsCacheSnapshot())
            }
            replaceAll(0)
            reads.set(0)
            repeat(24) { replaceAll(it + 1) }
            assertEquals(0, reads.get())
            assertEquals(24, store.readTeam("team")?.snapshot?.memberCount)
            assertEquals("42", store.readMenuRecommendations("menu")?.streams?.single()?.channelId)
            assertEquals(DropsCacheSnapshot(), store.readDrops("account"))
            assertEquals(3, reads.get())

            reads.set(0)
            store.writeNotifications("account", notifications, replace = false)
            store.writeWhisperThreads("account", whispers, replace = false)
            assertEquals(2, reads.get())
        } finally {
            db.close()
        }
    }

    @Test
    fun failedFallbackPreservesMenuCardsAndValidEmptyClearsThem() = runBlocking {
        val auth = RecommendationAuthMode.ANONYMOUS
        val saved = RecommendationResult(listOf(Stream(channelId = "99")), RecommendationSource.FALLBACK, auth)
        val empty = StreamsResponse.Data(StreamsResponse.Streams(emptyList()))
        val errors = listOf(Error("Unavailable"))
        fun partial(id: String, preview: String?) = StreamsResponse(
            errors, StreamsResponse.Data(StreamsResponse.Streams(listOf(
                StreamsResponse.Item(StreamsResponse.Stream(
                    broadcaster = StreamsResponse.User(id = id, profileImageURL = "avatar"),
                    previewImageURL = preview,
                )),
            ))),
        )
        val failures = listOf(
            StreamsResponse(errors), StreamsResponse(errors, empty), StreamsResponse(),
            partial("11", null), partial("10", "thumbnail"),
        )
        for (menu in RecommendationMenu.entries) {
            val key = "${menu.name}:ANONYMOUS:guest"
            cache.writeMenuRecommendations(key, saved)
            var visible = requireNotNull(cache.readMenuRecommendations(key)).streams
            suspend fun refresh(response: StreamsResponse, cached: List<Stream>?) {
                val fallback = response.recommendationStreams(setOf("10"), 12)
                val result = resolveRecommendations(
                    cached, fallback, setOf("10"), 12, auth, cached?.let { RecommendationSource.FALLBACK },
                )
                if (!result.isFailure) visible = result.streams
                cache.writeMenuRecommendations(key, result)
            }
            val excluded = listOf(Stream(channelId = "10"))
            for (cached in listOf(null, excluded)) {
                for (response in failures) {
                    refresh(response, cached)
                    assertEquals("99", visible.single().channelId)
                    assertEquals("99", cache.readMenuRecommendations(key)?.streams?.single()?.channelId)
                }
            }
            refresh(partial("11", "thumbnail"), excluded)
            assertEquals("11", visible.single().channelId)
            assertEquals("11", cache.readMenuRecommendations(key)?.streams?.single()?.channelId)
            refresh(StreamsResponse(data = empty), excluded)
            assertTrue(visible.isEmpty())
            assertTrue(requireNotNull(cache.readMenuRecommendations(key)).streams.isEmpty())
        }
    }

    @Test
    fun menuSnapshotsRespectFreshnessFailuresAndEmptyResults() = runBlocking {
        var now = System.currentTimeMillis()
        val store = MetadataCache(database, Json, clockMs = { now })
        val result = RecommendationResult(
            listOf(Stream(id = "stream", channelId = "99", title = "Live")),
            RecommendationSource.PERSONALIZED,
            RecommendationAuthMode.WEB,
        )
        val key = "OVERVIEW:WEB:42"
        store.writeMenuRecommendations(key, result)
        assertNull(store.readMenuRecommendations("OVERVIEW:WEB:43"))
        store.writeMenuRecommendations(key, result.copy(streams = emptyList(), isFailure = true))
        val snapshot = requireNotNull(store.readMenuRecommendations(key))
        assertEquals("99", snapshot.streams.single().channelId)
        assertEquals(result.source, snapshot.source)
        assertTrue(snapshot.isCacheHit)
        now += MetadataCachePolicy.ACCOUNT_BOOTSTRAP_MAX_AGE_MS
        store.writeMenuRecommendations(key, snapshot)
        now++
        assertNull(store.readMenuRecommendations(key))
        store.writeMenuRecommendations(key, result)
        store.writeMenuRecommendations(key, result.copy(streams = emptyList()))
        assertEquals(emptyList<Stream>(), store.readMenuRecommendations(key)?.streams)
    }

    @Test
    fun accountChannelAndGamePayloadsRoundTripThroughRoom() = runBlocking {
        val now = System.currentTimeMillis()
        cache.writeAccount(
            userId = "42",
            login = "Streamer",
            snapshot = AccountCacheSnapshot(
                user = HelixUser(id = "42", login = "Streamer", displayName = "Streamer", description = "Bio"),
                scopes = setOf("user:edit", "channel:manage:broadcast"),
                chatColor = "#123456",
                channel = ChannelInformation(broadcasterId = "42", title = "Live", tags = listOf("one")),
                chatSettings = ChatSettings(broadcasterId = "42", followerMode = true, followerModeDuration = 10),
                blockedUsers = listOf(BlockedUser(id = "9", login = "blocked", displayName = "Blocked")),
                blockedUsersCursor = "next",
            ),
            nowMs = now,
            scopesValidated = true,
            chatColorValidated = true,
            channelValidated = true,
            chatSettingsValidated = true,
            blockedUsersValidated = true,
        )

        val account = cache.readAccount(null, "STREAMER")
        assertNotNull(account)
        assertEquals("Bio", account?.user?.description)
        assertEquals(setOf("user:edit", "channel:manage:broadcast"), account?.scopes)
        assertEquals("Live", account?.channel?.title)
        assertEquals(true, account?.chatSettings?.followerMode)
        assertEquals("next", account?.blockedUsersCursor)

        cache.writeChannel(
            channelId = "99",
            login = "Channel",
            snapshot = ChannelPageCacheSnapshot(
                user = User(id = "99", login = "Channel", name = "Channel"),
                stream = Stream(id = "stream", channelId = "99", title = "Title"),
            ),
            nowMs = now,
        )
        assertEquals("Title", cache.readChannel(null, "channel")?.stream?.title)

        cache.writeGame(
            gameId = "7",
            slug = "game-slug",
            name = "Game",
            snapshot = GamePageCacheSnapshot(
                Game(id = "7", slug = "game-slug", name = "Game", tags = listOf(Tag(id = "t", name = "Tag"))),
            ),
            nowMs = now,
        )
        assertEquals("Tag", cache.readGame(null, null, "game")?.game?.tags?.firstOrNull()?.name)
    }

    @Test
    fun followingOverviewPayloadRoundTripsThroughRoom() = runBlocking {
        val snapshot = FollowingOverviewCacheSnapshot(
            scheduleChannelIds = setOf("channel-1", "channel-2"),
            schedulesValidatedAt = System.currentTimeMillis(),
            recentVideos = listOf(
                Video(id = "video-1", channelName = "Channel", title = "Recent video"),
            ),
            upcomingStreams = listOf(
                UpcomingStream(
                    id = "channel-1:segment-1",
                    channelId = "channel-1",
                    channelLogin = "channel",
                    channelName = "Channel",
                    channelImageURL = "image",
                    title = "Upcoming stream",
                    gameName = "Game",
                    startTimeMillis = System.currentTimeMillis() + 60_000,
                    endTimeMillis = null,
                    isRecurring = false,
                ),
            ),
        )

        cache.writeFollowingOverview("42", snapshot)

        val cached = cache.readFollowingOverview("42")
        assertNotNull(cached)
        assertEquals(snapshot.recentVideos.single().id, cached?.recentVideos?.single()?.id)
        assertEquals(snapshot.recentVideos.single().channelName, cached?.recentVideos?.single()?.channelName)
        assertEquals(snapshot.recentVideos.single().title, cached?.recentVideos?.single()?.title)
        assertEquals(snapshot.upcomingStreams, cached?.upcomingStreams)

        cache.writeFollowingOverview("42", FollowingOverviewCacheSnapshot(), replaceUpcomingStreams = false)
        val preserved = cache.readFollowingOverview("42")
        assertEquals(snapshot.scheduleChannelIds, preserved?.scheduleChannelIds)
        assertEquals(snapshot.schedulesValidatedAt, preserved?.schedulesValidatedAt)
        val checkedAt = requireNotNull(snapshot.schedulesValidatedAt)
        val ids = snapshot.scheduleChannelIds
        assertEquals(checkedAt, preserved?.validScheduleTimestamp(ids, checkedAt + 99, 100))
        assertNull(preserved?.validScheduleTimestamp(ids, checkedAt + 100, 100))
        assertNull(preserved?.validScheduleTimestamp(ids, checkedAt - 1, 100))
        assertNull(preserved?.validScheduleTimestamp(ids - "channel-1", checkedAt, 100))
        val started = snapshot.upcomingStreams.single().copy(startTimeMillis = System.currentTimeMillis() - 1)
        cache.writeFollowingOverview("42", snapshot.copy(upcomingStreams = listOf(started)))
        assertNull(cache.readFollowingOverview("42")?.schedulesValidatedAt)

        cache.writeFollowingOverview(null, snapshot)

        val anonymousCached = cache.readFollowingOverview(null)
        assertNotNull(anonymousCached)
        assertEquals(snapshot.recentVideos.single().id, anonymousCached?.recentVideos?.single()?.id)
        assertEquals(snapshot.upcomingStreams, anonymousCached?.upcomingStreams)
    }

    @Test
    fun inboxPagesRoundTripAndStayIsolatedByAccount() = runBlocking {
        val notification = TwitchNotification(
            id = "notification-1",
            type = "SUBSCRIPTION",
            title = "A sub",
            body = "Someone subscribed",
            createdAt = Instant.parse("2026-08-29T10:00:00Z"),
            imageUrl = "image",
            isUnread = true,
            canDismiss = false,
            action = TwitchNotificationAction.Channel("channel-1", "channel", "Channel", "avatar"),
        )
        val whisper = WhisperThread(
            id = "thread-1",
            peer = TwitchUserSummary("peer-1", "peer", "Peer", "avatar"),
            lastMessage = null,
            unreadCount = 1,
            isUnread = true,
            updatedAt = Instant.parse("2026-08-29T10:00:00Z"),
        )

        cache.writeNotifications(
            userId = "account-1",
            page = TwitchNotificationPage(
                notifications = listOf(notification),
                nextCursor = "notifications-next",
                hasNextPage = true,
                unreadCount = 1,
            ),
        )
        cache.writeWhisperThreads(
            userId = "account-1",
            page = WhisperThreadPage(
                threads = listOf(whisper),
                nextCursor = "whispers-next",
                hasNextPage = true,
                unreadThreadCount = 1,
            ),
        )

        assertEquals(notification, cache.readNotifications("account-1")?.notifications?.single())
        assertEquals(whisper, cache.readWhisperThreads("account-1")?.threads?.single())
        assertEquals("notifications-next", cache.readNotifications("account-1")?.nextCursor)
        assertEquals("whispers-next", cache.readWhisperThreads("account-1")?.nextCursor)

        cache.writeNotifications(
            userId = "account-1",
            page = TwitchNotificationPage(
                notifications = listOf(notification.copy(id = "notification-2")),
                nextCursor = null,
                hasNextPage = false,
                unreadCount = 2,
            ),
            replace = false,
        )
        cache.writeWhisperThreads(
            userId = "account-1",
            page = WhisperThreadPage(
                threads = listOf(whisper.copy(id = "thread-2")),
                nextCursor = null,
                hasNextPage = false,
                unreadThreadCount = 2,
            ),
            replace = false,
        )
        cache.markNotificationsRead("account-1", listOf("notification-1"))
        cache.removeNotification("account-1", "notification-2")
        cache.markWhisperThreadRead("account-1", "thread-1")

        assertEquals(listOf("notification-1"), cache.readNotifications("account-1")?.notifications?.map { it.id })
        assertFalse(cache.readNotifications("account-1")?.notifications?.single()?.isUnread == true)
        assertEquals(1, cache.readNotifications("account-1")?.unreadCount)
        assertEquals(listOf("thread-1", "thread-2"), cache.readWhisperThreads("account-1")?.threads?.map { it.id })
        assertFalse(cache.readWhisperThreads("account-1")?.threads?.first()?.isUnread == true)
        assertNull(cache.readNotifications("account-2"))
        assertNull(cache.readWhisperThreads("account-2"))
    }

    @Test
    fun failedStreamFallbackKeepsLiveChannelInRoom() = runBlocking {
        val now = System.currentTimeMillis()
        val liveSnapshot = ChannelPageCacheSnapshot(
            user = User(id = "99", login = "channel", name = "Old name"),
            stream = Stream(id = "stream", channelId = "99", title = "Still live"),
        )
        cache.writeChannel(
            channelId = "99",
            login = "channel",
            snapshot = liveSnapshot,
            nowMs = now,
            streamValidated = true,
        )

        val resolution = resolveChannelFallback(
            cached = cache.readChannel("99", "channel"),
            streamResult = Result.failure(IllegalStateException("temporary failure")),
            userResult = Result.success(User(id = "99", login = "channel", name = "New name")),
        )
        assertTrue(resolution.shouldPersist)
        resolution.snapshot?.let { cache.writeChannel("99", "channel", it, now + 1) }

        val persisted = cache.readChannel("99", "channel")
        assertEquals("New name", persisted?.user?.name)
        assertEquals("stream", persisted?.stream?.id)
        assertEquals("Still live", persisted?.stream?.title)
    }

    @Test
    fun stableIdRejectsMismatchedAccountAliasAndSameIdAliasStillWorks() = runBlocking {
        val oldSnapshot = AccountCacheSnapshot(
            user = HelixUser(id = "old", login = "old-login", displayName = "Old"),
            scopes = setOf("old:scope"),
        )
        cache.writeAccount("old", "old-login", oldSnapshot)

        assertNull(cache.readAccount("new", "old-login"))
        assertNull(cache.readAccount(null, "old-login"))

        val currentSnapshot = AccountCacheSnapshot(
            user = HelixUser(id = "new", login = "new-login", displayName = "New"),
            scopes = setOf("new:scope"),
        )
        cache.writeAccount("new", "new-login", currentSnapshot)
        assertEquals("New", cache.readAccount("new", "new-login")?.user?.displayName)
        assertEquals("New", cache.readAccount(null, "new-login")?.user?.displayName)

        cache.writeAccount("new", "renamed-login", currentSnapshot)
        assertNull(cache.readAccount(null, "new-login"))
        assertEquals("New", cache.readAccount(null, "renamed-login")?.user?.displayName)
        assertNull(cache.readAccount(null, "old-login"))
    }

    @Test
    fun durableMetadataRetentionDoesNotMakeVolatileFieldsLookFresh() = runBlocking {
        val now = maxOf(
            MetadataCachePolicy.CURRENT_STREAM_BOOTSTRAP_MAX_AGE_MS,
            MetadataCachePolicy.FOLLOWER_COUNT_BOOTSTRAP_MAX_AGE_MS,
        ) + 1L
        val clockedCache = MetadataCache(
            database = database,
            json = Json { ignoreUnknownKeys = true },
            clockMs = { now },
        )
        clockedCache.writeChannel(
            channelId = "99",
            login = "channel",
            snapshot = ChannelPageCacheSnapshot(
                user = User(id = "99", login = "channel", name = "Channel", followerCount = 321),
                stream = Stream(
                    id = "stream",
                    channelId = "99",
                    title = "Still useful title",
                    viewerCount = 123,
                ),
            ),
            nowMs = 0L,
        )

        val snapshot = clockedCache.readChannel("99", "channel")
        assertEquals("Still useful title", snapshot?.stream?.title)
        assertNull(snapshot?.stream?.viewerCount)
        assertNull(snapshot?.user?.followerCount)
    }

    @Test
    fun partialFallbackWriteDoesNotRejuvenateChannelLiveState() = runBlocking {
        var nowMs = 0L
        val clockedCache = MetadataCache(
            database = database,
            json = Json { ignoreUnknownKeys = true },
            clockMs = { nowMs },
        )
        val original = ChannelPageCacheSnapshot(
            user = User(id = "99", login = "channel", name = "Old name", followerCount = 321),
            stream = Stream(
                id = "stream",
                channelId = "99",
                title = "Old title",
                viewerCount = 123,
            ),
        )
        clockedCache.writeChannel(
            channelId = "99",
            login = "channel",
            snapshot = original,
            nowMs = nowMs,
            streamValidated = true,
            followerCountValidated = true,
        )

        nowMs = MetadataCachePolicy.CURRENT_STREAM_BOOTSTRAP_MAX_AGE_MS - 1L
        clockedCache.writeChannel(
            channelId = "99",
            login = "channel",
            snapshot = ChannelPageCacheSnapshot(
                user = User(id = "99", login = "channel", name = "Fresh static name", followerCount = 321),
                stream = original.stream,
            ),
            nowMs = nowMs,
        )

        nowMs = MetadataCachePolicy.CURRENT_STREAM_BOOTSTRAP_MAX_AGE_MS + 1L
        val snapshot = clockedCache.readChannel("99", "channel")
        assertEquals("Fresh static name", snapshot?.user?.name)
        assertEquals("Old title", snapshot?.stream?.title)
        assertNull(snapshot?.stream?.viewerCount)
    }

    @Test
    fun partialAccountMutationsDoNotRejuvenateUntouchedComponents() = runBlocking {
        var nowMs = 0L
        val clockedCache = MetadataCache(
            database = database,
            json = Json { ignoreUnknownKeys = true },
            clockMs = { nowMs },
        )
        val original = AccountCacheSnapshot(
            user = HelixUser(id = "42", login = "streamer", displayName = "Streamer"),
            channel = ChannelInformation(
                broadcasterId = "42",
                title = "Old title",
                delay = 3,
                tags = listOf("old"),
            ),
            chatSettings = ChatSettings(
                broadcasterId = "42",
                followerMode = true,
                followerModeDuration = 10,
                slowMode = false,
                slowModeWaitTime = 30,
                subscriberMode = true,
                emoteMode = true,
                uniqueChatMode = true,
            ),
        )
        clockedCache.writeAccount(
            userId = "42",
            login = "streamer",
            snapshot = original,
            nowMs = nowMs,
            channelValidated = true,
            chatSettingsValidated = true,
        )

        nowMs = MetadataCachePolicy.ACCOUNT_SETTINGS_BOOTSTRAP_MAX_AGE_MS - 1L
        clockedCache.writeAccount(
            userId = "42",
            login = "streamer",
            snapshot = original.copy(
                channel = original.channel?.copy(title = "Mutated title"),
                chatSettings = original.chatSettings?.copy(slowMode = true),
            ),
            nowMs = nowMs,
            // Simulates a successful one-field PATCH while the full GETs
            // failed: copied fields retain their original validation times.
        )

        nowMs = MetadataCachePolicy.ACCOUNT_SETTINGS_BOOTSTRAP_MAX_AGE_MS + 1L
        val cached = clockedCache.readAccount("42", "streamer")
        assertNull(cached?.channel)
        assertNull(cached?.chatSettings)
    }

    @Test
    fun appendingBlockedUsersPageDoesNotRejuvenateTheOriginalPage() = runBlocking {
        var nowMs = 0L
        val clockedCache = MetadataCache(
            database = database,
            json = Json { ignoreUnknownKeys = true },
            clockMs = { nowMs },
        )
        val firstPage = AccountCacheSnapshot(
            user = HelixUser(id = "42", login = "streamer", displayName = "Streamer"),
            blockedUsers = listOf(BlockedUser(id = "1", login = "first", displayName = "First")),
            blockedUsersCursor = "page-2",
        )
        clockedCache.writeAccount(
            userId = "42",
            login = "streamer",
            snapshot = firstPage,
            nowMs = nowMs,
            blockedUsersValidated = true,
        )

        nowMs = MetadataCachePolicy.ACCOUNT_SENSITIVE_BOOTSTRAP_MAX_AGE_MS - 1L
        clockedCache.writeAccount(
            userId = "42",
            login = "streamer",
            snapshot = firstPage.copy(
                blockedUsers = firstPage.blockedUsers + BlockedUser(
                    id = "2",
                    login = "second",
                    displayName = "Second",
                ),
                blockedUsersCursor = null,
            ),
            nowMs = nowMs,
            // Appending page two does not revalidate page one.
        )

        nowMs = MetadataCachePolicy.ACCOUNT_SENSITIVE_BOOTSTRAP_MAX_AGE_MS + 1L
        val cached = clockedCache.readAccount("42", "streamer")
        assertTrue(cached?.blockedUsers.isNullOrEmpty())
        assertNull(cached?.blockedUsersCursor)
    }
}
