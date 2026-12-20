package com.github.andreyasadchy.xtra.ui.common

import android.content.Context
import android.os.LocaleList
import android.util.LruCache
import android.view.View
import android.widget.TextView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal object FeedPresentationDispatcher {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(2))
}

internal fun Stream.displayName(preferences: FeedUiPreferences): String? {
    if (channelName == null || channelLogin == null || channelLogin.equals(channelName, true)) return channelName
    return when (preferences.nameDisplay) {
        "0" -> "$channelName($channelLogin)"
        "1" -> channelName
        else -> channelLogin
    }
}

internal fun bindLiveStatus(badge: TextView, viewers: View, uptime: View, label: Int) {
    val current = label == R.string.live
    badge.setText(label)
    if (current) {
        badge.background?.clearColorFilter()
    } else {
        badge.background?.mutate()?.colorFilter = android.graphics.PorterDuffColorFilter(
            0xDD303036.toInt(), android.graphics.PorterDuff.Mode.SRC_IN,
        )
    }
    // Preserve space and respect elements hidden by the user's display settings.
    val visibility = if (current) View.VISIBLE else View.INVISIBLE
    if (viewers.visibility != View.GONE) viewers.visibility = visibility
    if (uptime.visibility != View.GONE) uptime.visibility = visibility
}

// Only localized viewer labels need background formatting. A completion must
// never rebind the title, reset horizontal scrolling or recreate tag views.
internal object StreamViewerLabels {
    private data class Key(val count: Int, val compact: Boolean, val locale: Locale, val resourceLocales: LocaleList)
    private val cache = LruCache<Key, String>(512)
    private val pending = mutableMapOf<Key, MutableList<TextView>>()

    fun update(view: TextView, uptime: StreamCardUptimeBinder, stream: Stream) {
        val preferences = FeedUiPreferencesStore.current(view.context)
        bind(view, stream.viewerCount, preferences)
        uptime.bind(stream.createdAt, preferences.showUptime)
    }

    fun bind(view: TextView, count: Int?, preferences: FeedUiPreferences) {
        if (count == null) {
            view.tag = null
            view.visibility = View.GONE
            return
        }
        val key = key(view.context, count, preferences)
        view.tag = key
        view.visibility = View.VISIBLE
        val label = request(view.context, key, view) ?: count.toString()
        if (view.text != label) view.text = label
    }

    fun prewarm(
        context: Context,
        itemCount: Int,
        itemAt: (Int) -> Stream?,
        preferences: FeedUiPreferences,
    ) {
        for (index in 0 until minOf(itemCount, 32)) {
            val count = itemAt(index)?.viewerCount ?: continue
            request(context, key(context, count, preferences), null)
        }
    }

    private fun key(context: Context, count: Int, preferences: FeedUiPreferences) =
        Key(count, preferences.truncateViewCount, Locale.getDefault(), context.resources.configuration.locales)

    private fun request(context: Context, key: Key, view: TextView?): String? {
        synchronized(pending) {
            cache.get(key)?.let { return it }
            pending[key]?.let {
                if (view != null) it.add(view)
                return null
            }
            pending[key] = if (view == null) mutableListOf() else mutableListOf(view)
        }
        val resources = context.applicationContext.resources
        FeedPresentationDispatcher.scope.launch {
            val label = resources.getQuantityString(
                R.plurals.viewers, key.count, TwitchApiHelper.formatCount(key.count, key.compact),
            )
            val targets = synchronized(pending) {
                cache.put(key, label)
                pending.remove(key).orEmpty()
            }
            if (targets.isNotEmpty()) withContext(Dispatchers.Main.immediate) {
                targets.forEach { target ->
                    if (target.tag == key && target.text != label) target.text = label
                }
            }
        }
        return null
    }
}
