package com.github.andreyasadchy.xtra.ui.game

import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.login.TwitchWebLoginActivity
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.search.SearchPagerFragmentDirections
import com.github.andreyasadchy.xtra.ui.settings.SettingsActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal fun Fragment.bindGameMenu(
    toolbar: MaterialToolbar,
    args: GamePagerFragmentArgs,
    viewModel: GamePagerViewModel,
) {
    val activity = requireActivity() as MainActivity
    val isLoggedIn = TwitchApiHelper.hasLoginToken(requireContext())
    val setting = requireContext().prefs().getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0
    toolbar.menu.findItem(R.id.login).title = if (isLoggedIn) getString(R.string.log_out) else getString(R.string.log_in)
    toolbar.setOnMenuItemClickListener { menuItem ->
        when (menuItem.itemId) {
            R.id.followButton -> {
                viewModel.isFollowing.value?.let {
                    if (it) {
                        requireContext().getAlertDialogBuilder()
                            .setMessage(getString(R.string.unfollow_channel, args.gameName))
                            .setNegativeButton(getString(R.string.no), null)
                            .setPositiveButton(getString(R.string.yes)) { _, _ ->
                                viewModel.deleteFollowGame(
                                    args.gameId,
                                    setting,
                                    requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                    TwitchApiHelper.getGQLHeaders(requireContext(), true),
                                )
                            }
                            .show()
                    } else {
                        viewModel.saveFollowGame(
                            args.gameId,
                            args.gameSlug,
                            args.gameName,
                            setting,
                            requireContext().filesDir.path,
                            requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                            TwitchApiHelper.getGQLHeaders(requireContext(), true),
                            TwitchApiHelper.getHelixHeaders(requireContext()),
                        )
                    }
                }
                true
            }
            R.id.search -> {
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
            else -> false
        }
    }
    if (setting < 2) {
        val followButton = toolbar.menu.findItem(R.id.followButton)
        followButton?.isVisible = true
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.isFollowing.collectLatest {
                    if (it != null) {
                        followButton?.apply {
                            if (it) {
                                icon = ContextCompat.getDrawable(requireContext(), R.drawable.baseline_favorite_black_24)
                                title = getString(R.string.unfollow)
                            } else {
                                icon = ContextCompat.getDrawable(requireContext(), R.drawable.baseline_favorite_border_black_24)
                                title = getString(R.string.follow)
                            }
                        }
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.follow.collectLatest { pair ->
                    if (pair != null) {
                        val following = pair.first
                        val errorMessage = pair.second
                        if (!errorMessage.isNullOrBlank()) {
                            Toast.makeText(requireContext(), errorMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            if (following) {
                                Toast.makeText(requireContext(), getString(R.string.now_following, args.gameName), Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(requireContext(), getString(R.string.unfollowed, args.gameName), Toast.LENGTH_SHORT).show()
                            }
                        }
                        viewModel.follow.value = null
                    }
                }
            }
        }
    }
}
