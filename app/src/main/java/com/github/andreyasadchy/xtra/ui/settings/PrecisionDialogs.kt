package com.github.andreyasadchy.xtra.ui.settings

import android.app.Dialog
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.chatSizing
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.DEFAULT_CHAT_BADGE_SIZE_DP
import com.github.andreyasadchy.xtra.util.LivePlaybackSettings
import com.github.andreyasadchy.xtra.util.MAX_CHAT_BADGE_SIZE_DP
import com.github.andreyasadchy.xtra.util.MIN_CHAT_BADGE_SIZE_DP
import com.github.andreyasadchy.xtra.util.PlaybackBufferOverrides
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.parseChatBadgeSize
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.NumberFormat
import kotlin.math.roundToInt

/** Keep draft values local to the dialog, including across configuration changes. */
abstract class PrecisionDialog(private val title: Int, private val resetTitle: Int = R.string.settings_color_picker_default) : DialogFragment() {
    protected val host get() = requireParentFragment() as PreferenceFragmentCompat
    protected lateinit var panel: LinearLayout
    protected var valid = true
        set(value) {
            field = value
            (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = value
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        val inset = (20 * resources.displayMetrics.density).roundToInt()
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            requestFocus()
            setPadding(inset, inset / 2, inset, inset / 2)
        }
        populate(savedInstanceState)
        return ctx.getAlertDialogBuilder()
            .setTitle(title)
            .setView(NestedScrollView(ctx).apply { addView(panel) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                save()
                (activity as? SettingsActivity)?.setResult()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(resetTitle, null)
            .create()
    }

    override fun onStart() {
        super.onStart()
        val alert = requireDialog() as AlertDialog
        alert.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = valid
        alert.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { reset() }
    }

    protected fun label() = TextView(requireContext()).also { panel.addView(it) }

    protected fun field(
        title: Int, initial: String, flags: Int = 0, container: LinearLayout = panel,
    ): TextInputEditText {
        val layout = TextInputLayout(requireContext()).apply {
            hint = getString(title)
            isHintAnimationEnabled = false
        }
        val input = TextInputEditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or flags
            setSingleLine()
            setText(initial)
            setSelectAllOnFocus(true)
        }
        layout.addView(input)
        container.addView(layout, if (container === panel) LinearLayout.LayoutParams(-1, -2)
            else LinearLayout.LayoutParams(0, -2, 1f))
        return input
    }

    protected abstract fun populate(state: Bundle?)
    protected abstract fun save()
    protected abstract fun reset()
}

class BufferRangeDialog : PrecisionDialog(R.string.settings_live_tuning) {
    private lateinit var low: TextInputEditText
    private lateinit var high: TextInputEditText
    private val first get() = low.text.toString().trim()
    private val last get() = high.text.toString().trim()

    override fun populate(state: Bundle?) {
        val prefs = requireContext().prefs()
        val summary = label()
        fun seconds(ms: Int) = NumberFormat.getNumberInstance().format(ms / 1000.0) + " " + getString(R.string.seconds)
        val range = RangeSlider(requireContext()).apply {
            valueTo = LivePlaybackSettings.MAX_BUFFER_RANGE.last.toFloat()
            valueFrom = LivePlaybackSettings.MIN_BUFFER_RANGE.first.toFloat()
            val defaults = LivePlaybackSettings.defaults().policies().custom.buffers
            setValues(defaults.minBufferMs.toFloat(), defaults.maxBufferMs.toFloat())
            setLabelFormatter { seconds(it.roundToInt()) }
            contentDescription = getString(R.string.settings_live_tuning)
        }
        panel.addView(range)
        fun initial(key: String) = state?.getString(key) ?: prefs.getString(key, null).orEmpty()
        low = field(R.string.min_buffer, initial(C.PLAYER_BUFFER_MIN))
        high = field(R.string.max_buffer, initial(C.PLAYER_BUFFER_MAX))
        val hint = label()
        val hintColor = hint.textColors
        val errorColor = com.google.android.material.color.MaterialColors.getColor(
            hint, androidx.appcompat.R.attr.colorError,
        )
        var updating = false
        fun refresh() {
            if (updating) return
            val min = first.toIntOrNull()
            val max = last.toIntOrNull()
            val error = when {
                first.isNotEmpty() && (min == null || min !in LivePlaybackSettings.MIN_BUFFER_RANGE) ->
                    getString(R.string.min_buffer) + " · 250–60,000 ms"
                last.isNotEmpty() && (max == null || max !in LivePlaybackSettings.MAX_BUFFER_RANGE) ->
                    getString(R.string.max_buffer) + " · 500–120,000 ms"
                min != null && max != null && min >= max -> getString(R.string.buffer_order)
                else -> null
            }
            valid = error == null
            if (valid) hint.setTextColor(hintColor) else hint.setTextColor(errorColor)
            hint.text = error ?: getString(R.string.settings_live_tuning_summary)
            if (!valid) {
                summary.text = ""
                return
            }
            val buffers = LivePlaybackSettings.defaults().copy(
                buffers = PlaybackBufferOverrides(min, max),
            ).policies().custom.buffers
            val a = buffers.minBufferMs
            val b = buffers.maxBufferMs
            summary.text = "${seconds(a)} – ${seconds(b)}  ·  $a – $b ms"
            if (range.values != listOf(a.toFloat(), b.toFloat())) range.setValues(a.toFloat(), b.toFloat())
        }
        range.addOnChangeListener { slider, _, user ->
            if (user) {
                val (a, b) = slider.values
                // Round a dragged end to a quarter second. Preserve exact typing at the other end.
                fun snap(ms: Float, text: String): Int =
                    text.toIntOrNull()?.takeIf { it.toFloat() == ms } ?: (ms / 250).roundToInt() * 250
                val min = snap(a, first).coerceIn(LivePlaybackSettings.MIN_BUFFER_RANGE)
                val max = snap(b, last).coerceIn(LivePlaybackSettings.MAX_BUFFER_RANGE).coerceAtLeast(min + 1)
                updating = true
                low.setText(min.toString())
                high.setText(max.toString())
                updating = false
                refresh()
            }
        }
        low.doAfterTextChanged { refresh() }
        high.doAfterTextChanged { refresh() }
        refresh()
    }

