package com.github.andreyasadchy.xtra.ui.following.streams

import com.github.andreyasadchy.xtra.db.StreamFeedState
import com.github.andreyasadchy.xtra.model.ui.Stream

internal data class FollowedSelection(val accountId: String?, val defaultSort: String, val sort: String = defaultSort) {
    // Save as default can be followed by another Apply before the next resume.
    fun applySort(value: String, preference: String) = copy(defaultSort = preference, sort = value)

    // Apply is temporary. Only a different account or an actual preference change resets it.
    fun sync(account: String?, preference: String) =
        if (account == accountId && preference == defaultSort) this else FollowedSelection(account, preference)
}

internal enum class FollowedStatus { LOADING, NO_FOLLOWS, NONE_LIVE, FAILED, CACHED, LIVE }

internal data class FollowedSnapshot(val streams: List<Stream>, val status: FollowedStatus)

internal fun followedStatus(
    hasRows: Boolean,
    state: StreamFeedState?,
    refreshing: Boolean,
    hasChannels: Boolean,
): FollowedStatus {
    val failed = state?.failureBackoffUntil != null || state?.rateLimitUntil != null
    return when {
        hasRows -> if (failed && !refreshing) FollowedStatus.CACHED else FollowedStatus.LIVE
        !hasChannels -> FollowedStatus.NO_FOLLOWS
        refreshing -> FollowedStatus.LOADING
        failed -> FollowedStatus.FAILED
        state?.lastSuccessAt == null -> FollowedStatus.LOADING
        else -> FollowedStatus.NONE_LIVE
    }
}
