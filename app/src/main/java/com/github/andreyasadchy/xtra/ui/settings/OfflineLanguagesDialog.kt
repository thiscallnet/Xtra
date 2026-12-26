package com.github.andreyasadchy.xtra.ui.settings

import android.app.Dialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import java.text.Collator
import java.util.Locale

private fun languageName(code: String): String = Locale.forLanguageTag(code).displayLanguage

internal fun PreferenceFragmentCompat.configureOfflineLanguages() {
    val languages = TranslateLanguage.getAllLanguages()
    findPreference<ListPreference>("chat_translate_target")?.apply {
        entries = languages.map(::languageName).toTypedArray()
        entryValues = languages.toTypedArray()
    }
    findPreference<Preference>("downloaded_languages")?.setOnPreferenceClickListener {
        OfflineLanguagesDialog().show(childFragmentManager, "offline_languages")
        true
    }
}

internal data class LanguageState(
    val installed: Set<String>? = null,
    val pending: Set<String> = emptySet(),
    val failed: Set<String> = emptySet(),
    val loadFailed: Boolean = false,
) {
    fun completed(code: String, remove: Boolean, success: Boolean): LanguageState {
        val existing = installed ?: return this
        return copy(
            installed = when {
                !success -> existing
                remove -> existing - code
                else -> existing + code
            },
            pending = pending - code,
            failed = if (success) failed - code else failed + code,
        )
    }
}

internal class OfflineLanguagesModel : ViewModel() {
    val state = MutableLiveData(LanguageState())
    private val manager = RemoteModelManager.getInstance()
    private var loading = false
    private var revision = 0

    fun refresh() {
        val current = requireNotNull(state.value)
        if (loading || current.pending.isNotEmpty()) return
        val version = revision
        loading = true
        state.value = current.copy(loadFailed = false)
        manager.getDownloadedModels(TranslateRemoteModel::class.java).addOnCompleteListener { task ->
            loading = false
            // A transfer started after this listing. Its callback owns the newer state.
            if (version != revision) return@addOnCompleteListener
            state.value = if (task.isSuccessful) {
                val codes = task.result.map { it.language }.toSet()
                current.copy(installed = codes, loadFailed = false, failed = current.failed.filterTo(mutableSetOf()) {
                    (it in codes) == (current.installed?.contains(it) == true)
                })
            } else current.copy(loadFailed = true)
        }
    }

    fun change(code: String, remove: Boolean) {
        val current = requireNotNull(state.value)
        val installed = current.installed ?: return
        if (code in current.pending || (code in installed) != remove) return
        revision++
        state.value = current.copy(pending = current.pending + code, failed = current.failed - code)
        val model = TranslateRemoteModel.Builder(code).build()
        val request = if (remove) manager.deleteDownloadedModel(model)
            else manager.download(model, DownloadConditions.Builder().build())
        request.addOnCompleteListener { task ->
            state.value = requireNotNull(state.value).completed(code, remove, task.isSuccessful)
        }
    }
}

class OfflineLanguagesDialog : DialogFragment() {
    private val model by viewModels<OfflineLanguagesModel>({ requireParentFragment() })
    private var query = ""

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val ctx = requireContext()
        query = savedInstanceState?.getString("query").orEmpty()
        val inset = (20 * resources.displayMetrics.density).toInt()
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, 0, inset, 0)
            isFocusableInTouchMode = true
            requestFocus()
        }
        val search = EditText(ctx).apply {
            hint = getString(R.string.search)
            setSingleLine()
            setText(query)
            panel.addView(this)
        }
        val status = TextView(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(0, inset, 0, inset)
            panel.addView(this)
        }
        val retry = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.retry)
            setOnClickListener { model.refresh() }
            panel.addView(this, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        val collator = Collator.getInstance()
        val all = TranslateLanguage.getAllLanguages().sortedWith { a, b ->
            collator.compare(languageName(a), languageName(b))
        }
        val rows = LanguageAdapter { code, remove ->
            if (remove) {
                ctx.getAlertDialogBuilder()
                    .setMessage(getString(R.string.remove_language, languageName(code)))
                    .setPositiveButton(R.string.delete) { _, _ -> model.change(code, true) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else model.change(code, false)
        }
        val list = ListView(ctx).apply {
            adapter = rows
            divider = null
            panel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fun render(state: LanguageState) {
            rows.state = state
            rows.codes = if (state.installed == null) emptyList() else all.filter {
                languageName(it).contains(query.trim(), ignoreCase = true) || it.equals(query.trim(), true)
            }
            rows.notifyDataSetChanged()
            list.isVisible = rows.codes.isNotEmpty()
            status.isVisible = state.loadFailed || rows.codes.isEmpty()
            status.setText(when {
                state.loadFailed -> R.string.account_load_failed
                state.installed == null -> R.string.loading
                else -> R.string.nothing_here
            })
            retry.isVisible = state.loadFailed
            retry.isEnabled = state.pending.isEmpty()
        }
        search.doAfterTextChanged {
            query = it.toString()
            render(requireNotNull(model.state.value))
        }
        model.state.observe(this) { render(it) }
        return ctx.getAlertDialogBuilder()
            .setTitle(R.string.downloaded_languages)
            .setView(panel)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    }

    override fun onStart() {
        super.onStart()
        model.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("query", query)
    }
}

internal class LanguageAdapter(private val change: (String, Boolean) -> Unit) : BaseAdapter() {
    var codes: List<String> = emptyList()
    var state = LanguageState()

    override fun getCount() = codes.size
    override fun getItem(position: Int) = codes[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val ctx = parent.context
        val row = convertView as? LinearLayout ?: LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context), LinearLayout.LayoutParams(0, -2, 1f))
            addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle))
            val size = (24 * resources.displayMetrics.density).toInt()
            addView(ProgressBar(context), LinearLayout.LayoutParams(size, size))
            minimumHeight = 2 * size
        }
        val code = getItem(position)
        val name = languageName(code)
        val installed = state.installed?.contains(code) == true
        val busy = code in state.pending
        val failed = code in state.failed
        val detail = when {
            busy -> if (installed) R.string.removing_language else R.string.downloading
            failed -> if (installed) R.string.remove_language_failed else R.string.language_failed
            installed -> R.string.language_ready
            else -> null
        }
        (row.getChildAt(0) as TextView).text = if (detail == null) name else "$name\n${ctx.getString(detail)}"
        (row.getChildAt(1) as MaterialButton).apply {
            isVisible = !busy
            setText(when {
                failed -> R.string.retry
                installed -> R.string.delete
                else -> R.string.download
            })
            contentDescription = "$text · $name"
            setOnClickListener { change(code, installed) }
        }
        row.getChildAt(2).isVisible = busy
        return row
    }
}
