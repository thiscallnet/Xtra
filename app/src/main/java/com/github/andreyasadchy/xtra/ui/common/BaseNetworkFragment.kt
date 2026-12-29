package com.github.andreyasadchy.xtra.ui.common

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.login.TwitchWebLoginActivity
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.ui.main.MainViewModel
import com.github.andreyasadchy.xtra.ui.main.MainViewModel.Companion.MainViewModelFactory
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

abstract class BaseNetworkFragment : Fragment() {

    private companion object {
        const val LAST_KEY = "last"
        const val RESTORE_KEY = "restore"
        const val CREATED_KEY = "created"
    }

    private val mainViewModel: MainViewModel by activityViewModels { MainViewModelFactory }

    protected val networkAvailable get() = mainViewModel.isNetworkAvailable

    protected open var enableNetworkCheck = true
    /** Offline lists register their subscriptions once; players retain resume activation. */
    protected open val initializeOfflineOncePerView = false
    /** Cache-backed screens can render Room data before a network is validated. */
    protected open val initializeWithoutNetwork = false
    private var lastIsOnlineState = false
    private var shouldRestore = false
    private var reauthorizationLaunched = false
    protected var isInitialized = false
    private var created = false

    /** Routes unrecoverable Twitch web-auth failures through the normal login UI. */
    protected fun requestTwitchReauthorization() {
        if (reauthorizationLaunched) return
        val activity = activity as? MainActivity ?: return
        val launcher = activity.loginResultLauncher ?: return
        reauthorizationLaunched = true
        Toast.makeText(activity, R.string.token_expired, Toast.LENGTH_LONG).show()
        launcher.launch(
            Intent(activity, TwitchWebLoginActivity::class.java)
                .putExtra(TwitchWebLoginActivity.EXTRA_REAUTHORIZE, true),
        )
    }

    abstract fun initialize()
    abstract fun onNetworkRestored()
    open fun onNetworkLost() {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (enableNetworkCheck) {
            lastIsOnlineState = savedInstanceState?.getBoolean(LAST_KEY).let {
                if (it == null) {
                    val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    val networkCapabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
                    networkCapabilities != null
                            && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            && networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                } else {
                    it
                }
            }
            shouldRestore = savedInstanceState?.getBoolean(RESTORE_KEY) == true
            created = savedInstanceState?.getBoolean(CREATED_KEY) == true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (enableNetworkCheck) {
            viewLifecycleOwner.lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    mainViewModel.isNetworkAvailable.collectLatest { online ->
                        if (online != null) {
                            if (online) {
                                if (!lastIsOnlineState) {
                                    shouldRestore = if (isResumed) {
                                        if (isInitialized) {
                                            onNetworkRestored()
                                        } else {
                                            init()
                                        }
                                        false
                                    } else {
                                        true
                                    }
                                }
                            } else {
                                if (isInitialized) {
                                    onNetworkLost()
                                }
                            }
                            lastIsOnlineState = online
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reauthorizationLaunched = false
        if (enableNetworkCheck) {
            if (!isInitialized) {
                if (created || lastIsOnlineState || initializeWithoutNetwork) {
                    init()
                }
            } else if (shouldRestore && lastIsOnlineState) {
                onNetworkRestored()
                shouldRestore = false
            }
        } else if (initializeOfflineOncePerView) {
            // Offline screens also register collectors and listeners for the view's lifetime.
            if (!isInitialized) init()
        } else {
            initialize()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        isInitialized = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (enableNetworkCheck) {
            outState.putBoolean(LAST_KEY, lastIsOnlineState)
            outState.putBoolean(RESTORE_KEY, shouldRestore)
            outState.putBoolean(CREATED_KEY, created)
        }
    }

    private fun init() {
        logViewInitialization()
        initialize()
        isInitialized = true
        created = true
    }

    private fun logViewInitialization() {
        if (BuildConfig.DEBUG) {
            Log.d("XtraUiLifecycle", "event=initialize screen=${javaClass.simpleName} view=${System.identityHashCode(view)}")
        }
    }
}
