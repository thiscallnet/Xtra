package com.github.andreyasadchy.xtra

import android.app.Application
import android.net.http.HttpEngine
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.room.migration.Migration
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.db.ChannelStreamStartsDatabase
import com.github.andreyasadchy.xtra.db.MetadataCacheMigrations
import com.github.andreyasadchy.xtra.db.SearchHistoryMigrations
import com.github.andreyasadchy.xtra.db.StreamFeedMigrations
import com.github.andreyasadchy.xtra.db.GameFeedMigrations
import com.github.andreyasadchy.xtra.db.NotificationMigrations
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.ui.main.LiveNotificationMonitor
import com.github.andreyasadchy.xtra.ui.main.LiveNotificationScheduler
import com.github.andreyasadchy.xtra.db.EmoteUsageMigrations
import com.github.andreyasadchy.xtra.db.ViewingStatsMigrations
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsCategory
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsField
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsFieldKey
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsPhase
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsSeverity
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsTransport
import com.github.andreyasadchy.xtra.repository.AuthRepository
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.ChannelSortRepository
import com.github.andreyasadchy.xtra.repository.ChannelStreamStartsRepository
import com.github.andreyasadchy.xtra.repository.GameSortRepository
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.DropsRepository
import com.github.andreyasadchy.xtra.repository.EmoteUsageRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.LocalGameFollowsRepository
import com.github.andreyasadchy.xtra.repository.MetadataCache
import com.github.andreyasadchy.xtra.repository.NotificationsRepository
import com.github.andreyasadchy.xtra.repository.StreamStartsBackup
import com.github.andreyasadchy.xtra.repository.TwitchNotificationsRepository
import com.github.andreyasadchy.xtra.repository.TwitchPrivateGqlClient
import com.github.andreyasadchy.xtra.repository.WatchStreakReminderRepository
import com.github.andreyasadchy.xtra.repository.WatchStreakReminderStateStore
import com.github.andreyasadchy.xtra.repository.WhispersRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.repository.preload.StreamPreloadCoordinator
import com.github.andreyasadchy.xtra.repository.preload.StreamMedia3Runtime
import com.github.andreyasadchy.xtra.repository.preload.StreamPlaybackConfigurationStore
import com.github.andreyasadchy.xtra.repository.SearchHistoryRepository
import com.github.andreyasadchy.xtra.repository.StreamCreatedAtHydrator
import com.github.andreyasadchy.xtra.repository.RecommendationsRepository
import com.github.andreyasadchy.xtra.repository.SavedFiltersRepository
import com.github.andreyasadchy.xtra.repository.ViewingStatsRepository
import com.github.andreyasadchy.xtra.repository.auth.AuthSessionMaintainer
import com.github.andreyasadchy.xtra.repository.auth.TwitchWebSessionManager
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedCache
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedPager
import com.github.andreyasadchy.xtra.repository.streamfeed.StreamFeedRefreshCoordinator
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedCache
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedPager
import com.github.andreyasadchy.xtra.repository.gamefeed.GameFeedRefreshCoordinator
import com.github.andreyasadchy.xtra.ui.common.StreamPreviewCoordinator
import com.github.andreyasadchy.xtra.ui.following.overview.FollowingOverviewSections
import com.github.andreyasadchy.xtra.ui.statistics.StatisticsCategoryImageResolver
import com.github.andreyasadchy.xtra.ui.player.PlaybackPersistence
import com.github.andreyasadchy.xtra.ui.player.captions.LiveCaptionManager
import com.github.andreyasadchy.xtra.ui.player.captions.MoonshineModelManager
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.Twemoji
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.CoilChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.SelectedChatCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.TwitchChatCatalogSource
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatModerationDisplayMode
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatReward
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatRewardCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.session.ChatSessionManager
import com.github.andreyasadchy.xtra.ui.chat.v2.session.LiveChatSessionSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.session.RecentChatHistoryRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.session.RecentChatHistoryPage
import com.github.andreyasadchy.xtra.ui.chat.v2.session.RecentChatHistorySource
import com.github.andreyasadchy.xtra.ui.chat.v2.session.loadRecentChatTail
import com.github.andreyasadchy.xtra.ui.chat.v2.session.historyTimestampMs
import com.github.andreyasadchy.xtra.ui.chat.v2.session.recentChatMessages
import com.github.andreyasadchy.xtra.ui.main.ChatBubbleManager
import com.github.andreyasadchy.xtra.ui.main.DropsLiveUpdateManager
import com.github.andreyasadchy.xtra.ui.main.PredictionLiveUpdateManager
import com.github.andreyasadchy.xtra.model.gql.video.nextCursor
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreview
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewRepository
import com.github.andreyasadchy.xtra.ui.player.currentRecording
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.player.loadRecordingCandidates
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatEventParser
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatTransport
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.TwitchChatTransportConfig
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.VIEWER_CHAT_STATUS_QUERY
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.ViewerChatNotices
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.noticeText
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.parseViewerChatRestriction
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.github.andreyasadchy.xtra.ui.chat.v2.transport.SevenTvPresenceReporter
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.diagnostics.DiagnosticsLogger
import com.github.andreyasadchy.xtra.util.isRecentChatHistoryEnabled
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.github.andreyasadchy.xtra.util.viewingstats.ViewingStatsRecorder
import com.github.andreyasadchy.xtra.util.watch.PrimaryPlaybackWatchStateStore
import com.github.andreyasadchy.xtra.util.updater.ReleaseClient
import com.github.andreyasadchy.xtra.util.updater.UpdateRepository
import com.github.andreyasadchy.xtra.util.DatabaseRestoreRecovery
import com.github.andreyasadchy.xtra.ui.settings.SettingsRestoreCoordinator
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

private const val RECENT_HISTORY_WINDOW_SECONDS = 10 * 60
private const val RECENT_HISTORY_LOG_TAG = "RecentChatHistory"

@OptIn(UnstableApi::class)
class XtraModule(private val application: Application) {

    private val blockedChatUsersMutex = Mutex()
    private var blockedChatUsersViewerId: String? = null
    private var blockedChatUsersLastAttemptAt = 0L
    private var blockedChatUsersLoadedViewerId: String? = null
    private var blockedChatUsersRefreshJob: Job? = null
    private var blockedChatUserIds = emptySet<String>()
    private var blockedChatUserLogins = emptySet<String>()

    suspend fun isBlockedChatUser(userId: String?, userLogin: String?): Boolean {
        val viewerId = application.tokenPrefs().getString(C.USER_ID, null)
            ?.takeIf(String::isNotBlank) ?: return false
        var initialRefresh: Job? = null
        blockedChatUsersMutex.withLock {
            if (blockedChatUsersViewerId != viewerId) {
                blockedChatUsersViewerId = viewerId
                blockedChatUsersLastAttemptAt = 0L
                blockedChatUsersLoadedViewerId = null
                blockedChatUsersRefreshJob = null
                blockedChatUserIds = emptySet()
                blockedChatUserLogins = emptySet()
            }

            val refreshJob = blockedChatUsersRefreshJob?.takeIf(Job::isActive)
            if (refreshJob != null) {
                if (blockedChatUsersLoadedViewerId != viewerId) initialRefresh = refreshJob
            } else if (System.currentTimeMillis() - blockedChatUsersLastAttemptAt >= 30_000L) {
                blockedChatUsersLastAttemptAt = System.currentTimeMillis()
                val refresh = (application as XtraApp).applicationScope.launch(
                    context = Dispatchers.IO,
                    start = CoroutineStart.LAZY,
                ) {
                    refreshBlockedChatUsers(viewerId)
                }
                blockedChatUsersRefreshJob = refresh
                refresh.start()
                if (blockedChatUsersLoadedViewerId != viewerId) initialRefresh = refresh
            }
        }

        // The first load gates chat messages; later refreshes use the last successful snapshot
        // so network latency cannot stall the serialized chat event processor.
        initialRefresh?.join()
        return blockedChatUsersMutex.withLock {
            if (blockedChatUsersViewerId != viewerId) return@withLock false
            userId?.let(blockedChatUserIds::contains) == true ||
                userLogin?.lowercase(Locale.ROOT)?.let(blockedChatUserLogins::contains) == true
        }
    }