    override fun reset() {
        low.setText("")
        high.setText("")
    }

    override fun save() {
        requireContext().prefs().edit {
            putString(C.PLAYER_BUFFER_MIN, first)
            putString(C.PLAYER_BUFFER_MAX, last)
        }
        host.findPreference<EditTextPreference>(C.PLAYER_BUFFER_MIN)?.text = first
        host.findPreference<EditTextPreference>(C.PLAYER_BUFFER_MAX)?.text = last
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(C.PLAYER_BUFFER_MIN, first)
        outState.putString(C.PLAYER_BUFFER_MAX, last)
    }
}

class CaptionOffsetDialog : PrecisionDialog(R.string.live_caption_text_offset, R.string.caption_in_sync) {
    private val pref get() = requireNotNull(host.findPreference<EditTextPreference>(C.PLAYER_LIVE_CAPTION_TEXT_OFFSET_SECONDS))
    private lateinit var input: TextInputEditText
    private val value get() = input.text.toString().trim().replace(',', '.')

    override fun populate(state: Bundle?) {
        val summary = label()
        val slider = Slider(requireContext()).apply {
            valueFrom = -2f
            valueTo = 2f
            stepSize = 0.1f
            contentDescription = getString(R.string.live_caption_text_offset)
        }
        panel.addView(slider)
        input = field(R.string.seconds_full_label, state?.getString("offset") ?: pref.text ?: "0",
            InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        fun refresh() {
            val seconds = value.toDoubleOrNull()
            valid = seconds != null && seconds in -2.0..2.0
            if (seconds == null || !valid) {
                summary.setText(R.string.live_caption_text_offset_invalid)
                return
            }
            slider.value = (seconds * 10).roundToInt() / 10f
            summary.text = requireContext().captionTimingLabel(value)
        }
        slider.addOnChangeListener { _, n, user -> if (user) input.setText(((n * 10).roundToInt() / 10f).toString()) }
        input.doAfterTextChanged { refresh() }
        refresh()
    }

    override fun reset() = input.setText("0")

    override fun save() {
        if (pref.callChangeListener(value)) pref.text = value
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("offset", value)
    }
}

class ChatSizesDialog : PrecisionDialog(R.string.settings_chat_size) {
    private val defaults = linkedMapOf(C.CHAT_TEXT_SIZE to "14", C.CHAT_EMOTE_SIZE to "24", C.CHAT_EDGE_PADDING to "8")
    private val draft = Bundle()
    private val sliders = mutableMapOf<String, Slider>()
    private lateinit var badge: TextInputEditText

