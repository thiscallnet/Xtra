package com.github.andreyasadchy.xtra.ui.download

import android.content.Context
import android.content.Intent
import android.os.Parcel
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadActionTest {
    private fun roundTrip(intent: Intent): Intent {
        val parcel = Parcel.obtain()
        try {
            intent.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(parcel).apply {
                setExtrasClassLoader(OfflineVideo::class.java.classLoader)
            }
        } finally {
            parcel.recycle()
        }
    }

    @Test fun notificationReloadsCurrentDownloadAfterParceling() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.offlineVideos()
            val video = OfflineVideo(url = "clip.mp4", status = OfflineVideo.STATUS_DOWNLOADED).apply { id = 42 }
            dao.insert(video)
            val intent = roundTrip(context.openDownloadIntent(video.id))
            assertEquals(MainActivity.INTENT_OPEN_DOWNLOADED_VIDEO, intent.action)
            suspend fun load() = intent.resolveDownload { dao.getById(it) }
            assertEquals(42, requireNotNull(load()).id)

            video.url = "moved.mp4"
            video.lastWatchPosition = 1000L
            dao.update(video)
            val moved = requireNotNull(load())
            assertEquals(42, moved.id)
            assertEquals("moved.mp4", moved.url)
            assertEquals(1000L, moved.lastWatchPosition)

            video.status = OfflineVideo.STATUS_DELETING
            dao.update(video)
            assertNull(load())
            dao.delete(video)
            assertNull(load())
        } finally {
            db.close()
        }
    }

    @Test fun olderNotificationStillOpensItsSnapshot() = runBlocking {
        val video = OfflineVideo(url = "clip.mp4").apply { id = 42 }
        val intent = roundTrip(Intent().putExtra(MainActivity.KEY_VIDEO, video))
        val snapshot = requireNotNull(intent.resolveDownload { error("No ID in legacy notification") })
        assertEquals(0, snapshot.id)
        assertEquals("clip.mp4", snapshot.url)
    }

    @Test fun pendingTapSurvivesCollectorRecreationAndOpensOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pending = PendingDownloadLaunch()
        val loading = CompletableDeferred<Unit>()
        val opened = mutableListOf<Int>()
        val first = launch {
            pending.collect({ loading.complete(Unit); awaitCancellation() }) { opened.add(it.id) }
        }
        pending.request(context.openDownloadIntent(42))
        withTimeout(5000) { loading.await() }
        first.cancelAndJoin()
        val replacement = launch {
            pending.collect({ key ->
                OfflineVideo(url = "clip.mp4", status = OfflineVideo.STATUS_DOWNLOADED).apply { id = key }
            }) { opened.add(it.id) }
        }
        withTimeout(5000) { pending.awaitResolution() }
        replacement.cancelAndJoin()
        assertEquals(listOf(42), opened)
        assertEquals(false, pending.hasRequest)
    }

    @Test fun deletedDownloadReleasesSavedPlaybackAndNewerSelectionSupersedesLookup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pending = PendingDownloadLaunch()
        val loading = CompletableDeferred<Unit>()
        val lookup = CompletableDeferred<OfflineVideo?>()
        val collector = launch {
            pending.collect({ key ->
                if (key == 42) null else {
                    loading.complete(Unit)
                    lookup.await()
                }
            }) { error("Unexpected playback") }
        }
        pending.request(context.openDownloadIntent(42))
        val restore = async(start = CoroutineStart.UNDISPATCHED) {
            pending.awaitResolution()
            "saved-player"
        }
        assertEquals(false, restore.isCompleted)
        assertEquals("saved-player", withTimeout(5000) { restore.await() })

        pending.request(context.openDownloadIntent(43))
        withTimeout(5000) { loading.await() }
        pending.supersede()
        lookup.complete(OfflineVideo(url = "other.mp4", status = OfflineVideo.STATUS_DOWNLOADED))
        collector.cancelAndJoin()
        assertEquals(false, pending.hasRequest)
    }

    @Test fun actionsAreUniquePerRecordingAndStableAcrossProgressUpdates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val video = VideoDownloadService::class.java
        val live = StreamDownloadService::class.java
        val stop = VideoDownloadService.INTENT_STOP
        val first = context.downloadAction(video, -101, stop)
        val second = context.downloadAction(video, -102, stop)
        val stream = context.downloadAction(live, -101, stop)
        val other = context.downloadAction(video, -101, "test.pause")
        try {
            assertNotEquals(first, second)
            assertNotEquals(first, stream)
            assertNotEquals(first, other)
            assertEquals(first, context.downloadAction(video, -101, stop))
        } finally {
            listOf(first, second, stream, other).forEach { it.cancel() }
        }
    }
}
