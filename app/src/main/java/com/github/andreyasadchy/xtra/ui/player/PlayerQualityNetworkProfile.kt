package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import android.net.NetworkCapabilities
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.ui.player.PlaybackContract.AUDIO_ONLY_QUALITY
import com.github.andreyasadchy.xtra.ui.player.PlaybackContract.CHAT_ONLY_QUALITY
import com.github.andreyasadchy.xtra.util.C

internal fun preferredStartupQuality(configured: String?, saved: String?): String {
    val preference = configured?.substringBefore(" ")
    return (if (preference == "saved") saved?.substringBefore(" ") else preference) ?: PlaybackContract.AUTO_QUALITY
}

// Track rows and direct rewind URLs can both come from an incomplete playlist.
internal class NetworkQualityRequest {
    private var pending: PlayerQualityNetworkProfile? = null
    private var attemptedDirectRewind = false
    val hasPending get() = pending != null

    fun request(profile: PlayerQualityNetworkProfile) {
        pending = profile
        attemptedDirectRewind = false
    }

    fun takeFor(catalog: StreamQualityCatalogIdentity): PlayerQualityNetworkProfile? {
        val profile = pending ?: return null
        // A direct quality switch also settles a rewind. Don't start another
        // switch from that callback, especially if the previous URL failed.
        if (catalog.synthesized && attemptedDirectRewind) return null
        attemptedDirectRewind = catalog.synthesized
        if (!catalog.synthesized && catalog.trackRows == null) pending = null
        return profile
    }

    fun cancel() {
        pending = null
    }
}

internal fun List<VideoQuality>.networkVideoQuality(targetQualityString: String?): VideoQuality? {
    val targetQuality = targetQualityString?.split("p")
    return targetQuality?.getOrNull(0)?.takeWhile { it.isDigit() }?.toIntOrNull()?.let { targetResolution ->
        val targetFps = targetQuality.getOrNull(1)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 30
        val last = lastOrNull { it.name != AUDIO_ONLY_QUALITY && it.name != CHAT_ONLY_QUALITY }
        find { qualityString ->
            val quality = qualityString.name?.split("p")
            val resolution = quality?.getOrNull(0)?.takeWhile { it.isDigit() }?.toIntOrNull()
            val fps = quality?.getOrNull(1)?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 30
            resolution != null && ((targetResolution == resolution && targetFps >= fps) || targetResolution > resolution || qualityString == last)
        }
    }
}

internal enum class PlayerQualityNetworkProfile {
    WIFI,
    METERED_WIFI,
    CELLULAR;

    fun qualityPreference(preferences: SharedPreferences): String? = when (this) {
        WIFI -> preferences.getString(C.PLAYER_DEFAULT_QUALITY, "saved")
        CELLULAR -> preferences.getString(C.PLAYER_DEFAULT_CELLULAR_QUALITY, "saved")
        METERED_WIFI -> {
            val meteredWifiQuality = preferences.getString(
                C.PLAYER_DEFAULT_METERED_WIFI_QUALITY,
                USE_MOBILE_DATA_QUALITY,
            )
            if (meteredWifiQuality == USE_MOBILE_DATA_QUALITY) {
                preferences.getString(C.PLAYER_DEFAULT_CELLULAR_QUALITY, "saved")
            } else {
                meteredWifiQuality
            }
        }
    }

    companion object {
        const val USE_MOBILE_DATA_QUALITY = "mobile_data"

        fun from(networkCapabilities: NetworkCapabilities?): PlayerQualityNetworkProfile = when {
            networkCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> CELLULAR
            networkCapabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> METERED_WIFI
            else -> WIFI
        }
    }
}
