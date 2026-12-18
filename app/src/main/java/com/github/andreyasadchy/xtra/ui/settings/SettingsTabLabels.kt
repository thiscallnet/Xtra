package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.following.FollowingTabs
import com.github.andreyasadchy.xtra.util.C

internal fun Context.tabLabels(prefKey: String): Map<String, String> = when (prefKey) {
    C.UI_NAVIGATION_TAB_LIST -> mapOf(
        "0" to getString(R.string.browse),
        "4" to getString(R.string.discover),
        "1" to getString(R.string.following_overview),
        "2" to getString(R.string.following),
        "3" to getString(R.string.saved),
        "5" to getString(R.string.statistics),
        "6" to getString(R.string.drops),
    )
    C.UI_FOLLOWING_TABS -> FollowingTabs.definitions.associate { it.key to getString(it.titleRes) }
    C.UI_SAVED_TABS -> mapOf(
        "0" to getString(R.string.bookmarks),
        "1" to getString(R.string.downloads),
        "2" to getString(R.string.filters),
        "3" to getString(R.string.clips),
    )
    C.UI_CHANNEL_TABS -> mapOf(
        "0" to getString(R.string.suggestions),
        "1" to getString(R.string.videos),
        "2" to getString(R.string.clips),
        "3" to getString(R.string.chat),
        "4" to getString(R.string.about),
    )
    C.UI_GAME_TABS -> mapOf(
        "0" to getString(R.string.videos),
        "1" to getString(R.string.live),
        "2" to getString(R.string.clips),
    )
    C.UI_SEARCH_TABS -> mapOf(
        "4" to getString(R.string.search_all),
        "0" to getString(R.string.videos),
        "1" to getString(R.string.streams),
        "2" to getString(R.string.channels),
        "3" to getString(R.string.games),
    )
    else -> emptyMap()
}

internal fun Context.navigationTabSummary() =
    tabLabels(C.UI_NAVIGATION_TAB_LIST).values.joinToString(" \u00b7 ")
