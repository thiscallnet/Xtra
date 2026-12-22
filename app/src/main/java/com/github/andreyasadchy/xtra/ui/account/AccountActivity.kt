package com.github.andreyasadchy.xtra.ui.account

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.imageLoader
import coil3.load
import coil3.request.error
import coil3.request.placeholder
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.databinding.ActivityAccountBinding
import com.github.andreyasadchy.xtra.databinding.ItemAccountBlockedUserBinding
import com.github.andreyasadchy.xtra.databinding.ItemAccountSettingBinding
import com.github.andreyasadchy.xtra.model.helix.game.Game
import com.github.andreyasadchy.xtra.model.helix.channel.ChannelInformation
import com.github.andreyasadchy.xtra.model.helix.chat.ChatSettings
import com.github.andreyasadchy.xtra.model.helix.user.BlockedUser
import com.github.andreyasadchy.xtra.model.helix.user.User
import com.github.andreyasadchy.xtra.repository.auth.AuthHealth
import com.github.andreyasadchy.xtra.ui.login.TwitchWebLoginActivity
import com.github.andreyasadchy.xtra.ui.appearance.ActivityBackgroundController
import com.github.andreyasadchy.xtra.ui.appearance.AppearanceRepository
import com.github.andreyasadchy.xtra.ui.appearance.makeBackdropAwareChrome
import com.github.andreyasadchy.xtra.ui.settings.ColorPickerDialog
import com.github.andreyasadchy.xtra.ui.settings.parsePickerColor
import com.github.andreyasadchy.xtra.ui.tv.TvFocusHelper
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.applyAppOrientation
import com.github.andreyasadchy.xtra.util.applyTheme
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import androidx.appcompat.widget.TooltipCompat

class AccountActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAccountBinding
    private lateinit var appBackgroundController: ActivityBackgroundController
    private val viewModel: AccountViewModel by viewModels()
    private val authSessionMaintainer by lazy { (application as XtraApp).xtraModule.authSessionMaintainer }
    private var page = PAGE_MAIN
    private var categoryDialog: androidx.appcompat.app.AlertDialog? = null
    private var categoryResultsContainer: LinearLayout? = null
    private var lastActionMessage: String? = null
    private var lastActionError: String? = null
    private var blockedUsersRequested = false
    private var blockedUsersQuery = ""
    private var blockedUsersSource: List<BlockedUser>? = null
    private var blockedRows = emptyList<BlockedRow>()

    private class BlockedRow(val user: BlockedUser) {
        private val displayName = user.displayName?.lowercase()
        private val login = user.login?.lowercase()
        var item: ItemAccountBlockedUserBinding? = null

        fun matches(query: String) = query.isEmpty() ||
            displayName?.contains(query) == true || login?.contains(query) == true
    }
    private var logoutPending = false
    private var authHealth = AuthHealth.UNKNOWN
    private var selectedSection = R.id.profileTab
    private var coverUrl: String? = null
    private var avatarUrl: String? = null
    private var avatarInitialized = false
    private var lastProfileRowsKey: ProfileRowsKey? = null
    private var lastDetailsRowsKey: DetailsRowsKey? = null
    private var lastChannelRowsKey: ChannelRowsKey? = null
    private var lastPrivacyRowsKey: Boolean? = null
    private var lastAccountRowsKey: AccountRowsKey? = null

    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (logoutPending) {
            logoutPending = false
            if (result.resultCode == RESULT_OK) {
                setResult(RESULT_OK)
                finish()
            } else {
                viewModel.refresh()
            }
            return@registerForActivityResult
        }
        if (result.resultCode == RESULT_OK) {
            blockedUsersRequested = false
            viewModel.refresh()
        } else {
            viewModel.refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent.getStringExtra(EXTRA_PAGE) ?: PAGE_MAIN
        selectedSection = savedInstanceState?.getInt("account_section", R.id.profileTab) ?: R.id.profileTab
        applyTheme()
        binding = ActivityAccountBinding.inflate(layoutInflater)
        setContentView(binding.root)
        appBackgroundController = ActivityBackgroundController(
            root = binding.root,
            image = binding.appBackgroundImage,
            scrim = binding.appBackgroundScrim,
            repository = AppearanceRepository(this),
        )
        makeBackdropAwareChrome(binding.root)
        applyAppOrientation()
        setupWindowInsets()
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.menu.add(R.string.account_refresh).apply {
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)
            setOnMenuItemClickListener {
                viewModel.refresh()
                true
            }
        }
        if (page == PAGE_MAIN) binding.toolbar.menu.add(R.string.account_share_channel).setOnMenuItemClickListener {
            shareChannel()
            true
        }
        binding.viewChannel.setOnClickListener { openOwnProfile() }
        binding.retryAccount.setOnClickListener { viewModel.refresh() }
        binding.accountProgress.isIndeterminate = true
        binding.sectionChips.check(selectedSection)
        binding.sectionChips.setOnCheckedStateChangeListener { _, checked ->
            selectedSection = checked.firstOrNull() ?: R.id.profileTab
            showSelectedSection()
        }
        binding.blockedUsersSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                blockedUsersQuery = s?.toString().orEmpty()
                renderBlockedUsers(viewModel.uiState.value)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        configurePage()
        showSelectedSection()
        render(viewModel.uiState.value)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collectLatest(::render)
                }
                launch {
                    viewModel.categoryResults.collectLatest(::renderCategoryResults)
                }
                launch {
                    authSessionMaintainer.authHealth.collectLatest { health ->
                        authHealth = health
                        render(viewModel.uiState.value)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (::appBackgroundController.isInitialized) appBackgroundController.start()
    }

    override fun onStop() {
        appBackgroundController.stop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("account_section", selectedSection)
        super.onSaveInstanceState(outState)
    }

    private fun showSelectedSection() {
        binding.sectionNavigation.isVisible = page == PAGE_MAIN
        binding.profileSection.isVisible = selectedSection == R.id.profileTab
        binding.detailsSection.isVisible = selectedSection == R.id.profileTab
        binding.channelSection.isVisible = selectedSection == R.id.channelTab
        binding.privacySection.isVisible = selectedSection == R.id.privacyTab
        binding.accountSection.isVisible = selectedSection == R.id.accountTab
        scrollSelectedSectionIntoView()
    }

    private fun scrollSelectedSectionIntoView() {
        if (page != PAGE_MAIN) return
        val navigation = binding.sectionNavigation
        val tab = binding.sectionChips.findViewById<View>(selectedSection) ?: return
        navigation.post {
            val tabLeft = binding.sectionChips.left + tab.left
            val tabRight = tabLeft + tab.width
            val viewportLeft = navigation.scrollX + navigation.paddingLeft
            val viewportRight = navigation.scrollX + navigation.width - navigation.paddingRight
            when {
                tabLeft < viewportLeft -> navigation.smoothScrollTo(tabLeft - navigation.paddingLeft, 0)
                tabRight > viewportRight -> navigation.smoothScrollTo(
                    tabRight - navigation.width + navigation.paddingRight,
                    0,
                )
            }
        }
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.root.updatePadding(left = insets.left, right = insets.right)
            binding.toolbar.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = insets.top
            }
            binding.scrollView.updatePadding(bottom = 16.dp() + insets.bottom)
            windowInsets
        }
    }

    private fun configurePage() {
        when (page) {
            PAGE_CHAT_SETTINGS -> {
                binding.toolbar.setTitle(R.string.account_chat_settings_title)
                binding.headerCard.isGone = true
                binding.errorText.isGone = true
                binding.accountMain.isGone = true
                binding.chatSettingsPage.isVisible = true
                binding.blockedUsersPage.isGone = true
            }
            PAGE_BLOCKED_USERS -> {
                binding.toolbar.setTitle(R.string.account_blocked_users_title)
                binding.headerCard.isGone = true
                binding.errorText.isGone = true
                binding.accountMain.isGone = true
                binding.chatSettingsPage.isGone = true
                binding.blockedUsersPage.isVisible = true
            }
            else -> {
                binding.toolbar.setTitle(R.string.account_hub_title)
                binding.headerCard.isGone = true
                binding.accountMain.isGone = true
                binding.chatSettingsPage.isGone = true
                binding.blockedUsersPage.isGone = true
            }
        }
    }

    private fun render(state: AccountUiState) {
        val awaitingProfileCache = page == PAGE_MAIN && !state.cacheLoaded
        if (page == PAGE_MAIN) {
            binding.headerCard.isVisible = state.cacheLoaded
            binding.accountMain.isVisible = state.cacheLoaded
        }
        renderHeader(state.user, state.profileDetails?.takeIf { it.userId == state.user?.id })
        renderAuthHealth(state)
        binding.progressBar.isVisible = awaitingProfileCache || (state.loading && state.user == null)
        binding.errorText.isVisible = page == PAGE_MAIN && !state.error.isNullOrBlank()
        binding.errorText.text = state.error
        binding.retryAccount.isVisible = binding.errorText.isVisible && !state.loading
        binding.accountProgress.isVisible = state.saving || (!awaitingProfileCache && state.loading && state.user == null)
        binding.accountProgress.contentDescription = getString(if (state.saving) R.string.account_saved_status else R.string.account_details_loading)

        when (page) {
            PAGE_CHAT_SETTINGS -> renderChatSettings(state)
            PAGE_BLOCKED_USERS -> renderBlockedUsers(state)
            else -> if (!awaitingProfileCache) renderMain(state)
        }

        if (state.actionMessage == null) lastActionMessage = null
        if (state.actionError == null) lastActionError = null
        if (state.actionMessage != null && state.actionMessage != lastActionMessage) {
            lastActionMessage = state.actionMessage
            Toast.makeText(this, state.actionMessage, Toast.LENGTH_SHORT).show()
            viewModel.consumeActionMessage()
        }
        if (state.actionError != null && state.actionError != lastActionError) {
            lastActionError = state.actionError
            Toast.makeText(this, state.actionError, Toast.LENGTH_LONG).show()
            viewModel.consumeActionMessage()
        }

        if (page == PAGE_BLOCKED_USERS && !state.loading && !blockedUsersRequested) {
            blockedUsersRequested = true
            viewModel.loadBlockedUsers(reset = true)
        }
    }

    private fun renderAuthHealth(state: AccountUiState) {
        val spec = when {
            authHealth == AuthHealth.REAUTH_REQUIRED -> AuthHealthCardSpec(
                title = R.string.auth_health_reauth_title,
                message = R.string.auth_health_reauth_message,
                action = R.string.auth_health_reconnect,
                reauthorize = true,
            )
            else -> null
        }
        binding.authHealthCard.isVisible = page == PAGE_MAIN && spec != null
        if (page != PAGE_MAIN || spec == null) return
        binding.authHealthTitle.setText(spec.title)
        binding.authHealthMessage.setText(spec.message)
        binding.authHealthAction.setText(spec.action)
        binding.authHealthAction.setOnClickListener {
            if (spec.reauthorize) {
                loginLauncher.launch(
                    Intent(this, TwitchWebLoginActivity::class.java)
                        .putExtra(TwitchWebLoginActivity.EXTRA_REAUTHORIZE, true),
                )
            } else {
                openManageOnTwitch()
            }
        }
    }

    private fun renderHeader(user: User?, details: AccountProfileDetails?) {
        val login = user?.login?.takeIf { it.isNotBlank() }
            ?: tokenPrefs().getString(C.USERNAME, null)
        val displayName = user?.displayName?.takeIf { it.isNotBlank() } ?: login
        binding.displayName.text = displayName ?: getString(R.string.account_hub_title)
        binding.login.text = login?.let { "@$it" }.orEmpty()
        binding.broadcasterBadge.apply {
            val badge = if (details?.staff == true) getString(R.string.account_staff) else when (details?.broadcasterType ?: user?.broadcasterType?.lowercase()) {
                "affiliate" -> getString(R.string.account_affiliate)
                "partner" -> getString(R.string.account_partner)
                else -> null
            }
            text = badge
            isVisible = badge != null
        }
        binding.profileMetrics.isVisible = details?.followers != null || details?.following != null
        binding.followersMetric.text = details?.followers?.let { NumberFormat.getIntegerInstance().format(it) } ?: "—"
        binding.followingMetric.text = details?.following?.let { NumberFormat.getIntegerInstance().format(it) } ?: "—"
        binding.viewChannel.isEnabled = user?.id != null || !login.isNullOrBlank()
        val cover = user?.offlineImageUrl?.takeIf { it.isNotBlank() }
        if (cover != coverUrl) {
            coverUrl = cover
            binding.profileCover.load(cover ?: R.drawable.profile_landscape) {
                placeholder(R.drawable.profile_landscape)
                error(R.drawable.profile_landscape)
            }
        }
        val imageUrl = TwitchApiHelper.getProfileImage(user?.profileImageURL)
            ?: tokenPrefs().getString(C.PROFILE_IMAGE_URL, null)
        if (avatarInitialized && imageUrl == avatarUrl) return
        avatarInitialized = true
        avatarUrl = imageUrl
        binding.avatar.setImageDrawable(ContextCompat.getDrawable(this, R.drawable.baseline_person_black_24))
        if (imageUrl.isNullOrBlank()) {
            return
        } else {
            imageLoader.enqueue(
                ImageRequest.Builder(this)
                    .data(imageUrl)
                    .transformations(CircleCropTransformation())
                    .target(binding.avatar)
                    .build(),
            )
        }
    }

    private fun renderMain(state: AccountUiState) {
        val profileKey = ProfileRowsKey(
            userId = state.user?.id,
            description = state.user?.description,
            canEditBio = state.capabilities.editBio,
            canEditChatColor = state.capabilities.editChatColor,
            chatColor = state.chatColor,
            chatColorLoadError = state.chatColorLoadError,
        )
        if (profileKey != lastProfileRowsKey) {
            lastProfileRowsKey = profileKey
            binding.profileRows.removeAllViews()
            val canEditBio = state.capabilities.editBio
            addSettingRow(
                binding.profileRows,
                getString(R.string.account_bio),
                state.user?.description?.takeIf { it.isNotBlank() } ?: getString(R.string.account_not_set),
                onClick = if (canEditBio) ({ showBioEditor(state.user?.description.orEmpty()) }) else ({ reconnectFor(R.string.account_bio) }),
            )
            addSettingRow(
                binding.profileRows,
                getString(R.string.account_chat_color),
                when {
                    !state.capabilities.editChatColor -> getString(R.string.account_reconnect_to_enable)
                    state.chatColorLoadError != null -> getString(R.string.account_load_failed)
                    else -> state.chatColor ?: getString(R.string.account_not_set)
                },
                color = state.chatColor,
                onClick = when {
                    !state.capabilities.editChatColor -> ({ reconnectFor(R.string.account_chat_color) })
                    state.chatColorLoadError != null -> ({ viewModel.refresh() })
                    else -> ({ showChatColorDialog(state.chatColor) })
                },
            )
        }

        val detailsKey = DetailsRowsKey(
            userId = state.user?.id,
            userCreatedAt = state.user?.createdAt,
            profileDetails = state.profileDetails?.takeIf { it.userId == state.user?.id },
            profileDetailsLoading = state.profileDetails == null && state.profileDetailsLoading,
            profileDetailsError = state.profileDetails == null && state.profileDetailsError,
            benefits = state.benefits?.takeIf { it.userId == state.user?.id },
        )
        if (detailsKey != lastDetailsRowsKey) {
            lastDetailsRowsKey = detailsKey
            renderProfileDetails(state)
        }

        val channelKey = ChannelRowsKey(
            canEditChannel = state.capabilities.editChannel,
            canEditTags = state.capabilities.editChannelTags,
            canEditChatSettings = state.capabilities.editChatSettings,
            channel = state.channel,
            channelLoadError = state.channelLoadError,
            chatSettings = state.chatSettings,
            chatSettingsLoadError = state.chatSettingsLoadError,
        )
        if (channelKey != lastChannelRowsKey) {
            lastChannelRowsKey = channelKey
            binding.channelRows.removeAllViews()
            val channelAvailable = state.capabilities.editChannel && state.channel != null && state.channelLoadError == null
            val editableChannel = state.channel?.takeIf { channelAvailable }
            val channelValue = { value: String? ->
                when {
                    editableChannel != null -> value?.takeIf { it.isNotBlank() } ?: getString(R.string.account_not_set)
                    state.capabilities.editChannel -> getString(R.string.account_load_failed)
                    else -> getString(R.string.account_reconnect_to_enable)
                }
            }
            val channelUnavailableClick = if (state.capabilities.editChannel) {
                { viewModel.refresh() }
            } else {
                { reconnectFor(R.string.account_channel_section) }
            }
            val tagsEditable = state.capabilities.editChannelTags
            addSettingRow(
                binding.channelRows,
                getString(R.string.account_stream_title),
                channelValue(state.channel?.title),
                onClick = if (editableChannel != null) ({ showTextEditor(R.string.account_stream_title, editableChannel.title.orEmpty(), 140) { viewModel.updateChannel(title = it) } }) else channelUnavailableClick,
            )
            addSettingRow(
                binding.channelRows,
                getString(R.string.account_category),
                channelValue(state.channel?.gameName),
                onClick = if (editableChannel != null) ({ showCategoryDialog(editableChannel.gameName) }) else channelUnavailableClick,
            )
            addSettingRow(
                binding.channelRows,
                getString(R.string.account_language),
                if (editableChannel != null) languageLabel(editableChannel.language) else channelValue(null),
                onClick = if (editableChannel != null) ({ showLanguageDialog(editableChannel.language) }) else channelUnavailableClick,
            )
            addSettingRow(
                binding.channelRows,
                getString(R.string.account_tags),
                if (editableChannel != null) {
                    editableChannel.tags.joinToString(", ").takeUnless { it.isNullOrBlank() } ?: getString(R.string.account_not_set)
                } else {
                    channelValue(null)
                },
                enabled = true,
                onClick = when {
                    editableChannel != null && tagsEditable -> ({ showTextEditor(R.string.account_tags, editableChannel.tags.joinToString(", "), 260) { updateTags(it) } })
                    editableChannel != null -> ({ openManageOnTwitch() })
                    else -> channelUnavailableClick
                },
            )
            val chatEnabled = state.capabilities.editChatSettings && state.chatSettings != null && state.chatSettingsLoadError == null
            val chatSettingsClick = when {
                chatEnabled -> ({ openPage(PAGE_CHAT_SETTINGS) })
                state.capabilities.editChatSettings -> ({ viewModel.refresh() })
                else -> ({ reconnectFor(R.string.account_chat_settings) })
            }
            addSettingRow(
                binding.channelRows,
                getString(R.string.account_chat_settings),
                if (chatEnabled) chatSettingsSummary(state) else if (state.capabilities.editChatSettings) getString(R.string.account_load_failed) else getString(R.string.account_reconnect_to_enable),
                onClick = chatSettingsClick,
            )
        }

        val privacyKey = state.capabilities.readBlockedUsers
        if (privacyKey != lastPrivacyRowsKey) {
            lastPrivacyRowsKey = privacyKey
            binding.privacyRows.removeAllViews()
            val blockedEnabled = state.capabilities.readBlockedUsers
            addSettingRow(
                binding.privacyRows,
                getString(R.string.account_blocked_users),
                if (blockedEnabled) getString(R.string.account_manage_blocked_users) else getString(R.string.account_reconnect_to_enable),
                onClick = if (blockedEnabled) ({ openPage(PAGE_BLOCKED_USERS) }) else ({ reconnectFor(R.string.account_blocked_users) }),
            )
            addSettingRow(binding.privacyRows, getString(R.string.account_security), getString(R.string.account_security_hint),
                onClick = { openTwitchPage("https://www.twitch.tv/settings/security") })
            addSettingRow(binding.privacyRows, getString(R.string.account_connections), getString(R.string.account_connections_hint),
                onClick = { openTwitchPage("https://www.twitch.tv/settings/connections") })
        }

        val benefits = state.benefits?.takeIf { it.userId == state.user?.id }
        val accountKey = AccountRowsKey(
            userId = state.user?.id,
            benefits = benefits,
            benefitsLoading = state.benefits == null && state.benefitsLoading,
            benefitsError = state.benefits == null && state.benefitsError,
        )
        if (accountKey != lastAccountRowsKey) {
            lastAccountRowsKey = accountKey
            binding.accountRows.removeAllViews()
            addSettingRow(binding.accountRows, getString(R.string.account_subscriptions), getString(R.string.account_subscriptions_hint),
                onClick = { openTwitchPage("https://www.twitch.tv/subscriptions") })
            if (state.benefitsError && state.benefits == null) {
                addSettingRow(binding.accountRows, getString(R.string.account_benefits_retry), "",
                    onClick = { viewModel.refreshBenefits() })
            } else if (state.benefitsLoading && state.benefits == null) {
                addSettingRow(binding.accountRows, getString(R.string.account_benefits_loading), "")
            }
            benefits?.let { benefits ->
                benefits.prime?.let {
                    addSettingRow(binding.accountRows, getString(R.string.account_prime),
                        getString(if (it) R.string.account_benefit_active else R.string.account_benefit_inactive),
                        onClick = { openTwitchPage("https://gaming.amazon.com/") })
                }
                benefits.turbo?.let {
                    addSettingRow(binding.accountRows, getString(R.string.account_turbo),
                        getString(if (it) R.string.account_benefit_active else R.string.account_benefit_inactive),
                        onClick = { openTwitchPage("https://www.twitch.tv/turbo") })
                }
            }

            addSettingRow(
                binding.accountRows,
                getString(R.string.drops),
                getString(R.string.drops_progress_title),
                onClick = { openDrops() },
            )
            addSettingRow(binding.accountRows, getString(R.string.account_inventory), getString(R.string.account_inventory_hint),
                onClick = { openTwitchPage("https://www.twitch.tv/drops/inventory") })
            addSettingRow(
                binding.accountRows,
                getString(R.string.account_manage_on_twitch),
                getString(R.string.account_open_twitch),
                onClick = { openManageOnTwitch() },
            )
            addSettingRow(
                binding.accountRows,
                getString(R.string.log_out),
                "",
                onClick = { confirmLogout() },
            )
        }
    }

    private fun renderProfileDetails(state: AccountUiState) {
        binding.detailsRows.removeAllViews()
        val details = state.profileDetails?.takeIf { it.userId == state.user?.id }
        if (state.profileDetailsError && details == null) {
            addSettingRow(binding.detailsRows, getString(R.string.account_details_error), "",
                onClick = { viewModel.refreshProfileDetails() })
        } else if (state.profileDetailsLoading && details == null) {
            addSettingRow(binding.detailsRows, getString(R.string.account_details_loading), "")
        }
        val createdAt = details?.createdAt ?: state.user?.createdAt
        createdAt?.let { addSettingRow(binding.detailsRows, getString(R.string.account_joined), formatProfileDate(it)) }
        details?.let {
            val numbers = NumberFormat.getIntegerInstance()
            addSettingRow(binding.detailsRows, getString(R.string.account_live_status),
                if (it.live) it.liveViewers?.let { count -> getString(R.string.account_live_viewers, numbers.format(count)) }
                    ?: getString(R.string.account_live_label) else getString(R.string.account_offline_status),
                onClick = { openOwnProfile() })
            addSettingRow(binding.detailsRows, getString(R.string.account_last_broadcast),
                it.lastBroadcast?.let(::formatProfileDate) ?: getString(R.string.account_never_broadcast))
            if (!it.teamName.isNullOrBlank()) {
                addSettingRow(binding.detailsRows, getString(R.string.account_team), it.teamName,
                    onClick = it.teamLogin?.let { team -> { openTwitchPage("https://www.twitch.tv/team/${android.net.Uri.encode(team)}") } })
            }
            it.socialLinks.forEach { (title, url) ->
                addSettingRow(binding.detailsRows, title, url, onClick = { openTwitchPage(url) })
            }
        }
        state.user?.id?.let { id ->
            addSettingRow(binding.detailsRows, getString(R.string.account_user_id), id, onClick = { copyAccountId(id) })
        }
        state.benefits?.takeIf { it.userId == state.user?.id }?.let { benefits ->
            benefits.selectedBadge?.let {
                addSettingRow(binding.detailsRows, getString(R.string.account_selected_badge), it)
            }
            if (benefits.availableBadges.isNotEmpty()) {
                addSettingRow(binding.detailsRows, getString(R.string.account_available_badges), benefits.availableBadges.joinToString(", "))
            }
        }
    }

    private fun formatProfileDate(value: String): String = runCatching {
        DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .withLocale(Locale.getDefault()).withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    }.getOrDefault(value)

    private fun copyAccountId(id: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.account_user_id), id))
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.account_id_copied, Toast.LENGTH_SHORT).show()
    }

    private fun shareChannel() {
        val login = viewModel.uiState.value.user?.login ?: tokenPrefs().getString(C.USERNAME, null) ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "https://www.twitch.tv/${android.net.Uri.encode(login)}")
        }, getString(R.string.account_share_channel)))
    }

    private fun renderChatSettings(state: AccountUiState) {
        binding.chatSettingsRows.removeAllViews()
        val settings = state.chatSettings?.takeIf { state.chatSettingsLoadError == null } ?: run {
            addSettingRow(
                binding.chatSettingsRows,
                getString(R.string.account_chat_settings),
                if (state.capabilities.editChatSettings) getString(R.string.account_load_failed) else getString(R.string.account_reconnect_to_enable),
                onClick = if (state.capabilities.editChatSettings) ({ viewModel.refresh() }) else ({ reconnectFor(R.string.account_chat_settings) }),
            )
            return
        }
        val enabled = state.capabilities.editChatSettings
        addToggleRow(
            getString(R.string.account_followers_only),
            settings.followerMode,
            enabled,
        ) { viewModel.updateChatSettings(followers = it) }
        addSettingRow(
            binding.chatSettingsRows,
            getString(R.string.account_follower_duration),
            formatFollowerDuration(settings.followerModeDuration),
            enabled = enabled && settings.followerMode,
            onClick = { showDurationEditor(R.string.account_follower_duration, settings.followerModeDuration ?: 0, false) },
        )
        addToggleRow(
            getString(R.string.account_slow_mode),
            settings.slowMode,
            enabled,
        ) { viewModel.updateChatSettings(slow = it) }
        addSettingRow(
            binding.chatSettingsRows,
            getString(R.string.account_slow_interval),
            getString(R.string.account_seconds, settings.slowModeWaitTime ?: 30),
            enabled = enabled && settings.slowMode,
            onClick = { showDurationEditor(R.string.account_slow_interval, settings.slowModeWaitTime ?: 30, true) },
        )
        addToggleRow(
            getString(R.string.account_subscribers_only),
            settings.subscriberMode,
            enabled,
        ) { viewModel.updateChatSettings(subs = it) }
        addToggleRow(
            getString(R.string.account_emote_only),
            settings.emoteMode,
            enabled,
        ) { viewModel.updateChatSettings(emote = it) }
        addToggleRow(
            getString(R.string.account_unique_chat),
            settings.uniqueChatMode,
            enabled,
        ) { viewModel.updateChatSettings(unique = it) }
    }

    private fun addToggleRow(
        label: String,
        checked: Boolean,
        enabled: Boolean,
        onChanged: (Boolean) -> Unit,
    ) {
        val row = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            minimumHeight = 56.dp()
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(16.dp(), 4.dp(), 12.dp(), 4.dp())
        }
        val labelView = TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(MaterialColors.getColor(this, android.R.attr.textColorPrimary, Color.WHITE))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val switch = MaterialSwitch(this).apply {
            isChecked = checked
            isEnabled = enabled
            contentDescription = label
        }
        switch.setOnCheckedChangeListener { _, value ->
            if (enabled) onChanged(value)
        }
        row.addView(labelView)
        row.addView(switch)
        binding.chatSettingsRows.addView(row)
    }

    private fun renderBlockedUsers(state: AccountUiState) {
        if (blockedUsersSource !== state.blockedUsers) {
            binding.blockedUsersRows.removeAllViews()
            blockedUsersSource = state.blockedUsers
            blockedRows = state.blockedUsers.map(::BlockedRow)
        }
        val query = blockedUsersQuery.trim().lowercase()
        var childIndex = 0
        var lastVisible: ItemAccountBlockedUserBinding? = null
        for (row in blockedRows) {
            val visible = row.matches(query)
            val item = row.item ?: if (visible) {
                ItemAccountBlockedUserBinding.inflate(layoutInflater, binding.blockedUsersRows, false).also {
                    row.item = it
                    bindBlockedUser(it, row.user)
                    binding.blockedUsersRows.addView(it.root, childIndex)
                }
            } else continue
            childIndex++
            item.root.isVisible = visible
            if (visible) {
                item.unblock.isVisible = state.capabilities.manageBlockedUsers
                lastVisible?.divider?.isVisible = true
                lastVisible = item
            }
        }
        lastVisible?.divider?.isGone = true
        binding.blockedUsersProgress.isVisible = state.blockedUsersLoading
        val loadError = state.blockedUsersLoadError
        binding.blockedUsersEmpty.text = loadError ?: if (query.isBlank()) {
            getString(R.string.account_blocked_users_empty)
        } else {
            getString(R.string.account_blocked_users_no_match)
        }
        binding.blockedUsersEmpty.isVisible = !state.blockedUsersLoading &&
            (loadError != null || (lastVisible == null && state.error.isNullOrBlank()))
        binding.loadMoreBlockedUsers.text = getString(
            if (loadError != null) R.string.account_retry else R.string.account_load_more,
        )
        binding.loadMoreBlockedUsers.isVisible = !state.blockedUsersLoading &&
            (loadError != null || state.blockedUsersCursor != null)
        binding.loadMoreBlockedUsers.setOnClickListener {
            viewModel.loadBlockedUsers(reset = loadError != null)
        }
    }

    private fun bindBlockedUser(binding: ItemAccountBlockedUserBinding, user: BlockedUser) {
        binding.displayName.text = user.displayName ?: user.login ?: getString(R.string.account_unknown_user)
        binding.login.text = user.login?.let { "@$it" }.orEmpty()
        binding.unblock.setOnClickListener { viewModel.unblockUser(user) }
    }

    private fun addSettingRow(
        container: LinearLayout,
        label: String,
        value: String,
        color: String? = null,
        enabled: Boolean = true,
        onClick: (() -> Unit)? = null,
    ) {
        val row = ItemAccountSettingBinding.inflate(LayoutInflater.from(this), container, false)
        row.label.text = label
        row.value.text = value
        row.value.isGone = value.isBlank()
        row.root.isEnabled = enabled
        row.root.alpha = if (enabled) 1f else 0.55f
        row.root.isClickable = onClick != null
        row.root.isFocusable = onClick != null
        if (row.root.isFocusable) TvFocusHelper.install(row.root, focusedScale = 1.02f)
        row.arrow.isVisible = onClick != null
        if (label == getString(R.string.log_out)) row.label.setTextColor(MaterialColors.getColor(row.root, androidx.appcompat.R.attr.colorError))
        color?.let { parseColor(it) }?.let { parsed ->
            row.colorSwatch.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(parsed)
            }
            row.colorSwatch.isVisible = true
        }
        row.root.setOnClickListener { if (enabled) onClick?.invoke() }
        TooltipCompat.setTooltipText(row.root, value.takeIf { it.isNotBlank() })
        container.addView(row.root)
    }

    private fun showBioEditor(current: String) {
        showTextEditor(R.string.account_bio, current, 300) { viewModel.updateBio(it) }
    }

    private fun dialogContent(view: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24.dp(), 8.dp(), 24.dp(), 8.dp())
        addView(view)
    }

    private fun showTextEditor(title: Int, current: String, maxLength: Int, onSave: (String) -> Unit) {
        val inputLayout = TextInputLayout(this).apply {
            hint = getString(title)
            isCounterEnabled = true
            counterMaxLength = maxLength
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val input = TextInputEditText(this).apply {
            setText(current)
            setSelection(text?.length ?: 0)
            filters = arrayOf(InputFilter.LengthFilter(maxLength))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = if (title == R.string.account_bio) 3 else 1
            maxLines = if (title == R.string.account_bio) 6 else 3
        }
        inputLayout.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(dialogContent(inputLayout))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> onSave(input.text?.toString().orEmpty()) }
            .show()
    }

    private fun showChatColorDialog(current: String?) {
        val options = TWITCH_CHAT_COLOR_OPTIONS
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        options.forEach { option ->
            val row = TextView(this).apply {
                text = "●  ${option.name}  ${option.hex}"
                textSize = 16f
                setTextColor(Color.parseColor(option.hex))
                setPadding(8.dp(), 12.dp(), 8.dp(), 12.dp())
                contentDescription = option.name
                setOnClickListener {
                    dialog.dismiss()
                    viewModel.updateChatColor(option.apiValue)
                }
            }
            list.addView(row)
        }
        val custom = MaterialButton(this).apply {
            text = getString(R.string.account_custom_color)
            setOnClickListener {
                dialog.dismiss()
                showCustomColorEditor(current)
            }
        }
        list.addView(custom)
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.account_chat_color)
            .setView(dialogContent(ScrollView(this).apply { addView(list) }))
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    private fun showCustomColorEditor(current: String?) {
        val defaultColor = Color.parseColor("#9146FF")
        ColorPickerDialog.show(
            this,
            getString(R.string.account_custom_color),
            current?.let { parsePickerColor(it, allowAlpha = false) } ?: defaultColor,
            defaultColor,
            false,
            { value ->
                viewModel.updateChatColor(value)
                true
            },
        )
    }

    private fun showCategoryDialog(current: String?) {
        val searchLayout = TextInputLayout(this).apply {
            hint = getString(R.string.account_search_categories)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val input = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(current.orEmpty())
            setSelection(text?.length ?: 0)
        }
        searchLayout.addView(input)
        val resultList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        categoryResultsContainer = resultList
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(searchLayout)
            addView(ScrollView(this@AccountActivity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 320.dp())
                addView(resultList)
            })
        }
        categoryDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.account_category)
            .setView(dialogContent(content))
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        categoryDialog?.setOnDismissListener {
            categoryResultsContainer = null
            categoryDialog = null
        }
        var searchJob: Job? = null
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    delay(250)
                    viewModel.searchCategories(s?.toString().orEmpty())
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        categoryDialog?.show()
    }

    private fun renderCategoryResults(games: List<Game>) {
        val container = categoryResultsContainer ?: return
        container.removeAllViews()
        games.forEach { game ->
            val id = game.id ?: return@forEach
            TextView(this).apply {
                text = game.name.orEmpty()
                textSize = 16f
                setPadding(8.dp(), 12.dp(), 8.dp(), 12.dp())
                setOnClickListener {
                    categoryDialog?.dismiss()
                    viewModel.updateChannel(gameId = id, gameName = game.name)
                }
            }.also(container::addView)
        }
    }

    private fun showLanguageDialog(current: String?) {
        val normalizedCurrent = current?.trim()?.lowercase(Locale.ROOT)
        val languages = SUPPORTED_LANGUAGE_CODES.map { code ->
            LanguageOption(code, languageLabel(code))
        }.toMutableList().apply {
            if (!normalizedCurrent.isNullOrBlank() && none { it.code == normalizedCurrent }) {
                add(0, LanguageOption(normalizedCurrent, getString(R.string.account_language_current, normalizedCurrent)))
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.account_language)
            .setSingleChoiceItems(
                languages.map { it.label }.toTypedArray(),
                languages.indexOfFirst { it.code == normalizedCurrent },
            ) { dialog, which ->
                viewModel.updateChannel(language = languages[which].code)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDurationEditor(title: Int, current: Int, slow: Boolean) {
        val inputLayout = TextInputLayout(this).apply { hint = getString(title) }
        val input = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(current.toString())
            setSelectAllOnFocus(true)
        }
        inputLayout.addView(input)
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(dialogContent(inputLayout))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text?.toString()?.toIntOrNull() ?: return@setPositiveButton
                if (slow) {
                    viewModel.updateChatSettings(slow = true, slowDuration = value)
                } else {
                    viewModel.updateChatSettings(followers = true, followersDuration = value)
                }
            }
            .show()
    }

    private fun updateTags(text: String) {
        val tags = text.split(',', '\n').map(String::trim).filter(String::isNotBlank)
        viewModel.updateChannel(tags = tags)
    }

    private fun openPage(target: String) {
        startActivity(Intent(this, AccountActivity::class.java).putExtra(EXTRA_PAGE, target))
    }

    private fun openOwnProfile() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.INTENT_OPEN_OWN_PROFILE
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
        )
        finish()
    }

    private fun openDrops() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.INTENT_OPEN_DROPS
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
        )
        finish()
    }

    private fun reconnectFor(feature: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.account_reconnect_title)
            .setMessage(getString(R.string.account_reconnect_feature_message, getString(feature)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.account_reconnect) { _, _ ->
                loginLauncher.launch(
                    Intent(this, TwitchWebLoginActivity::class.java)
                        .putExtra(TwitchWebLoginActivity.EXTRA_REAUTHORIZE, true),
                )
            }
            .show()
    }

    private fun confirmLogout() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_logout_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.log_out) { _, _ ->
                logoutPending = true
                loginLauncher.launch(
                    Intent(this, TwitchWebLoginActivity::class.java)
                        .putExtra(TwitchWebLoginActivity.EXTRA_LOGOUT, true),
                )
            }
            .show()
    }

    private fun openManageOnTwitch() {
        openTwitchPage("https://dashboard.twitch.tv/settings/channel")
    }

    private fun openTwitchPage(url: String) {
        val uri = url.toUri()
        if (uri.scheme !in listOf("https", "http") || uri.host.isNullOrBlank()) {
            Toast.makeText(this, R.string.account_link_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.onFailure {
            Toast.makeText(this, R.string.no_browser_found, Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatFollowerDuration(minutes: Int?): String = when {
        minutes == null || minutes == 0 -> getString(R.string.account_all_followers)
        else -> getString(R.string.account_minutes, minutes)
    }

    private fun chatSettingsSummary(state: AccountUiState): String {
        val settings = state.chatSettings ?: return getString(R.string.account_not_set)
        return listOfNotNull(
            if (settings.followerMode) getString(R.string.account_followers_only) else null,
            if (settings.slowMode) getString(R.string.account_slow_mode) else null,
            if (settings.subscriberMode) getString(R.string.account_subscribers_only) else null,
        ).ifEmpty { listOf(getString(R.string.account_chat_open)) }.joinToString(", ")
    }

    private fun languageLabel(code: String?): String {
        val normalized = code?.trim()?.lowercase(Locale.ROOT)
        return when (normalized) {
            "en" -> getString(R.string.account_language_english)
            "es" -> getString(R.string.account_language_spanish)
            "de" -> getString(R.string.account_language_german)
            "fr" -> getString(R.string.account_language_french)
            "pt" -> getString(R.string.account_language_portuguese)
            "ru" -> getString(R.string.account_language_russian)
            "ja" -> getString(R.string.account_language_japanese)
            "ko" -> getString(R.string.account_language_korean)
            "zh" -> getString(R.string.account_language_chinese)
            "other" -> getString(R.string.account_language_other)
            null, "" -> getString(R.string.account_not_set)
            else -> Locale.forLanguageTag(normalized).getDisplayLanguage(Locale.getDefault()).takeIf { it.isNotBlank() } ?: normalized
        }
    }

    private fun parseColor(value: String): Int? = runCatching { Color.parseColor(value) }.getOrNull()

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private data class AuthHealthCardSpec(
        val title: Int,
        val message: Int,
        val action: Int,
        val reauthorize: Boolean,
    )

    private data class ProfileRowsKey(
        val userId: String?,
        val description: String?,
        val canEditBio: Boolean,
        val canEditChatColor: Boolean,
        val chatColor: String?,
        val chatColorLoadError: String?,
    )

    private data class DetailsRowsKey(
        val userId: String?,
        val userCreatedAt: String?,
        val profileDetails: AccountProfileDetails?,
        val profileDetailsLoading: Boolean,
        val profileDetailsError: Boolean,
        val benefits: AccountBenefits?,
    )

    private data class ChannelRowsKey(
        val canEditChannel: Boolean,
        val canEditTags: Boolean,
        val canEditChatSettings: Boolean,
        val channel: ChannelInformation?,
        val channelLoadError: String?,
        val chatSettings: ChatSettings?,
        val chatSettingsLoadError: String?,
    )

    private data class AccountRowsKey(
        val userId: String?,
        val benefits: AccountBenefits?,
        val benefitsLoading: Boolean,
        val benefitsError: Boolean,
    )

    companion object {
        const val EXTRA_PAGE = "account_page"
        const val PAGE_MAIN = "main"
        const val PAGE_CHAT_SETTINGS = "chat_settings"
        const val PAGE_BLOCKED_USERS = "blocked_users"

        private data class LanguageOption(val code: String, val label: String)

        private val SUPPORTED_LANGUAGE_CODES = listOf(
            "ar", "bg", "cs", "da", "de", "el", "en", "es", "fi", "fr", "hu", "it",
            "ja", "ko", "nl", "no", "pl", "pt", "ro", "ru", "sk", "sv", "th", "tr",
            "vi", "zh", "other",
        )
    }
}
