package com.github.andreyasadchy.xtra.ui.saved.downloads

import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.model.ui.OfflineVideo
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadFinalizationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(File(context.cacheDir, "live-clips").apply { mkdirs() })
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val repository = OfflineVideosRepository(database.offlineVideos(), database.bookmarks(), context.filesDir)
    private val model = DownloadsViewModel(context, repository)

    @After
    fun closeDatabase() = database.close()

    private suspend fun save(video: OfflineVideo): OfflineVideo {
        video.id = repository.save(video).toInt()
        return video
    }

    @Test
    fun deletingMissingLocalFilesDoesNotHideARealDeletionFailure() = runBlocking {
        val directory = folder.newFolder("media")
        val existing = File(directory, "unrelated.mp4").apply { writeText("other") }
        val item = save(OfflineVideo(
            url = directory.path, chatUrl = File(directory, "missing.json").path,
            status = OfflineVideo.STATUS_DOWNLOADED,
        ))
        assertFalse(model.delete(item, keepFiles = false).await())
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, repository.getById(item.id)?.status)
        assertEquals("other", existing.readText())
        assertTrue(model.delete(item, keepFiles = true).await())
        assertTrue(existing.exists())

        val stale = save(OfflineVideo(
            url = File(directory, "missing.mp4").path, chatUrl = File(directory, "missing.json").path,
            status = OfflineVideo.STATUS_DOWNLOADED,
        ))
        assertTrue(model.delete(stale, keepFiles = false).await())
        assertEquals(null, repository.getById(stale.id))
    }

    @Test
    fun removingOnlyTheEntryDoesNotRequireAccessibleArtwork() = runBlocking {
        val media = folder.newFile("movie.mp4")
        val item = save(OfflineVideo(
            url = media.path, videoId = "movie", thumbnail = "https://example.org/" + "a".repeat(512),
            status = OfflineVideo.STATUS_DOWNLOADED,
        ))
        assertTrue(model.delete(item, keepFiles = true).await())
        assertEquals(null, repository.getById(item.id))
        assertTrue(media.exists())
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun missingSharedMediaAndChatAreAlreadyDeletedButProviderFailuresAreRetryable() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val media = folder.newFile("movie.mp4")
        val item = save(OfflineVideo(
            url = provider.uri(media).toString(), chatUrl = provider.uri(File(folder.root, "chat.json")).toString(),
            status = OfflineVideo.STATUS_DOWNLOADED, progress = 42, maxProgress = 42,
        ))
        provider.denyDeletion = true
        assertFalse(downloads.delete(item, keepFiles = false).await())
        assertTrue(media.exists())
        assertEquals(42, repository.getById(item.id)?.progress)
        provider.denyDeletion = false
        assertTrue(media.delete())
        provider.listingIncomplete = true
        assertFalse(downloads.delete(item, keepFiles = false).await())
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, repository.getById(item.id)?.status)
        provider.listingIncomplete = false
        downloads.acknowledgeDeleteFailure()
        assertTrue(downloads.delete(item, keepFiles = false).await())
        assertEquals(null, repository.getById(item.id))
        assertFalse(downloads.deleteFailed.value)
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun stalePlaylistDoesNotBlockDeletingAnotherPlaylistOrItsMissingTracks() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val missing = provider.uri(File(folder.root, "missing.ts"))
        val kept = folder.newFile("kept.ts")
        val first = folder.newFile("first.m3u8").apply {
            writeText("#EXTM3U\n#EXTINF:5,\n$missing\n#EXTINF:5,\n${provider.uri(kept)}\n#EXT-X-ENDLIST")
        }
        val second = folder.newFile("second.m3u8").apply {
            writeText("#EXTM3U\n#EXTINF:5,\n${provider.uri(kept)}\n#EXT-X-ENDLIST")
        }
        suspend fun register(file: File) = save(OfflineVideo(
            url = provider.uri(file).toString(), status = OfflineVideo.STATUS_DOWNLOADED,
        ))
        val source = register(first)
        register(second)
        register(File(folder.root, "missing.m3u8"))
        assertTrue(downloads.delete(source, keepFiles = false).await())
        assertFalse(first.exists())
        assertTrue(kept.exists())
        assertTrue(second.exists())
    }

    private suspend fun playlist(directory: File, vararg segments: String): OfflineVideo {
        val file = File(directory, "123.m3u8")
        file.writeText(buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
            segments.forEach {
                appendLine("#EXTINF:5,")
                appendLine(it)
            }
            appendLine("#EXT-X-ENDLIST")
        })
        File(directory, "init.mp4").writeText("INIT")
        return save(OfflineVideo(
            url = file.path, thumbnail = file.path, videoId = "v", downloadDate = 123,
            status = OfflineVideo.STATUS_DOWNLOADED, progress = 42, maxProgress = 42,
        ))
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun sharedStorageConversionRespectsKeepFilesEvenAfterTheOtherRowIsGone() = keptPlaylist(convert = true)

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun deletionRespectsKeepFilesEvenAfterTheOtherRowIsGone() = keptPlaylist(convert = false)

    @androidx.annotation.RequiresApi(29)
    private fun keptPlaylist(convert: Boolean) = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val dir = folder.newFolder("shared")
        val init = File(dir, "init.mp4").apply { writeText("INIT") }
        val a = File(dir, "a.ts").apply { writeText("A") }
        val b = File(dir, "b.ts").apply { writeText("B") }
        val header = "#EXTM3U\n#EXT-X-MAP:URI=\"${provider.uri(init)}\"\n"
        val first = File(dir, "first.m3u8").apply {
            writeText(header + "#EXTINF:5,\n${provider.uri(a)}\n#EXTINF:5,\n${provider.uri(b)}\n#EXT-X-ENDLIST")
        }
        val second = File(dir, "second.m3u8").apply {
            writeText(header + "#EXTINF:5,\nb.ts\n#EXT-X-ENDLIST")
        }
        val source = save(OfflineVideo(url = provider.uri(first).toString(), downloadDate = 123, status = OfflineVideo.STATUS_DOWNLOADED))
        val kept = save(OfflineVideo(url = provider.uri(second).toString(), status = OfflineVideo.STATUS_DOWNLOADED))

        assertTrue(downloads.delete(kept, keepFiles = true).await())
        if (convert) {
            downloads.convertToFile(source).join()
            assertFalse(downloads.conversionFailed.value)
            val output = File(folder.root, "123.ts")
            assertEquals(provider.uri(output).toString(), repository.getById(source.id)?.url)
            assertEquals("INITAB", output.readText())
        } else {
            provider.listingIncomplete = true
            assertFalse(downloads.delete(source, keepFiles = false).await())
            assertEquals(source.url, repository.getById(source.id)?.url)
            assertTrue(first.exists())
            assertTrue(a.exists())
            provider.listingIncomplete = false
            assertTrue(downloads.delete(source, keepFiles = false).await())
            assertEquals(null, repository.getById(source.id))
        }
        assertFalse(first.exists())
        assertFalse(a.exists())
        assertTrue(second.exists())
        assertEquals("INIT", init.readText())
        assertEquals("B", b.readText())
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun samePlaylistThroughAnotherTreeGrantKeepsItsOriginalDocument() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val dir = folder.newFolder("shared")
        val track = File(dir, "a.ts").apply { writeText("A") }
        val file = File(dir, "first.m3u8")
        val contents = "#EXTM3U\n#EXTINF:5,\n${provider.uri(track)}\n#EXT-X-ENDLIST"
        file.writeText(contents)
        val source = save(OfflineVideo(url = provider.uri(file).toString(), downloadDate = 123, status = OfflineVideo.STATUS_DOWNLOADED))
        val alias = provider.uri(file, dir)
        assertNotEquals(source.url, alias.toString())
        save(OfflineVideo(url = alias.toString(), status = OfflineVideo.STATUS_DOWNLOADED))

        downloads.convertToFile(source).join()
        assertEquals(provider.uri(File(folder.root, "123.ts")).toString(), repository.getById(source.id)?.url)
        assertEquals("A", File(folder.root, "123.ts").readText())
        assertEquals(contents, file.readText())
        assertEquals("A", track.readText())
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun otherTreeGrantProtectsSegmentsAcrossFoldersAndDirectReferences() = sharedDocuments(convert = true)

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun deletingPlaylistKeepsSharedDocumentsAndDirectReferences() = sharedDocuments(convert = false)

    @androidx.annotation.RequiresApi(29)
    private fun sharedDocuments(convert: Boolean) = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val dir = folder.newFolder("shared")
        val init = File(dir, "init.mp4").apply { writeText("INIT") }
        val a = File(dir, "a.ts").apply { writeText("A") }
        val b = File(dir, "b.ts").apply { writeText("B") }
        val c = File(dir, "c.ts").apply { writeText("C") }
        val first = File(dir, "first.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-MAP:URI=\"${provider.uri(init)}\"\n" +
                listOf(a, b, c).joinToString("") { "#EXTINF:5,\n${provider.uri(it)}\n" } + "#EXT-X-ENDLIST")
        }
        val other = File(folder.newFolder("other"), "second.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-MAP:URI=\"${provider.uri(init, dir)}\"\n#EXTINF:5,\n${provider.uri(a, dir)}\n#EXT-X-ENDLIST")
        }
        val source = save(OfflineVideo(url = provider.uri(first).toString(), downloadDate = 123, status = OfflineVideo.STATUS_DOWNLOADED))
        save(OfflineVideo(url = provider.uri(other).toString(), status = OfflineVideo.STATUS_DOWNLOADED))
        save(OfflineVideo(url = provider.uri(b, dir).toString(), status = OfflineVideo.STATUS_DOWNLOADED))

        if (convert) {
            downloads.convertToFile(source).join()
            assertEquals("INITABC", File(folder.root, "123.ts").readText())
        } else {
            assertTrue(downloads.delete(source, keepFiles = false).await())
            assertEquals(null, repository.getById(source.id))
        }
        assertFalse(first.exists())
        assertFalse(c.exists())
        assertEquals("INIT", init.readText())
        assertEquals("A", a.readText())
        assertEquals("B", b.readText())
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun unknownProviderReferenceKeepsTheOriginalInputs() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val dir = folder.newFolder("shared")
        val track = File(dir, "a.ts").apply { writeText("A") }
        val file = File(dir, "first.m3u8").apply {
            writeText("#EXTM3U\n#EXTINF:5,\n${provider.uri(track)}\n#EXT-X-ENDLIST")
        }
        val source = save(OfflineVideo(url = provider.uri(file).toString(), downloadDate = 123, status = OfflineVideo.STATUS_DOWNLOADED))
        save(OfflineVideo(chatUrl = "content://test.downloads/opaque/123", status = OfflineVideo.STATUS_DOWNLOADED))

        downloads.convertToFile(source).join()
        val output = File(folder.root, "123.ts")
        assertEquals(provider.uri(output).toString(), repository.getById(source.id)?.url)
        assertEquals("A", output.readText())
        assertTrue(file.exists())
        assertEquals("A", track.readText())
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun providerChangesNeverDeleteUnverifiedInputs() = runBlocking {
        val provider = DownloadTestProvider(folder.root)
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val dir = folder.newFolder("shared")
        val track = File(dir, "a.ts").apply { writeText("A") }
        val added = File(dir, "b.ts").apply { writeText("B") }
        val file = File(dir, "first.m3u8")
        val original = "#EXTM3U\n#EXTINF:5,\n${provider.uri(track)}\n"
        val updated = original + "#EXTINF:5,\n${provider.uri(added)}\n#EXT-X-ENDLIST"
        file.writeText(original + "#EXT-X-ENDLIST")
        val item = save(OfflineVideo(url = provider.uri(file).toString(), downloadDate = 456, status = OfflineVideo.STATUS_DOWNLOADED))

        provider.onCreateOutput = { file.writeText(updated) }
        downloads.convertToFile(item).join()
        assertTrue(downloads.conversionFailed.value)
        assertEquals(item.url, repository.getById(item.id)?.url)
        assertFalse(File(folder.root, "456.ts").exists())
        assertEquals(updated, file.readText())

        downloads.acknowledgeConversionFailure()
        provider.onCreateOutput = null
        provider.listingIncomplete = true
        downloads.convertToFile(item).join()
        val output = File(folder.root, "456.ts")
        assertFalse(downloads.conversionFailed.value)
        assertEquals(provider.uri(output).toString(), repository.getById(item.id)?.url)
        assertEquals("AB", output.readText())
        assertEquals(updated, file.readText())
        assertEquals("A", track.readText())
        assertEquals("B", added.readText())
    }

    @Test
    fun conversionPreservesOrderRepeatedSegmentsAndOtherOwners() = runBlocking {
        val dir = folder.newFolder("v")
        val item = playlist(dir, "a.ts", "b.ts", "a.ts")
        val collision = folder.newFile("v123.ts").apply { writeText("another download") }
        val unrelated = File(dir, "notes").apply { writeText("keep") }
        File(dir, "a.ts").writeText("A")
        File(dir, "b.ts").writeText("B")
        File(dir, "other.m3u8").writeText("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5,\nb.ts\n")

        model.convertToFile(item).join()
        val row = requireNotNull(repository.getById(item.id))
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, row.status)
        assertEquals("INITABA", File(requireNotNull(row.url)).readText())
        assertEquals(row.url, row.thumbnail)
        assertEquals(3, row.maxProgress)
        assertEquals("another download", collision.readText())
        assertFalse(File(requireNotNull(item.url)).exists())
        assertFalse(File(dir, "a.ts").exists())
        assertEquals("B", File(dir, "b.ts").readText())
        assertEquals("INIT", File(dir, "init.mp4").readText())
        assertEquals("keep", unrelated.readText())
    }

    @Test
    fun conversionProtectsTracksReferencedFromOtherDirectories() = runBlocking {
        val dir = folder.newFolder("source")
        val item = playlist(dir, "a.ts", "b.ts", "c.ts")
        val a = File(dir, "a.ts").apply { writeText("A") }
        val b = File(dir, "b.ts").apply { writeText("B") }
        val c = File(dir, "c.ts").apply { writeText("C") }
        val init = File(dir, "init.mp4")
        val other = File(folder.newFolder("other"), "456.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-MAP:URI=\"${init.toURI()}\"\n#EXTINF:5,\n${a.path}\n#EXTINF:5,\n../source/b.ts\n#EXT-X-ENDLIST")
        }
        save(OfflineVideo(url = other.toURI().toString(), status = OfflineVideo.STATUS_DOWNLOADED))

        model.convertToFile(item).join()
        assertEquals("INITABC", File(requireNotNull(repository.getById(item.id)?.url)).readText())
        assertFalse(File(requireNotNull(item.url)).exists())
        assertFalse(c.exists())
        assertTrue(other.exists())
        assertEquals("A", a.readText())
        assertEquals("B", b.readText())
        assertEquals("INIT", init.readText())
    }

    @Test
    fun unknownLocalSiblingKeepsTheRowAndFilesForRetry() = runBlocking {
        val dir = folder.newFolder("source")
        val item = playlist(dir, "a.ts")
        val track = File(dir, "a.ts").apply { writeText("A") }
        val sibling = File(dir, "incomplete.m3u8").apply { writeText("#EXTM3U") }
        assertFalse(model.delete(item, keepFiles = false).await())
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, repository.getById(item.id)?.status)
        assertEquals("A", track.readText())
        assertTrue(File(requireNotNull(item.url)).exists())
        sibling.writeText("#EXTM3U\n#EXTINF:5,\na.ts\n#EXT-X-ENDLIST")
        assertTrue(model.delete(item, keepFiles = false).await())
        assertEquals("A", track.readText())
        assertFalse(File(requireNotNull(item.url)).exists())
    }

    @Test
    fun deletingLocalPlaylistRespectsAliasesAcrossFoldersAndDirectOwners() = runBlocking {
        val dir = folder.newFolder("source")
        val item = playlist(dir, "a.ts", "b.ts", "c.ts")
        val a = File(dir, "a.ts").apply { writeText("A") }
        val b = File(dir, "b.ts").apply { writeText("B") }
        val c = File(dir, "c.ts").apply { writeText("C") }
        val other = File(folder.newFolder("other"), "other.m3u8").apply {
            writeText("#EXTM3U\n#EXTINF:5,\n../source/a.ts\n#EXT-X-ENDLIST")
        }
        save(OfflineVideo(url = other.toURI().toString()))
        save(OfflineVideo(url = b.toURI().toString()))
        save(OfflineVideo(url = File(dir, "stale.m3u8").path))
        assertTrue(model.delete(item, keepFiles = false).await())
        assertFalse(File(requireNotNull(item.url)).exists())
        assertFalse(c.exists())
        assertEquals("A", a.readText())
        assertEquals("B", b.readText())
    }

    @Test
    fun fileUrisAndPathsShareMediaAndChatOwnership() = runBlocking {
        val file = folder.newFile("clip.mp4")
        val chat = folder.newFile("chat.json")
        val item = save(OfflineVideo(url = file.path, chatUrl = chat.toURI().toString()))
        save(OfflineVideo(url = file.toURI().toString(), chatUrl = chat.path))
        assertTrue(model.delete(item, keepFiles = false).await())
        assertTrue(file.exists())
        assertTrue(chat.exists())
    }

    @Test
    fun unavailableRegisteredPlaylistPreventsDestructiveCleanup() = runBlocking {
        val dir = folder.newFolder("source")
        val item = playlist(dir, "a.ts")
        val a = File(dir, "a.ts").apply { writeText("A") }
        val missing = File(folder.newFolder("offline"), "456.m3u8")
        save(OfflineVideo(url = missing.path, status = OfflineVideo.STATUS_DOWNLOADED))

        model.convertToFile(item).join()
        assertEquals("INITA", File(requireNotNull(repository.getById(item.id)?.url)).readText())
        assertTrue(File(requireNotNull(item.url)).isFile)
        assertEquals("A", a.readText())
        assertEquals("INIT", File(dir, "init.mp4").readText())
    }

    @Test
    fun lateChatPickerKeepsThePublishedDownload() = runBlocking {
        val dir = folder.newFolder("source")
        val item = playlist(dir, "a.ts")
        File(dir, "a.ts").writeText("A")
        val chat = folder.newFile("chat.json").apply { writeText("""{"video":{"title":"Attached"}}""") }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", chat)
        model.convertToFile(item).join()
        val published = requireNotNull(repository.getById(item.id)?.url)
        repository.updatePosition(item.id, 1234L)
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE position_writes (id INTEGER)")
        db.execSQL("""
            CREATE TRIGGER record_position_write AFTER UPDATE OF last_watch_position ON videos
            BEGIN INSERT INTO position_writes VALUES (NEW.id); END
        """.trimIndent())

        model.updateChatUrl(uri, item).join()
        val current = requireNotNull(repository.getById(item.id))
        assertEquals(published, current.url)
        assertEquals(1234L, current.lastWatchPosition)
        db.query("SELECT id FROM position_writes").use { assertFalse(it.moveToFirst()) }
        assertEquals(uri.toString(), current.chatUrl)
        assertEquals("Attached", current.name)
        assertEquals("INITA", File(published).readText())
    }

    @Test
    fun lateMovePickerCannotRestoreTheRemovedPlaylist() = runBlocking {
        val dir = folder.newFolder("source")
        val item = playlist(dir, "a.ts")
        File(dir, "a.ts").writeText("A")
        model.convertToFile(item).join()
        val published = requireNotNull(repository.getById(item.id)?.url)

        model.moveToSharedStorage(android.net.Uri.EMPTY, item).join()
        val current = requireNotNull(repository.getById(item.id))
        assertEquals(published, current.url)
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, current.status)
        assertEquals("INITA", File(published).readText())
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun currentMoveSelectionWorksInBothDirections() = runBlocking {
        val provider = DownloadTestProvider(folder.newFolder("shared"))
        val downloads = DownloadsViewModel(provider.wrap(context), repository)
        val local = folder.newFile("example.ts").apply { writeText("video") }
        val item = save(OfflineVideo(url = local.path, status = OfflineVideo.STATUS_DOWNLOADED))

        provider.onCreateOutput = {
            database.openHelper.writableDatabase.execSQL("UPDATE videos SET last_watch_position = 456 WHERE id = ${item.id}")
        }
        downloads.moveToSharedStorage(provider.tree, item).join()
        val shared = requireNotNull(repository.getById(item.id))
        val moved = File(folder.root, "shared/example.ts")
        assertEquals(provider.uri(moved).toString(), shared.url)
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, shared.status)
        assertEquals(456L, shared.lastWatchPosition)
        assertEquals("video", moved.readText())
        assertFalse(local.exists())

        downloads.moveToAppStorage(folder.root.path, shared).join()
        val restored = requireNotNull(repository.getById(item.id))
        assertEquals(local.path, restored.url)
        assertEquals(OfflineVideo.STATUS_DOWNLOADED, restored.status)
        assertEquals(456L, restored.lastWatchPosition)
        assertEquals("video", local.readText())
        assertFalse(moved.exists())
    }

    @Test
    fun failedCopyAndRejectedDatabaseCommitPreserveOriginalForRetry() = runBlocking {
        val dir = folder.newFolder("v")
        val item = playlist(dir, "a.ts", "b.ts")
        File(dir, "a.ts").writeText("A")
        val unrelated = File(dir, "notes").apply { writeText("keep") }
        suspend fun assertFailedConversion() {
            model.convertToFile(item).join()
            assertTrue(model.conversionFailed.value)
            model.acknowledgeConversionFailure()
            val row = requireNotNull(repository.getById(item.id))
            assertEquals(item.url, row.url)
            assertEquals(OfflineVideo.STATUS_DOWNLOADED, row.status)
            assertEquals(42, row.progress)
            assertEquals(42, row.maxProgress)
            assertTrue(File(requireNotNull(row.url)).isFile)
            assertEquals("A", File(dir, "a.ts").readText())
            assertEquals("INIT", File(dir, "init.mp4").readText())
            assertEquals(listOf(dir), folder.root.listFiles()!!.toList())
        }

        assertFailedConversion()
        File(dir, "b.ts").createNewFile()
        assertFailedConversion()
        File(dir, "b.ts").writeText("B")
        val db = database.openHelper.writableDatabase
        db.execSQL("""
            CREATE TRIGGER reject_conversion BEFORE UPDATE OF url ON videos
            WHEN NEW.url != OLD.url BEGIN SELECT RAISE(ABORT, 'rejected'); END
        """.trimIndent())
        assertFailedConversion()
        db.execSQL("DROP TRIGGER reject_conversion")
        db.execSQL("""
            CREATE TRIGGER watch_during_conversion AFTER UPDATE OF status ON videos
            WHEN NEW.status = ${OfflineVideo.STATUS_CONVERTING} BEGIN UPDATE videos SET last_watch_position = 456 WHERE id = NEW.id; END
        """.trimIndent())
        model.convertToFile(item).join()
        val row = requireNotNull(repository.getById(item.id))
        assertEquals("INITAB", File(requireNotNull(row.url)).readText())
        assertEquals(456L, row.lastWatchPosition)
        assertEquals("keep", unrelated.readText())
    }

    @Test
    fun anotherDownloadOfTheSamePlaylistKeepsAllInputs() = runBlocking {
        val dir = folder.newFolder("v")
        val item = playlist(dir, "a.ts")
        File(dir, "a.ts").writeText("A")
        save(OfflineVideo(url = item.url, status = OfflineVideo.STATUS_DOWNLOADED))

        model.convertToFile(item).join()
        assertEquals("INITA", File(requireNotNull(repository.getById(item.id)?.url)).readText())
        assertTrue(File(requireNotNull(item.url)).isFile)
        assertEquals("INIT", File(dir, "init.mp4").readText())
        assertEquals("A", File(dir, "a.ts").readText())
    }

    @Test
    fun finishLocalAndDocumentChatAtTheSavedByteOffset() = runBlocking {
        for (shared in listOf(false, true)) {
            for (started in listOf(false, true)) {
                val chat = folder.newFile()
                val prefix = "{\"title\":\"caf\u00e9\"" + if (started) ",\"comments\":[1" else ""
                chat.writeText(prefix + "unfinished tail")
                val url = if (shared) {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", chat).toString()
                } else chat.path
                val item = save(OfflineVideo(
                    live = true, chatUrl = url, liveCommentsArrayStarted = started, chatBytes = prefix.toByteArray().size.toLong(),
                ))
                model.finishDownload(item).join()
                assertEquals(OfflineVideo.STATUS_DOWNLOADED, repository.getById(item.id)?.status)
                assertEquals(prefix + if (started) "]}" else "}", chat.readText())
            }
        }
    }

    @Test
    fun invalidCheckpointsNeverEraseOrPadTheLog() = runBlocking {
        for (offset in listOf(0L, 500L)) {
            val chat = folder.newFile().apply { writeText("partial") }
            val item = save(OfflineVideo(live = true, chatUrl = chat.path, chatBytes = offset))
            model.finishDownload(item).join()
            assertEquals("partial", chat.readText())
            assertEquals(OfflineVideo.STATUS_FAILED, repository.getById(item.id)?.status)
        }
    }
}
