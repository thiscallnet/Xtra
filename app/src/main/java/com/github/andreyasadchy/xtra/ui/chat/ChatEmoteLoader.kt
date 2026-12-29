package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import com.github.andreyasadchy.xtra.model.chat.CheerEmote
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.TwitchBadge
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class ChatEmoteLoader(
    private val applicationContext: Context,
    private val playerRepository: PlayerRepository,
    private val diskCache: ChatDiskCache,
    private val scope: CoroutineScope,
    private val currentChannel: () -> String?,
    private val markPickerCatalogChanged: () -> Unit,
    private val emitThirdPartyEmotesUpdated: suspend () -> Unit,
    private val emitUserEmotesUpdated: suspend () -> Unit,
    private val addThirdPartySuggestions: (List<Emote>) -> Unit,
) {
    private val activeChannelId: String? get() = currentChannel()
    val allEmotes = HashSet<String>()
    val channelEmotes = mutableListOf<Emote>()
    val userEmotes = mutableListOf<Emote>()
    var loadedUserEmotes = false
    val thirdPartyEmotes = mutableListOf<Emote>()
    val globalBadges = mutableListOf<TwitchBadge>()
    val channelBadges = mutableListOf<TwitchBadge>()
    val cheerEmotes = mutableListOf<CheerEmote>()
    var channelSTVEmoteSetId: String? = null
    val reloadMessages = MutableStateFlow(false)

    fun updateEmoteSets(emoteSets: List<String>?, channelId: String?) {
        if (emoteSets != null && savedEmoteSets != emoteSets) {
            savedEmoteSets = emoteSets
            if (!loadedUserEmotes) {
                loadEmoteSets(channelId)
            }
        }
    }

    fun loadEmotes(channelId: String?, channelLogin: String?) {
        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
        val emoteQuality = "4"
        val animateGifs = applicationContext.prefs().getBoolean(C.ANIMATED_EMOTES, true)
        val useWebp = true
        // Twitch user emotes are refreshed separately; keep them during third-party reloads.
        synchronized(thirdPartyEmotes) {
            thirdPartyEmotes.clear()
        }
        markPickerCatalogChanged()
        val saved = savedGlobalBadges
        if (!saved.isNullOrEmpty()) {
            synchronized(globalBadges) {
                globalBadges.clear()
                globalBadges.addAll(saved)
            }
            markPickerCatalogChanged()
            if (!reloadMessages.value) {
                reloadMessages.value = true
            }
        } else {
            scope.launch {
                try {
                    val (badges, online) = diskCache.loadCachedOrFetchBadges("global", emoteQuality) {
                        playerRepository.loadGlobalBadges(networkLibrary, helixHeaders, gqlHeaders, emoteQuality)
                    }
                    if (badges.isNotEmpty()) {
                        savedGlobalBadges = badges
                        if (online) {
                            diskCache.writeBadgeCache("global", emoteQuality, badges)
                        }
                        synchronized(globalBadges) {
                            globalBadges.clear()
                            globalBadges.addAll(badges)
                        }
                        markPickerCatalogChanged()
                        if (!reloadMessages.value) {
                            reloadMessages.value = true
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
        }
        if (applicationContext.prefs().getBoolean(C.CHAT_ENABLE_STV, true)) {
            val saved = savedGlobalSTVEmotes
            if (!saved.isNullOrEmpty()) {
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.addAll(saved)
                    thirdPartyEmotes.sortBy { it.source }
                }
                if (!reloadMessages.value) {
                    reloadMessages.value = true
                }
                scope.launch {
                    emitThirdPartyEmotesUpdated()
                }
                addThirdPartySuggestions(saved)
            } else {
                scope.launch {
                    val pair = diskCache.loadCachedOrFetchEmoteResponse("global.stv", {
                        playerRepository.loadGlobalSTVEmoteSetResponse(networkLibrary)
                    }) { response ->
                        playerRepository.loadSTVEmoteSet(response, useWebp, true)
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadSTVEmoteSet(response, useWebp, true).second
                            if (emotes.isNotEmpty()) {
                                savedGlobalSTVEmotes = emotes
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                if (!reloadMessages.value) {
                                    reloadMessages.value = true
                                }
                                emitThirdPartyEmotesUpdated()
                                addThirdPartySuggestions(emotes)
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/global.stv").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
            if (!channelId.isNullOrBlank()) {
                scope.launch {
                    var response: String? = null
                    var setId: String? = null
                    var emotes: List<Emote>? = null
                    var online = false
                    suspend fun applyCachedResponse(savedResponse: String) {
                        val user = playerRepository.loadSTVUser(savedResponse, useWebp)
                        val userEmotes = user.second
                        if (!userEmotes.isNullOrEmpty()) {
                            setId = user.first
                            emotes = userEmotes
                        } else {
                            val emoteSet = playerRepository.loadSTVEmoteSet(savedResponse, useWebp, false)
                            setId = emoteSet.first
                            emotes = emoteSet.second
                        }
                    }
                    var cachedResponse = diskCache.readCachedEmoteResponse("${channelId}.stv")
                    if (cachedResponse != null && diskCache.isActiveNetworkMetered() && diskCache.isFreshCache(diskCache.emoteResponseFile("${channelId}.stv"))) {
                        try {
                            applyCachedResponse(cachedResponse)
                            response = cachedResponse
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            diskCache.invalidateEmoteResponseCache("${channelId}.stv")
                            cachedResponse = null
                        }
                    }
                    if (response == null) {
                        try {
                            val userResponse = playerRepository.loadSTVUserResponse(networkLibrary, channelId)
                            val user = playerRepository.loadSTVUser(userResponse, useWebp)
                            val userSetId = user.first
                            val userEmotes = user.second
                            if (!userEmotes.isNullOrEmpty()) {
                                response = userResponse
                                setId = userSetId
                                emotes = userEmotes
                                online = true
                            } else {
                                if (!userSetId.isNullOrBlank()) {
                                    val emoteSetResponse = playerRepository.loadSTVEmoteSetResponse(networkLibrary, userSetId)
                                    val emoteSet = playerRepository.loadSTVEmoteSet(emoteSetResponse, useWebp, false)
                                    response = emoteSetResponse
                                    setId = userSetId
                                    emotes = emoteSet.second
                                    online = true
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            try {
                                val savedResponse = cachedResponse ?: throw e
                                applyCachedResponse(savedResponse)
                                response = savedResponse
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                diskCache.invalidateEmoteResponseCache("${channelId}.stv")
                            }
                        }
                    }
                    if (response != null) {
                        try {
                            if (!emotes.isNullOrEmpty()) {
                                channelSTVEmoteSetId = setId
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                if (!reloadMessages.value) {
                                    reloadMessages.value = true
                                }
                                emitThirdPartyEmotesUpdated()
                                addThirdPartySuggestions(emotes)
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val files = directory.listFiles()
                                    if (files != null && files.size >= 100) {
                                        files.minBy { it.lastModified() }.delete()
                                    }
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.stv").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            } else {
                                if (online) {
                                    File("${applicationContext.cacheDir}/emote_responses/${channelId}.stv").delete()
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
        }
        if (applicationContext.prefs().getBoolean(C.CHAT_ENABLE_BTTV, true)) {
            val saved = savedGlobalBTTVEmotes
            if (!saved.isNullOrEmpty()) {
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.addAll(saved)
                    thirdPartyEmotes.sortBy { it.source }
                }
                if (!reloadMessages.value) {
                    reloadMessages.value = true
                }
                scope.launch {
                    emitThirdPartyEmotesUpdated()
                }
                addThirdPartySuggestions(saved)
            } else {
                scope.launch {
                    val pair = diskCache.loadCachedOrFetchEmoteResponse("global.bttv", {
                        playerRepository.loadGlobalBTTVEmotesResponse(networkLibrary)
                    }) { response ->
                        playerRepository.loadGlobalBTTVEmotes(response, useWebp)
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadGlobalBTTVEmotes(response, useWebp)
                            if (emotes.isNotEmpty()) {
                                savedGlobalBTTVEmotes = emotes
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                if (!reloadMessages.value) {
                                    reloadMessages.value = true
                                }
                                emitThirdPartyEmotesUpdated()
                                addThirdPartySuggestions(emotes)
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/global.bttv").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
            if (!channelId.isNullOrBlank()) {
                scope.launch {
                    val pair = diskCache.loadCachedOrFetchEmoteResponse("${channelId}.bttv", {
                        playerRepository.loadBTTVEmotesResponse(networkLibrary, channelId)
                    }) { response ->
                        playerRepository.loadBTTVEmotes(response, useWebp)
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadBTTVEmotes(response, useWebp)
                            if (emotes.isNotEmpty()) {
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                if (!reloadMessages.value) {
                                    reloadMessages.value = true
                                }
                                emitThirdPartyEmotesUpdated()
                                addThirdPartySuggestions(emotes)
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val files = directory.listFiles()
                                    if (files != null && files.size >= 100) {
                                        files.minBy { it.lastModified() }.delete()
                                    }
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.bttv").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            } else {
                                if (online) {
                                    File("${applicationContext.cacheDir}/emote_responses/${channelId}.bttv").delete()
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
        }
        if (applicationContext.prefs().getBoolean(C.CHAT_ENABLE_FFZ, true)) {
            val saved = savedGlobalFFZEmotes
            if (!saved.isNullOrEmpty()) {
                synchronized(thirdPartyEmotes) {
                    thirdPartyEmotes.addAll(saved)
                    thirdPartyEmotes.sortBy { it.source }
                }
                if (!reloadMessages.value) {
                    reloadMessages.value = true
                }
                scope.launch {
                    emitThirdPartyEmotesUpdated()
                }
                addThirdPartySuggestions(saved)
            } else {
                scope.launch {
                    val pair = diskCache.loadCachedOrFetchEmoteResponse("global.ffz", {
                        playerRepository.loadGlobalFFZEmotesResponse(networkLibrary)
                    }) { response ->
                        playerRepository.loadGlobalFFZEmotes(response)
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadGlobalFFZEmotes(response)
                            if (emotes.isNotEmpty()) {
                                savedGlobalFFZEmotes = emotes
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                if (!reloadMessages.value) {
                                    reloadMessages.value = true
                                }
                                emitThirdPartyEmotesUpdated()
                                addThirdPartySuggestions(emotes)
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/global.ffz").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
            if (!channelId.isNullOrBlank()) {
                scope.launch {
                    val pair = diskCache.loadCachedOrFetchEmoteResponse("${channelId}.ffz", {
                        playerRepository.loadFFZEmotesResponse(networkLibrary, channelId)
                    }) { response ->
                        playerRepository.loadFFZEmotes(response)
                    }
                    val response = pair.first
                    val online = pair.second
                    if (response != null) {
                        try {
                            val emotes = playerRepository.loadFFZEmotes(response)
                            if (emotes.isNotEmpty()) {
                                synchronized(thirdPartyEmotes) {
                                    thirdPartyEmotes.addAll(emotes)
                                    thirdPartyEmotes.sortBy { it.source }
                                }
                                if (!reloadMessages.value) {
                                    reloadMessages.value = true
                                }
                                emitThirdPartyEmotesUpdated()
                                addThirdPartySuggestions(emotes)
                                if (online) {
                                    val directory = File(applicationContext.cacheDir, "emote_responses")
                                    directory.mkdir()
                                    val files = directory.listFiles()
                                    if (files != null && files.size >= 100) {
                                        files.minBy { it.lastModified() }.delete()
                                    }
                                    val compressedStream = ByteArrayOutputStream()
                                    DeflaterOutputStream(compressedStream).use {
                                        it.write(response.toByteArray())
                                    }
                                    val compressedBytes = compressedStream.toByteArray()
                                    FileOutputStream("${applicationContext.cacheDir}/emote_responses/${channelId}.ffz").use {
                                        it.write(compressedBytes)
                                    }
                                }
                            } else {
                                if (online) {
                                    File("${applicationContext.cacheDir}/emote_responses/${channelId}.ffz").delete()
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e

                        }
                    }
                }
            }
        }
        if (!channelId.isNullOrBlank() || !channelLogin.isNullOrBlank()) {
            scope.launch {
                try {
                    val cacheScope = "channel_${channelId ?: channelLogin}"
                    val (badges, online) = diskCache.loadCachedOrFetchBadges(cacheScope, emoteQuality) {
                        playerRepository.loadChannelBadges(networkLibrary, helixHeaders, gqlHeaders, channelId, channelLogin, emoteQuality)
                    }
                    if (badges.isNotEmpty()) {
                        if (online) {
                            diskCache.writeBadgeCache(cacheScope, emoteQuality, badges)
                        }
                        synchronized(channelBadges) {
                            channelBadges.clear()
                            channelBadges.addAll(badges)
                        }
                        markPickerCatalogChanged()
                        if (!reloadMessages.value) {
                            reloadMessages.value = true
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
            scope.launch {
                try {
                    val emotes = playerRepository.loadCheerEmotes(networkLibrary, helixHeaders, gqlHeaders, channelId, channelLogin, animateGifs)
                    if (emotes.isNotEmpty()) {
                        synchronized(cheerEmotes) {
                            cheerEmotes.clear()
                            cheerEmotes.addAll(emotes)
                        }
                        if (!reloadMessages.value) {
                            reloadMessages.value = true
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
        }
    }

    private fun loadUserEmotes(channelId: String?) {
        val saved = channelId?.let { id ->
            synchronized(savedUserEmotes) { savedUserEmotes[id] }
        }
        if (!saved.isNullOrEmpty()) {
            updateChannelEmotes(saved, channelId)
            synchronized(userEmotes) {
                userEmotes.clear()
                userEmotes.addAll(
                    saved.sortedByDescending { it.isOwnedBy(channelId) }.map { it.toPickerEmote(channelId) },
                )
            }
            scope.launch {
                emitUserEmotesUpdated()
            }
            synchronized(allEmotes) {
                saved.mapNotNullTo(allEmotes) { it.name }
            }
        } else {
            val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
            val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext, true)
            if (!gqlHeaders[C.HEADER_TOKEN].isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                scope.launch {
                    try {
                        val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                        val accountId = applicationContext.tokenPrefs().getString(C.USER_ID, null)
                        val animateGifs =  applicationContext.prefs().getBoolean(C.ANIMATED_EMOTES, true)
                        val emotes = playerRepository.loadUserEmotes(networkLibrary, helixHeaders, gqlHeaders, channelId, accountId, animateGifs)
                        val currentChannelId = channelId?.takeIf { it == activeChannelId && it.isNotBlank() }
                        if (emotes.isNotEmpty() && currentChannelId != null) {
                            val sorted = emotes.sortedByDescending { it.setId }
                            synchronized(savedUserEmotes) {
                                savedUserEmotes[currentChannelId] = sorted
                            }
                            updateChannelEmotes(sorted, currentChannelId)
                            synchronized(userEmotes) {
                                userEmotes.clear()
                                userEmotes.addAll(
                                    sorted.sortedByDescending { it.isOwnedBy(currentChannelId) }.map { it.toPickerEmote(currentChannelId) },
                                )
                            }
                            emitUserEmotesUpdated()
                            synchronized(allEmotes) {
                                sorted.mapNotNullTo(allEmotes) { it.name }
                            }
                            loadedUserEmotes = true
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                    }
                }
            }
        }
    }

    fun reloadEmotes(channelId: String?, channelLogin: String?) {
        savedGlobalBadges = null
        savedGlobalSTVEmotes = null
        savedGlobalBTTVEmotes = null
        savedGlobalFFZEmotes = null
        loadEmotes(channelId, channelLogin)
    }

    private fun updateChannelEmotes(emotes: List<TwitchEmote>, channelId: String?) {
        if (channelId.isNullOrBlank() || channelId != activeChannelId) {
            return
        }
        synchronized(channelEmotes) {
            channelEmotes.clear()
            channelEmotes.addAll(
                emotes.filter { it.isOwnedBy(channelId) }.map { it.toPickerEmote(channelId) },
            )
        }
    }

    private fun loadEmoteSets(channelId: String?) {
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        if (!savedEmoteSets.isNullOrEmpty() && !helixHeaders[C.HEADER_CLIENT_ID].isNullOrBlank() && !helixHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
            scope.launch {
                try {
                    val networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                    val animateGifs =  applicationContext.prefs().getBoolean(C.ANIMATED_EMOTES, true)
                    val emotes = mutableListOf<TwitchEmote>()
                    savedEmoteSets?.chunked(25)?.forEach { list ->
                        playerRepository.loadEmotesFromSet(networkLibrary, helixHeaders, list, animateGifs).let { emotes.addAll(it) }
                    }
                    val currentChannelId = channelId?.takeIf { it == activeChannelId && it.isNotBlank() }
                    if (emotes.isNotEmpty() && currentChannelId != null) {
                        val sorted = emotes.sortedByDescending { it.setId }
                        synchronized(savedUserEmotes) {
                            savedUserEmotes[currentChannelId] = sorted
                        }
                        updateChannelEmotes(sorted, currentChannelId)
                        synchronized(userEmotes) {
                            userEmotes.clear()
                            userEmotes.addAll(
                                sorted.sortedByDescending { it.isOwnedBy(currentChannelId) }.map { it.toPickerEmote(currentChannelId) },
                            )
                        }
                        emitUserEmotesUpdated()
                        synchronized(allEmotes) {
                            sorted.mapNotNullTo(allEmotes) { it.name }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e

                }
            }
        }
    }

    companion object {
        private var savedEmoteSets: List<String>? = null
        private val savedUserEmotes = mutableMapOf<String, List<TwitchEmote>>()
        private var savedGlobalBadges: List<TwitchBadge>? = null
        private var savedGlobalSTVEmotes: List<Emote>? = null
        private var savedGlobalBTTVEmotes: List<Emote>? = null
        private var savedGlobalFFZEmotes: List<Emote>? = null
    }
}
