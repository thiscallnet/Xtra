package com.github.andreyasadchy.xtra.ui.player

import android.os.Bundle
import android.text.InputFilter
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogVodMomentsBinding
import com.github.andreyasadchy.xtra.ui.chat.ReplayMoments
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal interface VodMomentsHost {
    fun momentKey(): String?
    fun momentPreview(row: ReplayMoments.Row, timestamp: String): TextView? = null
    fun momentSnapshot(): ReplayMoments.Snapshot?
    fun momentDuration(): Long
    fun getCurrentPosition(): Long?
    fun seek(position: Long)
}

class VodMomentsDialog : BottomSheetDialogFragment(R.layout.dialog_vod_moments) {
    private var editor: AlertDialog? = null

    override fun onDestroyView() {
        editor?.dismiss()
        editor = null
        super.onDestroyView()
    }

    private fun time(ms: Long) = DateUtils.formatElapsedTime(ms / 1000)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = parentFragment as? VodMomentsHost ?: return dismiss()
        val key = host.momentKey() ?: return dismiss()
        val context = view.context
        val sheet = view.parent as View
        val surface = MaterialColors.getColor(requireActivity().window.decorView, com.google.android.material.R.attr.colorSurface)
        sheet.backgroundTintList = android.content.res.ColorStateList.valueOf(surface)
        val binding = DialogVodMomentsBinding.bind(view)
        val scope = viewLifecycleOwner.lifecycleScope
        val snapshot = host.momentSnapshot()
        val duration = host.momentDuration()
        val prefs = context.getSharedPreferences("vod_moments", android.content.Context.MODE_PRIVATE)
        val storageKey = context.tokenPrefs().getString(C.USER_ID, null).orEmpty() + ":" + key
        val marks = sortedMapOf<Long, String>()
        prefs.getStringSet(storageKey, null)?.forEach { entry ->
            entry.substringBefore(':').toLongOrNull()?.let { marks[it] = entry.substringAfter(':') }
        }
        val padding = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, padding + bottom)
            insets
        }
        BottomSheetBehavior.from(view.parent as View).apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        fun jump(ms: Long) {
            if (host.momentKey() == key) host.seek(ms)
            dismiss()
        }
        val chatAvailable = snapshot != null && !snapshot.isEmpty
        binding.query.isVisible = chatAvailable
        binding.activityLabel.isVisible = chatAvailable && duration > 0
        binding.activityBars.isVisible = binding.activityLabel.isVisible
        binding.axis.isVisible = binding.activityBars.isVisible
        binding.start.text = time(0L)
        binding.end.text = time(duration.coerceAtLeast(0))
        if (snapshot != null && binding.activityBars.isVisible) {
            binding.activityBars.doOnLayout { layout ->
                val slots = (layout.width / dp(48)).coerceIn(1, 24)
                scope.launch {
                    val bins = withContext(Dispatchers.Default) { snapshot.activity(duration, slots) }
                    val peak = bins.values.maxOfOrNull { it.count } ?: return@launch
                    val tint = MaterialColors.getColor(view, androidx.appcompat.R.attr.colorPrimary)
                    repeat(slots) { index ->
                        val bin = bins[index]
                        val cell = TextView(context).apply {
                            gravity = Gravity.CENTER
                            setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(tint, 18))
                            if (bin != null) {
                                text = bin.count.toString()
                                contentDescription = "${time(bin.firstMs)} · $text"
                                setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(tint, 35 + 75 * bin.count / peak))
                                setOnClickListener { jump(bin.firstMs) }
                            }
                        }
                        val height = if (bin == null) dp(8) else dp(48) + dp(16) * bin.count / peak
                        binding.activityBars.addView(cell, LinearLayout.LayoutParams(0, height, 1f).apply {
                            marginEnd = dp(2)
                        })
                    }
                }
            }
        }

        var searchJob: Job? = null
        fun render() {
            searchJob?.cancel()
            val query = binding.query.text.toString().trim()
            val searching = query.isNotEmpty()
            binding.rows.removeAllViews()
            binding.heading.isVisible = false
            binding.more.isVisible = false
            binding.previous.isVisible = false
            searchJob = scope.launch {
                val showingMarks = !searching && marks.isNotEmpty()
                val rows = if (searching && snapshot != null) {
                    delay(200)
                    withContext(Dispatchers.Default) { snapshot.search(query) }
                } else if (showingMarks) {
                    marks.map { ReplayMoments.Row(it.key, null, null, it.value) }
                } else snapshot?.recent().orEmpty()
                binding.heading.isVisible = searching || rows.isNotEmpty()
                binding.heading.text = when {
                    showingMarks -> getString(R.string.saved)
                    !searching -> getString(R.string.chat)
                    rows.isEmpty() -> getString(R.string.search_all_empty)
                    else -> getString(R.string.chat) + " · " + rows.size
                }
                fun showPage(start: Int) {
                    binding.rows.removeAllViews()
                    rows.subList(start, minOf(start + 20, rows.size)).forEach { row ->
                        val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                        val label = listOfNotNull(time(row.positionMs), row.displayName ?: row.login,
                            row.text.takeIf { it.isNotBlank() }).joinToString("   ")
                        val preview = if (showingMarks) null else host.momentPreview(row, time(row.positionMs))
                        val content = preview ?: TextView(context).apply {
                            val primary = MaterialColors.getColor(view, androidx.appcompat.R.attr.colorPrimary)
                            text = buildSpannedString {
                                val timestamp = time(row.positionMs)
                                color(primary) { append(timestamp) }
                                append(label.substring(timestamp.length))
                            }
                        }
                        content.apply {
                            if (!showingMarks && !searching) {
                                maxLines = 2
                                ellipsize = TextUtils.TruncateAt.END
                            }
                            minHeight = dp(48)
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(8), dp(8), dp(8))
                        }
                        val target = if (preview == null) content else line
                        target.setOnClickListener { jump(row.positionMs) }
                        line.addView(content, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        if (showingMarks) line.addView(ImageButton(context).apply {
                            setImageResource(R.drawable.ic_close)
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            contentDescription = getString(R.string.delete) + " " + label
                            setOnClickListener {
                                editor = context.getAlertDialogBuilder().setTitle(label)
                                    .setNegativeButton(R.string.cancel, null)
                                    .setPositiveButton(R.string.delete) { _, _ ->
                                        marks.remove(row.positionMs)
                                        persist(prefs, storageKey, marks)
                                        render()
                                    }.show()
                            }
                        }, dp(48), dp(48))
                        binding.rows.addView(line)
                    }
                    binding.previous.isVisible = start > 0
                    binding.more.isVisible = start + 20 < rows.size
                    fun navigate(offset: Int) {
                        showPage(offset)
                        binding.root.scrollTo(0, binding.heading.top)
                    }
                    binding.previous.setOnClickListener { navigate(start - 20) }
                    binding.more.setOnClickListener { navigate(start + 20) }
                }
                showPage(0)
            }
        }
        // Freeze the displayed position while the user names it, even if playback continues.
        val position = savedInstanceState?.getLong("position") ?: host.getCurrentPosition() ?: -1L
        capturedPosition = position
        binding.saveMoment.isEnabled = position >= 0
        binding.saveMoment.text = getString(R.string.vod_moments_save, time(position.coerceAtLeast(0)))
        binding.saveMoment.setOnClickListener {
            val name = EditText(context).apply {
                hint = getString(R.string.clips_sort_name)
                setSingleLine()
                filters = arrayOf(InputFilter.LengthFilter(100))
                setText(marks[position])
            }
            editor = context.getAlertDialogBuilder().setTitle(binding.saveMoment.text)
                .setView(name).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.settings_stream_proxy_save) { _, _ ->
                    marks[position] = name.text.toString().trim()
                    persist(prefs, storageKey, marks)
                    if (binding.query.text.isEmpty()) render() else binding.query.text.clear()
                }.show()
        }
        binding.query.doAfterTextChanged { render() }
        render()
    }

    private var capturedPosition = -1L

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("position", capturedPosition)
    }

    private fun persist(prefs: android.content.SharedPreferences, key: String, marks: Map<Long, String>) {
        prefs.edit {
            if (marks.isEmpty()) remove(key)
            else putStringSet(key, marks.mapTo(mutableSetOf()) { "${it.key}:${it.value}" })
        }
    }
}
