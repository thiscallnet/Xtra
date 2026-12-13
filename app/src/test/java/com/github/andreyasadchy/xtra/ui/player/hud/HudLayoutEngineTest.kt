package com.github.andreyasadchy.xtra.ui.player.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class HudLayoutEngineTest {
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
