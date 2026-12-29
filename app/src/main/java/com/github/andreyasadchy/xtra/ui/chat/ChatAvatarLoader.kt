package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.CancellationException

internal class ChatAvatarLoader(
    private val applicationContext: Context,
    private val helixRepository: HelixRepository,
    private val graphQLRepository: GraphQLRepository,
) {
    suspend fun load(
        networkLibrary: String?,
        headers: Map<String, String>,
        ids: List<String>? = null,
        logins: List<String>? = null,
    ): com.github.andreyasadchy.xtra.model.helix.user.UsersResponse? {
        if (headers[C.HEADER_TOKEN].isNullOrBlank()) {
            return loadChatUserAvatarsFromGraphQl(networkLibrary, ids, logins)
        }
        return try {
            helixRepository.getUsers(networkLibrary, headers, ids = ids, logins = logins)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadChatUserAvatarsFromGraphQl(networkLibrary, ids, logins)
        }
    }

    private suspend fun loadChatUserAvatarsFromGraphQl(
        networkLibrary: String?,
        ids: List<String>? = null,
        logins: List<String>? = null,
    ): com.github.andreyasadchy.xtra.model.helix.user.UsersResponse? = try {
        val response = graphQLRepository.loadQueryUsers(
            networkLibrary = networkLibrary,
            headers = TwitchApiHelper.getGQLHeaders(applicationContext, includeToken = true),
            ids = ids,
            logins = logins,
        )
        if (!response.errors.isNullOrEmpty()) {
            null
        } else {
            com.github.andreyasadchy.xtra.model.helix.user.UsersResponse(
                response.data?.users.orEmpty().mapNotNull { user ->
                    user?.let {
                        com.github.andreyasadchy.xtra.model.helix.user.User(
                            id = it.id,
                            login = it.login,
                            displayName = it.displayName,
                            profileImageURL = it.profileImageURL,
                        )
                    }
                },
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
