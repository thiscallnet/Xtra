package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.model.helix.user.User

internal fun List<User>.firstHelixUsersById(): Map<String, User> = buildMap(size) {
    for (user in this@firstHelixUsersById) {
        val id = user.id ?: continue
        getOrPut(id) { user }
    }
}
