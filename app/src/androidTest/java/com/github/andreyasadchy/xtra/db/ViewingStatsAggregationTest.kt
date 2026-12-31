package com.github.andreyasadchy.xtra.db

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.model.stats.ViewingInterval
import com.github.andreyasadchy.xtra.model.stats.ViewingSession
import com.github.andreyasadchy.xtra.repository.ViewingStatsRepository
import com.github.andreyasadchy.xtra.repository.observeLoadedPositions
import com.github.andreyasadchy.xtra.util.viewingstats.ViewingStatsMath
import com.github.andreyasadchy.xtra.util.viewingstats.ViewingStatsRange
import com.github.andreyasadchy.xtra.util.viewingstats.ViewingStatsRanges
import java.util.Calendar
import java.util.TimeZone
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.datasource.StreamFeedPage
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedCache
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedKey
import com.github.andreyasadchy.xtra.ui.common.StreamsSortDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewingStatsAggregationTest {

    private lateinit var database: AppDatabase
    private lateinit var repository: ViewingStatsRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).build()
        repository = ViewingStatsRepository(database.viewingStats())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun mostWatchedRanksAcrossPagesBeforeLimitingAndResetsWithStats() = runBlocking {
        val cache = StreamFeedCache(database)
        val key = StreamFeedKey.followed("account", StreamsSortDialog.MOST_WATCHED)
        fun stream(id: String, viewers: Int) = Stream(channelId = id, viewerCount = viewers)
        cache.replaceAfterRefresh(key, StreamFeedPage(listOf(stream("a", 100), stream("b", 50)), null), 1L)
        cache.appendPage(key, StreamFeedPage(listOf(stream("c", 1)), null), 2L)
        suspend fun firstTwo() = cache.activeItemsFlow(key, 2).first().map { it.channelId }
        assertEquals(listOf("a", "b"), firstTwo())
        for ((id, duration) in listOf("c" to 600L, "b" to 900L, "c" to 500L)) {
            val session = insertSession(id, 0L, duration, duration)
            database.viewingStats().insertInterval(interval(session, 0L, duration, id).copy(channelId = id))
        }
        assertEquals(listOf("c", "b"), firstTwo())
        val page = cache.pagingSource(key).load(PagingSource.LoadParams.Refresh(null, 2, false))
        assertTrue(page is PagingSource.LoadResult.Page)
        assertEquals(listOf("c", "b"), (page as PagingSource.LoadResult.Page).data.map { it.channelId })
        database.viewingStats().deleteAllIntervals()
        assertEquals(listOf("a", "b"), firstTwo())
    }

    @Test
    fun aggregatesIntervalsIntoChannelsCategoriesAndContentTypes() = runBlocking {
        val now = 1_720_000_000_000L
        val sessionId = database.viewingStats().insertSession(
            ViewingSession(
                channelId = "channel-a",
                channelLogin = "channel-a",
                channelName = "Channel A",
                channelImage = null,
                contentType = "live",
                contentId = "stream-1",
                startedAt = now - 2 * HOUR,
                endedAt = now - HOUR,
                watchedMs = HOUR,
                lastCheckpointAt = now - HOUR,
            ),
        )
        database.viewingStats().insertInterval(
            ViewingInterval(
                sessionId = sessionId,
                channelId = "channel-a",
                channelLogin = "channel-a",
                channelName = "Channel A",
                channelImage = null,
                categoryId = "game-1",
                categoryName = "Game One",
                contentType = "live",
                contentId = "stream-1",
                startAt = now - 2 * HOUR,
                endAt = now - HOUR,
                watchedMs = HOUR,
                lastCheckpointAt = now - HOUR,
            ),
        )

        val snapshot = repository.loadStatistics(
            range = ViewingStatsRange.LAST_7_DAYS,
            now = now,
            timeZone = TimeZone.getTimeZone("UTC"),
        )

        assertEquals(HOUR, snapshot.totalWatchMs)
        assertEquals(1, snapshot.sessionCount)
        assertEquals(1, snapshot.channelCount)
        assertEquals(1, snapshot.categoryCount)
        assertEquals(1, snapshot.topChannels.size)
        assertEquals(1, snapshot.topCategories.size)
        assertEquals(HOUR, snapshot.topChannels.single().watchedMs)
        assertEquals(HOUR, snapshot.topCategories.single().watchedMs)
        assertEquals("live", snapshot.contentTypes.single().contentType)
        assertTrue(snapshot.timeline.any { it.watchedMs == HOUR })

        val start = now - HOUR - HOUR / 2
        val detail = repository.loadBucketDetail(start, now)
        assertEquals(detail.topChannels.first(), repository.loadBucketTopChannel(start, now))
        assertEquals(null, repository.loadBucketTopChannel(now - HOUR, now))
    }

    @Test
    fun overlapBoundariesRemainHalfOpenAndUnfilteredFastPathMatches() = runBlocking {
        suspend fun insertBoundaryInterval(startAt: Long, endAt: Long, watchedMs: Long) {
            val sessionId = insertSession(
                channelId = "boundary-$startAt",
                startedAt = startAt,
                endedAt = endAt,
                watchedMs = watchedMs,
            )
            database.viewingStats().insertInterval(
                ViewingInterval(
                    sessionId = sessionId,
                    channelId = "boundary-$startAt",
                    channelLogin = null,
                    channelName = null,
                    channelImage = null,
                    contentType = "live",
                    startAt = startAt,
                    endAt = endAt,
                    watchedMs = watchedMs,
                    lastCheckpointAt = endAt,
                ),
            )
        }

        insertBoundaryInterval(0L, 100L, 100L)
        insertBoundaryInterval(100L, 200L, 100L)
        insertBoundaryInterval(200L, 300L, 100L)
        insertBoundaryInterval(50L, 250L, 200L)
        insertBoundaryInterval(199L, 201L, 2L)

        val dao = database.viewingStats()
        val overview = dao.getOverview(100L, 200L)

        assertEquals(201L, overview.totalWatchMs)
        assertEquals(overview, dao.getUnfilteredOverview(100L, 200L))
        assertEquals(201L, dao.getUnfilteredTotalWatchMs(100L, 200L))
    }

    @Test
    fun channelCategoryAndContentFiltersKeepTheirExistingResults() = runBlocking {
        val firstSession = insertSession("channel-a", 0L, 100L, 100L)
        val secondSession = insertSession("channel-b", 0L, 100L, 100L)
        database.viewingStats().insertInterval(
            interval(
                sessionId = firstSession,
                startAt = 0L,
                endAt = 100L,
                channelName = "Channel A",
                watchedMs = 100L,
            ).copy(categoryId = null, categoryName = "Game A", contentType = "live"),
        )
        database.viewingStats().insertInterval(
            interval(
                sessionId = secondSession,
                startAt = 0L,
                endAt = 100L,
                channelName = "Channel B",
                watchedMs = 100L,
            ).copy(
                channelId = "channel-b",
                channelLogin = "channel-b",
                categoryId = "game-b",
                categoryName = "Game B",
                contentType = "vod",
            ),
        )

        val dao = database.viewingStats()
        assertEquals(200L, dao.getOverview(0L, 100L).totalWatchMs)
        assertEquals(100L, dao.getOverview(0L, 100L, channelId = "channel-a").totalWatchMs)
        assertEquals(100L, dao.getOverview(0L, 100L, categoryKey = "name:game a").totalWatchMs)
        assertEquals(100L, dao.getOverview(0L, 100L, contentType = "vod").totalWatchMs)
    }

    @Test
    fun emptyHistoryRetainsTheEmptySnapshot() = runBlocking {
        val snapshot = repository.loadStatistics(
            range = ViewingStatsRange.LAST_7_DAYS,
            now = 1_720_000_000_000L,
            timeZone = TimeZone.getTimeZone("UTC"),
        )

        assertEquals(0L, snapshot.totalWatchMs)
        assertEquals(0, snapshot.sessionCount)
        assertTrue(snapshot.timeline.isEmpty())
        assertTrue(snapshot.topChannels.isEmpty())
    }

    @Test
    fun selectedRangeClipsAnIntervalWithoutLoadingRawHistoryIntoRepository() = runBlocking {
        val now = 1_720_000_000_000L
        val sessionId = database.viewingStats().insertSession(
            ViewingSession(
                channelId = "channel-a",
                contentType = "live",
                startedAt = now - 10 * DAY,
                endedAt = now,
                watchedMs = 10 * DAY,
                lastCheckpointAt = now,
                channelLogin = null,
                channelName = null,
                channelImage = null,
                contentId = null,
            ),
        )
        database.viewingStats().insertInterval(
            ViewingInterval(
                sessionId = sessionId,
                channelId = "channel-a",
                channelLogin = null,
                channelName = null,
                channelImage = null,
                contentType = "live",
                startAt = now - 10 * DAY,
                endAt = now,
                watchedMs = 10 * DAY,
                lastCheckpointAt = now,
            ),
        )

        val snapshot = repository.loadStatistics(
            range = ViewingStatsRange.LAST_7_DAYS,
            now = now,
            timeZone = TimeZone.getTimeZone("UTC"),
        )

        val bounds = ViewingStatsRanges.bounds(
            range = ViewingStatsRange.LAST_7_DAYS,
            now = now,
            earliestRecordedAt = now - 10 * DAY,
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        assertEquals(bounds.toExclusive - bounds.fromInclusive, snapshot.totalWatchMs)
    }

    @Test
    fun longIntervalContributesOnBothSidesOfEveryChunkBoundary() = runBlocking {
        val zone = TimeZone.getTimeZone("UTC")
        val start = timestamp(2024, Calendar.JANUARY, 1, 0, 0, zone)
        val end = start + 95 * 24 * 60 * MINUTE
        val id = insertSession("channel-a", start, end, end - start)
        database.viewingStats().insertInterval(interval(id, start, end, "A"))
        val stats = repository.loadStatistics(ViewingStatsRange.ALL_TIME, end, zone)
        assertEquals(95, stats.activeDays)
        assertEquals(end - start, stats.timeline.sumOf { it.watchedMs })
        assertTrue(stats.timeline.filter { it.watchedMs > 0 }.all { it.sessionCount == 1 && it.channelCount == 1 })
        assertEquals(end - start, repository.loadPatternTotals(start, end, zone).sumOf { it.watchedMs })
    }

    @Test
    fun patternAggregationSplitsLongIntervalsAcrossLocalBuckets() = runBlocking {
        val zone = TimeZone.getTimeZone("UTC")
        val start = timestamp(2024, Calendar.JANUARY, 1, 20, 50, zone)
        val end = timestamp(2024, Calendar.JANUARY, 1, 23, 10, zone)
        val sessionId = insertSession(
            channelId = "channel-pattern",
            startedAt = start,
            endedAt = end,
            watchedMs = end - start,
        )
        database.viewingStats().insertInterval(
            ViewingInterval(
                sessionId = sessionId,
                channelId = "channel-pattern",
                channelLogin = "channel-pattern",
                channelName = "Pattern",
                channelImage = null,
                contentType = "live",
                startAt = start,
                endAt = end,
                watchedMs = end - start,
                lastCheckpointAt = end,
            ),
        )

        val snapshot = repository.loadStatistics(
            range = ViewingStatsRange.ALL_TIME,
            now = timestamp(2024, Calendar.JANUARY, 2, 1, 0, zone),
            timeZone = zone,
        )

        assertEquals(7, snapshot.mostActiveTimeBucket)
    }

    @Test
    fun repositoryPatternAggregationUsesLocalClockBoundariesAcrossSpringForward() = runBlocking {
        val zone = TimeZone.getTimeZone("America/New_York")
        val start = timestamp(2024, Calendar.MARCH, 9, 0, 0, zone)
        val end = ViewingStatsRanges.addDays(start, 2, zone)
        val sessionId = insertSession("channel-spring", start, end, end - start)
        database.viewingStats().insertInterval(
            interval(sessionId, start, end, "Spring", watchedMs = end - start),
        )

        val patterns = repository.loadPatternTotals(start, end, zone)
        val sunday = ViewingStatsMath.weekday(
            ViewingStatsRanges.addDays(start, 1, zone),
            zone,
        )
        assertEquals(end - start, patterns.sumOf { it.watchedMs })
        assertEquals(2 * HOUR, patterns.single { it.weekday == sunday && it.timeBucket == 0 }.watchedMs)
        assertEquals(3 * HOUR, patterns.single { it.weekday == sunday && it.timeBucket == 1 }.watchedMs)

        val snapshot = repository.loadStatistics(ViewingStatsRange.ALL_TIME, end, zone)
        assertEquals(end - start, snapshot.totalWatchMs)
        assertEquals(snapshot.totalWatchMs, patterns.sumOf { it.watchedMs })
    }

    @Test
    fun repositoryPatternAggregationUsesLocalClockBoundariesAcrossFallBack() = runBlocking {
        val zone = TimeZone.getTimeZone("America/New_York")
        val start = timestamp(2024, Calendar.NOVEMBER, 2, 0, 0, zone)
        val end = ViewingStatsRanges.addDays(start, 2, zone)
        val sessionId = insertSession("channel-fall", start, end, end - start)
        database.viewingStats().insertInterval(
            interval(sessionId, start, end, "Fall", watchedMs = end - start),
        )

        val patterns = repository.loadPatternTotals(start, end, zone)
        val sunday = ViewingStatsMath.weekday(
            ViewingStatsRanges.addDays(start, 1, zone),
            zone,
        )
        assertEquals(end - start, patterns.sumOf { it.watchedMs })
        assertEquals(4 * HOUR, patterns.single { it.weekday == sunday && it.timeBucket == 0 }.watchedMs)
        assertEquals(3 * HOUR, patterns.single { it.weekday == sunday && it.timeBucket == 1 }.watchedMs)

        val snapshot = repository.loadStatistics(ViewingStatsRange.ALL_TIME, end, zone)
        assertEquals(end - start, snapshot.totalWatchMs)
        assertEquals(snapshot.totalWatchMs, patterns.sumOf { it.watchedMs })
    }

    @Test
    fun categoryTotalsClipBeforeRankingAndUseLatestMetadataOnEqualEndTimes() = runBlocking {
        val dao = database.viewingStats()
        val session = insertSession("channel-a", 0L, 200L, 200L)
        dao.insertInterval(interval(session, 0L, 200L, "A").copy(
            categoryId = null, categoryName = " Game ", categoryImage = "old",
        ))
        dao.insertInterval(interval(session, 100L, 200L, "A").copy(
            categoryId = "", categoryName = "GAME", categoryImage = null,
        ))
        dao.insertInterval(interval(session, 50L, 150L, "A").copy(
            categoryId = "other", categoryName = "Other",
        ))
        dao.insertInterval(interval(session, 0L, 200L, "A").copy(categoryName = "  "))

        val all = dao.getCategoryTotals(50L, 150L, Int.MAX_VALUE)
        assertEquals(
            listOf(
                ViewingStatsCategoryRow("name:game", "", "GAME", null, 150L, 1L),
                ViewingStatsCategoryRow("other", "other", "Other", null, 100L, 1L),
            ),
            all,
        )
        assertEquals(all.take(1), dao.getCategoryTotals(50L, 150L, 1))
    }

    @Test
    fun aggregatePresentationMetadataComesFromNewestInterval() = runBlocking {
        val oldStart = 1_720_000_000_000L - 2 * HOUR
        val newStart = 1_720_000_000_000L - HOUR
        val oldSession = insertSession("channel-a", oldStart, oldStart + HOUR, HOUR)
        val newSession = insertSession("channel-a", newStart, newStart + HOUR, HOUR)
        database.viewingStats().insertInterval(interval(oldSession, oldStart, oldStart + HOUR, "zOld name"))
        database.viewingStats().insertInterval(interval(newSession, newStart, newStart + HOUR, "New name"))

        val channels = database.viewingStats().getChannelTotals(
            fromInclusive = oldStart,
            toExclusive = newStart + HOUR,
            limit = 5,
        )

        assertEquals("New name", channels.single().channelName)
    }

    @Test
    fun observesNewCheckpointsEvenWhenTheTableStaysNonempty() = runBlocking {
        val changes = repository.observeChanges().produceIn(this)
        try {
            withTimeout(10_000) {
                changes.receive()
                val id = insertSession("channel-a", 1, 200, 199)
                val interval = interval(id, 1, 100, "Test")
                val row = database.viewingStats().insertInterval(interval)
                changes.receive()
                database.viewingStats().updateInterval(interval.copy(id = row, endAt = 200, watchedMs = 199))
                changes.receive()
                repository.resetAll()
                changes.receive()
            }
        } finally {
            changes.cancel()
        }
    }

    @Test
    fun sparseDaysKeepDailyChartAndLocalClockPatternAcrossDst() = runBlocking {
        val zone = TimeZone.getTimeZone("America/New_York")
        val now = timestamp(2024, Calendar.NOVEMBER, 6, 12, 0, zone)
        for (daysAgo in listOf(0, 3, 14, 63)) {
            val start = ViewingStatsRanges.addDays(now, -daysAgo, zone) - 12 * HOUR
            val duration = if (daysAgo == 3) 4 * HOUR else HOUR
            val id = insertSession("channel-a", start, start + duration, duration)
            database.viewingStats().insertInterval(interval(id, start, start + duration, "Test", duration))
        }
        for (range in ViewingStatsRange.entries) {
            val result = repository.loadStatistics(range, now, zone)
            val bounds = requireNotNull(result.bounds)
            val reference = repository.loadPatternTotals(bounds.fromInclusive, bounds.toExclusive, zone)
                .maxByOrNull { it.watchedMs }
            assertEquals(reference?.weekday, result.mostActiveWeekday)
            assertEquals(reference?.timeBucket, result.mostActiveTimeBucket)
            assertEquals(result.totalWatchMs, result.dailyTotals.sumOf { it.watchedMs })
            if (range in listOf(ViewingStatsRange.LAST_7_DAYS, ViewingStatsRange.LAST_30_DAYS, ViewingStatsRange.LAST_90_DAYS)) {
                assertEquals(result.timeline.map { it.watchedMs }, result.dailyTotals.map { it.watchedMs })
            }
        }
    }

    @Test
    fun allTimeHistorySpanningFiveYearsDoesNotRequireOneUnboundedDailyQuery() = runBlocking {
        val zone = TimeZone.getTimeZone("UTC")
        val first = Calendar.getInstance(zone).apply {
            clear()
            set(2019, Calendar.JANUARY, 1, 12, 0, 0)
        }
        repeat(60) { month ->
            val start = Calendar.getInstance(zone).apply {
                timeInMillis = first.timeInMillis
                add(Calendar.MONTH, month)
            }.timeInMillis
            val end = start + MINUTE
            val sessionId = insertSession("channel-$month", start, end, MINUTE)
            database.viewingStats().insertInterval(
                ViewingInterval(
                    sessionId = sessionId,
                    channelId = "channel-$month",
                    channelLogin = "channel-$month",
                    channelName = "Channel $month",
                    channelImage = null,
                    categoryId = "game-$month",
                    categoryName = "Game $month",
                    contentType = "live",
                    startAt = start,
                    endAt = end,
                    watchedMs = MINUTE,
                    lastCheckpointAt = end,
                ),
            )
        }

        val snapshot = repository.loadStatistics(
            range = ViewingStatsRange.ALL_TIME,
            now = timestamp(2024, Calendar.JULY, 1, 0, 0, zone),
            timeZone = zone,
        )

        assertEquals(60 * MINUTE, snapshot.totalWatchMs)
        assertTrue(snapshot.dailyTotals.size >= 1_800)
        assertEquals(60, snapshot.activeDays)
    }

    @Test
    fun rankedOverviewKeepsOffscreenExclusionsAndTracksWatchHistory() = runBlocking {
        val key = StreamFeedKey.followed("test", StreamsSortDialog.MOST_WATCHED)
        val cache = StreamFeedCache(database)
        val streams = List(25) { Stream(channelId = it.toString(), viewerCount = 100 - it) }
        cache.replaceAfterRefresh(key, StreamFeedPage(streams, null), 1L)
        val other = StreamFeedKey.followed("other", StreamsSortDialog.MOST_WATCHED)
        cache.replaceAfterRefresh(other, StreamFeedPage(listOf(Stream(channelId = "other")), null), 1L)
        val dao = database.streamFeedDao()
        dao.insertItems(listOf(dao.activeItems(key.value).first().copy(itemKey = "old", generation = 0, channelId = "old")))
        val expected = streams.mapNotNull { it.channelId }.toSet()
        assertEquals(expected, cache.activeChannelIds(key))
        val updates = cache.rankedOverview(key, 12).produceIn(this)
        try {
            withTimeout(10_000) {
                val (live, ids) = updates.receive()
                assertEquals(expected, ids)
                assertEquals(streams.take(12).map { it.channelId }, live.map { it.channelId })
                val session = insertSession("24", 0L, 500L, 500L)
                database.viewingStats().insertInterval(interval(session, 0L, 500L, "24").copy(channelId = "24"))
                assertEquals("24", updates.receive().first.first().channelId)
                cache.replaceAfterRefresh(key, StreamFeedPage(emptyList(), null), 2L)
                val empty = updates.receive()
                assertTrue(empty.first.isEmpty() && empty.second.isEmpty())
            }
        } finally {
            updates.cancel()
        }
    }

    @Test
    fun compareRankedOverviewReads() = runBlocking {
        val key = StreamFeedKey.followed("benchmark", StreamsSortDialog.MOST_WATCHED)
        val cache = StreamFeedCache(database)
        val measureWriter = InstrumentationRegistry.getArguments().getString("feedWriter") == "true"
        val follows = database.localChannelFollows()
        if (measureWriter) kotlinx.coroutines.withContext(Dispatchers.IO) {
            follows.insert(com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow(userId = "writer"))
        }
        for (size in listOf(25, 100, 500)) {
            val streams = List(size) { Stream(channelId = it.toString(), viewerCount = size - it) }
            cache.replaceAfterRefresh(key, StreamFeedPage(streams, null), size.toLong())
            suspend fun read(projected: Boolean): Pair<List<String?>, Set<String>> {
                val (live, ids) = if (projected) cache.rankedOverview(key, 12).first() else {
                    val all = cache.allActiveItemsFlow(key).first()
                    all.take(12) to all.mapNotNull { it.channelId }.toSet()
                }
                repeat(2) {
                    val excluded = if (projected) cache.activeChannelIds(key)
                    else cache.allActiveItemsFlow(key).first().mapNotNullTo(hashSetOf()) { it.channelId }
                    assertEquals(ids, excluded)
                }
                return live.map { it.channelId } to ids
            }
            val expected = read(false)
            repeat(24) { round ->
                for (projected in listOf(round % 2 == 0, round % 2 != 0)) {
                    val writer = if (measureWriter) async(Dispatchers.IO) {
                        delay(1)
                        val writeStart = System.nanoTime()
                        val changed = follows.updateChannelIdentity("writer", "name", "$round-$projected")
                        val elapsed = System.nanoTime() - writeStart
                        assertEquals(1, changed)
                        if (round >= 4) android.util.Log.i("FeedWriter", "size=$size projected=$projected ns=$elapsed")
                    } else null
                    val start = System.nanoTime()
                    val result = read(projected)
                    val elapsed = System.nanoTime() - start
                    writer?.await()
                    assertEquals(expected, result)
                    if (round >= 4) android.util.Log.i("FeedTiming", "size=$size projected=$projected ns=$elapsed")
                }
            }
        }
    }

    @Test
    fun loadedPositionsTrackPageChangesReplacementsAndClears() = runBlocking {
        val dao = database.videoPositions()
        val sql = database.openHelper.writableDatabase
        sql.beginTransaction()
        try {
            for (id in 1..1100) {
                sql.execSQL("INSERT INTO video_positions(id, position) VALUES (?, ?)", arrayOf(id, id * 1000))
            }
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
        val ids = MutableStateFlow(setOf(7L, 1200L))
        val updates = dao.observeLoadedPositions(ids).produceIn(this)
        try {
            withTimeout(10_000) {
                assertEquals(7L, updates.receive().single().id)
                ids.value = (1L..1101L).toSet()
                assertEquals(1100, updates.receive().size)
                ids.value = setOf(42L, 1200L)
                assertEquals(42L, updates.receive().single().id)
                dao.insert(VideoPosition(42, 0))
                assertEquals(0L, updates.receive().single().position)
                dao.insert(VideoPosition(1200, 100))
                assertEquals(setOf(42L, 1200L), updates.receive().map { it.id }.toSet())
                dao.deleteAll()
                assertTrue(updates.receive().isEmpty())
                dao.insert(VideoPosition(42, 12))
                assertEquals(12L, updates.receive().single().position)
            }
        } finally {
            updates.cancel()
        }
    }

    @Test
    fun equalWatchTimesUseTheSameTopGroupWithAndWithoutALimit() = runBlocking {
        val dao = database.viewingStats()
        for (key in listOf("b", "a")) {
            val session = insertSession(key, 0, 100, 100)
            dao.insertInterval(interval(session, 0, 100, key).copy(channelId = key, categoryId = key))
        }
        assertEquals("a", dao.getChannelTotals(0, 100, 1).single().channelId)
        assertEquals("a", dao.getCategoryTotals(0, 100, 1).single().categoryKey)
        assertEquals(listOf("a", "b"), dao.getChannelTotals(0, 100, 2).map { it.channelId })
        assertEquals(listOf("a", "b"), dao.getCategoryTotals(0, 100, 2).map { it.categoryKey })
    }

    private suspend fun insertSession(
        channelId: String,
        startedAt: Long,
        endedAt: Long,
        watchedMs: Long,
    ): Long = database.viewingStats().insertSession(
        ViewingSession(
            channelId = channelId,
            channelLogin = channelId,
            channelName = channelId,
            channelImage = null,
            contentType = "live",
            contentId = channelId,
            startedAt = startedAt,
            endedAt = endedAt,
            watchedMs = watchedMs,
            lastCheckpointAt = endedAt,
        ),
    )

    private fun interval(
        sessionId: Long,
        startAt: Long,
        endAt: Long,
        channelName: String,
        watchedMs: Long = endAt - startAt,
    ) = ViewingInterval(
        sessionId = sessionId,
        channelId = "channel-a",
        channelLogin = "channel-a",
        channelName = channelName,
        channelImage = null,
        contentType = "live",
        contentId = "stream-a",
        startAt = startAt,
        endAt = endAt,
        watchedMs = watchedMs,
        lastCheckpointAt = endAt,
    )

    private fun timestamp(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: TimeZone): Long {
        return Calendar.getInstance(zone).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }.timeInMillis
    }

    private companion object {
        const val HOUR = 60 * 60 * 1_000L
        const val DAY = 24 * HOUR
        const val MINUTE = 60 * 1_000L
    }
}
