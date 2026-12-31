package com.github.andreyasadchy.xtra.ui.settings

import android.content.res.Configuration
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.NumberPicker
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.SortBarBinding
import com.github.andreyasadchy.xtra.db.SavedFiltersDao
import com.github.andreyasadchy.xtra.model.ui.SavedFilter
import com.github.andreyasadchy.xtra.repository.SavedFiltersRepository
import com.github.andreyasadchy.xtra.ui.saved.filters.FilterDraft
import com.github.andreyasadchy.xtra.ui.saved.filters.FiltersAdapter
import com.github.andreyasadchy.xtra.ui.saved.filters.FiltersViewModel
import com.github.andreyasadchy.xtra.ui.common.showFilterChips
import com.github.andreyasadchy.xtra.ui.download.DownloadDialog
import com.github.andreyasadchy.xtra.ui.following.overview.StreamShelfLifecycleTestActivity
import com.github.andreyasadchy.xtra.ui.player.SleepTimerDialog
import com.github.andreyasadchy.xtra.ui.player.captions.LiveCaptionOverlayView
import com.github.andreyasadchy.xtra.ui.player.hud.HudElementId
import com.github.andreyasadchy.xtra.ui.player.hud.HudPlayback
import com.github.andreyasadchy.xtra.ui.player.hud.editorLabel
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class InteractionDialogTest {
    @Test
    fun hudPickerNamesAndSwitchesDistinguishControlsInEveryAppLanguage() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (tag in base.resources.getStringArray(R.array.language).drop(1)) {
            val local = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            })
            for (playback in HudPlayback.entries) {
                val labels = playback.controls.map { local.getString(it.editorLabel(playback)) }
                assertEquals("$tag $playback $labels", labels.size, labels.toSet().size)
                for (label in labels) {
                    val description = local.getString(R.string.settings_show_item, label)
                    assertTrue("$tag $description", label.isNotBlank() && description.contains(label))
                }
                val captions = if (playback == HudPlayback.LIVE) R.string.preview_caption_title else R.string.subtitles
                assertEquals(captions, HudElementId.CAPTIONS.editorLabel(playback))
            }
        }
    }

    @Test
    fun playbackSpeedEditorKeepsOneChoiceAndRepairsHiddenSpeedsOnlyOnSave() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var settings: PlayerButtonSettingsFragment
            lateinit var dialog: AlertDialog
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                host.navController.navigate(R.id.playerButtonSettingsFragment)
                host.childFragmentManager.executePendingTransactions()
                settings = host.childFragmentManager.primaryNavigationFragment as PlayerButtonSettingsFragment
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val prefs = instrumentation.targetContext.prefs()
            val originalOptions = prefs.getString(C.SETTINGS_PLAYER_SPEED_OPTIONS, null)
            val originalList = prefs.getString(C.PLAYER_SPEED_LIST, null)
            fun checkbox(position: Int): CheckBox {
                val list = (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<RecyclerView>().single()
                return requireNotNull(list.findViewHolderForAdapterPosition(position)).itemView.findViewById(R.id.checkBox)
            }
            try {
                prefs.edit().putString(C.SETTINGS_PLAYER_SPEED_OPTIONS, "1.375:0,1.0:0")
                    .putString(C.PLAYER_SPEED_LIST, "").commit()
                scenario.onActivity { dialog = settings.showSpeedOptionsDialog() }
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    val custom = checkbox(0)
                    val normal = checkbox(1)
                    assertTrue(normal.isChecked)
                    assertFalse(normal.isEnabled)
                    assertTrue(custom.isEnabled)
                    dialog.cancel()
                    assertEquals("", prefs.getString(C.PLAYER_SPEED_LIST, null))
                    assertEquals("1.375:0,1.0:0", prefs.getString(C.SETTINGS_PLAYER_SPEED_OPTIONS, null))
                    dialog = settings.showSpeedOptionsDialog()
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { checkbox(0).performClick() }
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(checkbox(1).isEnabled)
                    checkbox(1).performClick()
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    assertFalse(checkbox(0).isEnabled)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                }
                instrumentation.waitForIdleSync()
                assertEquals("1.375:1,1.0:0", prefs.getString(C.SETTINGS_PLAYER_SPEED_OPTIONS, null))
                assertEquals("1.375", prefs.getString(C.PLAYER_SPEED_LIST, null))
            } finally {
                prefs.edit().putString(C.SETTINGS_PLAYER_SPEED_OPTIONS, originalOptions)
                    .putString(C.PLAYER_SPEED_LIST, originalList).commit()
            }
        }
    }

    @Test
    fun seekEditorTriesBothDirectionsAndRejectsInvalidCustomValues() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                host.navController.navigate(R.id.playerSeekFragment)
                host.childFragmentManager.executePendingTransactions()
                val settings = host.childFragmentManager.primaryNavigationFragment as SettingsFragment
                val prefs = activity.prefs()
                val before = prefs.getString(C.PLAYER_REWIND, null)
                settings.onDisplayPreferenceDialog(requireNotNull(settings.findPreference<Preference>(C.PLAYER_FORWARD)))
                settings.childFragmentManager.executePendingTransactions()
                val editor = settings.childFragmentManager.findFragmentByTag("precision") as SeekIntervalDialog
                val dialog = editor.requireDialog() as AlertDialog
                val views = (dialog.window!!.decorView as ViewGroup).descendants
                val timeline = views.filterIsInstance<Slider>().single()
                val jumps = views.filterIsInstance<com.google.android.material.button.MaterialButton>()
                    .filter { it.icon != null }.toList()
                assertEquals(2, jumps.size)
                val (back, forward) = views.filterIsInstance<EditText>().toList()
                back.setText("601")
                assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                back.setText("12")
                forward.setText("30")
                jumps.first().performClick()
                assertEquals(748f, timeline.value, 0f)
                jumps.last().performClick()
                assertEquals(778f, timeline.value, 0f)
                dialog.cancel()
                assertEquals(before, prefs.getString(C.PLAYER_REWIND, null))
            }
        }
    }

    @Test
    fun recordingWaitDraftSurvivesRecreationAndCancel() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            fun editor(activity: SettingsActivity, open: Boolean): AlertDialog {
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                if (open) host.navController.navigate(R.id.downloadLiveFragment)
                host.childFragmentManager.executePendingTransactions()
                val settings = host.childFragmentManager.primaryNavigationFragment as SettingsFragment
                if (open) settings.onDisplayPreferenceDialog(requireNotNull(settings.findPreference<Preference>(C.DOWNLOAD_STREAM_START_WAIT)))
                settings.childFragmentManager.executePendingTransactions()
                return (settings.childFragmentManager.findFragmentByTag("precision") as RecordingWaitDialog)
                    .requireDialog() as AlertDialog
            }
            fun first(dialog: AlertDialog) = (dialog.window!!.decorView as ViewGroup)
                .descendants.filterIsInstance<ChipGroup>().first().getChildAt(0) as Chip
            var original: String? = null
            scenario.onActivity {
                val dialog = editor(it, true)
                // Inflating the screen persists ListPreference defaults on first use.
                original = it.prefs().getString(C.DOWNLOAD_STREAM_START_WAIT, null)
                first(dialog).performClick()
            }
            scenario.recreate()
            scenario.onActivity {
                val current = editor(it, false)
                assertTrue(first(current).isChecked)
                current.cancel()
                assertEquals(original, it.prefs().getString(C.DOWNLOAD_STREAM_START_WAIT, null))
            }
        }
    }

    @Test
    fun savingFilterEditsKeepsIdentityAndDoesNotMutateTheSource() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val source = SavedFilter(gameId = "42", tags = "Action,RPG", languages = "en").apply { id = 25 }
                var updated: SavedFilter? = null
                val drafts = mutableMapOf<Int, FilterDraft>()
                fun newHolder() = FiltersAdapter(androidx.fragment.app.Fragment(), drafts, { updated = it }, {})
                    .onCreateViewHolder(android.widget.FrameLayout(activity), 0).also { it.bind(source) }
                val group = newHolder().itemView.findViewById<ChipGroup>(R.id.criteria)
                assertEquals(3, group.childCount)
                group.getChildAt(0).performClick()
                group.getChildAt(2).performClick()
                val holder = newHolder()
                val restored = holder.itemView.findViewById<ChipGroup>(R.id.criteria)
                assertFalse((restored.getChildAt(0) as Chip).isChecked)
                holder.itemView.findViewById<View>(R.id.updateFilter).performClick()
                val result = requireNotNull(updated)
                assertEquals(25, result.id)
                assertEquals("42", result.gameId)
                assertEquals("RPG", result.tags)
                assertEquals(null, result.languages)
                assertEquals("Action,RPG", source.tags)
                assertFalse(restored.getChildAt(0).isEnabled)
                assertFalse(newHolder().itemView.findViewById<View>(R.id.resetFilters).isEnabled)
                holder.bind(result)
                assertTrue(restored.getChildAt(0).isEnabled)
                assertEquals(1, restored.childCount)
                assertTrue(drafts.isEmpty())
            }
        }
    }

    @Test
    fun failedFilterSaveKeepsTheDraftEditableAndRetryWaitsForRoomToRebind() {
        val source = SavedFilter(tags = "Action,RPG").apply { id = 25 }
        var writes = 0
        val allowFailure = CountDownLatch(1)
        val dao = object : SavedFiltersDao {
            override fun getAll() = error("No paging in this test")
            override fun insert(item: SavedFilter) = error("Unexpected insert")
            override fun delete(item: SavedFilter) = error("Unexpected delete")
            override fun update(item: SavedFilter): Int {
                if (++writes == 1) {
                    // Keep the first write in flight until both programmatic clicks have run.
                    check(allowFailure.await(5, TimeUnit.SECONDS))
                    throw android.database.sqlite.SQLiteException("Write failed")
                }
                return 1
            }
        }
        val model = FiltersViewModel(SavedFiltersRepository(dao))
        fun result() = runBlocking { withTimeout(5_000) { model.saveResults.first() } }
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            lateinit var holder: FiltersAdapter.PagingViewHolder
            scenario.onActivity { activity ->
                val adapter = FiltersAdapter(androidx.fragment.app.Fragment(), model.drafts, model::update, {})
                holder = adapter.onCreateViewHolder(android.widget.FrameLayout(activity), 0)
                holder.bind(source)
                holder.itemView.findViewById<ChipGroup>(R.id.criteria).getChildAt(0).performClick()
                val update = holder.itemView.findViewById<View>(R.id.updateFilter)
                try {
                    update.performClick()
                    assertFalse(update.isEnabled)
                    update.performClick()
                } finally {
                    allowFailure.countDown()
                }
            }
            assertFalse(result().updated)
            scenario.onActivity {
                holder.bind(source)
                val chip = holder.itemView.findViewById<ChipGroup>(R.id.criteria).getChildAt(0) as Chip
                assertFalse(chip.isChecked)
                assertTrue(chip.isEnabled)
                assertTrue(holder.itemView.findViewById<View>(R.id.resetFilters).isEnabled)
                holder.itemView.findViewById<View>(R.id.updateFilter).performClick()
            }
            assertTrue(result().updated)
            assertEquals(2, writes)
            scenario.onActivity {
                holder.bind(source)
                assertFalse(holder.itemView.findViewById<View>(R.id.updateFilter).isEnabled)
                holder.bind(SavedFilter(tags = "RPG").apply { id = source.id })
                val chip = holder.itemView.findViewById<ChipGroup>(R.id.criteria).getChildAt(0) as Chip
                assertTrue(chip.isEnabled)
                chip.performClick()
                holder.itemView.findViewById<View>(R.id.resetFilters).performClick()
                assertTrue(model.drafts.isEmpty())
            }
        }
    }

    @Test
    fun failedLanguageRowsRetryTheirOwnOperationAfterRecycling() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val parent = android.widget.ListView(activity)
                val calls = mutableListOf<Pair<String, Boolean>>()
                val adapter = LanguageAdapter { code, remove -> calls += code to remove }
                adapter.codes = listOf("sk", "cs", "it")
                adapter.state = LanguageState(setOf("cs"), pending = setOf("it"), failed = setOf("sk", "cs"))
                val row = adapter.getView(0, null, parent) as ViewGroup
                (row.getChildAt(1) as TextView).performClick()
                adapter.getView(1, row, parent)
                row.getChildAt(1).performClick()
                adapter.getView(2, row, parent)
                assertEquals(View.GONE, row.getChildAt(1).visibility)
                assertEquals(View.VISIBLE, row.getChildAt(2).visibility)
                adapter.getView(0, row, parent)
                assertEquals(View.GONE, row.getChildAt(2).visibility)
                assertEquals(listOf("sk" to false, "cs" to true), calls)
            }
        }
    }

    @Test
    fun mediaPreviewSwitchesBetweenLiveAndVideoWithoutChangingPlaybackSettings() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                host.navController.navigate(R.id.systemMediaNotificationSettingsFragment)
                host.childFragmentManager.executePendingTransactions()
                val settings = host.childFragmentManager.primaryNavigationFragment as SettingsFragment
                val pref = requireNotNull(settings.findPreference<SystemMediaPreviewPreference>("system_media_preview"))
                val root = activity.layoutInflater.inflate(pref.layoutResource, null)
                val holder = androidx.preference.PreferenceViewHolder.createInstanceForTests(root)
                pref.onBindViewHolder(holder)
                assertEquals("MiraLoops", root.findViewById<TextView>(R.id.mediaTitle).text.toString())
                root.findViewById<View>(R.id.videoExample).performClick()
                pref.onBindViewHolder(holder)
                assertEquals(activity.getString(R.string.settings_app_background_preview_stream_title),
                    root.findViewById<TextView>(R.id.mediaTitle).text.toString())
            }
        }
    }

    @Test
    fun interruptedCaptionDragRestoresPositionAtLargeFontScale() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            lateinit var overlay: LiveCaptionOverlayView
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            scenario.onActivity { activity ->
                val context = ContextThemeWrapper(activity, R.style.DarkTheme).apply {
                    applyOverrideConfiguration(Configuration().apply { fontScale = 1.6f })
                }
                val preview = LayoutInflater.from(context).inflate(R.layout.preference_caption_preview, null)
                activity.setContentView(preview)
                overlay = preview.findViewById(R.id.captionExample)
                overlay.submitCaption("One more run?\nLet's beat that time!", 0L)
            }
            instrumentation.waitForIdleSync()
            val keys = listOf(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X, C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y)
            fun saved() = keys.map { overlay.context.prefs().all[it] }
            val original = saved()
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int, y: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 10f, y, 0)
                try {
                    overlay.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
            scenario.onActivity {
                assertTrue(overlay.height > 0)
                assertTrue(overlay.height < (overlay.parent as View).height)
                touch(MotionEvent.ACTION_DOWN, 10f)
            }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 150L)
            scenario.onActivity {
                val before = overlay.translationY
                val parent = overlay.parent as View
                val move = if (overlay.y > (parent.height - overlay.height) / 2f) -50f else 50f
                touch(MotionEvent.ACTION_MOVE, 10f + move)
                assertTrue(overlay.translationY != before)
                touch(MotionEvent.ACTION_CANCEL, 10f + move)
                assertEquals(before, overlay.translationY, 0.01f)
                assertEquals(original, saved())
            }
        }
    }

    @Test
    fun chatSizePreviewRejectsInvalidBadgesAndCancelsWithoutPersisting() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                host.navController.navigate(R.id.chatAppearanceFragment)
                host.childFragmentManager.executePendingTransactions()
                val chat = host.childFragmentManager.primaryNavigationFragment as SettingsFragment
                val prefs = activity.prefs()
                val original = prefs.getString(C.CHAT_BADGE_SIZE, null)
                chat.onDisplayPreferenceDialog(chat.findPreference<Preference>(C.CHAT_TEXT_SIZE)!!)
                chat.childFragmentManager.executePendingTransactions()
                val editor = chat.childFragmentManager.findFragmentByTag("precision") as ChatSizesDialog
                val dialog = editor.requireDialog() as AlertDialog
                val views = (dialog.window!!.decorView as ViewGroup).descendants
                val input = views.filterIsInstance<EditText>().single()
                val sliders = views.filterIsInstance<Slider>().toList()
                assertEquals(4, sliders.size)
                input.setText("0")
                assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                input.setText("23.75")
                assertEquals(23.75f, sliders.last().value, 0f)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                assertEquals(18.5f, sliders.last().value, 0f)
                dialog.cancel()
                assertEquals(original, prefs.getString(C.CHAT_BADGE_SIZE, null))
            }
        }
    }

    @Test
    fun bufferPairValidatesBothLimitsAndCancelKeepsStoredValues() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.navHostFragment) as NavHostFragment
                host.navController.navigate(R.id.playerSettingsFragment)
                host.childFragmentManager.executePendingTransactions()
                val player = host.childFragmentManager.primaryNavigationFragment as PlayerSettingsFragment
                val keys = listOf(C.PLAYER_BUFFER_MIN, C.PLAYER_BUFFER_MAX)
                fun values() = keys.map { activity.prefs().getString(it, null) }
                val original = values()
                player.onDisplayPreferenceDialog(player.findPreference<Preference>(keys.first())!!)
                player.childFragmentManager.executePendingTransactions()
                val editor = player.childFragmentManager.findFragmentByTag("precision") as BufferRangeDialog
                val dialog = editor.requireDialog() as AlertDialog
                val (min, max) = (dialog.window!!.decorView as ViewGroup).descendants.filterIsInstance<EditText>().toList()
                min.setText("26000")
                max.setText("22000")
                assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                max.setText("26001")
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                assertTrue(min.text.isEmpty() && max.text.isEmpty())
                dialog.cancel()
                assertEquals(original, values())
            }
        }
    }

    @Test
    fun rangePresetsAndInvalidEndStayInSyncWithExactFields() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            val dialog = DownloadDialog.newVideoInstance(
                id = "1", channelId = null, channelLogin = null, channelName = null, channelImage = null,
                gameId = null, gameSlug = null, gameName = null, title = null, thumbnail = null, createdAt = null,
                durationSeconds = 5400, type = null, animatedPreviewUrl = null, currentPosition = 1080000,
                qualityNames = arrayOf("720p"), qualityCodecs = arrayOf("avc1"),
                qualityBitrates = arrayOf("3500000"), qualityUrls = arrayOf("https://example.invalid/test.m3u8"),
            )
            scenario.onActivity { dialog.showNow(it.supportFragmentManager, "range") }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val window = dialog.requireDialog()
                val range = window.findViewById<RangeSlider>(R.id.videoRange)
                assertEquals(listOf(1080000f, 5400000f), range.values)
                val preload = window.findViewById<android.widget.CheckBox>(R.id.preload)
                assertTrue(preload.isShown)
                assertTrue(window.findViewById<TextInputLayout>(R.id.storageSpinner).editText!!.text.isNotBlank())
                preload.performClick()
                assertEquals(listOf(1080000f, 1680000f), range.values)
                assertEquals(activity.getString(R.string.vod_preload), window.findViewById<TextView>(R.id.download).text)
                preload.performClick()
                assertEquals(listOf(1080000f, 5400000f), range.values)
                val chips = window.findViewById<ChipGroup>(R.id.videoPresets)
                chips.children.filterIsInstance<Chip>().first { it.text == activity.getString(R.string.range_next_ten) }.performClick()
                assertEquals(listOf(1080000f, 1680000f), range.values)
                val end = window.findViewById<TextInputLayout>(R.id.timeTo).editText!!
                assertEquals("00:28:00", end.text.toString())
                val summary = window.findViewById<TextView>(R.id.selectionSummary)
                assertTrue(summary.text.contains("≈"))
                end.setText("00:17:59")
                assertFalse(window.findViewById<View>(R.id.download).isEnabled)
                assertFalse(summary.text.contains("≈"))
                chips.getChildAt(0).performClick()
                assertEquals(listOf(0f, 5400000f), range.values)
            }
        }
    }

    @Test
    fun timerPresetsAndExtensionOnlyChangeTheDraft() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val dialog = SleepTimerDialog.newInstance(59_001)
                dialog.showNow(activity.supportFragmentManager, "timer")
                val window = dialog.requireDialog()
                val chips = window.findViewById<ChipGroup>(R.id.presets)
                val minutes = window.findViewById<NumberPicker>(R.id.minutes)
                assertEquals(1, minutes.value)
                chips.getChildAt(3).performClick()
                chips.getChildAt(4).performClick()
                assertEquals(1, window.findViewById<NumberPicker>(R.id.hours).value)
                assertEquals(10, minutes.value)
                assertTrue(window.findViewById<TextView>(R.id.finishTime).text.isNotBlank())
            }
        }
    }

    @Test
    fun removingOneFilterPreservesTheOtherKindAndOriginalCode() {
        ActivityScenario.launch(StreamShelfLifecycleTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val bar = SortBarBinding.inflate(activity.layoutInflater)
                var result = emptyList<String>()
                bar.showFilterChips(listOf("en"), listOf("en", "sk")) { tags, languages ->
                    result = tags + "|" + languages
                }
                (bar.filterChips.getChildAt(1) as Chip).performCloseIconClick()
                assertEquals(listOf("|", "en", "sk"), result)
                (bar.filterChips.getChildAt(2) as Chip).performCloseIconClick()
                assertEquals(listOf("en", "|", "sk"), result)
                bar.filterChips.getChildAt(0).performClick()
                assertEquals(listOf("|"), result)
            }
        }
    }
}