    override fun populate(state: Bundle?) {
        val preview = ChatAppearancePreviewView(requireContext()).apply {
            // Reserve room for larger badges and emotes so the sliders stay under the finger.
            setPadding(0, 0, 0, 0)
            minimumHeight = (136 * resources.displayMetrics.density).roundToInt()
        }
        panel.addView(preview, LinearLayout.LayoutParams(-1, -2))
        preview.render()
        val prefs = requireContext().prefs()
        val scale = prefs.getInt(C.CHAT_SIZE_MODIFIER, 100)
        fun refresh() {
            preview.showSizes(
                chatSizing(requireContext(), scale, draft.getString(C.CHAT_TEXT_SIZE), draft.getString(C.CHAT_EMOTE_SIZE),
                    draft.getString(C.CHAT_BADGE_SIZE)),
                draft.getString(C.CHAT_EDGE_PADDING)?.toIntOrNull() ?: 8,
            )
        }
        val compact = resources.configuration.let { it.screenWidthDp >= 360 && it.fontScale <= 1.15f }
        fun sliderRow() = LinearLayout(requireContext()).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            panel.addView(this)
        }
        fun sliderParams() = LinearLayout.LayoutParams(0, -2, 1.5f)
        for ((key, default) in defaults) {
            val preference = requireNotNull(host.findPreference<ListPreference>(key))
            val values = preference.entryValues.map { it.toString() }
            val initial = state?.getString(key) ?: preference.value ?: default
            val row = if (compact) sliderRow() else panel
            val title = if (compact) TextView(requireContext()).also {
                row.addView(it, LinearLayout.LayoutParams(0, -2, 1f))
            } else label()
            val slider = Slider(requireContext()).apply {
                valueTo = values.lastIndex.toFloat()
                stepSize = 1f
                contentDescription = preference.title
                value = values.indexOf(initial).coerceAtLeast(0).toFloat()
                setLabelFormatter { preference.entries[it.roundToInt()].toString() }
            }
            fun update(index: Int) {
                title.text = listOf(preference.title, preference.entries[index])
                    .joinToString(if (compact) "\n" else "  ·  ")
                draft.putString(key, values[index])
            }
            update(slider.value.roundToInt())
            slider.addOnChangeListener { _, n, _ -> update(n.roundToInt()); refresh() }
            sliders[key] = slider
            if (compact) row.addView(slider, sliderParams()) else row.addView(slider)
        }
        val badgeRow = if (compact) sliderRow() else panel
        badge = field(R.string.chat_badge_size, state?.getString(C.CHAT_BADGE_SIZE)
            ?: prefs.getString(C.CHAT_BADGE_SIZE, null) ?: DEFAULT_CHAT_BADGE_SIZE_DP.toString(),
            InputType.TYPE_NUMBER_FLAG_DECIMAL, badgeRow)
        val slider = Slider(requireContext()).apply {
            valueTo = MAX_CHAT_BADGE_SIZE_DP
            valueFrom = MIN_CHAT_BADGE_SIZE_DP
            contentDescription = getString(R.string.chat_badge_size)
            setLabelFormatter { "${(it * 2).roundToInt() / 2f} dp" }
        }
        if (compact) badgeRow.addView(slider, sliderParams()) else badgeRow.addView(slider)
        slider.addOnChangeListener { _, n, user -> if (user) badge.setText(((n * 2).roundToInt() / 2f).toString()) }
        fun updateBadge() {
            val raw = badge.text.toString()
            draft.putString(C.CHAT_BADGE_SIZE, raw)
            val size = parseChatBadgeSize(raw)
            valid = size != null
            badge.error = if (valid) null else getString(R.string.settings_number_range,
                MIN_CHAT_BADGE_SIZE_DP.toString(), MAX_CHAT_BADGE_SIZE_DP.toString())
            if (size != null) {
                slider.value = size
                refresh()
            }
        }
        badge.doAfterTextChanged { updateBadge() }
        updateBadge()
        preview.post { refresh() }
    }

    override fun reset() {
        defaults.forEach { (key, value) ->
            sliders.getValue(key).value = requireNotNull(host.findPreference<ListPreference>(key)).findIndexOfValue(value).toFloat()
        }
        badge.setText(DEFAULT_CHAT_BADGE_SIZE_DP.toString())
    }

    override fun save() {
        defaults.keys.forEach { key ->
            host.findPreference<ListPreference>(key)?.value = draft.getString(key)
        }
        host.findPreference<EditTextPreference>(C.CHAT_BADGE_SIZE)?.text = draft.getString(C.CHAT_BADGE_SIZE)
        host.findPreference<ChatAppearancePreviewPreference>("chat_appearance_preview")?.refreshPreview()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putAll(draft)
    }
}


internal fun android.content.Context.captionTimingLabel(raw: String?): String {
    val ms = com.github.andreyasadchy.xtra.ui.player.captions.parseCaptionTextOffsetMs(raw)
    val amount = NumberFormat.getNumberInstance().format(kotlin.math.abs(ms) / 1000.0)
    return when {
        ms < 0 -> getString(R.string.caption_earlier, amount)
        ms > 0 -> getString(R.string.caption_later, amount)
        else -> "0 " + getString(R.string.seconds)
    }
}
