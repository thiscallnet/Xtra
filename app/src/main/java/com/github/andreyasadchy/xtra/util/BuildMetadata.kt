package com.github.andreyasadchy.xtra.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

object BuildMetadata {
    const val CI_BUILD_NUMBER_METADATA_KEY = "com.github.andreyasadchy.xtra.BUILD_NUMBER"

    @Volatile
    var ciBuildNumber: Long = 0L
        private set

    fun initialize(context: Context) {
        val packageManager = context.packageManager
        val applicationInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        }
        ciBuildNumber = applicationInfo.metaData?.getInt(CI_BUILD_NUMBER_METADATA_KEY, 0)?.toLong() ?: 0L
    }
}
