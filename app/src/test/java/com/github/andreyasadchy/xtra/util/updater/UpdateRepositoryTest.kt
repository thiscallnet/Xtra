package com.github.andreyasadchy.xtra.util.updater

import android.app.DownloadManager
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.util.C
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UpdateRepositoryTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun oldHistoryRemainsUsableUntilAPublisherMarkerCanBeRecovered() {
        val latest = "v2.58.7-build.2"
        val previous = "v2.58.7-build.1"
        val preferences = MemoryPreferences().apply {
            edit {
                val old = listOf(
                    CachedUpdateRelease(latest, "2.58.7", 2, listOf("Fixed playback")),
                    CachedUpdateRelease(previous, "2.58.7", 1, listOf("Wait for the next frame", "Run CodeQL")),
                )
                putString(C.UPDATE_RELEASE_HISTORY, json.encodeToString(old))
                putBoolean(C.UPDATE_RELEASE_HISTORY_COMPLETE, true)
                putInt(C.UPDATE_RELEASE_HISTORY_NOTES_VERSION, 1)
            }
        }
        var fetches = 0
        val source = object : ReleaseSource {
            override suspend fun fetch(url: String, networkLibrary: String?) = response(latest)
            override suspend fun fetchHistory(url: String, networkLibrary: String?, page: Int) = buildJsonArray {
                if (++fetches == 1) throw UnknownHostException()
                add(buildJsonObject {
                    put("tag_name", previous)
                    put("assets", buildJsonArray {})
                    put("body", "* Wait for the next frame by @a in https://github.com/org/repo/pull/42 <!-- xtra-internal -->")
                })
            }
        }
        fun check(): UpdateRepository {
            // Run the in-memory check synchronously. Restoring the previous candidate
            // also emits Available, before a fresh history request has even started.
            val repository = UpdateRepository(
                TestContext(preferences), source, MemoryDownloadStore(), coroutineDispatcher = Dispatchers.Unconfined,
            )
            repository.check(null)
            assertTrue(repository.state.value is UpdateState.Available)
            return repository
        }
        val offline = check()
        assertTrue(offline.releaseHistoryComplete.value)
        assertEquals(listOf("Wait for the next frame"), offline.recentReleases().last().structuredReleaseNotes.items.map { it.text })
        assertEquals(listOf(latest), check().recentReleases().map { it.id })
        assertEquals(listOf(latest), check().recentReleases().map { it.id })
        assertEquals(2, fetches)
    }

    @Test
    fun checkAndDownloadUseTheSelectedAbiSha256() {
        val universalSha = "a".repeat(64)
        val arm64Sha = "b".repeat(64)
        val downloads = MemoryDownloadStore()
        val repository = UpdateRepository(
            TestContext(MemoryPreferences()),
            QueueReleaseSource(listOf(Result.success(responseWithArtifact("v2.58.7", arm64Sha)))),
            downloads,
            supportedAbis = { listOf("arm64-v8a") },
        )

        repository.check(null)
        val available = awaitState(repository) { it is UpdateState.Available } as UpdateState.Available
        assertEquals(arm64Sha, available.release.expectedSha256)
        assertTrue(available.release.expectedSha256 != universalSha)

        repository.download(available.release)
        val downloading = awaitState(repository) { it is UpdateState.Downloading } as UpdateState.Downloading
        assertEquals(arm64Sha, downloading.release.expectedSha256)
        assertEquals(arm64Sha, downloads.enqueuedRelease?.expectedSha256)
    }

    @Test
    fun downloadedReleaseSurvivesFailedRefresh() {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val source = QueueReleaseSource(listOf(Result.failure(UnknownHostException())))
        val repository = UpdateRepository(TestContext(preferences), source, downloadStore = downloads)

        awaitState(repository) { it is UpdateState.Downloaded }
        repository.check(null)
        val error = awaitState(repository) { it is UpdateState.Error } as UpdateState.Error

        assertEquals(UpdateStage.CHECK, error.stage)
        assertEquals("v2.58.6-build.125", error.release?.id)
        assertEquals(UpdatePrimaryAction.INSTALL, error.primaryAction())
        assertTrue(error.hasActionableUpdate())
        assertNotNull(error.artifact)
        assertEquals("v2.58.6-build.125", preferences.getString(C.UPDATE_AVAILABLE_VERSION, null))
        assertTrue(downloads.records.containsKey(125L))
    }

    @Test
    fun staleReleaseDownloadActionIsRejectedAfterARefresh() {
        val preferences = MemoryPreferences().apply { persistRelease("v2.58.6-build.125") }
        val downloads = MemoryDownloadStore()
        val source = QueueReleaseSource(listOf(Result.success(response("v2.58.6-build.126"))))
        val repository = UpdateRepository(
            TestContext(preferences),
            source,
            downloadStore = downloads,
        )

        val oldRelease = (awaitState(repository) { it is UpdateState.Available } as UpdateState.Available).release
        repository.check(null)
        awaitState(repository) { it is UpdateState.Available && it.release.id == "v2.58.6-build.126" }

        repository.download(oldRelease)
        Thread.sleep(100)

        assertEquals("v2.58.6-build.126", preferences.getString(C.UPDATE_AVAILABLE_VERSION, null))
        assertTrue(downloads.records.isEmpty())
        assertTrue(downloads.removed.isEmpty())
    }

    @Test
    fun downloadCompletionEntryPointReturnsAfterStateIsDurable() = runBlocking {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = UpdateDownloadRecord(
                status = DownloadManager.STATUS_RUNNING,
                downloadedBytes = 5L,
                totalBytes = 10L,
                uri = null,
            )
        }
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
        )
        awaitState(repository) { it is UpdateState.Downloading }

        downloads.records[125L] = successfulRecord()
        repository.handleDownloadComplete(125L)

        assertTrue(repository.state.value is UpdateState.Downloaded)
    }

    @Test
    fun installWinsAndCheckLeavesItsReleaseAuthoritativeUntilInstallTerminates() = runBlocking {
        val preferences = MemoryPreferences().apply {
            persistDownloadedRelease("v2.58.6-build.125", 125L)
        }
        val downloads = MemoryDownloadStore().apply { records[125L] = successfulRecord() }
        val preparer = BlockingCommitInstallPreparer()
        val source = QueueReleaseSource(listOf(Result.success(response("v2.58.6-build.126"))))
        val repository = UpdateRepository(
            TestContext(preferences),
            source,
            downloadStore = downloads,
            installPreparer = preparer,
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        repository.install()
        assertTrue(preparer.commitStarted.await(1, TimeUnit.SECONDS))
        assertTrue(repository.state.value is UpdateState.Installing)

        try {
            repository.check(null)
            delay(100)

            assertTrue(repository.state.value is UpdateState.Installing)
            assertEquals("v2.58.6-build.125", preferences.getString(C.UPDATE_AVAILABLE_VERSION, null))
            assertEquals(0, source.calls)
        } finally {
            preparer.releaseCommit.countDown()
        }

        awaitCondition { preparer.commitReturned }
        delay(100)
        assertTrue(repository.state.value is UpdateState.Installing)
        assertEquals("v2.58.6-build.125", preferences.getString(C.UPDATE_AVAILABLE_VERSION, null))
        assertEquals(0, source.calls)
    }

    @Test
    fun cancellationWinsOverAnInFlightDownloadReconciliation() = runBlocking {
        val preferences = MemoryPreferences()
        val downloads = BlockingQueryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        downloads.records[125L] = runningRecord()
        downloads.blockNextQuery()
        val completion = launch(Dispatchers.Default) {
            repository.handleDownloadComplete(125L)
        }
        assertTrue(downloads.queryStarted.await(1, TimeUnit.SECONDS))

        repository.cancelDownload()
        delay(100)
        assertTrue(downloads.removed.isEmpty())

        downloads.releaseQuery.countDown()
        completion.join()
        awaitCondition { downloads.removed.contains(125L) }
        awaitState(repository) { it is UpdateState.Available }
        delay(100)

        assertTrue(repository.state.value is UpdateState.Available)
        assertFalse(repository.state.value is UpdateState.Downloading)
    }

    @Test
    fun staleInstallCallbackDoesNotConsumeTheCurrentUpdate() = runBlocking {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        setPrivateField(repository, "activeInstallSessionId", 42)
        setPrivateField(repository, "activeInstallReleaseId", "v2.58.6-build.125")
        repository.handleInstallResult(
            android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED,
            callbackReleaseId = "v2.58.4-build.124",
            callbackSessionId = 42,
        )

        assertTrue(repository.state.value is UpdateState.Downloaded)
        assertTrue(downloads.records.containsKey(125L))
    }

    @Test
    fun installSessionOwnershipIsPersistedBeforeCommit() {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val preparer = RecordingInstallPreparer(preferences)
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
            installPreparer = preparer,
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        repository.install()
        awaitState(repository) { preparer.commitSawSessionId != null }

        assertEquals(42, preparer.commitSawSessionId)
        assertEquals("v2.58.6-build.125", preparer.commitSawReleaseId)
        assertTrue(preparer.commitSawCommitStarted)
        assertEquals(42, preferences.getInt(C.UPDATE_INSTALL_SESSION_ID, -1))
        assertEquals("v2.58.6-build.125", preferences.getString(C.UPDATE_INSTALL_RELEASE_ID, null))
    }

    @Test
    fun commitFailureRestoresTheDownloadedStateAndClearsSessionOwnership() {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val preparer = RecordingInstallPreparer(preferences, failCommit = true)
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
            installPreparer = preparer,
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        repository.install()
        awaitState(repository) { it is UpdateState.Downloaded && preparer.abandoned }

        assertEquals(-1, preferences.getInt(C.UPDATE_INSTALL_SESSION_ID, -1))
        assertNull(preferences.getString(C.UPDATE_INSTALL_RELEASE_ID, null))
    }

    @Test
    fun missingDownloadedArtifactBecomesRetryableDownloadAndRetryQueuesFreshDownload() = runBlocking {
        val preferences = MemoryPreferences().apply {
            persistDownloadedRelease("v2.58.6-build.125", 125L)
        }
        val downloads = MemoryDownloadStore().apply { records[125L] = successfulRecord() }
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
            installPreparer = MissingArtifactInstallPreparer(),
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        repository.install()
        val error = awaitState(repository) {
            it is UpdateState.Error && it.cause == UpdateError.DownloadedFileMissing
        } as UpdateState.Error

        assertEquals(UpdateStage.DOWNLOAD, error.stage)
        assertTrue(error.retryable)
        assertEquals("v2.58.6-build.125", error.release?.id)
        assertNull(error.artifact)
        assertEquals(UpdateRetryAction.DOWNLOAD, error.retryAction())
        assertTrue(downloads.removed.contains(125L))
        assertEquals(-1L, preferences.getLong(C.UPDATE_DOWNLOAD_ID, -1L))

        repository.retry()
        awaitState(repository) { it is UpdateState.Downloading }
        assertEquals(1, downloads.enqueued.size)
        assertTrue(downloads.records.containsKey(downloads.enqueued.single()))
    }

    @Test
    fun repeatedInstallTapsPrepareOnlyOneSession() {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val preparer = RecordingInstallPreparer(preferences)
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
            installPreparer = preparer,
        )
        awaitState(repository) { it is UpdateState.Downloaded }

        repository.install()
        awaitState(repository) { it is UpdateState.Installing && it.sessionId == 42 }
        repository.install()
        Thread.sleep(100)

        assertEquals(1, preparer.prepareCalls)
    }

    @Test
    fun processDeathAfterCommitKeepsTheOwnedSessionUntilItsCallback() = runBlocking {
        val preferences = MemoryPreferences()
        val downloads = MemoryDownloadStore().apply {
            preferences.persistDownloadedRelease("v2.58.6-build.125", 125L)
            records[125L] = successfulRecord()
        }
        val preparer = RecordingInstallPreparer(preferences)
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
            installPreparer = preparer,
        )
        awaitState(repository) { it is UpdateState.Downloaded }
        repository.install()
        awaitState(repository) {
            it is UpdateState.Installing && it.sessionId == 42 && preparer.commitSawSessionId != null
        }
        assertTrue(preferences.getBoolean(C.UPDATE_INSTALL_COMMIT_STARTED, false))

        val sessions = RecordingInstallSessionStore(
            UpdateInstallSessionSnapshot(
                committed = false,
                sealed = false,
                terminal = false,
                commitStateKnown = false,
            ),
            recommitResult = true,
        )
        val recovered = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            downloadStore = downloads,
            installSessionStore = sessions,
        )
        awaitState(recovered) { it is UpdateState.Installing && it.sessionId == 42 }
        assertEquals(1, sessions.recommitCalls)

        recovered.handleInstallResult(
            android.content.pm.PackageInstaller.STATUS_SUCCESS,
            callbackReleaseId = "v2.58.6-build.125",
            callbackSessionId = 42,
        )

        assertTrue(recovered.state.value is UpdateState.Idle)
        assertTrue(sessions.abandoned.isEmpty())
    }

    @Test
    fun resetAbandonsAnActiveInstallSessionBeforeClearingOwnership() {
        val preferences = MemoryPreferences().apply {
            persistRelease("v2.58.6-build.125")
            edit {
                putInt(C.UPDATE_INSTALL_SESSION_ID, 42)
                putString(C.UPDATE_INSTALL_RELEASE_ID, "v2.58.6-build.125")
            }
        }
        val sessions = RecordingInstallSessionStore(
            UpdateInstallSessionSnapshot(committed = true, sealed = true, terminal = false),
        )
        val repository = UpdateRepository(
            TestContext(preferences),
            QueueReleaseSource(emptyList()),
            null,
            installSessionStore = sessions,
        )
        awaitState(repository) { it is UpdateState.Installing }

        repository.reset()
        awaitState(repository) { it is UpdateState.Idle }

        assertEquals(listOf(42), sessions.abandoned)
        assertEquals(-1, preferences.getInt(C.UPDATE_INSTALL_SESSION_ID, -1))
        assertNull(preferences.getString(C.UPDATE_INSTALL_RELEASE_ID, null))
    }

    @Test
    fun automaticChecksRespectTheSettingsPreferenceStore() {
        val tokenPreferences = MemoryPreferences()
        val settingsPreferences = MemoryPreferences().apply {
            edit { putBoolean(C.UPDATE_CHECK_ENABLED, false) }
        }
        val source = QueueReleaseSource(listOf(Result.success(response("v2.58.6-build.132"))))
        val repository = UpdateRepository(TestContext(tokenPreferences, settingsPreferences), source, null)

        repository.checkIfDue(null)
        Thread.sleep(100)
        assertEquals(0, source.calls)

        settingsPreferences.edit { putBoolean(C.UPDATE_CHECK_ENABLED, true) }
        repository.checkIfDue(null)
        awaitState(repository) { it is UpdateState.Available }
        assertEquals(1, source.calls)
    }

    @Test
    fun resetCancelsInFlightCheckAndLeavesNoPreResetStateOrPrompt() = runBlocking {
        val preferences = MemoryPreferences()
        val source = BlockingReleaseSource(response("v2.58.6-build.132"))
        val repository = UpdateRepository(TestContext(preferences), source, null)
        val events = mutableListOf<String>()
        val collector = launch(Dispatchers.Default) {
            repository.automaticPromptEvents.collect { events += it.id }
        }
        delay(50)

        repository.check(null, automatic = true)
        source.started.await()
        assertTrue(repository.state.value is UpdateState.Checking)

        repository.reset()
        source.release.complete(Unit)
        awaitState(repository) { it === UpdateState.Idle }
        delay(100)
        collector.cancel()

        assertNull(preferences.getString(C.UPDATE_AVAILABLE_VERSION, null))
        assertNull(preferences.getString(C.UPDATE_DOWNLOAD_FILE, null))
        assertEquals(-1, preferences.getInt(C.UPDATE_INSTALL_SESSION_ID, -1))
        assertTrue(events.isEmpty())
    }

    private fun awaitState(repository: UpdateRepository, predicate: (UpdateState) -> Boolean): UpdateState {
        repeat(200) {
            val state = repository.state.value
            if (predicate(state)) return state
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for updater state; got ${repository.state.value}")
    }

    private fun awaitCondition(predicate: () -> Boolean) {
        repeat(200) {
            if (predicate()) return
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for condition")
    }

    private fun response(tag: String, includeApk: Boolean = true, expectedVersionCode: Long? = null): JsonObject {
        val assets = if (includeApk) {
            "[{\"name\":\"app-release.apk\",\"content_type\":\"application/vnd.android.package-archive\",\"browser_download_url\":\"https://example.test/app-release.apk\",\"size\":10}]"
        } else {
            "[{\"name\":\"notes.txt\",\"content_type\":\"text/plain\",\"browser_download_url\":\"https://example.test/notes.txt\",\"size\":10}]"
        }
        val metadata = expectedVersionCode?.let { ",\n              \"xtra_release_metadata\": {\"versionCode\": $it}" }.orEmpty()
        return json.parseToJsonElement(
            """
            {
              "tag_name": "$tag",
              "name": "Xtra $tag",
              "body": "Fix something",
              "html_url": "https://example.test/releases/1",
              "draft": false,
              "prerelease": false,
              "assets": $assets$metadata
            }
            """.trimIndent()
        ).jsonObject
    }

    private fun responseWithArtifact(tag: String, artifactSha: String): JsonObject {
        return JsonObject(
            response(tag).toMutableMap().apply {
                    put(
                    "xtra_release_metadata",
                    kotlinx.serialization.json.buildJsonObject {
                        put("versionName", "2.58.7")
                        put("versionCode", 294L)
                        put("sha256", "a".repeat(64))
                        put("artifacts", kotlinx.serialization.json.buildJsonArray {
                            add(kotlinx.serialization.json.buildJsonObject {
                                put("name", "app-arm64-v8a-release.apk")
                                put("sha256", artifactSha)
                            })
                        })
                    },
                )
                put(
                    "assets",
                    kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.buildJsonObject {
                            put("name", "app-release.apk")
                            put("content_type", UpdateRepository.APK_MIME_TYPE)
                            put("browser_download_url", "https://example.test/app-release.apk")
                            put("size", 10L)
                        })
                        add(kotlinx.serialization.json.buildJsonObject {
                            put("name", "app-arm64-v8a-release.apk")
                            put("content_type", UpdateRepository.APK_MIME_TYPE)
                            put("browser_download_url", "https://example.test/app-arm64-v8a-release.apk")
                            put("size", 10L)
                        })
                    },
                )
            },
        )
    }

    private fun MemoryPreferences.persistRelease(tag: String) {
        edit {
            putString(C.UPDATE_AVAILABLE_VERSION, tag)
            putString(C.UPDATE_AVAILABLE_TITLE, "Xtra $tag")
            putString(C.UPDATE_AVAILABLE_BODY, "Old release")
            putString(C.UPDATE_AVAILABLE_URL, "https://example.test/old")
            putString(C.UPDATE_AVAILABLE_DOWNLOAD_URL, "https://example.test/old.apk")
            putString(C.UPDATE_AVAILABLE_ASSET_NAME, "app-release.apk")
            putLong(C.UPDATE_AVAILABLE_SIZE, 10L)
        }
    }

    private fun MemoryPreferences.persistDownloadedRelease(tag: String, downloadId: Long) {
        persistRelease(tag)
        edit {
            putLong(C.UPDATE_DOWNLOAD_ID, downloadId)
            putString(C.UPDATE_DOWNLOAD_FILE, "xtra-update-$downloadId.apk")
        }
    }

    private fun successfulRecord(): UpdateDownloadRecord = UpdateDownloadRecord(
        status = DownloadManager.STATUS_SUCCESSFUL,
        downloadedBytes = 10L,
        totalBytes = 10L,
        uri = null,
        fileAvailable = true,
    )

    private fun runningRecord(): UpdateDownloadRecord = UpdateDownloadRecord(
        status = DownloadManager.STATUS_RUNNING,
        downloadedBytes = 5L,
        totalBytes = 10L,
        uri = null,
    )

    private fun setPrivateField(repository: UpdateRepository, name: String, value: Any?) {
        UpdateRepository::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(repository, value)
        }
    }

    private class QueueReleaseSource(private val results: List<Result<JsonObject>>) : ReleaseSource {
        var calls = 0
            private set

        override suspend fun fetch(url: String, networkLibrary: String?): JsonObject {
            calls++
            return results.getOrNull(calls - 1)?.getOrThrow()
                ?: throw AssertionError("Unexpected release request")
        }
    }

    private class BlockingReleaseSource(private val result: JsonObject) : ReleaseSource {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()

        override suspend fun fetch(url: String, networkLibrary: String?): JsonObject {
            started.complete(Unit)
            withContext(NonCancellable) { release.await() }
            returned.complete(Unit)
            return result
        }
    }

    private class MemoryDownloadStore : UpdateDownloadStore {
        val records = mutableMapOf<Long, UpdateDownloadRecord>()
        val removed = mutableListOf<Long>()
        val enqueued = mutableListOf<Long>()
        var enqueuedRelease: UpdateRelease? = null
        private var nextId = 1000L

        override fun enqueue(release: UpdateRelease, asset: UpdateAsset, fileName: String): Long {
            enqueuedRelease = release
            val id = nextId++
            enqueued += id
            records[id] = UpdateDownloadRecord(DownloadManager.STATUS_PENDING, 0L, asset.size, null)
            return id
        }

        override fun remove(id: Long) {
            removed += id
            records.remove(id)
        }

        override fun query(id: Long): UpdateDownloadRecord? = records[id]
    }

    private class BlockingQueryDownloadStore : UpdateDownloadStore {
        val records = mutableMapOf<Long, UpdateDownloadRecord>()
        val removed = mutableListOf<Long>()
        val queryStarted = CountDownLatch(1)
        val releaseQuery = CountDownLatch(1)
        @Volatile private var blockNext = false

        fun blockNextQuery() {
            blockNext = true
        }

        override fun enqueue(release: UpdateRelease, asset: UpdateAsset, fileName: String): Long = error("Unexpected enqueue")

        override fun remove(id: Long) {
            removed += id
            records.remove(id)
        }

        override fun query(id: Long): UpdateDownloadRecord? {
            val result = records[id]
            if (blockNext) {
                blockNext = false
                queryStarted.countDown()
                releaseQuery.await()
            }
            return result
        }
    }

    private class RecordingInstallPreparer(
        private val preferences: SharedPreferences,
        private val failCommit: Boolean = false,
        private val failPrepare: Boolean = false,
    ) : UpdateInstallPreparer {
        var prepareCalls = 0
            private set
        var commitSawSessionId: Int? = null
            private set
        var commitSawReleaseId: String? = null
            private set
        var commitSawCommitStarted: Boolean = false
            private set
        var abandoned = false
            private set

        override fun prepare(release: UpdateRelease, artifact: DownloadedArtifact): PreparedUpdateInstall {
            prepareCalls++
            if (failPrepare) throw IOException("prepare failed")
            return object : PreparedUpdateInstall {
                override val sessionId: Int = 42

                override fun commit() {
                    commitSawSessionId = preferences.getInt(C.UPDATE_INSTALL_SESSION_ID, -1)
                        .takeIf { it >= 0 }
                    commitSawReleaseId = preferences.getString(C.UPDATE_INSTALL_RELEASE_ID, null)
                    commitSawCommitStarted = preferences.getBoolean(C.UPDATE_INSTALL_COMMIT_STARTED, false)
                    if (failCommit) throw IOException("commit failed")
                }

                override fun abandon() {
                    abandoned = true
                }
            }
        }
    }

    private class MissingArtifactInstallPreparer : UpdateInstallPreparer {
        override fun prepare(release: UpdateRelease, artifact: DownloadedArtifact): PreparedUpdateInstall =
            throw UpdateException(UpdateError.DownloadedFileMissing)
    }

    private class BlockingCommitInstallPreparer : UpdateInstallPreparer {
        val commitStarted = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        @Volatile var commitReturned = false

        override fun prepare(release: UpdateRelease, artifact: DownloadedArtifact): PreparedUpdateInstall =
            object : PreparedUpdateInstall {
                override val sessionId: Int = 42

                override fun commit() {
                    commitStarted.countDown()
                    releaseCommit.await()
                    commitReturned = true
                }

                override fun abandon() = Unit
            }
    }

    private class RecordingInstallSessionStore(
        private val snapshot: UpdateInstallSessionSnapshot?,
        private val recommitResult: Boolean = false,
    ) : UpdateInstallSessionStore {
        val abandoned = mutableListOf<Int>()
        var recommitCalls = 0
            private set

        override fun inspect(sessionId: Int): UpdateInstallSessionSnapshot? = snapshot

        override fun recommit(sessionId: Int, releaseId: String): Boolean {
            recommitCalls++
            return recommitResult
        }

        override fun abandon(sessionId: Int) {
            abandoned += sessionId
        }
    }

    private class TestContext(
        private val tokenPreferences: SharedPreferences,
        private val settingsPreferences: SharedPreferences = tokenPreferences,
    ) : ContextWrapper(null) {

        override fun getPackageName(): String = "com.github.andreyasadchy.xtra.test"

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            if (name == "prefs2") tokenPreferences else settingsPreferences

        override fun getApplicationContext(): Context = this

    }

    private class MemoryPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = values.toMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? = values[key] as? Set<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (values[key] as? Number)?.toInt() ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (values[key] as? Number)?.toLong() ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (values[key] as? Number)?.toFloat() ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = put(key, value)
            override fun putStringSet(key: String?, value: Set<String>?): SharedPreferences.Editor = put(key, value)
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = put(key, value)
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = put(key, value)
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = put(key, value)
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = put(key, value)
            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removals += key
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                values.keys.toList().forEach(removals::add)
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                removals.forEach(values::remove)
                updates.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
            private fun <T> put(key: String?, value: T): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }
        }
    }
}
