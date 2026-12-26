package com.github.andreyasadchy.xtra.ui.player

import android.app.Dialog
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.core.content.edit
import androidx.fragment.app.DialogFragment
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogSleepTimerBinding
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.google.android.material.chip.Chip

class SleepTimerDialog : DialogFragment() {

    companion object {
        private const val KEY_TIME_LEFT = "timeLeft"

        fun newInstance(timeLeft: Long): SleepTimerDialog {
            return SleepTimerDialog().apply {
                arguments = Bundle().apply {
                    putLong(KEY_TIME_LEFT, timeLeft)
                }
            }
        }
    }

    private var _binding: DialogSleepTimerBinding? = null
    private val binding get() = _binding!!

    private val updateFinish = object : Runnable {
        override fun run() {
            val view = _binding ?: return
            val duration = view.hours.value * 60 + view.minutes.value
            val now = System.currentTimeMillis()
            val end = now + duration * 60_000L
            val label = if (DateUtils.isToday(end)) {
                DateFormat.getTimeFormat(requireContext()).format(java.util.Date(end))
            } else {
                DateUtils.formatDateTime(requireContext(), end, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_TIME)
            }
            view.finishTime.text = if (duration == 0) getString(R.string.stop) else getString(R.string.timer_ends, label)
            view.finishTime.removeCallbacks(this)
            view.finishTime.postDelayed(this, 60_000L - now % 60_000L)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        _binding = DialogSleepTimerBinding.inflate(layoutInflater)
        val builder = requireContext().getAlertDialogBuilder()
            .setTitle(getString(R.string.sleep_timer))
            .setView(binding.root)
        with(binding) {
            hours.apply {
                minValue = 0
                maxValue = 23
            }
            minutes.apply {
                minValue = 0
                maxValue = 59
            }
            val positiveListener: (dialog: DialogInterface, which: Int) -> Unit = { _, _ ->
                // NumberPicker commits keyboard edits when its input loses focus.
                hours.clearFocus()
                minutes.clearFocus()
                (parentFragment as? Media3PlayerFragment)?.onSleepTimerChanged(hours.value * 3600_000L + minutes.value * 60_000L,  hours.value, minutes.value, lockCheckbox.isChecked)
                requireContext().prefs().edit {
                    putInt(C.SLEEP_TIMER_MINUTES, hours.value * 60 + minutes.value)
                }
                dismiss()
            }
            val timeLeft = requireArguments().getLong(KEY_TIME_LEFT)
            if (timeLeft < 0L) {
                val savedValue = requireContext().prefs().getInt(C.SLEEP_TIMER_MINUTES, 15)
                hours.value = savedValue / 60
                minutes.value = savedValue % 60
                builder.setPositiveButton(getString(R.string.start), positiveListener)
                builder.setNegativeButton(android.R.string.cancel) { _, _ -> dismiss() }
            } else {
                // Round up so reopening a running timer never turns its last
                // partial minute into the zero-duration cancellation value.
                val minutesLeft = ((timeLeft + 59_999L) / 60_000L).coerceIn(0L, 23 * 60 + 59L)
                hours.value = (minutesLeft / 60).toInt()
                minutes.value = (minutesLeft % 60).toInt()
                builder.setPositiveButton(getString(R.string.set), positiveListener)
                builder.setNegativeButton(getString(R.string.stop)) { _, _ ->
                    (parentFragment as? Media3PlayerFragment)?.onSleepTimerChanged(-1L, 0, 0, lockCheckbox.isChecked)
                    dismiss()
                }
                builder.setNeutralButton(android.R.string.cancel) { _, _ -> dismiss() }
            }
            savedInstanceState?.let {
                hours.value = it.getInt("draftHours", hours.value)
                minutes.value = it.getInt("draftMinutes", minutes.value)
            }
            hours.setOnValueChangedListener { _, _, _ -> updateFinish.run() }
            minutes.setOnValueChangedListener { _, _, _ -> updateFinish.run() }
            fun preset(amount: Int, add: Boolean = false) {
                presets.addView(Chip(requireContext()).apply {
                    text = (if (add) "+" else "") + amount + getString(R.string.minutes)
                    isCheckable = false
                    setOnClickListener {
                        hours.clearFocus()
                        minutes.clearFocus()
                        val value = if (add) (hours.value * 60 + minutes.value + amount).coerceAtMost(1439) else amount
                        hours.value = value / 60
                        minutes.value = value % 60
                        updateFinish.run()
                    }
                })
            }
            listOf(15, 30, 45, 60).forEach { preset(it) }
            if (timeLeft >= 0) preset(10, add = true)
            val devicePolicyManager = requireContext().getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(requireContext(), DeviceAdminReceiver::class.java)
            if (devicePolicyManager.isAdminActive(admin)) {
                lockCheckbox.apply {
                    isChecked = requireContext().prefs().getBoolean(C.SLEEP_TIMER_LOCK, false)
                    text = getString(R.string.sleep_timer_lock)
                }
            } else {
                lockCheckbox.apply {
                    isChecked = false
                    text = getString(R.string.sleep_timer_lock_permissions)
                    setOnClickListener {
                        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                        }
                        startActivity(intent)
                        dismiss()
                    }
                }
            }
        }
        return builder.create()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        _binding?.let {
            outState.putInt("draftHours", it.hours.value)
            outState.putInt("draftMinutes", it.minutes.value)
        }
    }

    override fun onStart() {
        super.onStart()
        updateFinish.run()
    }

    override fun onStop() {
        binding.finishTime.removeCallbacks(updateFinish)
        super.onStop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
