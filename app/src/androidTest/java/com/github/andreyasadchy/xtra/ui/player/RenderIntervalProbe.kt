package com.github.andreyasadchy.xtra.ui.player

import android.os.Debug
import android.os.Process
import java.io.IOException
import java.io.RandomAccessFile

internal enum class RenderCase(val periodic: Boolean, val limitAudio: Boolean) {
    CONTROL(false, false), PERIODIC(true, false), AUDIO(false, true), BOTH(true, true),
}

/** Entry-to-entry intervals on the playback thread, including all intervening audio calls.
 * CPU and runnable wait describe the whole interval and overlap the wall-time phases.
 */
internal class RenderIntervals {
    private var start = 0L
    private var cpuStart = 0L
    private var waitStart = -1L
    private var probeNs = 0L
    private var videoNs = 0L
    private var audioNs = 0L
    private var count = 0
    private var longCalls = 0
    private var longNs = 0L
    private var longCpu = 0L
    private var longVideo = 0L
    private var longAudio = 0L
    private var longProbe = 0L
    private var longWait = 0L
    private var waitSamples = 0
    private var peak = 0L
    private var peakStart = 0L
    private var peakCpu = 0L
    private var peakWait = -1L
    private var peakVideo = 0L
    private var peakAudio = 0L
    private var peakProbe = 0L

    fun enter(now: Long, cpu: Long, wait: Long) {
        if (start != 0L) {
            val elapsed = now - start
            count++
            val runnable = if (waitStart >= 0L && wait >= waitStart) wait - waitStart else -1L
            if (elapsed >= 50_000_000L) {
                longCalls++
                longNs += elapsed
                longCpu += cpu - cpuStart
                longVideo += videoNs
                longAudio += audioNs
                longProbe += probeNs
                if (runnable >= 0L) {
                    longWait += runnable
                    waitSamples++
                }
            }
            if (elapsed > peak) {
                peak = elapsed
                peakStart = start
                peakCpu = cpu - cpuStart
                peakWait = runnable
                peakProbe = probeNs
                peakVideo = videoNs
                peakAudio = audioNs
            }
        }
        start = now
        cpuStart = cpu
        waitStart = wait
        probeNs = 0L
        audioNs = 0L
        videoNs = 0L
    }

    fun sampled(now: Long) { probeNs = now - start }

    fun leave(now: Long) { videoNs = now - start - probeNs }

    fun audio(duration: Long) { audioNs += duration }

    fun report() = "intervals=$count over50=$longCalls peakNs=$peak peakStartNs=$peakStart" +
        " videoNs=$peakVideo audioNs=$peakAudio otherNs=${peak - peakVideo - peakAudio - peakProbe}" +
        " cpuNs=$peakCpu runnableNs=$peakWait probeNs=$peakProbe" +
        " longNs=$longNs longVideoNs=$longVideo longAudioNs=$longAudio longProbeNs=$longProbe" +
        " longCpuNs=$longCpu longWaitNs=${if (waitSamples == longCalls) longWait else -1L}"
}

internal class RenderIntervalProbe(private val mode: RenderCase, private val readWait: Boolean) : AutoCloseable {
    private val intervals = RenderIntervals()
    private var thread = 0
    private var stats: RandomAccessFile? = null
    private val bytes = ByteArray(96)
    private var audioCalls = 0
    private var videoCalls = 0
    @Volatile private var from = Long.MAX_VALUE
    @Volatile private var stopped = false

    fun firstFrame(now: Long) { from = now + 500_000_000L }
    fun stop() { stopped = true }

    fun videoStart(): Boolean {
        if (stopped) return false
        val now = System.nanoTime()
        if (now < from) return false
        if (thread == 0) {
            thread = Process.myTid()
            if (readWait) {
                stats = try {
                    RandomAccessFile("/proc/self/task/$thread/schedstat", "r")
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }
        }
        videoCalls++
        intervals.enter(now, Debug.threadCpuTimeNanos(), waitNs())
        intervals.sampled(System.nanoTime())
        return true
    }

    fun videoEnd() = intervals.leave(System.nanoTime())

    fun audioEnd(start: Long) {
        if (stopped || videoCalls == 0) return
        audioCalls++
        intervals.audio(System.nanoTime() - start)
    }

    private fun waitNs(): Long {
        val file = stats ?: return -1L
        return try {
            file.seek(0)
            parseWait(bytes, file.read(bytes))
        } catch (_: IOException) {
            close()
            -1L
        }
    }

    override fun close() {
        val file = stats
        stats = null
        file?.close()
    }

    fun report(): String {
        check(audioCalls > 0 && videoCalls > 1) { "Missing active audio or video renderer" }
        return "mode=$mode tid=$thread audioCalls=$audioCalls videoCalls=$videoCalls " + intervals.report()
    }

    companion object {
        // Linux schedstat's second field is cumulative time runnable but waiting for a CPU.
        // Reject partial lines and unavailable counters. Do not allocate strings per call.
        fun parseWait(bytes: ByteArray, length: Int): Long {
            var value = 0L
            var field = 0
            var digits = false
            for (i in 0 until length) {
                val c = bytes[i].toInt()
                if (c in 48..57) {
                    val digit = c - 48
                    if (value > (Long.MAX_VALUE - digit) / 10) return -1L
                    value = value * 10 + digit
                    digits = true
                } else if (c == 32 || c == 9) {
                    if (!digits) continue
                    if (field == 1) return if (value > 0) value else -1L
                    field++
                    value = 0
                    digits = false
                } else return -1L
            }
            return -1L
        }
    }
}
