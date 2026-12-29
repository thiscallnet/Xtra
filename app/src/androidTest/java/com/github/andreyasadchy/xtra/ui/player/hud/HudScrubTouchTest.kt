package com.github.andreyasadchy.xtra.ui.player.hud

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.media3.ui.TimeBar
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.view.PlayerLayout
import com.github.andreyasadchy.xtra.ui.chat.v2.ChatMessageTextViewTestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HudScrubTouchTest {
    @Test
    fun portraitPlayerMeasuresOverlayOnlyAtItsFinalHeight() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val player = PlayerLayout(activity).apply { isPortrait = true }
                val heights = mutableListOf<Int>()
                val overlay = object : View(activity) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        heights += MeasureSpec.getSize(heightMeasureSpec)
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }
                player.addView(overlay, -1, -1)
                fun measure(height: Int, widthMode: Int = View.MeasureSpec.EXACTLY) {
                    heights.clear()
                    overlay.requestLayout()
                    player.measure(
                        View.MeasureSpec.makeMeasureSpec(1080, widthMode),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                    )
                    player.layout(0, 0, player.measuredWidth, player.measuredHeight)
                }
                measure(2204)
                assertEquals(listOf(607), heights)
                measure(400)
                assertEquals(listOf(400), heights)
                measure(2204, View.MeasureSpec.AT_MOST)
                assertEquals(607, player.measuredHeight)
                player.isPortrait = false
                measure(980)
                assertEquals(listOf(980), heights)
            }
        }
    }

    @Test
    fun clockTicksKeepControlGeometryStable() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false) as PlayerHudLayout
                hud.visibility = View.VISIBLE
                hud.setSafeInsetsOverride(Rect())
                hud.setPreviewPlayback(HudPlayback.LIVE)
                hud.setHudProfile(PlayerHudDefaults.config().portrait)
                val player = PlayerLayout(activity).apply {
                    isPortrait = true
                    addView(hud, -1, -1)
                }
                val clock = hud.findViewById<TextView>(R.id.liveTimeGroup)
                fun tick(i: Int, width: Int = 1080, label: String = "32:2${i % 10} \u00b7 LIVE") {
                    clock.text = label
                    hud.requestLayout()
                    player.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(2204, View.MeasureSpec.EXACTLY),
                    )
                    player.layout(0, 0, width, player.measuredHeight)
                }
                tick(0)
                val initial = hud.resolvedElements()
                assertTrue(initial.any { it.id == HudElementId.TIME_STATUS })
                repeat(7) { run ->
                    val elapsed = kotlin.system.measureNanoTime { repeat(20) { tick(it) } }
                    android.util.Log.i("RenderWork", "clock run=$run ns=$elapsed")
                }
                tick(0)
                assertEquals(initial, hud.resolvedElements())
                tick(0, label = "123:45:00 \u00b7 LIVE")
                val longer = hud.resolvedElements()
                assertTrue(initial != longer)
                tick(0, 1570)
                assertTrue(initial != hud.resolvedElements())
                tick(0, label = "123:45:00 \u00b7 LIVE")
                assertEquals(longer, hud.resolvedElements())
                tick(0)
                assertEquals(initial, hud.resolvedElements())
                hud.setHudProfile(hud.hudProfile().copy(globalScale = 0.8f))
                tick(1)
                val scaled = hud.resolvedElements()
                assertTrue(scaled != initial)
                tick(2)
                tick(1)
                assertEquals(scaled, hud.resolvedElements())
                hud.setPreviewPlayback(HudPlayback.VOD)
                tick(3)
                assertTrue(hud.resolvedElements().none { it.id == HudElementId.TIME_STATUS })
            }
        }
    }

    @Test
    fun bufferUpdatesLeaveThePlayheadAlone() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val bar = HudTimeBar(activity)
                bar.setDuration(100_000L)
                bar.setPosition(25_000L)
                var updates = 0
                bar.setEdgeMarkerListener { updates++ }
                val initial = updates
                repeat(100) { bar.setBufferedPosition(30_000L + it * 100L) }
                assertEquals(initial, updates)
                assertEquals(0.25f, bar.edgeMarkerFraction())
                bar.setPosition(50_000L)
                assertEquals(initial + 1, updates)
                assertEquals(0.5f, bar.edgeMarkerFraction())
            }
        }
    }

    @Test
    fun repairTrialsAreDeterministicAndDoNotMoveOtherControls() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            lateinit var hud: PlayerHudLayout
            val play = HudElementId.PLAY_PAUSE
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false) as PlayerHudLayout
                activity.root.addView(hud, (360 * density).toInt(), (203 * density).toInt())
                hud.visibility = View.VISIBLE
                hud.setSafeInsetsOverride(Rect())
                hud.setEditing(true)
                hud.setHudProfile(PlayerHudDefaults.config().portrait)
            }
            fun positions() = hud.resolvedElements().associate { it.id to it.visualRect }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val before = positions()
                val base = hud.defaultEditorPlacement(play)
                val trials = listOf(.5f to .5f, .5f to .8f, .15f to .18f, .9f to .3f, .82f to .76f)
                trials.forEach { (x, y) ->
                    val requested = base.copy(x = x, y = y, enabled = true)
                    val expected = hud.repairEditorPlacement(play, requested)
                    val samples = List(11) {
                        val start = System.nanoTime()
                        val repaired = hud.repairEditorPlacement(play, requested)
                        val elapsed = System.nanoTime() - start
                        assertEquals(expected, repaired)
                        elapsed
                    }
                    android.util.Log.i("HudRepairProbe", "x=$x y=$y result=$expected ns=$samples")
                }
                assertEquals(before, positions())
            }
        }
    }

    @Test
    fun editorNudgesOneDpWithoutSnappingOrMovingNeighbours() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            lateinit var hud: PlayerHudLayout
            val play = HudElementId.PLAY_PAUSE
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false) as PlayerHudLayout
                activity.root.addView(hud, (360 * density).toInt(), (203 * density).toInt())
                hud.visibility = View.VISIBLE
                hud.setSafeInsetsOverride(Rect())
                hud.setEditing(true)
                hud.setHudProfile(PlayerHudDefaults.config().portrait)
            }
            fun positions() = hud.resolvedElements().associate { it.id to it.visualRect }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            lateinit var before: Map<HudElementId, HudRect>
            scenario.onActivity {
                before = positions()
                val nudged = requireNotNull(hud.nudgeEditorControl(play, 0, -1))
                val saved = HudConfigJson.encode(PlayerHudDefaults.config().copy(portrait = nudged))
                val restored = HudConfigMigration.apply(requireNotNull(HudConfigJson.decode(saved)))
                hud.setHudProfile(restored.portrait)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val after = positions()
                val density = hud.resources.displayMetrics.density
                assertEquals(before.getValue(play).centerY - density, after.getValue(play).centerY, 0.1f)
                assertEquals(before.getValue(play).centerX, after.getValue(play).centerX, 0.1f)
                assertEquals(before - play, after - play)
                hud.setHudProfile(requireNotNull(hud.nudgeEditorControl(play, 1, 0)))
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val after = positions()
                val density = hud.resources.displayMetrics.density
                assertEquals(before.getValue(play).centerX + density, after.getValue(play).centerX, 0.1f)
                assertEquals(before.getValue(play).centerY - density, after.getValue(play).centerY, 0.1f)
                assertEquals(before - play, after - play)
                hud.setEditing(false)
                assertEquals(null, hud.nudgeEditorControl(play, 0, 1))
            }
        }
    }

    @Test
    fun twoStreamInfoNudgesBeforeLayoutKeepTheResponsiveWidthAndNeighbours() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            lateinit var hud: PlayerHudLayout
            val info = HudElementId.STREAM_INFO
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false) as PlayerHudLayout
                activity.root.addView(hud, (360 * density).toInt(), (202 * density).toInt())
                hud.visibility = View.VISIBLE
                hud.setSafeInsetsOverride(Rect())
                hud.setPreviewPlayback(HudPlayback.LIVE)
                hud.setEditing(true)
                hud.setHudOrientationAndProfile(HudOrientation.PORTRAIT, PlayerHudDefaults.config().portrait)
            }
            fun positions() = hud.resolvedElements().associate { it.id to it.visualRect }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            lateinit var before: Map<HudElementId, HudRect>
            scenario.onActivity {
                before = positions()
                repeat(2) {
                    hud.setHudProfile(requireNotNull(hud.nudgeEditorControl(info, 0, 1)))
                }
                val saved = HudConfigJson.encode(PlayerHudDefaults.config().copy(portrait = hud.hudProfile()))
                hud.setHudProfile(requireNotNull(HudConfigJson.decode(saved)).portrait)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val after = positions()
                assertEquals(before - info, after - info)
                val expected = before.getValue(info).offsetBy(0f, 2f * hud.resources.displayMetrics.density)
                val actual = after.getValue(info)
                assertEquals(expected.left, actual.left, 0.1f)
                assertEquals(expected.top, actual.top, 0.1f)
                assertEquals(expected.right, actual.right, 0.1f)
                assertEquals(expected.bottom, actual.bottom, 0.1f)
            }
        }
    }

    @Test
    fun tapGoesLiveAndHorizontalDragScrubsFromTheSamePoint() {
        var taps = 0
        var starts = 0
        var stops = 0
        lateinit var hud: PlayerHudLayout
        lateinit var bar: HudTimeBar
        var x = 0f
        var y = 0f
        fun gesture(dx: Float, dy: Float = 0f, cancel: Boolean = false) {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, elapsed: Long, offset: Float) {
                val event = MotionEvent.obtain(down, down + elapsed, action, x + dx * offset, y + dy * offset, 0)
                try {
                    assertTrue(hud.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            send(MotionEvent.ACTION_DOWN, 0, 0f)
            if (dx != 0f || dy != 0f) send(MotionEvent.ACTION_MOVE, 30, 1f)
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 60, 1f)
        }

        // Reuse the debug activity's empty window so Android dispatches to
        // attached views, including the actual time bar and clickable label.
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val density = activity.resources.displayMetrics.density
                hud = activity.layoutInflater.inflate(R.layout.player_layout, activity.root, false) as PlayerHudLayout
                activity.root.addView(hud, (360 * density).toInt(), (203 * density).toInt())
                hud.visibility = View.VISIBLE
                hud.alpha = 1f
                hud.setSafeInsetsOverride(Rect())
                hud.setLiveHud(true)
                hud.setLiveRewindEnabled(true)
                hud.setHudProfile(PlayerHudDefaults.config().portrait.placeFirst(
                    HudElementId.TIME_STATUS,
                    HudPlacement(true, .2f, .8f, 1f, timeDock = HudEditorHorizontalAlignment.CENTER),
                ))
                hud.findViewById<TextView>(R.id.liveTimeGroup).apply {
                    visibility = View.VISIBLE
                    text = "32:23 ? LIVE"
                    setOnClickListener { taps++ }
                }
                bar = hud.findViewById(R.id.progressBar)
                bar.visibility = View.VISIBLE
                bar.isEnabled = true
                bar.setDuration(120_000L)
                bar.addListener(object : TimeBar.OnScrubListener {
                    override fun onScrubStart(timeBar: TimeBar, position: Long) { starts++ }
                    override fun onScrubMove(timeBar: TimeBar, position: Long) = Unit
                    override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                        if (!canceled) stops++
                    }
                })
                hud.refreshAvailability()
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val timer = hud.resolvedElements().single { it.id == HudElementId.TIME_STATUS }.visualRect
                x = timer.centerX
                y = timer.centerY
                val lane = Rect()
                bar.getDrawingRect(lane)
                hud.offsetDescendantRectToMyCoords(bar, lane)
                assertTrue(lane.contains(x.toInt(), y.toInt()))
                gesture(0f)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(1, taps)
                assertEquals(0, starts)
                gesture(hud.width / 4f)
                assertEquals(1, starts)
                assertEquals(1, stops)
                gesture(-hud.width / 4f, cancel = true)
                gesture(0f, -hud.height / 3f, cancel = true)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(1, taps)
                assertEquals(2, starts)
                assertEquals(1, stops)
            }
        }
    }
}
