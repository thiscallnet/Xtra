package com.github.andreyasadchy.xtra.ui.settings

import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.ui.SettingsDragListItem
import com.github.andreyasadchy.xtra.util.isTelevision
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import java.util.Collections

class PlayerButtonSettingsFragment : MaterialPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.player_controls_preferences, rootKey)
        findPreference<Preference>("player_seek_controls")?.setOnPreferenceClickListener { findNavController().navigate(R.id.playerSeekFragment); true }
        findPreference<Preference>("player_gestures")?.setOnPreferenceClickListener { findNavController().navigate(R.id.playerGesturesFragment); true }
        findPreference<Preference>("player_information")?.setOnPreferenceClickListener { findNavController().navigate(R.id.playerInformationFragment); true }
        findPreference<Preference>("clip_settings")?.setOnPreferenceClickListener { findNavController().navigate(R.id.clipSettingsFragment); true }
        findPreference<Preference>("player_speed_options")?.setOnPreferenceClickListener { showSpeedOptionsDialog(); true }
        findPreference<Preference>("customize_hud")?.let { preference ->
            preference.isVisible = !requireContext().isTelevision()
            if (preference.isVisible) {
                preference.setOnPreferenceClickListener {
                    findNavController().navigate(R.id.playerHudEditorFragment)
                    true
                }
            }
        }
    }

    internal fun showSpeedOptionsDialog(items: MutableList<SettingsDragListItem> = readSpeedItems()): AlertDialog {
        val listAdapter = SettingsDragListAdapter().apply {
            minimumVisibleItems = 1
            onItemChanged = {
                ensureMinimumVisibleItems(items, minimumVisibleItems)
                // Only entering or leaving the last-choice state can affect other checkboxes.
                if (items.count { it.enabled } <= 2) notifyItemRangeChanged(0, itemCount, Unit)
            }
            onMoveItem = { from, to ->
                Collections.rotate(items.subList(minOf(from, to), maxOf(from, to) + 1), if (from < to) -1 else 1)
            }
        }
        val itemTouchHelper = ItemTouchHelper(
            object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
                override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                    return listAdapter.moveItem(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

                override fun isLongPressDragEnabled(): Boolean = false
            }
        )
        listAdapter.itemTouchHelper = itemTouchHelper
        val recyclerView = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = listAdapter
            val padding = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10F, resources.displayMetrics).toInt()
            setPadding(0, padding, 0, 0)
        }
        lateinit var dialog: AlertDialog
        val listContainer = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setText(R.string.settings_speed_reorder_help)
                // Leave room for the editable list on short landscape screens.
                isVisible = resources.configuration.screenHeightDp >= 400
                val padding = (24 * resources.displayMetrics.density).toInt()
                setPadding(padding, 0, padding, padding / 2)
            })
            addView(
                recyclerView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (resources.displayMetrics.heightPixels * 0.42f).toInt(),
                    1f,
                ),
            )
            addView(
                com.google.android.material.button.MaterialButton(
                    context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
                ).apply {
                    text = "Add custom speed"
                    setOnClickListener {
                        dialog.dismiss()
                        showCustomSpeedDialog(items)
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val margin = (24 * resources.displayMetrics.density).toInt()
                    marginStart = margin
                    marginEnd = margin
                },
            )
        }
        itemTouchHelper.attachToRecyclerView(recyclerView)
        listAdapter.submitList(items)
        dialog = requireActivity().getAlertDialogBuilder()
            .setTitle(R.string.settings_playback_speed_options)
            .setView(listContainer)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                saveSpeeds(items)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return dialog
    }

    private fun showCustomSpeedDialog(items: MutableList<SettingsDragListItem>) {
        val input = android.widget.EditText(requireContext()).apply {
            keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,")
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            hint = "> 0 and ≤ 16"
        }
        val dialog = requireActivity().getAlertDialogBuilder()
            .setTitle("Add custom speed")
            .setView(input)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.setOnDismissListener {
            if (isResumed) showSpeedOptionsDialog(items)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = parsePlaybackSpeed(input.text.toString())?.toFloat()
            if (value == null) {
                input.error = "Enter a speed greater than 0 and at most 16."
            } else {
                if (items.none { it.key.toFloatOrNull() == value }) {
                    items.add(SettingsDragListItem(value.toString(), "${value}×", default = false, enabled = true))
                }
                dialog.dismiss()
            }
        }
    }

    private fun readSpeedItems() = speedOptionItems(
        requireContext().prefs().getString(C.SETTINGS_PLAYER_SPEED_OPTIONS, null)
    )

    private fun saveSpeeds(items: List<SettingsDragListItem>) {
        requireContext().prefs().edit {
            putString(C.SETTINGS_PLAYER_SPEED_OPTIONS, serializeSpeedOptions(items))
            putString(C.PLAYER_SPEED_LIST, items.filter { it.enabled }.joinToString("\n") { it.key })
        }
    }

}
