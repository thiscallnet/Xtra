package com.github.andreyasadchy.xtra.ui.settings

import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.preference.Preference
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.settings.SettingsViewModel.Companion.SettingsViewModelFactory

class DownloadSettingsFragment : MaterialPreferenceFragment() {
    private val viewModel: SettingsViewModel by activityViewModels { SettingsViewModelFactory }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.download_preferences, rootKey)
        findPreference<Preference>("import_app_downloads")?.setOnPreferenceClickListener {
            viewModel.importDownloads()
            true
        }
        configureIntervals()
    }
}
