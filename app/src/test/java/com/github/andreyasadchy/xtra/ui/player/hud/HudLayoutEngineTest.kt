package com.github.andreyasadchy.xtra.ui.player.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class HudLayoutEngineTest {
    @Test
    fun `legacy profiles split on first edit in either mode and survive save and sharing`() {
        val old = PlayerHudDefaults.config().copy(portrait = defaultProfile().copy(globalScale = .91f))
        val legacy = requireNotNull(HudConfigJson.decode(HudConfigJson.encode(old)))
        for (first in HudPlayback.entries) for (orientation in HudOrientation.entries) {
            val other = HudPlayback.entries.single { it != first }
            val initial = legacy.profile(orientation)
            assertEquals(initial, legacy.profile(orientation, first))
            val edited = HudTemplate.COMPACT.create(first).copy(snapToGuides = false)
            val split = legacy.withProfile(orientation, first, edited)
            assertEquals(initial, split.profile(orientation, other))
            val second = HudTemplate.MINIMAL.create(other)
            val both = split.withProfile(orientation, other, second)
            val restored = requireNotNull(HudConfigShareCodec.decode(HudConfigShareCodec.encode(both)))
            assertEquals(both, restored)
            assertEquals(edited, restored.profile(orientation, first))
            assertEquals(second, restored.profile(orientation, other))
            val untouched = HudOrientation.entries.single { it != orientation }
            for (mode in HudPlayback.entries) assertEquals(old.profile(untouched), restored.profile(untouched, mode))
        }
    }

    @Test
    fun `preview fits wide and short windows before scaling to the inspector`() {
        assertEquals(640, hudPreviewWidth(800, 360, HudOrientation.LANDSCAPE))
        assertEquals(640, hudPreviewWidth(360, 800, HudOrientation.LANDSCAPE))
        assertEquals(360, hudPreviewWidth(800, 360, HudOrientation.PORTRAIT))
        assertEquals(488, hudPreviewWidth(488, 305, HudOrientation.LANDSCAPE))
        assertEquals(305, hudPreviewWidth(488, 305, HudOrientation.PORTRAIT))
    }

    @Test
    fun `templates keep playback actions clear of each other and their timeline`() {
        for (mode in HudPlayback.entries) for (template in HudTemplate.entries) {
            val live = mode == HudPlayback.LIVE
            val profile = template.create(mode)
            for ((width, height) in listOf(305f to 172f, 320f to 180f, 385f to 217f, 640f to 360f, 760f to 360f)) {
                val orientation = if (width > 400f) HudOrientation.LANDSCAPE else HudOrientation.PORTRAIT
                val result = engine().resolve(HudRect(0f, 0f, width, height), orientation, profile,
                    sizes(width, height), availability = mode.controls, live = live,
                    // Production measures the two text rows before packing.
                    measuredPresentations = mapOf(HudElementId.TIME_STATUS to
                        HudMeasuredPresentation(profile.globalScale, HudSize(76f * profile.globalScale, 28f * profile.globalScale))))

                val ids = result.map { it.id }
                val label = "$mode $template $width $ids"
                assertTrue(label, ids.containsAll(listOf(HudElementId.PLAY_PAUSE, HudElementId.FULLSCREEN, HudElementId.MORE)))
                assertEquals(label, live, HudElementId.TIME_STATUS in ids)
                assertTrue(label, result.all { it.hitRect.bottom <= height - HudDefaultLayout.bottomClearance(live) + .01f })
                assertTrue(label, result.none { a -> result.any { b -> a.id != b.id && a.hitRect.overlaps(b.hitRect) } })
            }
        }
    }

    @Test
    fun `live timer sits near line with adjustable lift and replay keeps full scrub height`() {
        val safe = HudRect(0f, 0f, 360f, 203f)
        val time = HudElementId.TIME_STATUS
        for (lift in listOf(0, 12, 24)) for (dock in HudEditorHorizontalAlignment.entries) {
            val profile = defaultProfile().placeFirst(time, HudPlacement(true, 0f, 0f, 1f, timeDock = dock, timeLiftDp = lift))
            val config = PlayerHudDefaults.config().copy(portrait = profile)
            assertEquals(config, HudConfigShareCodec.decode(HudConfigShareCodec.encode(config)))
            for (live in listOf(true, false)) {
                val result = engine().resolve(safe, HudOrientation.PORTRAIT, profile, sizes(360f, 203f),
                    measuredPresentations = mapOf(time to HudMeasuredPresentation(1f, HudSize(76f, 28f))), live = live)
                val bottom = safe.bottom - if (live) 12f else 48f
                assertEquals(bottom - lift, result.single { it.id == time }.visualRect.bottom, .01f)
                assertTrue(result.all { it.hitRect.bottom <= bottom + .01f })
                assertTrue(result.none { a -> result.any { b -> a.id != b.id && a.hitRect.overlaps(b.hitRect) } })
            }
        }
    }

    @Test
    fun `compact live controls share edge insets and equal gaps in both directions`() {
        for (rtl in listOf(true, false)) for (scale in listOf(.85f, 1f, 1.1f)) {
            val safe = HudRect(0f, 0f, 385f, 217f)
            val layout = engine(rtl).resolve(safe, HudOrientation.PORTRAIT, defaultProfile().copy(globalScale = scale),
                sizes(385f, 217f), live = true).associate { it.id to it.visualRect }
            val cc = layout.getValue(HudElementId.CAPTIONS)
            val full = layout.getValue(HudElementId.FULLSCREEN)
            val chat = layout.getValue(HudElementId.CHAT)
            assertEquals(205f, cc.bottom, .01f)
            assertEquals(full.centerY, cc.centerY, .01f)
            assertEquals(full.centerY, chat.centerY, .01f)
            assertEquals(chat.centerX, layout.getValue(HudElementId.INTERACTION_LOCK).centerX, .01f)
            assertEquals(full.centerX, layout.getValue(HudElementId.MORE).centerX, .01f)
            assertEquals(4f, if (rtl) cc.left - full.right else full.left - cc.right, .01f)
            assertEquals(4f, if (rtl) full.left else safe.right - full.right, .01f)
            assertEquals(4f, if (rtl) safe.right - chat.right else chat.left, .01f)
            assertEquals(layout.getValue(HudElementId.MORE).centerY, layout.getValue(HudElementId.QUALITY).centerY, .01f)
        }
    }

    @Test
    fun `narrowing from inline or stacked preserves the same requested text scale`() {
        val bounds = HudRect(0f, 0f, 120f, 137f)
        val play = HudRect(40f, 70f, 80f, 115f)
        val status = HudRect(20f, 81f, 100f, 137f)
        for (parent in listOf(HudSize(150f, 28f), HudSize(80f, 56f))) {
            val rows = HudTimePresentations.fromRows(1f, parent, HudSize(80f, 28f), HudSize(70f, 28f))
            assertEquals(HudSize(80f, 56f), rows.stacked.visualSize)
            assertEquals(HudMeasuredPresentation(1f, HudSize(80f, 56f)), rows.choose(status, play, bounds))
            assertEquals(rows.inline, rows.choose(status, play, bounds.copy(right = 160f)))
        }
    }

    @Test
    fun `dragging across play in either direction uses the candidate bounds`() {
        val stacked = HudMeasuredPresentation(1f, HudSize(80f, 35f))
        val inline = HudMeasuredPresentation(1f, HudSize(130f, 18f))
        val sizes = HudTimePresentations(stacked, inline)
        val bounds = HudRect(0f, 0f, 385f, 185f - 48f)
        val play = HudRect(170f, 70f, 215f, 115f)
        val above = HudRect(150f, 10f, 230f, 45f)
        val below = HudRect(150f, 102f, 230f, 137f)
        assertEquals(stacked, sizes.choose(above, play, bounds))
        assertEquals(inline, sizes.choose(below, play, bounds))
        assertEquals(stacked, sizes.choose(above, play, bounds))
        assertEquals(stacked, sizes.choose(below, play, bounds.copy(right = 120f)))
    }

    @Test
    fun `go live grows only into free space above the scrub lane`() {
        val safe = HudRect(0f, 0f, 385f, 185f)
        val rect = HudRect(150f, 119f, 230f, 137f)
        val status = ResolvedHudElement(HudElementId.TIME_STATUS, rect, rect, 1f)
        val expanded = engine().fitGoLive(listOf(status), safe).single()
        assertEquals(48f, expanded.hitRect.height, .01f)
        assertEquals(137f, expanded.hitRect.bottom, .01f)
        assertEquals(expanded.hitRect, expanded.visualRect)
        val play = HudRect(170f, 70f, 215f, 115f)
        val button = ResolvedHudElement(HudElementId.PLAY_PAUSE, play, play, 1f)
        val crowded = engine().fitGoLive(listOf(status, button), safe)
        assertEquals(button, crowded.last())
        assertEquals(115f, crowded.first().hitRect.top, .01f)
        assertEquals(137f, crowded.first().hitRect.bottom, .01f)
    }

    @Test
    fun `a tightly packed row makes room by shifting a second neighbor`() {
        val profile = defaultProfile()
            .placeFirst(HudElementId.FULLSCREEN, HudPlacement(true, 72f / 108f, 1f, 1f))
            .placeFirst(HudElementId.VOLUME, HudPlacement(true, 36f / 108f, 1f, 1f))
            .placeFirst(HudElementId.CLIP, HudPlacement(true, 0f, 1f, 1f))
        val row = engine().resolve(
            HudRect(0f, 0f, 108f, 84f), HudOrientation.PORTRAIT, profile, sizes(108f, 84f),
            availability = profile.placements.keys,
        ).associateBy { it.id }
        assertEquals(0f, row.getValue(HudElementId.CLIP).hitRect.left, .01f)
        assertEquals(36f, row.getValue(HudElementId.VOLUME).hitRect.left, .01f)
        assertEquals(72f, row.getValue(HudElementId.FULLSCREEN).hitRect.left, .01f)
    }

    @Test
    fun `timer docks survive text changes resizing RTL and sharing without displacing the requested anchor`() {
        val time = HudElementId.TIME_STATUS
        for (dock in HudEditorHorizontalAlignment.entries) {
            val profile = defaultProfile()
                .placeFirst(HudElementId.VOLUME, HudPlacement(true, 0f, 1f, 1f))
                .placeFirst(HudElementId.FULLSCREEN, HudPlacement(true, 1f, 1f, 1f))
                .placeFirst(time, HudPlacement(true, .2f, .4f, 1f, timeDock = dock))
            val config = PlayerHudDefaults.config().copy(portrait = profile)
            assertEquals(config, HudConfigShareCodec.decode(HudConfigShareCodec.encode(config)))
            for (rtl in listOf(false, true)) for ((width, height) in viewports) {
                val safe = HudRect(8f, 5f, width + 8f, height + 5f)
                for (size in listOf(HudSize(64f, 15f), HudSize(124f, 28f))) {
                    val elements = engine(rtl).resolve(
                        safe, HudOrientation.PORTRAIT, profile, sizes(width, height),
                        availability = profile.placements.keys,
                        measuredPresentations = mapOf(time to HudMeasuredPresentation(1f, size)),
                    )
                    assertEquals(3, elements.size)
                    val rect = elements.single { it.id == time }.visualRect
                    assertEquals(safe.bottom - 48f, rect.bottom, .01f)
                    when (dock) {
                        HudEditorHorizontalAlignment.LEFT -> assertEquals(safe.left + HudDefaultLayout.edgeInset(safe, 1f), rect.left, .01f)
                        HudEditorHorizontalAlignment.CENTER -> assertEquals(safe.centerX, rect.centerX, .01f)
                        HudEditorHorizontalAlignment.RIGHT -> assertEquals(safe.right - HudDefaultLayout.edgeInset(safe, 1f), rect.right, .01f)
                    }
                    elements.forEach { a ->
                        assertTrue(a.hitRect.bottom <= safe.bottom - 48f)
                        assertTrue(elements.none { b -> a.id != b.id && a.hitRect.overlaps(b.hitRect) })
                    }
                }
            }
        }
    }

    @Test
    fun `dragging onto a customized control moves the neighbor and restores it when released elsewhere`() {
        val safe = HudRect(0f, 0f, 360f, 203f)
        val a = HudElementId.FULLSCREEN
        val b = HudElementId.SEEK_FORWARD
        val corner = HudPlacement(true, 1f, 1f, 1f)
        val original = defaultProfile().placeFirst(a, corner)
        fun layout(profile: HudProfile) = engine().resolve(
            safe, HudOrientation.PORTRAIT, profile, sizes(360f, 203f), availability = setOf(a, b),
        ).associateBy { it.id }
        val pushed = original.placeFirst(b, corner)
        val packed = layout(pushed)
        assertEquals(360f, packed.getValue(b).visualRect.right, .01f)
        assertEquals(155f, packed.getValue(b).visualRect.bottom, .01f)
        assertTrue(!packed.getValue(a).hitRect.overlaps(packed.getValue(b).hitRect))
        assertEquals(corner, pushed.placements[a])
        assertEquals(layout(original)[a], layout(pushed.placeFirst(b, corner.copy(x = 0f)))[a])
        assertEquals(listOf(a, b), pushed.placeFirst(a, corner).placementOrder)
    }

    @Test
    fun `saved playback time fits below transport at screenshot scale without moving neighbors`() {
        val time = HudElementId.TIME_STATUS
        val profile = defaultProfile().copy(
            mode = HudProfileMode.CUSTOM,
            globalScale = .85f,
            placements = mapOf(
                time to HudPlacement(true, .4f, .8f, 1.15f),
                HudElementId.VOLUME to HudPlacement(true, .05f, .72f, 1f),
                HudElementId.CLIP to HudPlacement(true, .14f, .72f, 1f),
            ),
        )
        for (density in listOf(1f, 2.1875f, 3f)) {
            val safe = HudRect(0f, 0f, 385f * density, 217f * density)
            val measured = mapOf(time to HudMeasuredPresentation(.9775f, HudSize(76f * density, 28f * density)))
            val elements = engine(density = density).resolve(
                safe, HudOrientation.PORTRAIT, profile, sizes(385f, 217f, density),
                measuredPresentations = measured,
            ).associateBy { it.id }
            val timer = elements.getValue(time)
            assertEquals(safe.width * .4f, timer.visualRect.left, .01f)
            assertEquals(safe.bottom - 48f * density, timer.visualRect.bottom, .01f)
            assertTrue(timer.visualRect.top >= elements.getValue(HudElementId.PLAY_PAUSE).visualRect.bottom)
            assertEquals(timer.visualRect, timer.hitRect)
            assertTrue(elements.values.none { it.id != time && it.hitRect.overlaps(timer.hitRect) })
        }
    }

    @Test
    fun `resizing repairs collisions between overrides and exposes original blockers during drop`() {
        val profile = defaultProfile().copy(
            mode = HudProfileMode.CUSTOM,
            placements = mapOf(
                HudElementId.VOLUME to HudPlacement(true, .4f, .4f, 1f),
                HudElementId.FULLSCREEN to HudPlacement(true, .49f, .4f, 1f),
            ),
        )
        fun layout(width: Float, preview: Boolean = false) = engine().resolve(
            HudRect(0f, 0f, width, 203f), HudOrientation.PORTRAIT, profile, sizes(width, 203f),
            availability = profile.placements.keys, previewDrop = preview,
        )
        val compact = layout(320f)
        assertEquals(2, compact.size)
        assertTrue(!compact.first().hitRect.overlaps(compact.last().hitRect))
        val drag = layout(320f, preview = true)
        assertTrue(drag.first().hitRect.overlaps(drag.last().hitRect))
        assertEquals(layout(640f, preview = true), layout(640f))
    }

    @Test
    fun `saved corner controls stay above the fixed scrub target`() {
        val profile = defaultProfile().copy(
            mode = HudProfileMode.CUSTOM,
            placements = mapOf(
                HudElementId.VOLUME to HudPlacement(true, 0f, 1f, 1f),
                HudElementId.FULLSCREEN to HudPlacement(true, 1f, 1f, 1.25f),
            ),
        )
        for ((width, height) in viewports) {
            val safe = HudRect(12f, 4f, width - 8f, height - 4f)
            for (orientation in HudOrientation.entries) {
                val elements = engine().resolve(safe, orientation, profile, sizes(width, height), availability = profile.placements.keys)
                for (id in profile.placements.keys) {
                    val element = elements.single { it.id == id }
                    assertEquals(safe.bottom - 48f, element.visualRect.bottom, .01f)
                    assertEquals(element.visualRect, element.hitRect)
                }
            }
        }
    }

    @Test
    fun `stacked saved buttons retain independent hit regions above timestamps`() {
        val safe = HudRect(0f, 0f, 640f, 360f)
        val profile = defaultProfile().copy(
            mode = HudProfileMode.CUSTOM,
            placements = mapOf(
                HudElementId.VOLUME to HudPlacement(true, .1f, 326f / 360f, 1f),
                HudElementId.FULLSCREEN to HudPlacement(true, .1f, 285f / 360f, 1f),
            ),
        )
        val result = engine().resolve(
            safe, HudOrientation.LANDSCAPE, profile, sizes(640f, 360f),
            availability = profile.placements.keys,
        )
        assertEquals(2, result.size)
        assertTrue(result.all { it.hitRect.bottom <= 312f })
        assertTrue(!result.first().hitRect.overlaps(result.last().hitRect))
    }

    @Test
    fun `crowded controls leave neighbors alone and return when space permits`() {
        val profile = defaultProfile().copy(
            mode = HudProfileMode.CUSTOM,
            placements = mapOf(
                HudElementId.VOLUME to HudPlacement(true, 0f, 0f, 1f),
                HudElementId.FULLSCREEN to HudPlacement(true, 0f, 1f, 1f),
            ),
        )
        fun layout(width: Float) = engine().resolve(
            HudRect(0f, 0f, width, 90f), HudOrientation.PORTRAIT, profile, sizes(width, 90f),
            availability = profile.placements.keys,
        )
        val neighbor = layout(60f).single()
        assertEquals(HudElementId.VOLUME, neighbor.id)
        val wider = layout(120f)
        assertEquals(neighbor, wider.single { it.id == neighbor.id })
        val moved = wider.single { it.id == HudElementId.FULLSCREEN }
        assertTrue(!neighbor.hitRect.overlaps(moved.hitRect))
        assertTrue(moved.hitRect.bottom <= 42f)
    }

    @Test
    fun `fullscreen dragged in compact preview stays clear of More in wider playback`() {
        val profile = defaultProfile().copy(
            mode = HudProfileMode.CUSTOM,
            placements = mapOf(HudElementId.FULLSCREEN to HudPlacement(true, .95f, .68f, 1f)),
        )
        val elements = engine().resolve(
            HudRect(0f, 0f, 560f, 315f), HudOrientation.LANDSCAPE, profile, sizes(560f, 315f),
        )
        val fullscreen = elements.single { it.id == HudElementId.FULLSCREEN }
        val more = elements.single { it.id == HudElementId.MORE }
        assertTrue(!fullscreen.hitRect.overlaps(more.hitRect))
        assertTrue(fullscreen.hitRect.bottom <= 315f - 48f)
    }

    private val viewports = listOf(
        320f to 180f,
        360f to 203f,
        393f to 221f,
        568f to 320f,
        640f to 360f,
        800f to 360f,
        852f to 393f,
        915f to 412f,
        960f to 600f,
    )

    @Test
    fun `default layouts stay inside safe viewport with tight hit targets`() {
        viewports.forEach { (width, height) ->
            listOf(HudOrientation.PORTRAIT, HudOrientation.LANDSCAPE).forEach { orientation ->
                val safe = HudRect(0f, 0f, width, height)
                val result = engine().resolve(safe, orientation, defaultProfile(), sizes(width, height))

                result.forEach { element ->
                    assertTrue("${width}x$height ${element.id} visual left", element.visualRect.left >= safe.left - .01f)
                    assertTrue("${width}x$height ${element.id} visual top", element.visualRect.top >= safe.top - .01f)
                    assertTrue("${width}x$height ${element.id} visual right", element.visualRect.right <= safe.right + .01f)
                    assertTrue("${width}x$height ${element.id} visual bottom", element.visualRect.bottom <= safe.bottom + .01f)
                    assertTrue("${width}x$height ${element.id} hit left", element.hitRect.left >= safe.left - .01f)
                    assertTrue("${width}x$height ${element.id} hit top", element.hitRect.top >= safe.top - .01f)
                    assertTrue("${width}x$height ${element.id} hit right", element.hitRect.right <= safe.right + .01f)
                    assertTrue("${width}x$height ${element.id} hit bottom", element.hitRect.bottom <= safe.bottom + .01f)
                    assertEquals(
                        "${width}x$height ${element.id} hit geometry must match visible geometry",
                        element.visualRect,
                        element.hitRect,
                    )
                    assertTrue(
                        "${width}x$height ${element.id} visible center is actionable",
                        element.hitRect.contains(element.visualRect.centerX, element.visualRect.centerY),
                    )
                }
                assertTrue(result.none { it.id == HudElementId.TIMELINE })
                result.forEachIndexed { index, element ->
                    result.drop(index + 1).forEach { other ->
                        assertTrue(
                            "${width}x$height $orientation overlap: ${element.id}/${other.id}",
                            !element.visualRect.overlaps(other.visualRect),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `responsive defaults restore legacy actions when the viewport allows them`() {
        val portraitNarrow = engine().resolve(HudRect(0f, 0f, 320f, 203f), HudOrientation.PORTRAIT, defaultProfile(), sizes(320f, 203f))
        val portraitWide = engine().resolve(HudRect(0f, 0f, 360f, 203f), HudOrientation.PORTRAIT, defaultProfile(), sizes(360f, 203f))
        val landscapeNarrow = engine().resolve(HudRect(0f, 0f, 568f, 320f), HudOrientation.LANDSCAPE, defaultProfile(), sizes(568f, 320f))
        val landscapeWide = engine().resolve(HudRect(0f, 0f, 640f, 360f), HudOrientation.LANDSCAPE, defaultProfile(), sizes(640f, 360f))

        listOf(portraitNarrow, portraitWide).forEach { result ->
            assertTrue(result.any { it.id == HudElementId.QUALITY })
            assertTrue(result.any { it.id == HudElementId.CAPTIONS })
            assertTrue(result.any { it.id == HudElementId.FULLSCREEN })
            assertTrue(result.any { it.id == HudElementId.MORE })
            assertTrue(result.none { it.id == HudElementId.VOLUME })
            assertTrue(result.none { it.id == HudElementId.ASPECT_RATIO })
        }
        listOf(
            HudElementId.FOLLOW,
            HudElementId.QUALITY,
            HudElementId.VOLUME,
            HudElementId.CLIP,
            HudElementId.CAPTIONS,
            HudElementId.CHAT,
            HudElementId.FULLSCREEN,
            HudElementId.MORE,
        ).forEach { id ->
            assertTrue("568x320 missing $id", landscapeNarrow.any { it.id == id })
        }
        assertTrue(landscapeNarrow.none { it.id == HudElementId.ASPECT_RATIO })
        listOf(
            HudElementId.FOLLOW,
            HudElementId.QUALITY,
            HudElementId.ASPECT_RATIO,
            HudElementId.INTERACTION_LOCK,
            HudElementId.VOLUME,
            HudElementId.CLIP,
            HudElementId.CAPTIONS,
            HudElementId.CHAT,
            HudElementId.FULLSCREEN,
            HudElementId.MORE,
        ).forEach { id ->
            assertTrue("640x360 missing $id", landscapeWide.any { it.id == id })
        }
    }

    @Test
    fun `compact metrics keep timeline at the safe bottom and honor cutouts`() {
        val safe = HudRect(28f, 16f, 876f, 237f)
        val result = engine().resolve(safe, HudOrientation.PORTRAIT, defaultProfile(), sizes(safe.width, safe.height))
            .associateBy { it.id }

        assertTrue(result.keys.none { it == HudElementId.TIMELINE })
        assertEquals(safe.centerX, result.getValue(HudElementId.PLAY_PAUSE).hitRect.centerX, .01f)
        result.values.forEach { element ->
            assertTrue(element.hitRect.left >= safe.left - .01f)
            assertTrue(element.hitRect.right <= safe.right + .01f)
            assertTrue(element.hitRect.top >= safe.top - .01f)
            assertTrue(element.hitRect.bottom <= safe.bottom + .01f)
        }
    }

    @Test
    fun `wide titles can use the full row up to the nearest action in either direction`() {
        for (rtl in listOf(false, true)) {
            for ((orientation, width) in listOf(HudOrientation.PORTRAIT to 480f, HudOrientation.LANDSCAPE to 780f)) {
                val safe = HudRect(0f, 0f, width, 340f)
                val measured = sizes(width, safe.height) + (HudElementId.STREAM_INFO to HudSize(width, 70f))
                val result = engine(rtl).resolve(safe, orientation, defaultProfile(), measured, live = true)
                val info = result.first { it.id == HudElementId.STREAM_INFO }.visualRect
                val actions = result.filter { it.id != HudElementId.STREAM_INFO && it.visualRect.top < info.bottom }
                val gap = if (rtl) info.left - actions.maxOf { it.visualRect.right }
                    else actions.minOf { it.visualRect.left } - info.right
                assertEquals(HudDefaultLayout.SPACING, gap, .01f)
                assertTrue(info.width > HudDefaultLayout.metadataWidth(orientation))
            }
        }
    }

    @Test
    fun `compact metadata stays clear of packed top end visuals in both directions`() {
        val safe = HudRect(0f, 0f, 360f, 203f)
        val measured = sizes(safe.width, safe.height) +
            (HudElementId.STREAM_INFO to HudSize(700f, 60f))

        listOf(false, true).forEach { rtl ->
            val result = engine(rtl = rtl)
                .resolve(safe, HudOrientation.PORTRAIT, defaultProfile(), measured)
                .associateBy { it.id }
            val metadata = result.getValue(HudElementId.STREAM_INFO).visualRect
            val topEnd = listOf(
                HudElementId.QUALITY,
                HudElementId.CAPTIONS,
                HudElementId.MORE,
            ).map { result.getValue(it).visualRect }

            if (rtl) {
                val nearest = topEnd.maxBy { it.right }
                assertTrue(metadata.left >= nearest.right + HudDefaultLayout.SPACING - .01f)
            } else {
                val nearest = topEnd.minBy { it.left }
                assertTrue(metadata.right <= nearest.left - HudDefaultLayout.SPACING + .01f)
            }
        }
    }

    @Test
    fun `custom edge placement translates visual and hit rectangles together`() {
        val safe = HudRect(24f, 16f, 824f, 376f)
        val profile = HudProfile(
            HudProfileMode.CUSTOM,
            1.30f,
            mapOf(
                HudElementId.QUALITY to HudPlacement(true, 0f, 0f, 1.75f),
            ),
        )
        val element = engine().resolve(safe, HudOrientation.LANDSCAPE, profile, sizes(safe.width, safe.height))
            .single { it.id == HudElementId.QUALITY }

        assertTrue(element.visualRect.left >= safe.left - .01f)
        assertTrue(element.visualRect.top >= safe.top - .01f)
        assertTrue(element.visualRect.right <= safe.right + .01f)
        assertTrue(element.visualRect.bottom <= safe.bottom + .01f)
        assertTrue(element.hitRect.left >= safe.left - .01f)
        assertTrue(element.hitRect.top >= safe.top - .01f)
        assertEquals(element.visualRect.centerX, element.hitRect.centerX, .01f)
        assertEquals(element.visualRect.centerY, element.hitRect.centerY, .01f)
    }

    @Test
    fun `custom profiles round trip without changing placements`() {
        val profile = HudProfile(
            HudProfileMode.CUSTOM,
            1.23f,
            HudElementId.entries.filter { it != HudElementId.TIMELINE }.associateWith { id ->
                HudPlacement(id.ordinal % 2 == 0, (id.ordinal + 1) / 30f, (id.ordinal + 2) / 31f, 1f)
            },
        )
        val config = PlayerHudConfig(portrait = profile, landscape = PlayerHudDefaults.config().landscape)
        val decoded = HudConfigJson.decode(HudConfigJson.encode(config))

        assertEquals(config, decoded)
    }

    @Test
    fun `old sparse profiles keep legacy defaults when policy field is absent`() {
        val custom = HudProfile(
            HudProfileMode.CUSTOM,
            1f,
            mapOf(HudElementId.QUALITY to HudPlacement(true, .2f, .3f, 1f)),
        )
        val staleDefault = PlayerHudDefaults.config().landscape.copy(
            defaultPolicyVersion = HudDefaultPolicy.COMPACT_PHONE_V3,
        )
        val raw = JSONObject(HudConfigJson.encode(PlayerHudConfig(
            portrait = custom,
            landscape = staleDefault,
        ))).apply {
            remove("migrationVersion")
            getJSONObject("portrait").remove("defaultPolicyVersion")
        }.toString()

        val decoded = HudConfigJson.decode(raw)

        assertEquals(HudDefaultPolicy.LEGACY_V2, decoded?.portrait?.defaultPolicyVersion)
        assertEquals(HudDefaultPolicy.CURRENT, decoded?.landscape?.defaultPolicyVersion)
        assertEquals(HudConfigMigration.INITIAL, decoded?.migrationVersion)

        val migrated = decoded?.let(HudConfigMigration::apply)
        assertEquals(HudDefaultPolicy.FIXED_PLAYER_CHROME_V5, migrated?.portrait?.defaultPolicyVersion)
        assertEquals(custom.placements, migrated?.portrait?.placements)
        assertEquals(HudConfigMigration.CURRENT, migrated?.migrationVersion)
        assertEquals(migrated, migrated?.let(HudConfigMigration::apply))
    }

    private fun defaultProfile() = PlayerHudDefaults.config().landscape

    private fun engine(rtl: Boolean = false, density: Float = 1f) = HudLayoutEngine(density = density, rtl = rtl)

    private fun sizes(width: Float, height: Float, density: Float = 1f): Map<HudElementId, HudSize> =
        HudElementRegistry.all.associate { spec ->
            spec.id to spec.visualSize(height < 260f / density)
                .let { HudSize(it.width * density, it.height * density) }
        }
}
