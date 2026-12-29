package com.github.andreyasadchy.xtra.ui.saved

import android.app.Activity
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.setupWithNavController
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.login.TwitchWebLoginActivity
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.saved.SavedPagerViewModel.Companion.SavedPagerViewModelFactory
import com.github.andreyasadchy.xtra.ui.search.SearchPagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.settings.SettingsActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.appbar.MaterialToolbar

internal class SavedImports(
    val folders: ActivityResultLauncher<Intent>,
    val files: ActivityResultLauncher<Intent>,
)

internal fun Fragment.registerSavedImports(): SavedImports {
    val viewModel: SavedPagerViewModel by viewModels { SavedPagerViewModelFactory }
    val folders = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let {
                requireContext().contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                viewModel.saveFolders(it.toString())
            }
        }
    }
    val files = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val list = mutableListOf<String>()
            result.data?.clipData?.let { clipData ->
                for (i in 0 until clipData.itemCount) {
                    val item = clipData.getItemAt(i)
                    item.uri?.let {
                        requireContext().contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        list.add(it.toString())
                    }
                }
            } ?: result.data?.data?.let {
                requireContext().contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                list.add(it.toString())
            }
            viewModel.saveVideos(list)
        }
    }
    return SavedImports(folders, files)
}

internal fun Fragment.bindSavedMenu(
    toolbar: MaterialToolbar,
    imports: SavedImports,
    selectItems: () -> Unit,
) {
    val activity = requireActivity() as MainActivity
    val isLoggedIn = TwitchApiHelper.hasLoginToken(requireContext())
    val navController = findNavController()
    val appBarConfiguration = AppBarConfiguration(setOf(R.id.rootGamesFragment, R.id.rootTopFragment, R.id.followPagerFragment, R.id.followMediaFragment, R.id.savedPagerFragment, R.id.savedMediaFragment))
    toolbar.setupWithNavController(navController, appBarConfiguration)
    toolbar.menu.findItem(R.id.login).title = if (isLoggedIn) getString(R.string.log_out) else getString(R.string.log_in)
    toolbar.setOnMenuItemClickListener { menuItem ->
        when (menuItem.itemId) {
            R.id.selectSavedItems -> {
                selectItems()
                true
            }
            R.id.search, R.id.searchOverflow -> {
                findNavController().navigate(SearchPagerFragmentDirections.actionGlobalSearchPagerFragment())
                true
            }
            R.id.settings -> {
                activity.settingsResultLauncher?.launch(Intent(activity, SettingsActivity::class.java))
                true
            }
            R.id.login -> {
                if (isLoggedIn) {
                    activity.getAlertDialogBuilder().apply {
                        setTitle(getString(R.string.logout_title))
                        requireContext().tokenPrefs().getString(C.USERNAME, null)?.let { setMessage(getString(R.string.logout_msg, it)) }
                        setNegativeButton(getString(R.string.no), null)
                        setPositiveButton(getString(R.string.yes)) { _, _ -> activity.logoutResultLauncher?.launch(Intent(activity, TwitchWebLoginActivity::class.java).putExtra(TwitchWebLoginActivity.EXTRA_LOGOUT, true)) }
                    }.show()
                } else {
                    activity.loginResultLauncher?.launch(Intent(activity, TwitchWebLoginActivity::class.java))
                }
                true
            }
            R.id.importFolders -> {
                imports.folders.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                true
            }
            R.id.importFiles -> {
                imports.files.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                })
                true
            }
            else -> false
        }
    }
}
