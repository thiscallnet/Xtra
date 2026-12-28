package com.github.andreyasadchy.xtra.ui.player

import android.content.SharedPreferences
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class AlternateStreamsNoticePollingTest {
    private val values = mutableMapOf<String, Boolean>()
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var reads = 0
    private val prefs = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getBoolean" -> {
                reads++
                values[args[0] as String] ?: args[1]
            }
            "registerOnSharedPreferenceChangeListener" -> {
                listener = args[0] as SharedPreferences.OnSharedPreferenceChangeListener
                null
            }
            "unregisterOnSharedPreferenceChangeListener" -> {
                assertSame(listener, args[0])
                listener = null
                null
            }
            else -> error(method.name)
        }
    } as SharedPreferences

    private fun set(key: String, value: Boolean) {
        values[key] = value
        checkNotNull(listener).onSharedPreferenceChanged(prefs, key)
    }

    @Test
    fun dormantUntilDisabledAndStopsWhenSeenOrReenabled() = runTest {
        var checks = 0
        val job = launch { pollAlternateStreamsNotice(prefs) { checks++ } }
        runCurrent()
        val initialReads = reads
        advanceTimeBy(60_000)
        assertEquals(initialReads, reads)
        assertEquals(0, checks)
        set(C.PLAYER_VAFT_ENABLED, false)
        advanceTimeBy(2_500)
        assertEquals(3, checks)
        set(C.PLAYER_VAFT_ENABLED, true)
        advanceTimeBy(5_000)
        assertEquals(3, checks)
        set(C.PLAYER_VAFT_ENABLED, false)
        runCurrent()
        assertEquals(4, checks)
        set(C.PLAYER_VAFT_AD_NOTICE_SEEN, true)
        advanceTimeBy(5_000)
        assertEquals(4, checks)
        job.cancelAndJoin()
        assertNull(listener)
    }

    @Test
    fun inFlightCheckCancelledOnPreferenceClearAndLifecycleExit() = runTest {
        values[C.PLAYER_VAFT_ENABLED] = false
        var cancelled = 0
        val job = launch {
            pollAlternateStreamsNotice(prefs) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled++
                }
            }
        }
        runCurrent()
        values.clear()
        checkNotNull(listener).onSharedPreferenceChanged(prefs, null)
        runCurrent()
        assertEquals(1, cancelled)
        set(C.PLAYER_VAFT_ENABLED, false)
        runCurrent()
        job.cancelAndJoin()
        assertEquals(2, cancelled)
        assertNull(listener)
    }
}
