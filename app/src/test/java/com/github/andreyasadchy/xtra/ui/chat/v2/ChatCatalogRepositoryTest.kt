package com.github.andreyasadchy.xtra.ui.chat.v2

import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogCache
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogCacheEntry
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogBadge
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogLoadResult
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogProviderUpdate
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSnapshot
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogSource
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatDecorationUpdate
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ScopeUpdate
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ScopedEmoteCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.isReadyForChatPublication
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ChatCatalogRepositoryTest {
    @Test
    fun catalogPersistenceKeepsOnlyTheLatestPendingRevision() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstWriteStarted = CompletableDeferred<Unit>()
        val releaseFirstWrite = CompletableDeferred<Unit>()
        val writes = CopyOnWriteArrayList<ChatCatalogSnapshot>()
        val cache = object : ChatCatalogCache {
            override suspend fun read(): ChatCatalogSnapshot? = null

            override suspend fun write(snapshot: ChatCatalogSnapshot) {
                writes += snapshot
                if (writes.size == 1) {
                    firstWriteStarted.complete(Unit)
                    releaseFirstWrite.await()
                }
            }
        }
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                ChatCatalogLoadResult(
                    twitch = ChatCatalogProviderUpdate(emptyMap()),
                    sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                    bttv = ChatCatalogProviderUpdate(emptyMap()),
                    ffz = ChatCatalogProviderUpdate(emptyMap()),
                    badges = ChatCatalogProviderUpdate(emptyMap()),
                    cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                )
            },
            cache = cache,
        )
        repository.refresh()
        withTimeout(1_000) { firstWriteStarted.await() }

        repository.applyDecorationUpdate(
            ChatDecorationUpdate.EmoteSet(
                setId = "set",
                added = mapOf("first" to emote("first", ChatAssetProvider.SEVEN_TV)),
            ),
        )
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.pending["set"]?.containsKey("first") != true) delay(1)
        }
        repository.applyDecorationUpdate(
            ChatDecorationUpdate.EmoteSet(
                setId = "set",
                added = mapOf("second" to emote("second", ChatAssetProvider.SEVEN_TV)),
            ),
        )
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.pending["set"]?.containsKey("second") != true) delay(1)
        }

        repository.close()
        releaseFirstWrite.complete(Unit)
        withTimeout(1_000) { while (writes.size < 2) delay(1) }
        assertEquals(2, writes.size)
        assertTrue(writes.last().sevenTv.pending["set"]?.containsKey("second") == true)
        scope.cancel()
    }

    @Test
    fun independentBadgeSettlementDoesNotWaitForUnrelatedProviders() = runBlocking {
        val aggregateStarted = CompletableDeferred<Unit>()
        val releaseUnrelatedProviders = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = object : ChatCatalogSource {
                override val hasIndependentBadgeProvider = true

                override suspend fun loadBadges() = ChatCatalogProviderUpdate(emptyMap<String, ChatCatalogBadge>())

                override suspend fun load(): ChatCatalogLoadResult {
                    aggregateStarted.complete(Unit)
                    releaseUnrelatedProviders.await()
                    return ChatCatalogLoadResult(
                        twitch = ChatCatalogProviderUpdate(emptyMap()),
                        sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                        bttv = ChatCatalogProviderUpdate(emptyMap()),
                        ffz = ChatCatalogProviderUpdate(emptyMap()),
                        cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                    )
                }
            },
        )

        repository.refresh()
        aggregateStarted.await()
        withTimeout(1_000) {
            while (!repository.state.value.badgesSettled) delay(1)
        }
        assertFalse(repository.state.value.structuralCatalogSettled)
        assertFalse(repository.state.value.isReadyForChatPublication(showBadges = true))

        releaseUnrelatedProviders.complete(Unit)
        withTimeout(1_000) {
            while (!repository.state.value.structuralCatalogSettled) delay(1)
        }
        assertTrue(repository.state.value.isReadyForChatPublication(showBadges = true))
        repository.close()
        scope.cancel()
    }

    @Test
    fun badgeCacheWrittenBeforeAggregateCannotBypassNextColdStart() = runBlocking {
        val badge = ChatCatalogBadge(
            name = "subscriber:1",
            asset = ChatAssetSpec(ChatAssetKey("https://cdn.example.test/subscriber.png"), 18, 18, 18),
            provider = ChatAssetProvider.TWITCH,
            setId = "subscriber",
            versionId = "1",
        )
        val persisted = AtomicReference<ChatCatalogSnapshot?>()
        val cache = object : ChatCatalogCache {
            override suspend fun read(): ChatCatalogSnapshot? = persisted.get()

            override suspend fun write(snapshot: ChatCatalogSnapshot) {
                persisted.set(snapshot)
            }
        }
        val firstAggregateRelease = CompletableDeferred<Unit>()
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstRepository = ChatCatalogRepository(
            scope = firstScope,
            source = object : ChatCatalogSource {
                override val hasIndependentBadgeProvider = true

                override suspend fun loadBadges() = ChatCatalogProviderUpdate(mapOf("subscriber:1" to badge))

                override suspend fun load(): ChatCatalogLoadResult {
                    firstAggregateRelease.await()
                    return ChatCatalogLoadResult(
                        twitch = ChatCatalogProviderUpdate(emptyMap()),
                        sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                        bttv = ChatCatalogProviderUpdate(emptyMap()),
                        ffz = ChatCatalogProviderUpdate(emptyMap()),
                        cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                    )
                }
            },
            cache = cache,
        )
        firstRepository.refresh()
        withTimeout(1_000) {
            while (persisted.get()?.badges.isNullOrEmpty()) delay(1)
        }
        assertFalse(firstRepository.state.value.structuralCatalogSettled)
        firstRepository.close()
        firstScope.cancel()

        val secondAggregateRelease = CompletableDeferred<Unit>()
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val secondRepository = ChatCatalogRepository(
            scope = secondScope,
            source = object : ChatCatalogSource {
                override val hasIndependentBadgeProvider = true

                override suspend fun loadBadges() = ChatCatalogProviderUpdate(mapOf("subscriber:1" to badge))

                override suspend fun load(): ChatCatalogLoadResult {
                    secondAggregateRelease.await()
                    return ChatCatalogLoadResult(
                        twitch = ChatCatalogProviderUpdate(emptyMap()),
                        sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                        bttv = ChatCatalogProviderUpdate(emptyMap()),
                        ffz = ChatCatalogProviderUpdate(emptyMap()),
                        cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                    )
                }
            },
            cache = cache,
        )
        secondRepository.refresh()
        withTimeout(1_000) {
            while (!secondRepository.state.value.hydrated || !secondRepository.state.value.badgesSettled) delay(1)
        }
        assertFalse(secondRepository.state.value.structuralCatalogSettled)
        assertFalse(secondRepository.state.value.isReadyForChatPublication(showBadges = true))

        secondAggregateRelease.complete(Unit)
        withTimeout(1_000) {
            while (!secondRepository.state.value.structuralCatalogSettled) delay(1)
        }
        secondRepository.close()
        secondScope.cancel()
    }

    @Test
    fun providerConfigChangeInvalidatesFreshStructuralCache() = runBlocking {
        val aggregateCalls = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = object : ChatCatalogSource {
                override val catalogConfigFingerprint = "new-config"

                override suspend fun load(): ChatCatalogLoadResult {
                    aggregateCalls.incrementAndGet()
                    return ChatCatalogLoadResult(
                        twitch = ChatCatalogProviderUpdate(emptyMap()),
                        sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                        bttv = ChatCatalogProviderUpdate(emptyMap()),
                        ffz = ChatCatalogProviderUpdate(emptyMap()),
                        badges = ChatCatalogProviderUpdate(emptyMap()),
                        cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                    )
                }
            },
            cache = object : ChatCatalogCache {
                override suspend fun read() = null

                override suspend fun readEntry() = ChatCatalogCacheEntry(
                    snapshot = ChatCatalogSnapshot(revision = 3),
                    fetchedAtMs = System.currentTimeMillis(),
                    catalogConfigFingerprint = "old-config",
                    badgeConfigFingerprint = "old-config",
                )

                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
        )

        repository.refresh(force = false)
        withTimeout(1_000) { while (!repository.state.value.structuralCatalogSettled) delay(1) }
        assertEquals(1, aggregateCalls.get())

        repository.close()
        scope.cancel()
    }

    @Test
    fun newlyObservedPersonalSetIsLoadedOnceAndAttachedToItsSetId() = runBlocking {
        val calls = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val personal = ChatCatalogEmote(
            name = "VIPWave",
            asset = ChatAssetSpec(ChatAssetKey("vip"), 28, 28, 28),
            provider = ChatAssetProvider.SEVEN_TV,
            animated = false,
            scope = ChatEmoteScope.PERSONAL,
        )
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                ChatCatalogLoadResult(
                    twitch = ChatCatalogProviderUpdate(emptyMap()),
                    sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                    bttv = ChatCatalogProviderUpdate(emptyMap()),
                    ffz = ChatCatalogProviderUpdate(emptyMap()),
                    badges = ChatCatalogProviderUpdate(emptyMap()),
                    cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                )
            },
            personalEmoteSetLoader = { setId ->
                calls.incrementAndGet()
                delay(50)
                mapOf(personal.name to personal)
            },
        )

        repository.applyDecorationUpdate(ChatDecorationUpdate.User("user", personalEmoteSetId = "set-a"))
        repository.applyDecorationUpdate(ChatDecorationUpdate.User("another", personalEmoteSetId = "set-a"))
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.personal["set-a"].isNullOrEmpty()) delay(1)
        }

        assertEquals(1, calls.get())
        assertEquals(personal, repository.state.value.snapshot.sevenTv.personal["set-a"]?.get("VIPWave"))
        repository.close()
        scope.cancel()
    }

    @Test
    fun liveSevenTvSetUpdatesUseChannelIdentityAndKeepUnknownSetsIsolated() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                ChatCatalogLoadResult(
                    twitch = ChatCatalogProviderUpdate(emptyMap()),
                    sevenTv = ChatCatalogProviderUpdate(
                        value = emptyMap(),
                        global = ScopeUpdate.Success(emptyMap()),
                        channel = ScopeUpdate.Success(emptyMap()),
                        personal = ScopeUpdate.Success(emptyMap()),
                        channelSetId = "channel-set",
                    ),
                    bttv = ChatCatalogProviderUpdate(emptyMap()),
                    ffz = ChatCatalogProviderUpdate(emptyMap()),
                    badges = ChatCatalogProviderUpdate(emptyMap()),
                    cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                )
            },
        )
        repository.refresh()
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTvChannelSetId != "channel-set") delay(1)
        }

        repository.applyDecorationUpdate(ChatDecorationUpdate.EmoteSet(
            setId = "channel-set",
            added = mapOf("ChannelLive" to emote("ChannelLive", ChatAssetProvider.SEVEN_TV)),
        ))
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.channel["ChannelLive"] == null) delay(1)
        }
        assertEquals(ChatEmoteScope.CHANNEL, repository.state.value.snapshot.sevenTv.channel["ChannelLive"]?.scope)
        assertTrue(repository.state.value.snapshot.sevenTv.pending.isEmpty())

        repository.applyDecorationUpdate(ChatDecorationUpdate.User("user", personalEmoteSetId = "personal-set"))
        repository.applyDecorationUpdate(ChatDecorationUpdate.EmoteSet(
            setId = "personal-set",
            added = mapOf("PersonalLive" to emote("PersonalLive", ChatAssetProvider.SEVEN_TV)),
        ))
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.personal["personal-set"]?.get("PersonalLive") == null) delay(1)
        }
        assertEquals(ChatEmoteScope.PERSONAL, repository.state.value.snapshot.sevenTv.personal["personal-set"]?.get("PersonalLive")?.scope)
        assertTrue(repository.state.value.snapshot.sevenTv.channel["PersonalLive"] == null)

        repository.applyDecorationUpdate(ChatDecorationUpdate.EmoteSet(
            setId = "unseen-personal-set",
            added = mapOf("PendingLive" to emote("PendingLive", ChatAssetProvider.SEVEN_TV)),
        ))
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.pending["unseen-personal-set"]?.containsKey("PendingLive") != true) delay(1)
        }
        assertTrue(repository.state.value.snapshot.sevenTv.channel["PendingLive"] == null)
        assertTrue(repository.state.value.snapshot.sevenTv.pending["unseen-personal-set"]?.containsKey("PendingLive") == true)

        repository.applyDecorationUpdate(ChatDecorationUpdate.User("other-user", personalEmoteSetId = "unseen-personal-set"))
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv.personal["unseen-personal-set"]?.get("PendingLive") == null) delay(1)
        }
        assertEquals(ChatEmoteScope.PERSONAL, repository.state.value.snapshot.sevenTv.personal["unseen-personal-set"]?.get("PendingLive")?.scope)
        assertTrue(repository.state.value.snapshot.sevenTv.pending["unseen-personal-set"].isNullOrEmpty())

        repository.close()
        scope.cancel()
    }

    @Test
    fun badgeFailureDoesNotMarkThirdPartyPickerAsFailed() {
        val result = ChatCatalogLoadResult(
            sevenTv = ChatCatalogProviderUpdate(emptyMap()),
            bttv = ChatCatalogProviderUpdate(emptyMap()),
            ffz = ChatCatalogProviderUpdate(emptyMap()),
            // Badges are unrelated to the third-party emote picker.
            badges = null,
        )

        assertFalse(result.hasFailedThirdPartyProvider)
        assertTrue(result.hasFailedProvider)
    }

    @Test
    fun failedChannelScopeKeepsLastGoodChannelEmotesAndRetries() = runBlocking {
        val oldGlobal = emote("old-global", ChatAssetProvider.SEVEN_TV).copy(scope = ChatEmoteScope.GLOBAL)
        val oldChannel = emote("old-channel", ChatAssetProvider.SEVEN_TV).copy(scope = ChatEmoteScope.CHANNEL)
        val newGlobal = emote("new-global", ChatAssetProvider.SEVEN_TV).copy(scope = ChatEmoteScope.GLOBAL)
        val attempts = AtomicInteger()
        val waitStarted = CompletableDeferred<Unit>()
        val releaseRetry = CompletableDeferred<Unit>()
        val retryInvocation = CompletableDeferred<Unit>()
        val waits = CopyOnWriteArrayList<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                if (attempts.incrementAndGet() == 2) retryInvocation.complete(Unit)
                ChatCatalogLoadResult(
                    sevenTv = ChatCatalogProviderUpdate(
                        value = emptyMap(),
                        global = ScopeUpdate.Success(mapOf("new-global" to newGlobal)),
                        channel = ScopeUpdate.Failed,
                    ),
                )
            },
            cache = object : ChatCatalogCache {
                override suspend fun read() = ChatCatalogSnapshot(
                    revision = 1,
                    sevenTv = ScopedEmoteCatalog(global = mapOf("old-global" to oldGlobal), channel = mapOf("old-channel" to oldChannel)),
                )
                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
            wait = { delayMs ->
                if (waits.isEmpty()) {
                    waits += delayMs
                    waitStarted.complete(Unit)
                    releaseRetry.await()
                } else {
                    awaitCancellation()
                }
            },
        )

        withTimeout(1_000) {
            while (!repository.state.value.hydrated) delay(1)
        }
        repository.refresh()
        withTimeout(1_000) { waitStarted.await() }
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv["new-global"] != newGlobal) delay(1)
        }

        assertEquals(newGlobal, repository.state.value.snapshot.sevenTv["new-global"])
        assertEquals(oldChannel, repository.state.value.snapshot.sevenTv["old-channel"])
        assertTrue(repository.state.value.refreshFailed)
        assertEquals(1, attempts.get())
        releaseRetry.complete(Unit)
        withTimeout(1_000) { retryInvocation.await() }
        assertEquals(2, attempts.get())
        assertEquals(listOf(1_000L), waits)
        repository.close()
        scope.cancel()
    }

    @Test
    fun scopedCacheRestoresShadowedAliasesAfterRestart() = runBlocking {
        val global = emote("global", ChatAssetProvider.FFZ).copy(name = "same", scope = ChatEmoteScope.GLOBAL)
        val channel = emote("channel", ChatAssetProvider.FFZ).copy(name = "same", scope = ChatEmoteScope.CHANNEL)
        val cached = ChatCatalogSnapshot(
            revision = 5,
            ffz = ScopedEmoteCatalog(global = mapOf("same" to global), channel = mapOf("same" to channel)),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource { ChatCatalogLoadResult() },
            cache = object : ChatCatalogCache {
                override suspend fun read() = cached
                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
        )

        withTimeout(1_000) { while (!repository.state.value.hydrated) delay(1) }
        assertEquals(global, repository.state.value.snapshot.ffz.global["same"])
        assertEquals(channel, repository.state.value.snapshot.ffz.channel["same"])
        assertEquals(channel, repository.state.value.snapshot.ffz["same"])
        repository.close()
        scope.cancel()
    }

    @Test
    fun successfulEmptyChannelScopeClearsOnlyChannelEntries() = runBlocking {
        val oldGlobal = emote("global", ChatAssetProvider.BTTV).copy(scope = ChatEmoteScope.GLOBAL)
        val oldChannel = emote("channel", ChatAssetProvider.BTTV).copy(scope = ChatEmoteScope.CHANNEL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                ChatCatalogLoadResult(
                    twitch = ChatCatalogProviderUpdate(emptyMap()),
                    bttv = ChatCatalogProviderUpdate(
                        value = emptyMap(),
                        global = ScopeUpdate.Success(mapOf("global" to oldGlobal)),
                        channel = ScopeUpdate.Success(emptyMap()),
                    ),
                    sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                    ffz = ChatCatalogProviderUpdate(emptyMap()),
                    badges = ChatCatalogProviderUpdate(emptyMap()),
                    cheermotes = ChatCatalogProviderUpdate(emptyMap()),
                )
            },
            cache = object : ChatCatalogCache {
                override suspend fun read() = ChatCatalogSnapshot(
                    revision = 1,
                    bttv = ScopedEmoteCatalog(global = mapOf("global" to oldGlobal), channel = mapOf("channel" to oldChannel)),
                )
                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
        )
        withTimeout(1_000) { while (!repository.state.value.hydrated) delay(1) }
        repository.refresh()
        withTimeout(1_000) { while (repository.state.value.snapshot.revision < 2) delay(1) }

        assertEquals(oldGlobal, repository.state.value.snapshot.bttv["global"])
        assertTrue("channel" !in repository.state.value.snapshot.bttv.effective)
        assertTrue(!repository.state.value.refreshFailed)
        repository.close()
        scope.cancel()
    }

    @Test
    fun lateCacheHydrationFillsProvidersStillRetrying() = runBlocking {
        val cacheReadStarted = CompletableDeferred<Unit>()
        val releaseCacheRead = CompletableDeferred<Unit>()
        val cachedBttv = emote("cached-bttv", ChatAssetProvider.BTTV)
        val networkSevenTv = emote("network-seven", ChatAssetProvider.SEVEN_TV)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                ChatCatalogLoadResult(
                    sevenTv = ChatCatalogProviderUpdate(mapOf("network" to networkSevenTv)),
                    // Other providers failed and must remain eligible for cache hydration.
                )
            },
            cache = object : ChatCatalogCache {
                override suspend fun read(): ChatCatalogSnapshot {
                    cacheReadStarted.complete(Unit)
                    releaseCacheRead.await()
                    return ChatCatalogSnapshot(
                        revision = 4,
                        sevenTv = ScopedEmoteCatalog(global = mapOf("cached" to emote("cached-seven", ChatAssetProvider.SEVEN_TV))),
                        bttv = ScopedEmoteCatalog(global = mapOf("cached" to cachedBttv)),
                    )
                }

                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
            wait = { awaitCancellation() },
        )

        cacheReadStarted.await()
        repository.refresh()
        withTimeout(1_000) {
            while (repository.state.value.snapshot.sevenTv["network"] != networkSevenTv) delay(1)
        }

        releaseCacheRead.complete(Unit)
        withTimeout(1_000) {
            while (repository.state.value.snapshot.bttv["cached"] != cachedBttv) delay(1)
        }
        assertTrue(repository.state.value.structuralCatalogSettled)
        assertEquals(networkSevenTv, repository.state.value.snapshot.sevenTv["network"])

        repository.close()
        scope.cancel()
    }

    @Test
    fun lateCacheCannotOverwriteAnAuthoritativeFullNetworkResult() = runBlocking {
        val cacheReadStarted = CompletableDeferred<Unit>()
        val releaseCacheRead = CompletableDeferred<Unit>()
        val networkFinished = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                val result = ChatCatalogLoadResult(
                    twitch = ChatCatalogProviderUpdate(emptyMap()),
                    sevenTv = ChatCatalogProviderUpdate(
                        value = emptyMap(),
                        global = ScopeUpdate.Success(emptyMap()),
                        channel = ScopeUpdate.Success(emptyMap()),
                    ),
                    bttv = ChatCatalogProviderUpdate(emptyMap()),
                    ffz = ChatCatalogProviderUpdate(emptyMap()),
                    badges = ChatCatalogProviderUpdate(emptyMap()),
                )
                networkFinished.complete(Unit)
                result
            },
            cache = object : ChatCatalogCache {
                override suspend fun read(): ChatCatalogSnapshot {
                    cacheReadStarted.complete(Unit)
                    releaseCacheRead.await()
                    return ChatCatalogSnapshot(
                        revision = 4,
                        sevenTv = ScopedEmoteCatalog(
                            legacyCombined = mapOf(
                                "stale" to emote("stale", ChatAssetProvider.SEVEN_TV)
                                    .copy(scope = ChatEmoteScope.LEGACY_COMBINED),
                            ),
                        ),
                    )
                }

                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
        )

        cacheReadStarted.await()
        repository.refresh()
        networkFinished.await()
        releaseCacheRead.complete(Unit)
        delay(50)

        assertTrue(repository.state.value.snapshot.sevenTv.global.isEmpty())
        assertTrue(repository.state.value.snapshot.sevenTv.channel.isEmpty())
        assertTrue(repository.state.value.snapshot.sevenTv.legacyCombined.isEmpty())
        assertTrue("stale" !in repository.state.value.snapshot.sevenTv)
        repository.close()
        scope.cancel()
    }

    @Test
    fun providerFailurePreservesLastGoodMapButSuccessfulEmptyMapReplacesIt() = runBlocking {
        val oldSevenTv = emote("old", ChatAssetProvider.SEVEN_TV)
        val oldBttv = emote("old-bttv", ChatAssetProvider.BTTV)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                ChatCatalogLoadResult(
                    sevenTv = ChatCatalogProviderUpdate(emptyMap()),
                    // Null means this provider failed and its last-good map must survive.
                )
            },
            cache = object : ChatCatalogCache {
                override suspend fun read() = ChatCatalogSnapshot(
                    revision = 7,
                    sevenTv = ScopedEmoteCatalog(global = mapOf("old" to oldSevenTv)),
                    bttv = ScopedEmoteCatalog(global = mapOf("old-bttv" to oldBttv)),
                )

                override suspend fun write(snapshot: ChatCatalogSnapshot) = Unit
            },
        )
        withTimeout(1_000) { while (repository.state.value.snapshot.revision != 7L) delay(1) }

        repository.refresh()
        withTimeout(1_000) { while (repository.state.value.snapshot.revision != 8L) delay(1) }

        assertTrue(repository.state.value.snapshot.sevenTv.isEmpty())
        assertEquals(oldBttv, repository.state.value.snapshot.bttv["old-bttv"])
        scope.cancel()
    }

    @Test
    fun refreshAfterCloseDoesNotStartSourceWork() = runBlocking {
        val attempts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatCatalogRepository(
            scope = scope,
            source = ChatCatalogSource {
                attempts.incrementAndGet()
                ChatCatalogLoadResult()
            },
        )

        repository.close()
        repository.refresh()

        assertEquals(0, attempts.get())
        scope.cancel()
    }

    private fun emote(name: String, provider: ChatAssetProvider) = ChatCatalogEmote(
        name = name,
        asset = ChatAssetSpec(ChatAssetKey(name), 28, 28, 28),
        provider = provider,
        animated = false,
    )
}