    private suspend fun refreshBlockedChatUsers(viewerId: String) {
        try {
            val scopes = application.tokenPrefs().getString(C.TOKEN_SCOPES, null)
                .orEmpty().split(Regex("\\s+")).toSet()
            val webToken = application.tokenPrefs().getString(C.GQL_TOKEN_WEB, null)
            val ids = linkedSetOf<String>()
            val logins = linkedSetOf<String>()
            if (!webToken.isNullOrBlank()) {
                val headers = TwitchApiHelper.getGQLHeaders(application, true)
                val response = graphQLRepository.executeRawOperation(
                    application.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    headers,
                    "CurrentUserBlockedUsers",
                    """
                    query CurrentUserBlockedUsers {
                        currentUser {
                            blockedUsers { id login displayName }
                        }
                    }
                    """.trimIndent(),
                )
                val users = response["data"]!!.jsonObject["currentUser"]!!.jsonObject["blockedUsers"]!!.jsonArray
                users.forEach { item ->
                    val user = item.jsonObject
                    user["id"]?.jsonPrimitive?.content?.takeIf(String::isNotBlank)?.let(ids::add)
                    user["login"]?.jsonPrimitive?.content?.takeIf(String::isNotBlank)
                        ?.lowercase(Locale.ROOT)?.let(logins::add)
                }
            } else if ("user:read:blocked_users" in scopes) {
                val headers = TwitchApiHelper.getHelixHeaders(application)
                val network = application.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                var cursor: String? = null
                val seenCursors = mutableSetOf<String>()
                do {
                    val response = helixRepository.getBlockedUsers(
                        networkLibrary = network,
                        headers = headers,
                        broadcasterId = viewerId,
                        cursor = cursor,
                    )
                    response.data.forEach { user ->
                        user.id?.takeIf(String::isNotBlank)?.let(ids::add)
                        user.login?.takeIf(String::isNotBlank)?.lowercase(Locale.ROOT)?.let(logins::add)
                    }
                    cursor = response.pagination?.cursor
                    if (!cursor.isNullOrBlank() && !seenCursors.add(cursor)) {
                        error("Twitch repeated the blocked-user pagination cursor")
                    }
                } while (!cursor.isNullOrBlank())
            } else error("Blocked-user access is unavailable")

            blockedChatUsersMutex.withLock {
                if (blockedChatUsersViewerId == viewerId) {
                    blockedChatUserIds = ids
                    blockedChatUserLogins = logins
                    blockedChatUsersLoadedViewerId = viewerId
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Keep the last successful list during transient authentication/network errors.
        }
    }

    val playbackPersistence by lazy {
        PlaybackPersistence(this)
    }

    val streamFeedCache by lazy {
        StreamFeedCache(database)
    }

    internal fun observeLiveStreams(streams: List<Stream>) {
        if (streams.isEmpty() || !application.prefs().getBoolean(C.LIVE_NOTIFICATIONS_ENABLED, false) ||
            !LiveNotificationScheduler.isRealtime(application)
        ) return
        (application as XtraApp).applicationScope.launch(Dispatchers.IO) {
            try {
                LiveNotificationMonitor(application).observed(streams)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("LiveNotificationMonitor", "Stream observation failed", e)
            }
        }
    }

    val streamFeedRefreshCoordinator by lazy {
        StreamFeedRefreshCoordinator(
            cache = streamFeedCache,
            onLivePage = ::observeLiveStreams,
            onFollowedStreamsRefreshed = { streams ->
                // Start history is only collected while the Expected Soon shelf is enabled.
                val shelves = FollowingOverviewSections.visibleKeys(
                    application.prefs().getString(C.UI_FOLLOWING_OVERVIEW_SECTIONS, null),
                )
                if (FollowingOverviewSections.EXPECTED_SOON in shelves) {
                    channelStreamStartsRepository.recordLiveStreams(streams)
                }
            },
        )
    }

    val streamFeedPager by lazy {
        StreamFeedPager(streamFeedCache, streamFeedRefreshCoordinator)
    }

    val gameFeedCache by lazy {
        GameFeedCache(database)
    }

    val gameFeedRefreshCoordinator by lazy {
        GameFeedRefreshCoordinator(gameFeedCache)
    }

    val gameFeedPager by lazy {
        GameFeedPager(gameFeedCache, gameFeedRefreshCoordinator)
    }

    val moonshineModelManager by lazy {
        MoonshineModelManager(application.applicationContext, okHttpClient.value)
    }

    val liveCaptionManager by lazy {
        LiveCaptionManager(
            context = application.applicationContext,
            modelManager = moonshineModelManager,
        )
    }

    val streamMedia3Runtime by lazy {
        StreamMedia3Runtime(application, this, configurationStore = streamPlaybackConfigurationStore)
    }

    val streamPlaybackConfigurationStore by lazy {
        StreamPlaybackConfigurationStore(application)
    }

    internal val streamPreloadCoordinatorLazy = lazy {
        StreamPreloadCoordinator(
            context = application,
            playerRepository = playerRepository,
            streamFeedRefreshCoordinator = streamFeedRefreshCoordinator,
            mediaPreloadRuntime = streamMedia3Runtime,
            configurationStore = streamPlaybackConfigurationStore,
        )
    }

    val streamPreloadCoordinator by streamPreloadCoordinatorLazy

    private val streamPreviewCoordinatorLazy = lazy {
        StreamPreviewCoordinator(
            context = application,
            mediaRuntime = streamMedia3Runtime,
            urlCoordinator = streamPreloadCoordinator,
            streamFeedRefreshCoordinator = streamFeedRefreshCoordinator,
        )
    }

    val streamPreviewCoordinator by streamPreviewCoordinatorLazy

    fun onStreamPreloadAppForeground() {
        if (streamPreloadCoordinatorLazy.isInitialized()) streamPreloadCoordinator.onAppForeground()
        if (streamPreviewCoordinatorLazy.isInitialized()) streamPreviewCoordinator.onAppForeground()
    }

    fun onStreamPreloadAppBackground() {
        if (streamPreloadCoordinatorLazy.isInitialized()) streamPreloadCoordinator.onAppBackground()
        if (streamPreviewCoordinatorLazy.isInitialized()) streamPreviewCoordinator.onAppBackground()
    }

    val metadataCache by lazy {
        MetadataCache(database, json)
    }

    val httpEngine = lazy {
        if (Build.VERSION.SDK_INT >= 34 ||
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7
        ) {
            try {
                HttpEngine.Builder(application).apply {
                    addQuicHint("gql.twitch.tv", 443, 443)
                    addQuicHint("www.twitch.tv", 443, 443)
                    addQuicHint("7tv.io", 443, 443)
                    addQuicHint("cdn.7tv.app", 443, 443)
                    addQuicHint("api.betterttv.net", 443, 443)
                }.build()
            } catch (error: RuntimeException) {
                Log.w("HttpEngine", "Initialization failed; using OkHttp (${error.javaClass.simpleName})")
                null
            } catch (error: LinkageError) {
                Log.w("HttpEngine", "Platform implementation unavailable; using OkHttp (${error.javaClass.simpleName})")
                null
            }
        } else {
            null
        }
    }

    val httpExecutor = lazy {
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "xtra-http").apply {
                isDaemon = true
            }
        }
    }
    val okHttpClient = lazy {
        OkHttpClient.Builder().apply {
            if (BuildConfig.DEBUG) {
                val sensitiveQueryParameter = Regex(
                    "([?&](?:token|access_token|client_secret|password|code)=)[^&\\s]+",
                    RegexOption.IGNORE_CASE,
                )
                addInterceptor(HttpLoggingInterceptor { message ->
                    Log.d("OkHttp", message.replace(sensitiveQueryParameter, "\$1<redacted>"))
                }.apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                    redactHeader("Authorization")
                    redactHeader("Cookie")
                    redactHeader("Set-Cookie")
                    redactHeader("Client-Id")
                    redactHeader("Client-Integrity")
                    redactHeader("X-Device-Id")
                    redactHeader("Client-Session-Id")
                })
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                val sslContext = SSLContext.getInstance("TLSv1.3")
                sslContext.init(null, arrayOf(trustManager.value), null)
                sslSocketFactory(sslContext.socketFactory, trustManager.value)
            }
        }.build()
    }

    val updateRepository by lazy {
        UpdateRepository(
            application,
            ReleaseClient(httpEngine, httpExecutor, okHttpClient, json),
            diagnosticsLogger = diagnosticsLogger,
        )
    }

    val trustManager = lazy {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        keyStore.load(null, null)
        var count = 0
        val certificateFactory = CertificateFactory.getInstance("X.509")
        application.resources.openRawResource(R.raw.isrgrootx1).use {
            val certificate = certificateFactory.generateCertificate(it)
            keyStore.setCertificateEntry("cert_0", certificate)
            count += 1
        }
        val defaultTrustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        defaultTrustManagerFactory.init(null as KeyStore?)
        val defaultTrustManager = defaultTrustManagerFactory.trustManagers.first() as X509TrustManager
        defaultTrustManager.acceptedIssuers.forEach {
            keyStore.setCertificateEntry("cert_$count", it)
            count += 1
        }
        val trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagerFactory.init(keyStore)
        trustManagerFactory.trustManagers.first() as X509TrustManager
    }

    val json by lazy {
        Json { ignoreUnknownKeys = true }
    }

    val database by lazy {
        // Recover any interrupted file swap before Room can create a missing
        // database path and accidentally discard both restore candidates.
        DatabaseRestoreRecovery.recoverBeforeDatabaseOpen(application)
        val pendingRestore = DatabaseRestoreRecovery.hasPendingRestore(application)
        val candidate = try {
            buildDatabase(application)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (!pendingRestore) throw error
            SettingsRestoreCoordinator.markDatabaseValidationFailed(application, error.message)
            DatabaseRestoreRecovery.rollback(application)
            buildDatabase(application)
        }
        if (!pendingRestore) {
            candidate
        } else {
            try {
                // Opening the database forces Room's complete schema validation
                // before the retained pre-restore files are discarded.
                candidate.openHelper.writableDatabase
                if (!SettingsRestoreCoordinator.hasPending(application)) {
                    DatabaseRestoreRecovery.complete(application)
                }
                candidate
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                candidate.close()
                SettingsRestoreCoordinator.markDatabaseValidationFailed(application, error.message)
                DatabaseRestoreRecovery.rollback(application)
                buildDatabase(application)
            }
        }
    }

    private fun buildDatabase(application: Application): AppDatabase = Room.databaseBuilder(application, AppDatabase::class.java, "database").apply {
            addMigrations(
                Migration(9, 10) { db ->
                    db.execSQL("DELETE FROM emotes")
                },
                Migration(10, 11) { db ->
                    db.execSQL("ALTER TABLE videos ADD COLUMN videoId TEXT DEFAULT null")
                },
                Migration(11, 12) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS local_follows_games (game_id TEXT NOT NULL, game_name TEXT, boxArt TEXT, PRIMARY KEY (game_id))")
                },
                Migration(12, 13) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT NOT NULL, source_url TEXT NOT NULL, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER NOT NULL, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, status INTEGER NOT NULL, type TEXT, videoId TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                },
                Migration(13, 14) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, status INTEGER, type TEXT, videoId TEXT, is_bookmark INTEGER, userType TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id = id, is_vod = is_vod FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                    db.execSQL("CREATE TABLE IF NOT EXISTS vod_bookmark_ignored_users (user_id TEXT NOT NULL, PRIMARY KEY (user_id))")
                },
                Migration(14, 15) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, status INTEGER NOT NULL, type TEXT, videoId TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT OR IGNORE INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id = id, is_vod = is_vod FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                    db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (id TEXT NOT NULL, userId TEXT, userLogin TEXT, userName TEXT, userLogo TEXT, gameId TEXT, gameName TEXT, title TEXT, createdAt TEXT, thumbnail TEXT, type TEXT, duration TEXT, PRIMARY KEY (id))")
                },
                Migration(15, 16) { db ->
                    db.execSQL("ALTER TABLE bookmarks ADD COLUMN userType TEXT DEFAULT null")
                    db.execSQL("ALTER TABLE bookmarks ADD COLUMN userBroadcasterType TEXT DEFAULT null")
                },
                Migration(16, 17) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS sort_channel (id TEXT NOT NULL, saveSort INTEGER, videoSort TEXT, videoType TEXT, clipPeriod TEXT, PRIMARY KEY (id))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS sort_game (id TEXT NOT NULL, saveSort INTEGER, videoSort TEXT, videoPeriod TEXT, videoType TEXT, videoLanguageIndex INTEGER, clipPeriod TEXT, clipLanguageIndex INTEGER, PRIMARY KEY (id))")
                },
                Migration(17, 18) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS recent_emotes1 (name TEXT NOT NULL, url1x TEXT, url2x TEXT, url3x TEXT, url4x TEXT, used_at INTEGER NOT NULL, PRIMARY KEY (name))")
                    db.execSQL("INSERT INTO recent_emotes1 (name, url1x, used_at) SELECT name, url, used_at FROM recent_emotes")
                    db.execSQL("DROP TABLE recent_emotes")
                    db.execSQL("ALTER TABLE recent_emotes1 RENAME TO recent_emotes")
                },
                Migration(18, 19) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks1 (videoId TEXT, userId TEXT, userLogin TEXT, userName TEXT, userType TEXT, userBroadcasterType TEXT, userLogo TEXT, gameId TEXT, gameName TEXT, title TEXT, createdAt TEXT, thumbnail TEXT, type TEXT, duration TEXT, animatedPreviewURL TEXT, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO bookmarks1 (videoId, userId, userLogin, userName, userType, userBroadcasterType, userLogo, gameId, gameName, title, createdAt, thumbnail, type, duration) SELECT id, userId, userLogin, userName, userType, userBroadcasterType, userLogo, gameId, gameName, title, createdAt, thumbnail, type, duration FROM bookmarks")
                    db.execSQL("DROP TABLE bookmarks")
                    db.execSQL("ALTER TABLE bookmarks1 RENAME TO bookmarks")
                    db.execSQL("CREATE TABLE IF NOT EXISTS local_follows1 (userId TEXT, userLogin TEXT, userName TEXT, channelLogo TEXT, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO local_follows1 (userId, userLogin, userName, channelLogo) SELECT user_id, user_login, user_name, channelLogo FROM local_follows")
                    db.execSQL("DROP TABLE local_follows")
                    db.execSQL("ALTER TABLE local_follows1 RENAME TO local_follows")
                    db.execSQL("CREATE TABLE IF NOT EXISTS local_follows_games1 (gameId TEXT, gameName TEXT, boxArt TEXT, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO local_follows_games1 (gameId, gameName, boxArt) SELECT game_id, game_name, boxArt FROM local_follows_games")
                    db.execSQL("DROP TABLE local_follows_games")
                    db.execSQL("ALTER TABLE local_follows_games1 RENAME TO local_follows_games")
                    db.execSQL("CREATE TABLE IF NOT EXISTS requests1 (offline_video_id INTEGER NOT NULL, url TEXT NOT NULL, path TEXT NOT NULL, video_id TEXT, video_type TEXT, segment_from INTEGER, segment_to INTEGER, PRIMARY KEY (offline_video_id), FOREIGN KEY('offline_video_id') REFERENCES videos('id') ON DELETE CASCADE)")
                    db.execSQL("INSERT INTO requests1 (offline_video_id, url, path, video_id, segment_from, segment_to) SELECT offline_video_id, url, path, video_id, segment_from, segment_to FROM requests")
                    db.execSQL("DROP TABLE requests")
                    db.execSQL("ALTER TABLE requests1 RENAME TO requests")
                },
                Migration(19, 20) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS recent_emotes1 (name TEXT NOT NULL, used_at INTEGER NOT NULL, PRIMARY KEY (name))")
                    db.execSQL("INSERT INTO recent_emotes1 (name, used_at) SELECT name, used_at FROM recent_emotes")
                    db.execSQL("DROP TABLE recent_emotes")
                    db.execSQL("ALTER TABLE recent_emotes1 RENAME TO recent_emotes")
                },
                Migration(20, 21) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS requests1 (offline_video_id INTEGER NOT NULL, url TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY (offline_video_id), FOREIGN KEY('offline_video_id') REFERENCES videos('id') ON DELETE CASCADE)")
                    db.execSQL("INSERT INTO requests1 (offline_video_id, url, path) SELECT offline_video_id, url, path FROM requests")
                    db.execSQL("DROP TABLE requests")
                    db.execSQL("ALTER TABLE requests1 RENAME TO requests")
                },
                Migration(21, 22) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, status INTEGER NOT NULL, type TEXT, videoId TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                    db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks1 (videoId TEXT, userId TEXT, userLogin TEXT, userName TEXT, userType TEXT, userBroadcasterType TEXT, userLogo TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, title TEXT, createdAt TEXT, thumbnail TEXT, type TEXT, duration TEXT, animatedPreviewURL TEXT, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO bookmarks1 (videoId, userId, userLogin, userName, userType, userBroadcasterType, userLogo, gameId, gameName, title, createdAt, thumbnail, type, duration, animatedPreviewURL, id) SELECT videoId, userId, userLogin, userName, userType, userBroadcasterType, userLogo, gameId, gameName, title, createdAt, thumbnail, type, duration, animatedPreviewURL, id FROM bookmarks")
                    db.execSQL("DROP TABLE bookmarks")
                    db.execSQL("ALTER TABLE bookmarks1 RENAME TO bookmarks")
                    db.execSQL("CREATE TABLE IF NOT EXISTS local_follows_games1 (gameId TEXT, gameSlug TEXT, gameName TEXT, boxArt TEXT, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO local_follows_games1 (gameId, gameName, boxArt, id) SELECT gameId, gameName, boxArt, id FROM local_follows_games")
                    db.execSQL("DROP TABLE local_follows_games")
                    db.execSQL("ALTER TABLE local_follows_games1 RENAME TO local_follows_games")
                },
                Migration(22, 23) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, downloadPath TEXT, fromTime INTEGER, toTime INTEGER, status INTEGER NOT NULL, type TEXT, videoId TEXT, quality TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, status, type, videoId, id, is_vod FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                },
                Migration(23, 24) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT NOT NULL, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, downloadPath TEXT, fromTime INTEGER, toTime INTEGER, status INTEGER NOT NULL, type TEXT, videoId TEXT, quality TEXT, downloadChat INTEGER, downloadChatEmotes INTEGER, chatProgress INTEGER, chatUrl TEXT, id INTEGER NOT NULL, is_vod INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, downloadPath, fromTime, toTime, status, type, videoId, quality, id, is_vod) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, downloadPath, fromTime, toTime, status, type, videoId, quality, id, is_vod FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                },
                Migration(24, 25) { db ->
                    db.execSQL("DROP TABLE requests")
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, bytes INTEGER NOT NULL, downloadPath TEXT, fromTime INTEGER, toTime INTEGER, status INTEGER NOT NULL, type TEXT, videoId TEXT, clipId TEXT, quality TEXT, downloadChat INTEGER NOT NULL, downloadChatEmotes INTEGER NOT NULL, chatProgress INTEGER NOT NULL, maxChatProgress INTEGER NOT NULL, chatBytes INTEGER NOT NULL, chatOffsetSeconds INTEGER NOT NULL, chatUrl TEXT, playlistToFile INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, bytes, downloadPath, fromTime, toTime, status, type, videoId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, id) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, 0, downloadPath, fromTime, toTime, status, type, videoId, quality, 0, 0, 0, 100, 0, 0, chatUrl, 0, id FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                },
                Migration(25, 26) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, bytes INTEGER NOT NULL, downloadPath TEXT, fromTime INTEGER, toTime INTEGER, status INTEGER NOT NULL, type TEXT, videoId TEXT, clipId TEXT, quality TEXT, downloadChat INTEGER NOT NULL, downloadChatEmotes INTEGER NOT NULL, chatProgress INTEGER NOT NULL, maxChatProgress INTEGER NOT NULL, chatBytes INTEGER NOT NULL, chatOffsetSeconds INTEGER NOT NULL, chatUrl TEXT, playlistToFile INTEGER NOT NULL, live INTEGER NOT NULL, lastSegmentUrl TEXT, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, bytes, downloadPath, fromTime, toTime, status, type, videoId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, live, id) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, max_progress, downloadPath, fromTime, toTime, status, type, videoId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, 0, id FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                },
                Migration(26, 27) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS shown_notifications (channelId TEXT NOT NULL, startedAt INTEGER NOT NULL, PRIMARY KEY (channelId))")
                },
                Migration(27, 28) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS notifications (channelId TEXT NOT NULL, PRIMARY KEY (channelId))")
                },
                Migration(28, 29) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS translate_all_messages (channelId TEXT NOT NULL, PRIMARY KEY (channelId))")
                },
                Migration(29, 30) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS sort_game1 (id TEXT NOT NULL, saveSort INTEGER, videoSort TEXT, videoPeriod TEXT, videoType TEXT, videoLanguages TEXT, clipPeriod TEXT, clipLanguages TEXT, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO sort_game1 (id, saveSort, videoSort, videoPeriod, videoType, clipPeriod) SELECT id, saveSort, videoSort, videoPeriod, videoType, clipPeriod FROM sort_game")
                    db.execSQL("DROP TABLE sort_game")
                    db.execSQL("ALTER TABLE sort_game1 RENAME TO sort_game")
                },
                Migration(30, 31) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS sort_game1 (id TEXT NOT NULL, streamSort TEXT, streamTags TEXT, streamLanguages TEXT, videoSort TEXT, videoPeriod TEXT, videoType TEXT, videoLanguages TEXT, clipPeriod TEXT, clipLanguages TEXT, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO sort_game1 (id, videoSort, videoPeriod, videoType, videoLanguages, clipPeriod, clipLanguages) SELECT id, videoSort, videoPeriod, videoType, videoLanguages, clipPeriod, clipLanguages FROM sort_game WHERE saveSort=1")
                    db.execSQL("DROP TABLE sort_game")
                    db.execSQL("ALTER TABLE sort_game1 RENAME TO sort_game")
                    db.execSQL("CREATE TABLE IF NOT EXISTS sort_channel1 (id TEXT NOT NULL, videoSort TEXT, videoType TEXT, clipPeriod TEXT, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO sort_channel1 (id, videoSort, videoType, clipPeriod) SELECT id, videoSort, videoType, clipPeriod FROM sort_channel WHERE saveSort=1")
                    db.execSQL("DROP TABLE sort_channel")
                    db.execSQL("ALTER TABLE sort_channel1 RENAME TO sort_channel")
                },
                Migration(31, 32) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS filters (id INTEGER NOT NULL, gameId TEXT, gameSlug TEXT, gameName TEXT, tags TEXT, languages TEXT, PRIMARY KEY (id))")
                },
                Migration(32, 33) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS recent_search (id INTEGER NOT NULL, query TEXT NOT NULL, type TEXT NOT NULL, lastSearched INTEGER NOT NULL, PRIMARY KEY (id))")
                },
                Migration(33, 34) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS playback_states (type TEXT, streamId TEXT, videoId TEXT, clipId TEXT, offlineVideoId INTEGER, channelId TEXT, channelLogin TEXT, channelName TEXT, channelImage TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, title TEXT, thumbnail TEXT, createdAt TEXT, viewerCount INTEGER, durationSeconds INTEGER, videoType TEXT, videoOffsetSeconds INTEGER, videoAnimatedPreviewURL TEXT, position INTEGER, paused INTEGER NOT NULL, qualities TEXT, quality TEXT, previousQuality TEXT, restoreQuality INTEGER NOT NULL, playlistUrl TEXT, restorePlaylist INTEGER NOT NULL, useCustomProxy INTEGER NOT NULL, skipAccessToken INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (id))")
                },
                Migration(34, 35) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, bytes INTEGER NOT NULL, downloadPath TEXT, fromTime INTEGER, toTime INTEGER, status INTEGER NOT NULL, type TEXT, videoId TEXT, clipId TEXT, quality TEXT, downloadChat INTEGER NOT NULL, downloadChatEmotes INTEGER NOT NULL, chatProgress INTEGER NOT NULL, maxChatProgress INTEGER NOT NULL, chatBytes INTEGER NOT NULL, chatOffsetSeconds INTEGER NOT NULL, chatUrl TEXT, playlistToFile INTEGER NOT NULL, live INTEGER NOT NULL, lastSegmentUrl TEXT, liveCommentsArrayStarted INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, bytes, downloadPath, fromTime, toTime, status, type, videoId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, live, lastSegmentUrl, liveCommentsArrayStarted, id) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, bytes, downloadPath, fromTime, toTime, status, type, videoId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, live, lastSegmentUrl, 0, id FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                },
                Migration(35, 36) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS videos1 (url TEXT, source_url TEXT, source_start_position INTEGER, name TEXT, channel_id TEXT, channel_login TEXT, channel_name TEXT, channel_logo TEXT, thumbnail TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, duration INTEGER, upload_date INTEGER, download_date INTEGER, last_watch_position INTEGER, progress INTEGER NOT NULL, max_progress INTEGER NOT NULL, bytes INTEGER NOT NULL, downloadPath TEXT, fromTime INTEGER, toTime INTEGER, status INTEGER NOT NULL, type TEXT, videoId TEXT, videoCreatedAt TEXT, clipId TEXT, quality TEXT, downloadChat INTEGER NOT NULL, downloadChatEmotes INTEGER NOT NULL, chatProgress INTEGER NOT NULL, maxChatProgress INTEGER NOT NULL, chatBytes INTEGER NOT NULL, chatOffsetSeconds INTEGER NOT NULL, chatUrl TEXT, playlistToFile INTEGER NOT NULL, live INTEGER NOT NULL, lastSegmentUrl TEXT, liveCommentsArrayStarted INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO videos1 (url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, bytes, downloadPath, fromTime, toTime, status, type, videoId, clipId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, live, lastSegmentUrl, liveCommentsArrayStarted, id) SELECT url, source_url, source_start_position, name, channel_id, channel_login, channel_name, channel_logo, thumbnail, gameId, gameSlug, gameName, duration, upload_date, download_date, last_watch_position, progress, max_progress, bytes, downloadPath, fromTime, toTime, status, type, videoId, clipId, quality, downloadChat, downloadChatEmotes, chatProgress, maxChatProgress, chatBytes, chatOffsetSeconds, chatUrl, playlistToFile, live, lastSegmentUrl, liveCommentsArrayStarted, id FROM videos")
                    db.execSQL("DROP TABLE videos")
                    db.execSQL("ALTER TABLE videos1 RENAME TO videos")
                    db.execSQL("CREATE TABLE IF NOT EXISTS playback_states1 (type TEXT, streamId TEXT, videoId TEXT, clipId TEXT, offlineVideoId INTEGER, channelId TEXT, channelLogin TEXT, channelName TEXT, channelImage TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, title TEXT, thumbnail TEXT, createdAt TEXT, viewerCount INTEGER, durationSeconds INTEGER, videoType TEXT, videoOffsetSeconds INTEGER, videoCreatedAt TEXT, videoAnimatedPreviewURL TEXT, position INTEGER, paused INTEGER NOT NULL, qualities TEXT, quality TEXT, previousQuality TEXT, restoreQuality INTEGER NOT NULL, playlistUrl TEXT, restorePlaylist INTEGER NOT NULL, useCustomProxy INTEGER NOT NULL, skipAccessToken INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO playback_states1 (type, streamId, videoId, clipId, offlineVideoId, channelId, channelLogin, channelName, channelImage, gameId, gameSlug, gameName, title, thumbnail, createdAt, viewerCount, durationSeconds, videoType, videoOffsetSeconds, videoAnimatedPreviewURL, position, paused, qualities, quality, previousQuality, restoreQuality, playlistUrl, restorePlaylist, useCustomProxy, skipAccessToken, id) SELECT type, streamId, videoId, clipId, offlineVideoId, channelId, channelLogin, channelName, channelImage, gameId, gameSlug, gameName, title, thumbnail, createdAt, viewerCount, durationSeconds, videoType, videoOffsetSeconds, videoAnimatedPreviewURL, position, paused, qualities, quality, previousQuality, restoreQuality, playlistUrl, restorePlaylist, useCustomProxy, skipAccessToken, id FROM playback_states")
                    db.execSQL("DROP TABLE playback_states")
                    db.execSQL("ALTER TABLE playback_states1 RENAME TO playback_states")
                },
                Migration(36, 37) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS playback_states1 (type TEXT, streamId TEXT, videoId TEXT, clipId TEXT, offlineVideoId INTEGER, channelId TEXT, channelLogin TEXT, channelName TEXT, channelImage TEXT, gameId TEXT, gameSlug TEXT, gameName TEXT, title TEXT, thumbnail TEXT, createdAt TEXT, viewerCount INTEGER, durationSeconds INTEGER, videoType TEXT, videoOffsetSeconds INTEGER, videoCreatedAt TEXT, videoAnimatedPreviewURL TEXT, videoUrl TEXT, position INTEGER, paused INTEGER NOT NULL, qualities TEXT, quality TEXT, previousQuality TEXT, restoreQuality INTEGER NOT NULL, playlistUrl TEXT, restorePlaylist INTEGER NOT NULL, useCustomProxy INTEGER NOT NULL, skipAccessToken INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY (id))")
                    db.execSQL("INSERT INTO playback_states1 (type, streamId, videoId, clipId, offlineVideoId, channelId, channelLogin, channelName, channelImage, gameId, gameSlug, gameName, title, thumbnail, createdAt, viewerCount, durationSeconds, videoType, videoOffsetSeconds, videoCreatedAt, videoAnimatedPreviewURL, position, paused, qualities, quality, previousQuality, restoreQuality, playlistUrl, restorePlaylist, useCustomProxy, skipAccessToken, id) SELECT type, streamId, videoId, clipId, offlineVideoId, channelId, channelLogin, channelName, channelImage, gameId, gameSlug, gameName, title, thumbnail, createdAt, viewerCount, durationSeconds, videoType, videoOffsetSeconds, videoCreatedAt, videoAnimatedPreviewURL, position, paused, qualities, quality, previousQuality, restoreQuality, playlistUrl, restorePlaylist, useCustomProxy, skipAccessToken, id FROM playback_states")
                    db.execSQL("DROP TABLE playback_states")
                    db.execSQL("ALTER TABLE playback_states1 RENAME TO playback_states")
                },
                Migration(37, 38) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS notification_events (eventId TEXT NOT NULL, channelId TEXT NOT NULL, streamId TEXT, channelLogin TEXT, channelName TEXT, channelImageURL TEXT, gameName TEXT, title TEXT, thumbnailURL TEXT, createdAt TEXT, viewerCount INTEGER, startedAt INTEGER NOT NULL, queuedAt INTEGER NOT NULL, PRIMARY KEY (eventId))")
                },
                ViewingStatsMigrations.FROM_38,
                ViewingStatsMigrations.FROM_HISTORICAL_39,
                // Version 39 only contained the removed notification log table.
                Migration(39, 37) { db ->
                    db.execSQL("DROP TABLE IF EXISTS live_notification_logs")
                },
                Migration(39, 38) { db ->
                    db.execSQL("DROP TABLE IF EXISTS live_notification_logs")
                    db.execSQL("CREATE TABLE IF NOT EXISTS notification_events (eventId TEXT NOT NULL, channelId TEXT NOT NULL, streamId TEXT, channelLogin TEXT, channelName TEXT, channelImageURL TEXT, gameName TEXT, title TEXT, thumbnailURL TEXT, createdAt TEXT, viewerCount INTEGER, startedAt INTEGER NOT NULL, queuedAt INTEGER NOT NULL, PRIMARY KEY (eventId))")
                },
                StreamFeedMigrations.FROM_40,
                StreamFeedMigrations.FROM_41,
                MetadataCacheMigrations.FROM_42,
                StreamFeedMigrations.FROM_43,
                ViewingStatsMigrations.FROM_44,
                Migration(45, 46) { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS favorite_emotes (provider TEXT NOT NULL, emote_id TEXT NOT NULL, favorited_at INTEGER NOT NULL, PRIMARY KEY (provider, emote_id))")
                },
                Migration(46, 47) { db ->
                    db.execSQL("ALTER TABLE favorite_emotes ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0")
                },
                Migration(47, 48) { db ->
                    db.execSQL("""
                        CREATE TABLE IF NOT EXISTS video_history (
                            id INTEGER NOT NULL PRIMARY KEY,
                            position INTEGER NOT NULL,
                            durationSeconds INTEGER,
                            channelId TEXT,
                            channelLogin TEXT,
                            channelName TEXT,
                            channelImageURL TEXT,
                            title TEXT,
                            thumbnailURL TEXT,
                            gameId TEXT,
                            gameSlug TEXT,
                            gameName TEXT,
                            createdAt TEXT,
                            updatedAt INTEGER NOT NULL
                        )
                    """.trimIndent())
                },
                Migration(48, 49) { db ->
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_videos_url ON videos(url)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_videos_status ON videos(status)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_videos_videoId ON videos(videoId)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_videos_channel_id ON videos(channel_id)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_video_history_updatedAt ON video_history(updatedAt)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_video_history_channelId ON video_history(channelId)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_recent_search_type_lastSearched ON recent_search(type, lastSearched)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_recent_search_query_type ON recent_search(query, type)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_videoId ON bookmarks(videoId)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_userId ON bookmarks(userId)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_notification_events_channelId ON notification_events(channelId)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_notification_events_queuedAt ON notification_events(queuedAt)")
                },
                GameFeedMigrations.FROM_49,
                NotificationMigrations.FROM_50,
                EmoteUsageMigrations.FROM_51,
                StreamFeedMigrations.FROM_52,
                StreamFeedMigrations.FROM_53,
                SearchHistoryMigrations.FROM_54,
            )
        }.build()

    val authRepository by lazy {
        AuthRepository(httpEngine, httpExecutor, okHttpClient, json)
    }

    val authSessionMaintainer by lazy {
        AuthSessionMaintainer(application, authRepository)
    }

    val diagnosticsLogger by lazy {
        DiagnosticsLogger(application)
    }

    val twitchWebSessionManager by lazy {
        TwitchWebSessionManager(application, authRepository, authSessionMaintainer, diagnosticsLogger)
    }

    val bookmarksRepository by lazy {
        BookmarksRepository(database.bookmarks(), database.bookmarkIgnoredUsers(), database.offlineVideos())
    }

    val channelSortRepository by lazy {
        ChannelSortRepository(database.channelSort())
    }

    val gameSortRepository by lazy {
        GameSortRepository(database.gameSort())
    }

    val graphQLRepository by lazy {
        GraphQLRepository(
            httpEngine = httpEngine,
            httpExecutor = httpExecutor,
            okHttpClient = okHttpClient,
            json = json,
            twitchWebSessionManager = twitchWebSessionManager,
            diagnosticsLogger = diagnosticsLogger,
        )
    }

    val dropsRepository by lazy {
        DropsRepository(application, graphQLRepository, metadataCache, diagnosticsLogger)
    }

    val twitchPrivateGqlClient by lazy {
        TwitchPrivateGqlClient(
            httpEngine = httpEngine,
            httpExecutor = httpExecutor,
            okHttpClient = okHttpClient,
            json = json,
            twitchWebSessionManager = twitchWebSessionManager,
            diagnosticsLogger = diagnosticsLogger,
        )
    }

    val twitchNotificationsRepository by lazy {
        TwitchNotificationsRepository(application, twitchPrivateGqlClient, metadataCache)
    }

    val whispersRepository by lazy {
        WhispersRepository(application, twitchPrivateGqlClient, graphQLRepository, metadataCache)
    }

    val helixRepository by lazy {
        HelixRepository(httpEngine, httpExecutor, okHttpClient, json, diagnosticsLogger)
    }

    val localChannelFollowsRepository by lazy {
        LocalChannelFollowsRepository(
            localChannelFollowsDao = database.localChannelFollows(),
            offlineVideosDao = database.offlineVideos(),
            bookmarksDao = database.bookmarks(),
            onChanged = { streamFeedRefreshCoordinator.invalidateFollowedFeeds() },
        )
    }

    val localGameFollowsRepository by lazy {
        LocalGameFollowsRepository(database.localGameFollows())
    }

    val streamCreatedAtHydrator by lazy {
        StreamCreatedAtHydrator(graphQLRepository, (application as XtraApp).applicationScope)
    }

    val recommendationsRepository by lazy {
        RecommendationsRepository(application, graphQLRepository, localChannelFollowsRepository, streamCreatedAtHydrator, metadataCache)
    }

    val notificationsRepository by lazy {
        NotificationsRepository(database.shownNotifications(), database.notificationUsers(), database.notificationEvents(), graphQLRepository, helixRepository)
    }

    val watchStreakReminderStateStore by lazy {
        WatchStreakReminderStateStore(application)
    }

    val watchStreakReminderRepository by lazy {
        WatchStreakReminderRepository(
            context = application,
            twitchNotificationsRepository = twitchNotificationsRepository,
            notificationsRepository = notificationsRepository,
            graphQLRepository = graphQLRepository,
            stateStore = watchStreakReminderStateStore,
        )
    }

    val offlineVideosRepository by lazy {
        OfflineVideosRepository(database.offlineVideos(), database.bookmarks(), application.filesDir)
    }

    val playerRepository by lazy {
        PlayerRepository(httpEngine, httpExecutor, okHttpClient, json, database.recentEmotes(), database.favoriteEmotes(), database.translatedChannels(), database.videoPositions(), database.videoHistory(), database.playbackStates(), graphQLRepository, helixRepository, diagnosticsLogger)
    }

    val emoteUsageRepository by lazy {
        EmoteUsageRepository(database.emoteUsage())
    }

    val searchHistoryRepository by lazy {
        SearchHistoryRepository(database.searchHistory())
    }

    val savedFiltersRepository by lazy {
        SavedFiltersRepository(database.savedFilters())
    }

    val channelStreamStartsRepository by lazy {
        ChannelStreamStartsRepository(
            database = channelStreamStartsDatabase,
            pendingImportFile = File(application.noBackupFilesDir, StreamStartsBackup.PENDING_IMPORT_FILE),
        )
    }

    private val channelStreamStartsDatabase by lazy {
        Room.databaseBuilder(application, ChannelStreamStartsDatabase::class.java, "channel_stream_starts.db").build()
    }

    val viewingStatsRepository by lazy {
        ViewingStatsRepository(database.viewingStats())
    }

    val viewingStatsCategoryImageResolver by lazy {
        StatisticsCategoryImageResolver(application.applicationContext, helixRepository)
    }

    val viewingStatsRecorder by lazy {
        ViewingStatsRecorder(viewingStatsRepository)
    }

    val primaryPlaybackWatchState by lazy {
        PrimaryPlaybackWatchStateStore()
    }

    val chatAssetLoader: ChatAssetLoader by lazy {
        CoilChatAssetLoader(application.applicationContext)
    }

    /** Process-owned, bounded asset state shared by disposable chat renderers. */
    val chatAssetRepository by lazy {
        ChatAssetRepository(
            scope = (application as XtraApp).applicationScope,
            loader = chatAssetLoader,
            isBulkAsset = { key -> Twemoji.isAsset(key) },
        )
    }

    val chatClipPreviewRepository by lazy {
        val appContext = application.applicationContext
        ChatClipPreviewRepository(
            scope = (application as XtraApp).applicationScope,
            loader = { slug ->
                val network = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                val clip = graphQLRepository.loadQueryClip(
                    network,
                    TwitchApiHelper.getGQLHeaders(appContext, true),
                    slug,
                ).data?.clip ?: return@ChatClipPreviewRepository null
                ChatClipPreview(
                    title = clip.title,
                    broadcasterName = clip.broadcaster?.displayName ?: clip.broadcaster?.login,
                    creatorName = clip.curator?.displayName ?: clip.curator?.login,
                    thumbnailUrl = TwitchApiHelper.getClipThumbnail(clip.thumbnailURL),
                    gameName = clip.game?.displayName,
                    durationSeconds = clip.durationSeconds,
                    createdAt = clip.createdAt?.toString(),
                )
            },
        )
    }

    /** Process-owned live chat entry point. ChatFragment only observes its active handle. */
    private var selectedRecording: RecordingLookup? = null

    /** Start validated Twitch history on selection. Third-party fallback stays session-owned. */
    @Synchronized
    internal fun prepareRecording(channelId: String, streamId: String?) {
        selectedRecording?.cancel()
        val scope = (application as XtraApp).applicationScope
        val lookup = RecordingLookup(channelId, scope, streamId, settings = {
            application.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP) to TwitchApiHelper.getGQLHeaders(application, true)
        }) { network, headers, preview ->
            twitchHistory(LiveChatSessionSpec(channelId, "", streamId), network, headers, preview)
        }
        selectedRecording = lookup
        scope.launch {
            delay(5_000)
            synchronized(this@XtraModule) {
                if (selectedRecording === lookup) {
                    selectedRecording = null
                    lookup.cancel()
                }
            }
        }
    }

    private suspend fun twitchHistory(
        liveSpec: LiveChatSessionSpec,
        network: String?,
        headers: Map<String, String>,
        preview: suspend (List<ChatMessage>) -> Unit,
    ): List<ChatMessage> {
        // Recording lookup needs only the channel identity. Validate the live
        // broadcast independently before accepting any replay messages.
        val vod = coroutineScope {
            val recordings = async {
                graphQLRepository.loadRecordingCandidates(network, headers, liveSpec.channelId, liveSpec.channelLogin)
            }
            val stream = graphQLRepository.loadQueryUserChannelPage(
                network, headers, id = liveSpec.channelId,
                login = liveSpec.channelLogin.takeIf { liveSpec.channelId.isBlank() },
            ).data?.user?.stream
            val start = stream?.createdAt?.toString()?.let {
                kotlin.time.Instant.parseOrNull(it)?.toEpochMilliseconds()
            }
            if (start == null || start <= 0L || (liveSpec.streamId != null && liveSpec.streamId != stream.id)) {
                recordings.cancel()
                return@coroutineScope null
            }
            recordings.await().currentRecording(start)
        } ?: return emptyList()
        val vodStartMs = runCatching { kotlin.time.Instant.parse(vod.createdAt).toEpochMilliseconds() }.getOrNull()
        val currentOffset = vodStartMs?.let {
            ((System.currentTimeMillis() - it).coerceAtLeast(0L) / 1000L).toInt()
        } ?: 0
        val offset = (currentOffset - RECENT_HISTORY_WINDOW_SECONDS).coerceAtLeast(0)
        val started = android.os.SystemClock.elapsedRealtime()
        var pages = 0
        val history = loadRecentChatTail(offset, currentOffset, enough = { items ->
            val now = System.currentTimeMillis()
            items.asSequence().filter { !it.id.isNullOrBlank() && it.historyTimestampMs(vodStartMs, now) <= now }
                .distinctBy { it.id }
                .take(100).count() == 100
        }, preview = { items ->
            val rows = items.recentChatMessages(liveSpec.channelId, vodStartMs)
            if (rows.isNotEmpty()) preview(rows)
        }) { pageOffset, cursor ->
            pages++
            val comments = graphQLRepository.loadVideoMessages(
                network, headers, vod.id, offset = pageOffset, cursor = cursor,
            ).data?.video?.comments
            val items = comments?.edges.orEmpty().mapNotNull { it?.node }
            RecentChatHistoryPage(
                items = items,
                hasNextPage = comments?.pageInfo?.hasNextPage == true,
                nextCursor = comments?.nextCursor,
            )
        }
        if (BuildConfig.DEBUG) {
            Log.d("RecentChatHistory", "replay pages=$pages items=${history.size} elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}")
        }
        return history.recentChatMessages(liveSpec.channelId, vodStartMs)
    }

    internal val selectedChatCatalog by lazy { SelectedChatCatalog(application, (application as XtraApp).applicationScope) }

    val chatSessionManager by lazy {
        val appContext = application.applicationContext
        ChatSessionManager(
            scrollbackLimit = {
                appContext.prefs().getString(C.CHAT_SCROLLBACK_LIMIT, "600")?.toIntOrNull()?.coerceIn(600, 30000) ?: 600
            },
            parentScope = (application as XtraApp).applicationScope,
            diagnosticsLogger = diagnosticsLogger,
            allowMessage = { message -> !isBlockedChatUser(message.user?.id, message.user?.login) },
            compressCommunityGiftRecipients = {
                appContext.prefs().getBoolean(C.CHAT_COMPRESS_COMMUNITY_GIFT_RECIPIENTS, false)
            },
            transportFactory = { spec: LiveChatSessionSpec ->
                val scopes = appContext.tokenPrefs().getString(C.TOKEN_SCOPES, null)
                    .orEmpty().split(Regex("\\s+")).filter(String::isNotBlank).toSet()
                val showClearChat = appContext.prefs().getBoolean(C.CHAT_SHOW_CLEAR_CHAT, true)
                val accountId = appContext.tokenPrefs().getString(C.USER_ID, null)
                val helixHeaders = TwitchApiHelper.getHelixHeaders(appContext)
                val network = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                val useEventSub = !spec.anonymousMode &&
                        !helixHeaders[C.HEADER_TOKEN].isNullOrBlank() &&
                        (appContext.prefs().getBoolean(C.DEBUG_EVENT_SUB_CHAT, false) ||
                                (!accountId.isNullOrBlank() && "user:read:chat" in scopes))
                val autoModSkipReason = when {
                    spec.anonymousMode -> "anonymous_mode"
                    accountId.isNullOrBlank() -> "missing_account"
                    "user:read:chat" !in scopes -> "missing_scope"
                    !useEventSub -> "eventsub_unavailable"
                    else -> null
                }
                if (autoModSkipReason != null && diagnosticsLogger.isEnabled) {
                    listOf("channel.chat.user_message_hold", "channel.chat.user_message_update")
                        .forEach { subscriptionType ->
                            diagnosticsLogger.event(
                                category = DiagnosticsCategory.CHAT,
                                severity = DiagnosticsSeverity.INFO,
                                transport = DiagnosticsTransport.EVENTSUB,
                                operation = "chat_automod_subscription",
                                event = "subscription_skipped",
                                phase = DiagnosticsPhase.RESULT,
                                code = autoModSkipReason,
                                fields = listOf(
                                    DiagnosticsField(DiagnosticsFieldKey.REQUEST_TYPE, subscriptionType),
                                    DiagnosticsField(DiagnosticsFieldKey.STATE, autoModSkipReason),
                                ),
                            )
                        }
                }
                // Do not send account-backed 7TV presence for anonymous chat sessions.
                val sevenTvPresence = accountId?.takeIf(String::isNotBlank)
                    ?.takeIf { !spec.anonymousMode }
                    ?.let { userId ->
                        SevenTvPresenceReporter(
                            channelId = spec.channelId,
                            resolveStvUserId = { playerRepository.getSTVUser(network, userId) },
                            sendPresence = { stvUserId, channelId, sessionId, self ->
                                playerRepository.sendSTVPresence(network, stvUserId, channelId, sessionId, self)
                            },
                        )
                    }
                TwitchChatTransport(
                    config = TwitchChatTransportConfig(
                        channelId = spec.channelId,
                        channelLogin = spec.channelLogin,
                        // EventSub is required for structured Twitch chat fragments such as
                        // GIFs. Keep the developer switch useful for v2 as well; a failed
                        // subscription still falls back to IRC in TwitchChatTransport.
                        useEventSub = useEventSub,
                        accountId = accountId,
                        gqlClientId = appContext.prefs().getString(C.GQL_CLIENT_ID_WEB, C.DEFAULT_GQL_CLIENT_ID_WEB),
                        gqlToken = appContext.tokenPrefs().getString(C.GQL_TOKEN_WEB, null),
                        diagnosticsLogger = diagnosticsLogger,
                        enableHermesRewards = !spec.legacySupplementalSockets,
                        enableRewardRedemptions = !spec.legacySupplementalSockets &&
                                !accountId.isNullOrBlank() && (
                            "channel:read:redemptions" in scopes || "channel:manage:redemptions" in scopes
                        ),
                        enableModerationActionNotices = !spec.legacySupplementalSockets &&
                                !accountId.isNullOrBlank() && showClearChat && "channel:moderate" in scopes,
                        enableAutoModUserEvents = !spec.anonymousMode &&
                                !accountId.isNullOrBlank() && "user:read:chat" in scopes,
                        enableSevenTv = appContext.prefs().getBoolean(C.CHAT_ENABLE_STV, true),
                        updateSevenTvPresence = sevenTvPresence?.let { reporter ->
                            { sessionId, self -> reporter.update(sessionId, self) }
                        },
                        helixHeaders = helixHeaders,
                        networkLibrary = network,
                        showUserNotices = appContext.prefs().getBoolean(C.CHAT_SHOW_USER_NOTICE, true),
                        showClearMessages = appContext.prefs().getBoolean(C.CHAT_SHOW_CLEAR_MSG, true),
                        showClearChat = showClearChat,
                        viewerNotices = accountId?.takeIf { it.isNotBlank() && !spec.anonymousMode }?.let { viewer ->
                            ViewerChatNotices(
                                viewerId = viewer,
                                load = lookup@{
                                    val headers = TwitchApiHelper.getWebGQLHeaders(appContext)
                                    if (headers[C.HEADER_TOKEN].isNullOrBlank()) return@lookup null
                                    val response = graphQLRepository.executeRawOperation(
                                        network, headers, "ViewerChatStatus", VIEWER_CHAT_STATUS_QUERY,
                                        buildJsonObject { put("id", spec.channelId) },
                                    )
                                    if (viewer != appContext.tokenPrefs().getString(C.USER_ID, null)) return@lookup null
                                    parseViewerChatRestriction(response, spec.channelId, viewer)
                                },
                                format = { it.noticeText(appContext) },
                                nowMillis = android.os.SystemClock::elapsedRealtime,
                            )
                        },
                        moderationDisplayMode = {
                            ChatModerationDisplayMode.fromPreference(
                                appContext.prefs().getString(C.CHAT_MODERATION_DISPLAY, "notice"),
                            )
                        },
                        joinedMessage = appContext.getString(R.string.chat_join),
                        messageDeletedMessage = appContext.getString(R.string.chat_message_deleted),
                        chatClearedMessage = appContext.getString(R.string.chat_clear),
                        chatTimeoutMessage = { login, seconds ->
                            appContext.getString(R.string.chat_timeout).format(
                                login,
                                TwitchApiHelper.getDurationFromSeconds(appContext, seconds.toString()).orEmpty(),
                            )
                        },
                        chatBanMessage = { login -> appContext.getString(R.string.chat_ban).format(login) },
                        chatUserMessagesClearedMessage = { login ->
                            appContext.getString(R.string.chat_clear_user).format(login)
                        },
                        moderatorBanMessage = { moderator, target ->
                            appContext.getString(R.string.chat_mod_action_ban).format(moderator, target)
                        },
                        moderatorTimeoutMessage = { moderator, target, durationSeconds ->
                            if (durationSeconds != null) {
                                val duration = TwitchApiHelper.getDurationFromSeconds(
                                    appContext,
                                    durationSeconds.toString(),
                                )?.takeIf(String::isNotBlank)
                                if (duration != null) {
                                    appContext.getString(R.string.chat_mod_action_timeout).format(moderator, target, duration)
                                } else {
                                    appContext.getString(R.string.chat_mod_action_timeout_unknown).format(moderator, target)
                                }
                            } else {
                                appContext.getString(R.string.chat_mod_action_timeout_unknown).format(moderator, target)
                            }
                        },
                        moderatorUnbanMessage = { moderator, target ->
                            appContext.getString(R.string.chat_mod_action_unban).format(moderator, target)
                        },
                        moderatorActionReason = { reason ->
                            appContext.getString(R.string.chat_mod_action_reason).format(reason)
                        },
                    ),
                    trustManager = trustManager,
                    createSubscription = { headers, subscription, sessionId ->
                        helixRepository.createEventSubSubscriptionResult(
                            network, headers, subscription, sessionId,
                        )
                    },
                )
            },
            catalogFactory = { spec, scope ->
                val source = TwitchChatCatalogSource(appContext, playerRepository, spec.channelId, spec.channelLogin)
                ChatCatalogRepository(
                    scope = scope,
                    source = source,
                    cache = selectedChatCatalog.take(spec.channelId),
                    personalEmoteSetLoader = source::loadPersonalEmoteSet,
                )
            },
            recentHistory = { spec, publish ->
                RecentChatHistoryRepository(
                    twitch = RecentChatHistorySource { liveSpec ->
                        val network = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                        val headers = TwitchApiHelper.getGQLHeaders(appContext, true)
                        val preview: suspend (List<ChatMessage>) -> Unit = { rows ->
                            publish(rows)
                            if (BuildConfig.DEBUG) Log.d("RecentChatHistory", "history stage=preview reconciled_count=${rows.size}")
                        }
                        val warm = synchronized(this@XtraModule) {
                            selectedRecording?.takeIf { it.channelId == liveSpec.channelId }?.also { selectedRecording = null }
                        }
                        warm?.takeIfMatching(network, headers, liveSpec.streamId, preview)
                            ?: twitchHistory(liveSpec, network, headers, preview)
                    },
                    robotty = RecentChatHistorySource { liveSpec ->
                        val url = liveSpec.recentMessagesUrl
                            ?: "https://recent-messages.robotty.de/api/v2/recent-messages/\$channel"
                        val network = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                        val rawMessages = playerRepository
                            .loadRecentMessages(network, url, liveSpec.channelLogin, "100")
                            .messages
                        Log.d(RECENT_HISTORY_LOG_TAG, "history stage=robotty raw_count=${rawMessages.size}")
                        val parsedMessages = rawMessages.asSequence()
                            .mapNotNull { raw -> TwitchChatEventParser.fromIrc(com.github.andreyasadchy.xtra.util.chat.ChatUtils.parseIRCMessage(raw), liveSpec.channelId) }
                            .mapNotNull { (it as? com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEvent.Message)?.message }
                            .toList()
                        Log.d(RECENT_HISTORY_LOG_TAG, "history stage=robotty parsed_count=${parsedMessages.size}")
                        parsedMessages
                    },
                    enabled = { appContext.prefs().isRecentChatHistoryEnabled() },
                ).load(spec)
            },
            initialSettings = { spec ->
                val userId = appContext.tokenPrefs().getString(C.USER_ID, null)
                val headers = TwitchApiHelper.getHelixHeaders(appContext)
                if (userId.isNullOrBlank() || headers[C.HEADER_TOKEN].isNullOrBlank()) {
                    null
                } else {
                    helixRepository.getChatSettings(
                        networkLibrary = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                        headers = headers,
                        broadcasterId = spec.channelId,
                        moderatorId = userId,
                    )?.let { settings ->
                        ChatEvent.SettingsUpdated(
                            channelId = spec.channelId,
                            slowModeSeconds = settings.slowModeWaitTime.takeIf { settings.slowMode },
                            followerOnlyDurationMinutes = settings.followerModeDuration.takeIf { settings.followerMode },
                            subscriberOnly = settings.subscriberMode,
                            emoteOnly = settings.emoteMode,
                            uniqueChatMode = settings.uniqueChatMode,
                            eventId = null,
                            receivedAtMs = System.currentTimeMillis(),
                        )
                    }
                }
            },
            rewardCatalogFactory = { spec, scope ->
                val rewards = MutableStateFlow(ChatRewardCatalog())
                scope.launch {
                    val network = appContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                    val headers = TwitchApiHelper.getGQLHeaders(appContext, true)
                    val settings = runCatching {
                        graphQLRepository.loadChannelPointsContext(network, headers, spec.channelLogin)
                            .data?.community?.channel?.communityPointsSettings
                    }.getOrNull() ?: return@launch
                    val byId = buildMap {
                        settings.customRewards.forEach { reward ->
                            val id = reward.id?.takeIf { it.isNotBlank() }
                            val title = reward.title?.takeIf { it.isNotBlank() }
                            if (id != null && title != null) {
                                put(
                                    id,
                                    ChatReward(
                                        title = title,
                                        cost = reward.cost,
                                        imageUrl = reward.image?.url4x ?: reward.image?.url2x ?: reward.image?.url1x
                                            ?: reward.defaultImage?.url4x ?: reward.defaultImage?.url2x ?: reward.defaultImage?.url1x,
                                    ),
                                )
                            }
                        }
                        settings.automaticRewards.forEach { reward ->
                            val id = reward.id?.takeIf { it.isNotBlank() }
                            val automatic = automaticChatReward(reward.type, reward.cost ?: reward.defaultCost, reward.image, reward.defaultImage)
                            if (id != null && automatic != null) {
                                put(id, automatic)
                            }
                        }
                    }
                    val automaticByType = buildMap {
                        settings.automaticRewards.forEach { reward ->
                            val type = reward.type?.uppercase()?.takeIf { it.isNotBlank() } ?: return@forEach
                            val automatic = automaticChatReward(reward.type, reward.cost ?: reward.defaultCost, reward.image, reward.defaultImage)
                            if (automatic != null) {
                                put(type, automatic)
                            }
                        }
                    }
                    rewards.value = ChatRewardCatalog(byId = byId, automaticByType = automaticByType)
                }
                rewards
            },
        )
    }

    val predictionLiveUpdateManager by lazy {
        PredictionLiveUpdateManager(
            application.applicationContext,
            (application as XtraApp).applicationScope,
            json,
            chatSessionManager,
        )
    }

    val dropsLiveUpdateManager by lazy {
        DropsLiveUpdateManager(
            application.applicationContext,
            (application as XtraApp).applicationScope,
            json,
        )
    }

    val chatBubbleManager by lazy {
        ChatBubbleManager(application.applicationContext, (application as XtraApp).applicationScope)
    }

    private fun automaticChatReward(
        type: String?,
        cost: Int?,
        image: com.github.andreyasadchy.xtra.model.gql.chat.ChannelPointContextResponse.RewardImage?,
        defaultImage: com.github.andreyasadchy.xtra.model.gql.chat.ChannelPointContextResponse.RewardImage?,
    ): ChatReward? {
        val title = when (type?.uppercase()) {
            "RANDOM_SUB_EMOTE_UNLOCK" -> "Unlock a Random Sub Emote"
            "SINGLE_MESSAGE_BYPASS_SUB_MODE" -> "Send a Message in Sub-Only Mode"
            "CHOSEN_SUB_EMOTE_UNLOCK" -> "Choose an Emote to Unlock"
            "CHOSEN_MODIFIED_SUB_EMOTE_UNLOCK" -> "Modify a Single Emote"
            "SEND_HIGHLIGHTED_MESSAGE" -> "Highlight My Message"
            else -> null
        } ?: return null
        if (cost == null || cost <= 0) return null
        return ChatReward(
            title = title,
            cost = cost,
            imageUrl = image?.url4x ?: image?.url2x ?: image?.url1x
                ?: defaultImage?.url4x ?: defaultImage?.url2x ?: defaultImage?.url1x,
        )
    }
}

internal class RecordingLookup(
    val channelId: String,
    scope: CoroutineScope,
    private val streamId: String? = null,
    settings: () -> Pair<String?, Map<String, String>>,
    load: suspend (String?, Map<String, String>, suspend (List<ChatMessage>) -> Unit) -> List<ChatMessage>,
) {
    private val preview = CompletableDeferred<List<ChatMessage>>()
    @Volatile private var request: Pair<String?, Map<String, String>>? = null
    private val result = scope.async(Dispatchers.IO) {
        val snapshot = settings()
        request = snapshot
        load(snapshot.first, snapshot.second) { preview.complete(it) }
    }

    fun cancel() = result.cancel()

    suspend fun takeIfMatching(
        network: String?,
        headers: Map<String, String>,
        expectedStream: String? = null,
        publish: suspend (List<ChatMessage>) -> Unit = {},
    ): List<ChatMessage>? =
        try {
            // If preparation hasn't run yet, let the session start its own request immediately.
            if ((expectedStream == null || streamId == expectedStream) && request == (network to headers)) {
                select {
                    result.onAwait { it }
                    preview.onAwait { rows ->
                        publish(rows)
                        result.await()
                    }
                }
            } else null
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            cancel()
        }
}
