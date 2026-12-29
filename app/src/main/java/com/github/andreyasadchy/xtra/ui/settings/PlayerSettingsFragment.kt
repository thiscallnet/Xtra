package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.settings.SettingsViewModel.Companion.SettingsViewModelFactory
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.PlaybackAudioSettings
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.ui.player.captions.LIVE_CAPTION_ENGINE_MOONSHINE
import com.github.andreyasadchy.xtra.ui.player.captions.LIVE_CAPTION_ENGINE_SYSTEM
import com.github.andreyasadchy.xtra.ui.player.captions.MoonshineModelState
import com.github.andreyasadchy.xtra.ui.player.captions.engine.SystemSpeechAvailability
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// AndroidX caps seek bar summaries at four lines, which hides the live catch-up
// warning on narrow screens in longer translations.
class PlaybackDelayPreference(context: Context, attrs: AttributeSet) : SeekBarPreference(context, attrs) {
    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        (holder.findViewById(android.R.id.summary) as? TextView)?.maxLines = Int.MAX_VALUE
    }
}

internal fun linkedDelayDelta(current: Int, other: Int, requested: Int): Int =
    (requested - current).coerceIn(-minOf(current, other), 1000 - maxOf(current, other))

class PlayerSettingsFragment : MaterialPreferenceFragment() {
    private val viewModel: SettingsViewModel by activityViewModels { SettingsViewModelFactory }
    private val moonshineModelManager
        get() = (requireContext().applicationContext as XtraApp).xtraModule.moonshineModelManager
    private var engineJob: Job? = null
    private var moonshineModelDialog: AlertDialog? = null
    private var moonshineModelDialogMessage: TextView? = null
    private var moonshineModelDialogProgress: ProgressBar? = null
    private var editingHeadphoneProfile = false

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        if (arguments?.getString("settings_screen") == SCREEN_LIVE_CAPTIONS) {
            setPreferencesFromResource(R.xml.live_caption_preferences, rootKey)
            configureLiveCaptionPreferences()
            return
        }
        setPreferencesFromResource(R.xml.playback_preferences, rootKey)
        configurePlaybackOutputProfile(savedInstanceState?.getBoolean(STATE_EDITING_HEADPHONES) == true)
        configurePlaybackDelays()
        configureLivePlaybackPreferences()
        findPreference<Preference>("live_caption_page")?.setOnPreferenceClickListener {
            findNavController().navigate(R.id.liveCaptionsFragment)
            true
        }
        findPreference<Preference>("system_media_controls_page")?.setOnPreferenceClickListener {
            findNavController().navigate(R.id.action_global_systemMediaNotificationSettingsFragment)
            true
        }
        if (!requireContext().supportsPlayerPip()) {
            findPreference<SwitchPreferenceCompat>(C.PLAYER_PICTURE_IN_PICTURE)?.isVisible = false
            findPreference<SwitchPreferenceCompat>(C.PLAYER_PIP_CHAT)?.isVisible = false
            findPreference<SwitchPreferenceCompat>(C.PLAYER_KEEP_PLAYING_AFTER_PIP_CLOSED)?.isVisible = false
        }
        findPreference<Preference>("delete_video_positions")?.setOnPreferenceClickListener {
            requireActivity().getAlertDialogBuilder()
                .setMessage(getString(R.string.delete_video_positions_message))
                .setPositiveButton(getString(R.string.yes)) { _, _ ->
                    viewModel.deletePositions()
                }
                .setNegativeButton(getString(R.string.no), null)
                .show()
            true
        }
    }

    private fun configurePlaybackDelays() {
        val link = findPreference<SwitchPreferenceCompat>(C.PLAYER_DELAYS_LINKED) ?: return
        val video = findPreference<SeekBarPreference>(C.PLAYER_VIDEO_DELAY_MS) ?: return
        val audio = findPreference<SeekBarPreference>(C.PLAYER_AUDIO_DELAY_MS) ?: return
        fun bind(slider: SeekBarPreference, other: SeekBarPreference) {
            slider.setOnPreferenceChangeListener { _, requested ->
                if (!link.isChecked) return@setOnPreferenceChangeListener true
                val delta = linkedDelayDelta(slider.value, other.value, requested as Int)
                val first = slider.value + delta
                val second = other.value + delta
                // Publish one consistent pair to the player before refreshing both widgets.
                requireContext().prefs().edit {
                    putInt(slider.key, first)
                    putInt(other.key, second)
                }
                slider.value = first
                other.value = second
                // Reject the original drag position if the other slider reached a limit.
                first == requested
            }
        }
        bind(video, audio)
        bind(audio, video)
    }

    // Selecting Headphones for the first time initializes and enables overrides.
    // Search should show the selector and leave that choice to the user.
    override fun scrollToSearchResult(key: String) {
        if (key == C.PLAYER_HEADPHONE_OVERRIDES_ENABLED && !editingHeadphoneProfile) {
            // The selector is already bound. Position it before the first frame.
            scrollToPreference(OUTPUT_PROFILE)
        } else {
            super.scrollToSearchResult(key)
        }
    }

    private fun configurePlaybackOutputProfile(initialHeadphonesSelected: Boolean) {
        val context = requireContext()
        val preferences = context.prefs()
        val selector = findPreference<PlaybackOutputProfilePreference>(OUTPUT_PROFILE) ?: return
        val background = findPreference<SwitchPreferenceCompat>(C.SETTINGS_BACKGROUND_PLAYBACK) ?: return
        val continueAfterClosing = findPreference<SwitchPreferenceCompat>(C.PLAYER_KEEP_PLAYING_AFTER_TASK_REMOVED) ?: return
        val mixAudio = findPreference<SwitchPreferenceCompat>("settings_mix_audio") ?: return
        val headphoneOverrides = findPreference<SwitchPreferenceCompat>(C.PLAYER_HEADPHONE_OVERRIDES_ENABLED) ?: return

        fun initializeProfileIfNeeded() {
            if (preferences.getBoolean(C.PLAYER_HEADPHONE_PROFILE_INITIALIZED, false)) return
            val defaults = PlaybackAudioSettings.speakerProfile(preferences)
            preferences.edit {
                putBoolean(C.PLAYER_HEADPHONE_BACKGROUND_PLAYBACK, defaults.backgroundPlaybackEnabled)
                putBoolean(C.PLAYER_HEADPHONE_KEEP_PLAYING_AFTER_TASK_REMOVED, defaults.continueAfterClosingEnabled)
                putBoolean(C.PLAYER_HEADPHONE_AUDIO_FOCUS, !defaults.mixAudioWithOtherApps)
                putBoolean(C.PLAYER_HEADPHONE_PROFILE_INITIALIZED, true)
                putBoolean(C.PLAYER_HEADPHONE_OVERRIDES_ENABLED, true)
            }
        }

        fun updateDisplayedOptions() {
            val options = if (editingHeadphoneProfile) {
                PlaybackAudioSettings.headphoneProfile(preferences)
            } else {
                PlaybackAudioSettings.speakerProfile(preferences)
            }
            background.isChecked = options.backgroundPlaybackEnabled
            continueAfterClosing.isChecked = options.continueAfterClosingEnabled
            mixAudio.isChecked = options.mixAudioWithOtherApps
            headphoneOverrides.isChecked = preferences.getBoolean(C.PLAYER_HEADPHONE_OVERRIDES_ENABLED, false)
            headphoneOverrides.isVisible = editingHeadphoneProfile
        }

        editingHeadphoneProfile = initialHeadphonesSelected
        if (editingHeadphoneProfile) initializeProfileIfNeeded()
        selector.setHeadphonesSelected(editingHeadphoneProfile)
        headphoneOverrides.isChecked = preferences.getBoolean(C.PLAYER_HEADPHONE_OVERRIDES_ENABLED, false)
        updateDisplayedOptions()

        selector.onProfileSelected = { headphonesSelected ->
            editingHeadphoneProfile = headphonesSelected
            if (headphonesSelected) initializeProfileIfNeeded()
            updateDisplayedOptions()
        }
        background.setOnPreferenceChangeListener { _, value ->
            val enabled = value as Boolean
            preferences.edit {
                if (editingHeadphoneProfile) putBoolean(C.PLAYER_HEADPHONE_BACKGROUND_PLAYBACK, enabled)
                else putBoolean(C.SETTINGS_BACKGROUND_PLAYBACK, enabled)
            }
            true
        }
        continueAfterClosing.setOnPreferenceChangeListener { _, value ->
            val enabled = value as Boolean
            preferences.edit {
                if (editingHeadphoneProfile) putBoolean(C.PLAYER_HEADPHONE_KEEP_PLAYING_AFTER_TASK_REMOVED, enabled)
                else putBoolean(C.PLAYER_KEEP_PLAYING_AFTER_TASK_REMOVED, enabled)
            }
            true
        }
        mixAudio.setOnPreferenceChangeListener { _, value ->
            val mix = value as Boolean
            preferences.edit {
                if (editingHeadphoneProfile) putBoolean(C.PLAYER_HEADPHONE_AUDIO_FOCUS, !mix)
                else putBoolean(C.PLAYER_AUDIO_FOCUS, !mix)
            }
            true
        }
        headphoneOverrides.setOnPreferenceChangeListener { _, value ->
            if (value as Boolean) initializeProfileIfNeeded()
            true
        }
    }

    private fun configureLivePlaybackPreferences() {
        val liveModePreference = findPreference<ListPreference>(C.PLAYER_LIVE_MODE)
        if (liveModePreference?.value == C.PLAYER_LIVE_MODE_ADAPTIVE) {
            // Keep existing Adaptive users' selection and custom values under the renamed mode.
            liveModePreference.value = C.PLAYER_LIVE_MODE_CUSTOM
        }
        liveModePreference?.summaryProvider =
            Preference.SummaryProvider<ListPreference> { preference ->
                val modeDescription = getString(
                    when (preference.value) {
                        C.PLAYER_LIVE_MODE_CUSTOM -> R.string.settings_live_mode_custom_summary
                        C.PLAYER_LIVE_MODE_NORMAL -> R.string.settings_live_mode_normal_summary
                        else -> R.string.settings_live_mode_minimum_summary
                    },
                )
                getString(
                    R.string.settings_live_mode_summary,
                    preference.entry ?: getString(R.string.settings_live_mode_minimum_delay),
                    modeDescription,
                )
            }

        findPreference<ListPreference>(C.PLAYER_VAFT_PLAYBACK_PRIORITY)?.summaryProvider =
            Preference.SummaryProvider<ListPreference> { preference ->
                getString(if (preference.value == C.VAFT_PRIORITY_LIVE) {
                    R.string.settings_live_priority_live_summary
                } else {
                    R.string.settings_live_priority_continuity_summary
                })
            }

        val numericPreferences = listOf(
            C.PLAYER_LIVE_TARGET_OFFSET to (InputType.TYPE_CLASS_NUMBER to 500..30_000),
            C.PLAYER_BUFFER_MIN to (InputType.TYPE_CLASS_NUMBER to 250..60_000),
            C.PLAYER_BUFFER_MAX to (InputType.TYPE_CLASS_NUMBER to 500..120_000),
            C.PLAYER_BUFFER_PLAYBACK to (InputType.TYPE_CLASS_NUMBER to 100..60_000),
            C.PLAYER_BUFFER_REBUFFER to (InputType.TYPE_CLASS_NUMBER to 100..60_000),
            C.PLAYER_LIVE_MAX_SPEED to ((InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) to 100..150),
        )
        val descriptions = mapOf(
            C.PLAYER_LIVE_TARGET_OFFSET to R.string.settings_live_tuning_target_description,
            C.PLAYER_BUFFER_MIN to R.string.settings_live_tuning_min_buffer_description,
            C.PLAYER_BUFFER_MAX to R.string.settings_live_tuning_max_buffer_description,
            C.PLAYER_BUFFER_PLAYBACK to R.string.settings_live_tuning_start_buffer_description,
            C.PLAYER_BUFFER_REBUFFER to R.string.settings_live_tuning_rebuffer_description,
            C.PLAYER_LIVE_MAX_SPEED to R.string.settings_live_tuning_max_speed_description,
        )
        val setCustomTuningEnabled: (Boolean) -> Unit = { enabled ->
            numericPreferences.forEach { (key, _) ->
                findPreference<EditTextPreference>(key)?.isEnabled = enabled
            }
        }
        setCustomTuningEnabled(liveModePreference?.value == C.PLAYER_LIVE_MODE_CUSTOM)
        val maxSpeedPreference = findPreference<EditTextPreference>(C.PLAYER_LIVE_MAX_SPEED)
        val maxSpeedEnabledPreference = findPreference<SwitchPreferenceCompat>(C.PLAYER_LIVE_MAX_SPEED_ENABLED)
        val updateMaxSpeedEnabled = { customMode: Boolean ->
            maxSpeedEnabledPreference?.isEnabled = customMode
            maxSpeedPreference?.isEnabled = customMode && maxSpeedEnabledPreference?.isChecked == true
        }
        updateMaxSpeedEnabled(liveModePreference?.value == C.PLAYER_LIVE_MODE_CUSTOM)
        maxSpeedEnabledPreference?.setOnPreferenceChangeListener { _, value ->
            maxSpeedPreference?.isEnabled = value == true && liveModePreference?.value == C.PLAYER_LIVE_MODE_CUSTOM
            true
        }
        liveModePreference?.setOnPreferenceChangeListener { _, newValue ->
            setCustomTuningEnabled(newValue == C.PLAYER_LIVE_MODE_CUSTOM)
            updateMaxSpeedEnabled(newValue == C.PLAYER_LIVE_MODE_CUSTOM)
            true
        }
        numericPreferences.forEach { (key, inputAndRange) ->
            val preference = findPreference<EditTextPreference>(key) ?: return@forEach
            val (inputType, _) = inputAndRange
            preference.setOnBindEditTextListener { editText -> editText.inputType = inputType }
            if (key == C.PLAYER_LIVE_MAX_SPEED) {
                preference.setOnBindEditTextListener { editText ->
                    editText.inputType = inputType
                    editText.hint = getString(R.string.live_speed_range)
                }
            }
            preference.extras.putString(
                MaterialEditTextPreference.VALIDATION_ERROR,
                getString(R.string.settings_invalid_value),
            )
            preference.summaryProvider = Preference.SummaryProvider<EditTextPreference> { current ->
                val value = current.text?.trim().orEmpty()
                val setting = if (value.isEmpty()) {
                    getString(R.string.settings_live_tuning_mode_default)
                } else {
                    getString(R.string.settings_live_tuning_current, if (key == C.PLAYER_LIVE_MAX_SPEED) "$value×" else "$value ms")
                }
                getString(R.string.settings_live_tuning_row_summary, setting, getString(descriptions.getValue(key)))
            }
            preference.setOnPreferenceChangeListener { _, newValue ->
                val text = newValue.toString().trim()
                val valid = if (key == C.PLAYER_LIVE_MAX_SPEED) {
                    if (text.isEmpty()) true else text.replace(',', '.').toFloatOrNull()?.let { it.isFinite() && it in 1.0f..1.5f } == true
                } else if (text.isEmpty()) {
                    true
                } else {
                    val parsed = text.toIntOrNull()
                    val inRange = parsed != null && parsed in inputAndRange.second
                    val otherBuffer = when (key) {
                        C.PLAYER_BUFFER_MIN -> C.PLAYER_BUFFER_MAX
                        C.PLAYER_BUFFER_MAX -> C.PLAYER_BUFFER_MIN
                        else -> null
                    }
                    val other = otherBuffer?.let { requireContext().prefs().getString(it, null)?.toIntOrNull() }
                    inRange && (other == null || if (key == C.PLAYER_BUFFER_MIN) parsed < other else parsed > other)
                }
                valid
            }
        }
    }

    private fun configureLiveCaptionPreferences() {
            configureLiveCaptionEngine()
            findPreference<Preference>(C.PLAYER_LIVE_CAPTION_MODEL)?.setOnPreferenceClickListener {
                showMoonshineModelDialog()
                true
            }
            val background = findPreference<ListPreference>(C.PLAYER_LIVE_CAPTION_BACKGROUND)
            val customColor = findPreference<EditTextPreference>(C.PLAYER_LIVE_CAPTION_BACKGROUND_COLOR)
            customColor?.isVisible = background?.value == "custom"
            background?.setOnPreferenceChangeListener { _, value ->
                customColor?.isVisible = value == "custom"
                true
            }
            customColor?.setOnBindEditTextListener { editText ->
                editText.inputType = InputType.TYPE_CLASS_TEXT
                editText.hint = "#1A1A1A"
            }
            customColor?.setOnPreferenceChangeListener { _, value ->
                val valid = parsePickerColor(value.toString(), allowAlpha = true) != null
                if (!valid) {
                    Toast.makeText(requireContext(), R.string.live_caption_custom_color_summary, Toast.LENGTH_SHORT).show()
                }
                valid
            }
            findPreference<EditTextPreference>(C.PLAYER_LIVE_CAPTION_TEXT_OFFSET_SECONDS)?.apply {
                fun updateSummary(value: String?) {
                    summary = requireContext().captionTimingLabel(value)
                }

                updateSummary(text)
                setOnBindEditTextListener { editText ->
                    editText.inputType =
                        InputType.TYPE_CLASS_NUMBER or
                            InputType.TYPE_NUMBER_FLAG_DECIMAL or
                            InputType.TYPE_NUMBER_FLAG_SIGNED
                    editText.hint = "0.0"
                }
                setOnPreferenceChangeListener { preference, value ->
                    val rawValue = value.toString().trim()
                    val seconds = rawValue.toDoubleOrNull()
                    if (seconds == null || !seconds.isFinite() || seconds !in -2.0..2.0) {
                        Toast.makeText(
                            requireContext(),
                            R.string.live_caption_text_offset_invalid,
                            Toast.LENGTH_SHORT,
                        ).show()
                        false
                    } else {
                        // Normalize the displayed value but preserve the
                        // user's signed seconds in SharedPreferences.
                        updateSummary(rawValue)
                        requireContext().prefs().edit {
                            putString(C.PLAYER_LIVE_CAPTION_TEXT_OFFSET_SECONDS, rawValue)
                        }
                        (requireContext().applicationContext as XtraApp).xtraModule
                            .liveCaptionManager.reloadCaptionSettings()
                        true
                    }
                }
            }
            findPreference<EditTextPreference>(C.PLAYER_LIVE_CAPTION_TEXT_COLOR)?.apply {
                setOnBindEditTextListener { editText ->
                    editText.inputType = InputType.TYPE_CLASS_TEXT
                    editText.hint = "#FFFFFF"
                }
                setOnPreferenceChangeListener { _, value ->
                    val valid = parsePickerColor(value.toString(), allowAlpha = false) != null
                    if (!valid) {
                        Toast.makeText(
                            requireContext(),
                            R.string.live_caption_text_color_summary,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    valid
                }
            }
            findPreference<Preference>(C.PLAYER_LIVE_CAPTION_RESET_POSITION)?.setOnPreferenceClickListener {
                requireContext().prefs().edit {
                    remove(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_X)
                    remove(C.PLAYER_LIVE_CAPTION_POSITION_CENTER_Y)
                    remove(C.PLAYER_LIVE_CAPTION_POSITION_X)
                    remove(C.PLAYER_LIVE_CAPTION_POSITION_Y)
                }
                true
            }
    }

    private companion object {
        const val SCREEN_LIVE_CAPTIONS = "live_captions"
        const val OUTPUT_PROFILE = "playback_output_profile"
        const val STATE_EDITING_HEADPHONES = "editing_headphone_profile"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_EDITING_HEADPHONES, editingHeadphoneProfile)
        super.onSaveInstanceState(outState)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (requireActivity() as? SettingsActivity)?.consumeSettingsHighlightPreference()?.let { key ->
            listView.post { scrollToPreference(key) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                moonshineModelManager.state.collectLatest(::updateMoonshineModelUi)
            }
        }
    }

    override fun onDestroyView() {
        moonshineModelDialog?.dismiss()
        moonshineModelDialog = null
        moonshineModelDialogMessage = null
        moonshineModelDialogProgress = null
        super.onDestroyView()
    }

    /**
     * Moonshine is always available. The system recognizer is only selectable once the device
     * reports it, so a missing AICore never leaves captions pointing at an engine that cannot start.
     */
    private fun configureLiveCaptionEngine() {
        findPreference<ListPreference>(C.PLAYER_LIVE_CAPTION_ENGINE)?.setOnPreferenceChangeListener { preference, newValue ->
            if (newValue != LIVE_CAPTION_ENGINE_SYSTEM) {
                applyLiveCaptionEngine(preference as ListPreference, LIVE_CAPTION_ENGINE_MOONSHINE)
                return@setOnPreferenceChangeListener false
            }
            val list = preference as ListPreference
            val previousSummary = list.summary
            list.summary = getString(R.string.live_caption_engine_system_checking)
            // One check or download at a time; picking again restarts it cleanly.
            engineJob?.cancel()
            engineJob = viewLifecycleOwner.lifecycleScope.launch {
                val status = SystemSpeechAvailability.status()
                when (status) {
                    FeatureStatus.AVAILABLE -> applyLiveCaptionEngine(list, LIVE_CAPTION_ENGINE_SYSTEM)
                    FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                        list.summary = getString(R.string.live_caption_engine_system_downloading)
                        val result = try {
                            SystemSpeechAvailability.download().first {
                                it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            null
                        }
                        if (result is DownloadStatus.DownloadCompleted) {
                            applyLiveCaptionEngine(list, LIVE_CAPTION_ENGINE_SYSTEM)
                        } else {
                            list.summary = previousSummary
                            showEngineToast(R.string.live_caption_engine_system_download_failed)
                        }
                    }
                    else -> {
                        list.summary = previousSummary
                        showEngineToast(R.string.live_caption_engine_system_unavailable)
                    }
                }
            }
            false
        }
    }

    private fun applyLiveCaptionEngine(preference: ListPreference, value: String) {
        preference.value = value
        preference.summary = preference.entry
        (requireContext().applicationContext as XtraApp).xtraModule.liveCaptionManager.reloadConfiguration()
    }

    private fun showEngineToast(message: Int) {
        if (isAdded) Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    private fun updateMoonshineModelUi(state: MoonshineModelState) {
        findPreference<Preference>(C.PLAYER_LIVE_CAPTION_MODEL)?.summary = when (state) {
            MoonshineModelState.Checking -> getString(R.string.live_caption_model_checking)
            MoonshineModelState.NotInstalled -> getString(R.string.live_caption_model_not_installed)
            is MoonshineModelState.Downloading -> getString(
                R.string.live_caption_model_downloading,
                downloadPercent(state.downloadedBytes, state.totalBytes),
            )
            MoonshineModelState.Verifying -> getString(R.string.live_caption_model_verifying)
            MoonshineModelState.Ready -> getString(R.string.live_caption_model_ready)
            is MoonshineModelState.Error -> getString(R.string.live_caption_model_error)
        }
        updateMoonshineModelDialog(state)
    }
    private fun showMoonshineModelDialog() {
        if (moonshineModelDialog != null) return
        val horizontalPadding = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            24f,
            resources.displayMetrics,
        ).toInt()
        val message = TextView(requireContext())
        val progress = ProgressBar(
            requireContext(),
            null,
            android.R.attr.progressBarStyleHorizontal,
        ).apply {
            max = 100
            visibility = View.GONE
        }
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(horizontalPadding, 0, horizontalPadding, 0)
            addView(
                message,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                progress,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        16f,
                        resources.displayMetrics,
                    ).toInt()
                },
            )
        }
        moonshineModelDialogMessage = message
        moonshineModelDialogProgress = progress
        moonshineModelDialog = requireActivity().getAlertDialogBuilder()
            .setTitle(R.string.live_caption_model)
            .setView(container)
            .setPositiveButton(R.string.live_caption_model_download, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .also { dialog ->
                moonshineModelDialog = dialog
                dialog.setOnShowListener {
                    updateMoonshineModelDialog(moonshineModelManager.state.value)
                }
                dialog.setOnDismissListener {
                    moonshineModelDialog = null
                    moonshineModelDialogMessage = null
                    moonshineModelDialogProgress = null
                }
                dialog.show()
            }
    }

    private fun updateMoonshineModelDialog(state: MoonshineModelState) {
        val dialog = moonshineModelDialog ?: return
        val message = moonshineModelDialogMessage ?: return
        val progress = moonshineModelDialogProgress ?: return
        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        when (state) {
            MoonshineModelState.Checking -> {
                message.text = getString(R.string.live_caption_model_checking)
                progress.isIndeterminate = true
                progress.visibility = View.VISIBLE
                positive.isEnabled = false
            }
            MoonshineModelState.NotInstalled -> {
                message.text = getString(R.string.live_caption_model_dialog_message)
                progress.visibility = View.GONE
                positive.text = getString(R.string.live_caption_model_download)
                positive.isEnabled = true
                positive.setOnClickListener { moonshineModelManager.download() }
            }
            is MoonshineModelState.Downloading -> {
                message.text = getString(
                    R.string.live_caption_model_downloading,
                    downloadPercent(state.downloadedBytes, state.totalBytes),
                )
                progress.isIndeterminate = false
                progress.progress = downloadPercent(state.downloadedBytes, state.totalBytes)
                progress.visibility = View.VISIBLE
                positive.text = getString(R.string.live_caption_model_cancel_download)
                positive.isEnabled = true
                positive.setOnClickListener { moonshineModelManager.cancelDownload() }
            }
            MoonshineModelState.Verifying -> {
                message.text = getString(R.string.live_caption_model_verifying)
                progress.isIndeterminate = true
                progress.visibility = View.VISIBLE
                positive.isEnabled = false
            }
            MoonshineModelState.Ready -> {
                message.text = getString(R.string.live_caption_model_ready)
                progress.visibility = View.GONE
                positive.text = getString(R.string.live_caption_model_remove)
                positive.isEnabled = true
                positive.setOnClickListener {
                    dialog.dismiss()
                    confirmRemoveMoonshineModel()
                }
            }
            is MoonshineModelState.Error -> {
                message.text = getString(R.string.live_caption_model_dialog_error)
                progress.visibility = View.GONE
                positive.text = getString(R.string.live_caption_model_download)
                positive.isEnabled = true
                positive.setOnClickListener { moonshineModelManager.download() }
            }
        }
    }

    private fun confirmRemoveMoonshineModel() {
        if (requireContext().prefs().getBoolean(C.PLAYER_LIVE_CAPTIONS, false)) {
            Toast.makeText(
                requireContext(),
                R.string.live_caption_model_remove_disabled,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        requireActivity().getAlertDialogBuilder()
            .setTitle(R.string.live_caption_model_remove)
            .setMessage(R.string.live_caption_model_remove_message)
            .setPositiveButton(R.string.yes) { _, _ -> moonshineModelManager.removeDownloadedModel() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    private fun downloadPercent(downloadedBytes: Long, totalBytes: Long): Int =
        if (totalBytes <= 0L) 0 else ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)

}
