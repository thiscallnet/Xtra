# Playback buffer benchmark

`PlaybackBufferBenchmark` is an opt-in Android instrumentation test. It runs the app's adaptive load control in an isolated Media3 player with Faster rewind off and on. It does not write user preferences or connect to a streaming service.

## Prepare a fixture

Build and install matching debug and debug Android test APKs. Use an empty directory on the host. Run this command twice with FFmpeg, replacing RATE throughout with 1800 and then 12000. The fixture uses 86 seconds of synthetic video and silent audio. Keep the same files for each build under comparison.

```text
ffmpeg -f lavfi -i testsrc2=size=640x360:rate=24 -f lavfi -i anullsrc=r=48000:cl=stereo -t 86 -c:v libx264 -preset ultrafast -threads 2 -g 48 -keyint_min 48 -sc_threshold 0 -b:v RATEk -minrate RATEk -maxrate RATEk -bufsize RATEk -x264-params nal-hrd=cbr -c:a aac -b:a 64k -f hls -hls_time 2 -hls_list_size 0 -hls_segment_filename RATE-%03d.ts RATE.m3u8
```

With a single test device selected, copy the two playlists and 86 segments into a new directory in the debug app's cache. Stop if the directory already exists. The following commands assume the host working directory contains only those files.

```text
adb shell run-as com.github.andreyasadchy.xtra.debug mkdir cache/playback-buffer-benchmark
tar -cf ../playback-buffer.tar .
adb push ../playback-buffer.tar /data/local/tmp/playback-buffer.tar
adb shell "cat /data/local/tmp/playback-buffer.tar | run-as com.github.andreyasadchy.xtra.debug tar -xf - -C cache/playback-buffer-benchmark"
```

## Run one profile at a time

Replace PROFILE with `memory`, `vod` or `live`. Save the BufferBench log lines for the instrumentation process after each run.

```text
adb shell am instrument -w -e class com.github.andreyasadchy.xtra.ui.player.PlaybackBufferBenchmark -e bufferBenchmark true -e profile PROFILE com.github.andreyasadchy.xtra.debug.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -v time BufferBench:I "*:S"
```

- **memory** reads 12 Mbps VOD segments at local speed. Compare allocator bytes and buffered duration at the same playback position. Allocator bytes exclude decoder, display and app memory.
- **vod** and **live** pace reads of 1.8 Mbps media at 2.6 Mbps, dip to 850 kbps, fail one segment open, delay the retry by 350 ms and recover at 8 Mbps. Live uses a moving 36-second window. This models application-visible effects of loss without dropping packets on the device.
- Each run waits for playback, rewinds ten seconds, jumps to the live default or 76 seconds in the archive and replaces the source at another bitrate. Replacement exercises decoder and buffer recovery separately from UI quality selection. The bandwidth dip can cause a stall. Compare time spent buffering and verify subsequent recovery.

Use the same emulator, refresh rate and host load. Separate initial startup from rebuffering and user seeks. Afterward remove only the fixture directory and archives created for this run.
