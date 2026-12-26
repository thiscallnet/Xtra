package com.github.andreyasadchy.xtra.ui.settings

import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.C
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider

private val seekDefaults = mapOf(C.PLAYER_REWIND to "10", C.PLAYER_FORWARD to "10")
private val waitDefaults = mapOf(C.DOWNLOAD_STREAM_START_WAIT to "120", C.DOWNLOAD_STREAM_END_WAIT to "15")

internal fun PreferenceFragmentCompat.configureIntervals() {
    (seekDefaults + waitDefaults).forEach { (key, default) ->
        findPreference<ListPreference>(key)?.summaryProvider = Preference.SummaryProvider<ListPreference> { pref ->
            val raw = pref.value ?: default
            if (key in seekDefaults) return@SummaryProvider "$raw ${getString(R.string.seconds)}"
            val duration = pref.entry ?: "$raw ${getString(R.string.minutes)}"
            val summary = if (key == C.DOWNLOAD_STREAM_START_WAIT) R.string.settings_download_start_wait_summary
                else R.string.settings_download_restart_wait_summary
            "$duration\n${getString(summary)}"
        }
    }
}

internal fun previewSeek(position: Int, delta: Int) = (position + delta).coerceIn(0, 1500)

class SeekIntervalDialog : PrecisionDialog(R.string.settings_seek_controls) {
    private val fields = mutableMapOf<String, EditText>()
    private var position = 760

    override fun populate(state: Bundle?) {
        val ctx = requireContext()
        position = state?.getInt("position", position) ?: position
        val time = label().apply {
            gravity = Gravity.CENTER
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        }
        val timeline = Slider(ctx).apply {
            valueTo = 1500f
            stepSize = 1f
            isTickVisible = false
            value = position.toFloat()
            contentDescription = getString(R.string.settings_layout_preview)
            setLabelFormatter { DateUtils.formatElapsedTime(it.toLong()) }
            panel.addView(this)
        }
        fun displayTime() {
            time.text = DateUtils.formatElapsedTime(position.toLong()) + " / " + DateUtils.formatElapsedTime(1500)
        }
        timeline.addOnChangeListener { _, n, _ -> position = n.toInt(); displayTime() }
        displayTime()
        val buttons = LinearLayout(ctx).apply { gravity = Gravity.CENTER; panel.addView(this) }
        for ((key, default) in seekDefaults) {
            val pref = requireNotNull(host.findPreference<ListPreference>(key))
            val backward = key == C.PLAYER_REWIND
            val sign = if (backward) "−" else "+"
            val jump = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setIconResource(if (backward) R.drawable.ic_pref_rewind else R.drawable.ic_pref_forward)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                val gap = (8 * resources.displayMetrics.density).toInt()
                setPaddingRelative(gap, paddingTop, gap, paddingBottom)
                buttons.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (!backward) marginStart = gap
                })
                setOnClickListener {
                    val interval = fields[key]?.text.toString().toIntOrNull() ?: return@setOnClickListener
                    timeline.value = previewSeek(position, if (backward) -interval else interval).toFloat()
                }
            }
            val title = if (backward) R.string.rewind else R.string.forward
            val input = field(title, state?.getString(key) ?: pref.value ?: default)
            fields[key] = input
            val presets = ChipGroup(ctx).apply {
                isSingleSelection = true
                panel.addView(this)
            }
            val chips = pref.entryValues.mapNotNull { it.toString().toIntOrNull() }.associateWith { seconds ->
                Chip(ctx).apply {
                    isCheckable = true
                    text = seconds.toString()
                    contentDescription = getString(R.string.seconds_full, text)
                    setOnClickListener { input.setText(text); input.setSelection(text.length) }
                    presets.addView(this)
                }
            }
            fun refresh() {
                val n = input.text.toString().toIntOrNull()
                val ok = n != null && n in 1..600
                jump.isEnabled = ok
                jump.text = if (ok) "$sign$n ${getString(R.string.seconds)}" else getString(title)
                jump.contentDescription = if (ok) "${pref.title} · ${jump.text}" else pref.title
                input.error = if (ok) null else getString(R.string.settings_whole_number_range, "1", "600")
                chips.forEach { (seconds, chip) -> chip.isChecked = n == seconds }
                valid = fields.values.all { (it.text.toString().toIntOrNull() ?: 0) in 1..600 }
            }
            input.doAfterTextChanged { refresh() }
            refresh()
        }
    }

    override fun reset() = seekDefaults.forEach { (key, default) -> fields.getValue(key).setText(default) }

    override fun save() {
        fields.forEach { (key, field) ->
            host.findPreference<ListPreference>(key)?.value = field.text.toString().toInt().toString()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("position", position)
        fields.forEach { (key, field) -> outState.putString(key, field.text.toString()) }
    }
}

class RecordingWaitDialog : PrecisionDialog(R.string.settings_live_downloads) {
    private val draft = mutableMapOf<String, String>()
    private val groups = mutableMapOf<String, Map<String, Chip>>()
    private var anchor = System.currentTimeMillis()

    override fun populate(state: Bundle?) {
        anchor = state?.getLong("anchor", anchor) ?: anchor
        fun time(minutes: Long): String {
            val end = anchor + minutes * 60_000
            val flags = DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(end)) 0 else DateUtils.FORMAT_SHOW_WEEKDAY
            return DateUtils.formatDateTime(requireContext(), end, flags)
        }
        for ((key, default) in waitDefaults) {
            val pref = requireNotNull(host.findPreference<ListPreference>(key))
            label().apply {
                text = pref.title
                if (key == C.DOWNLOAD_STREAM_END_WAIT) setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 0)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            }
            val summary = label()
            val choices = ChipGroup(requireContext()).apply {
                isSingleSelection = true
                isSelectionRequired = true
                panel.addView(this)
            }
            val initial = pref.value ?: default
            val options = pref.entryValues.map { it.toString() } + initial
            val chips = options.distinct().associateWith { raw ->
                Chip(requireContext()).apply {
                    isCheckable = true
                    text = pref.entries.getOrNull(pref.findIndexOfValue(raw)) ?: "$raw ${getString(R.string.minutes)}"
                    setOnCheckedChangeListener { _, checked ->
                        if (!checked) return@setOnCheckedChangeListener
                        draft[key] = raw
                        val minutes = raw.toLongOrNull()
                        summary.text = if (minutes == null) pref.summary else getString(
                            if (key == C.DOWNLOAD_STREAM_START_WAIT) R.string.wait_example else R.string.restart_example,
                            time(0), time(minutes),
                        )
                    }
                    choices.addView(this)
                }
            }
            groups[key] = chips
            (chips[state?.getString(key)] ?: chips.getValue(initial)).isChecked = true
        }
    }

    override fun reset() = waitDefaults.forEach { (key, default) -> groups.getValue(key).getValue(default).isChecked = true }

    override fun save() {
        draft.forEach { (key, raw) -> host.findPreference<ListPreference>(key)?.value = raw }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("anchor", anchor)
        draft.forEach { (key, raw) -> outState.putString(key, raw) }
    }
}
