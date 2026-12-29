package com.github.andreyasadchy.xtra.util.m3u8

import java.io.InputStream
import java.io.OutputStream
import java.util.regex.Pattern
import kotlin.time.Instant
import kotlin.time.Duration.Companion.seconds

object PlaylistUtils {
    private object Patterns {
        val targetDuration = Pattern.compile("#EXT-X-TARGETDURATION:(\\d+)\\b")
        val rangeId = Pattern.compile("ID=\"(.+?)\"")
        val startDate = Pattern.compile("START-DATE=\"(.+?)\"")
        val rangeDuration = Pattern.compile("(?:^|,)DURATION=([\\d.]+)")
        val plannedDuration = Pattern.compile("(?:^|,)PLANNED-DURATION=([\\d.]+)")
        val vaftMarker = Pattern.compile("X-TV-TWITCH-AD-[^=]+=\"(.+?)\"")
        val rangeClass = Pattern.compile("CLASS=\"(.+?)\"")
        val endDate = Pattern.compile("END-DATE=\"(.+?)\"")
        val mapUri = Pattern.compile("URI=\"(.+?)\"")
        val segmentDuration = Pattern.compile("#EXTINF:([\\d.]+)\\b")
        val segmentTitle = Pattern.compile("#EXTINF:[\\d.]+\\b,(.+)")
    }

    fun parseMediaPlaylist(input: InputStream): MediaPlaylist {
        var targetDuration = 10
        val dateRanges = mutableListOf<DateRange>()
        var programDateTime: String? = null
        var initSegmentUri: String? = null
        val segments = mutableListOf<Segment>()
        var segmentInfo: Pair<Float, String?>? = null
        var end = false
        input.bufferedReader().forEachLine { line ->
            if (line.isNotBlank()) {
                if (line.startsWith('#')) {
                    when {
                        line.startsWith("#EXT-X-TARGETDURATION") -> {
                            val matcher = Patterns.targetDuration.matcher(line)
                            if (matcher.find()) {
                                matcher.group(1)?.toIntOrNull()?.let { targetDuration = it }
                            }
                        }
                        line.startsWith("#EXT-X-DATERANGE") -> {
                            val id = Patterns.rangeId.matcher(line).let { if (it.find()) it.group(1) else null }
                            val startDate = Patterns.startDate.matcher(line).let { if (it.find()) it.group(1) else null }
                            val previousRange = dateRanges.find { it.id == id }
                            val effectiveStart = startDate ?: previousRange?.startDate
                            if (id != null && effectiveStart != null) {
                                dateRanges.removeAll { it.id == id }
                                val parsedDuration = Patterns.rangeDuration.matcher(line).let { if (it.find()) it.group(1)?.toFloatOrNull() else null }
                                val parsedPlannedDuration = Patterns.plannedDuration.matcher(line).let { if (it.find()) it.group(1)?.toFloatOrNull() else null }
                                val hasVaftMarker = Patterns.vaftMarker.matcher(line).find()
                                dateRanges.add(DateRange(
                                    id = id,
                                    rangeClass = Patterns.rangeClass.matcher(line).let { if (it.find()) it.group(1) else previousRange?.rangeClass },
                                    startDate = effectiveStart,
                                    endDate = Patterns.endDate.matcher(line).let { if (it.find()) it.group(1) else previousRange?.endDate },
                                    duration = parsedDuration ?: previousRange?.duration,
                                    plannedDuration = parsedPlannedDuration ?: previousRange?.plannedDuration,
                                    vaftMarker = hasVaftMarker || previousRange?.vaftMarker == true
                                ))
                            }
                        }
                        line.startsWith("#EXT-X-PROGRAM-DATE-TIME") -> {
                            programDateTime = line.substringAfter("#EXT-X-PROGRAM-DATE-TIME:")
                        }
                        line.startsWith("#EXT-X-MAP") -> {
                            val matcher = Patterns.mapUri.matcher(line)
                            if (matcher.find()) {
                                matcher.group(1)?.let { initSegmentUri = it }
                            }
                        }
                        line.startsWith("#EXTINF") -> {
                            val durationMatcher = Patterns.segmentDuration.matcher(line)
                            if (durationMatcher.find()) {
                                durationMatcher.group(1)?.toFloatOrNull()?.let { duration ->
                                    val titleMatcher = Patterns.segmentTitle.matcher(line)
                                    val title = if (titleMatcher.find()) {
                                        titleMatcher.group(1)
                                    } else null
                                    segmentInfo = Pair(duration, title)
                                }
                            }
                        }
                        line.startsWith("#EXT-X-ENDLIST") -> {
                            end = true
                        }
                    }
                } else {
                    segmentInfo?.let {
                        segments.add(Segment(line, it.first, it.second, programDateTime))
                        programDateTime = programDateTime?.let { value ->
                            Instant.parseOrNull(value)?.plus(it.first.toDouble().seconds)?.toString()
                        }
                        segmentInfo = null
                    }
                }
            }
        }
        return MediaPlaylist(targetDuration, dateRanges, initSegmentUri, segments, end)
    }

    fun writeMediaPlaylist(playlist: MediaPlaylist, output: OutputStream) {
        output.bufferedWriter().use { writer ->
            writer.write("#EXTM3U")
            writer.newLine()
            writer.write("#EXT-X-VERSION:${if (playlist.initSegmentUri != null) 6 else 3}")
            writer.newLine()
            writer.write("#EXT-X-PLAYLIST-TYPE:EVENT")
            writer.newLine()
            writer.write("#EXT-X-TARGETDURATION:${playlist.targetDuration}")
            writer.newLine()
            writer.write("#EXT-X-MEDIA-SEQUENCE:0")
            if (playlist.initSegmentUri != null) {
                writer.newLine()
                writer.write("#EXT-X-MAP:URI=\"${playlist.initSegmentUri}\"")
            }
            playlist.segments.forEach {
                writer.newLine()
                writer.write("#EXTINF:${it.duration}")
                writer.newLine()
                writer.write(it.uri)
            }
            writer.newLine()
            writer.write("#EXT-X-ENDLIST")
        }
    }
}
