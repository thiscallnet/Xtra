package com.github.andreyasadchy.xtra.ui.chat

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.content.ContextCompat.getSystemService
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.imageLoader
import coil3.load
import coil3.request.error
import coil3.request.placeholder
import com.google.android.material.tabs.TabLayout
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.target
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.DialogChatMessageClickBinding
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage as V2ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.ui.chat.MessageClickedViewModel.Companion.MessageClickedViewModelFactory
import com.github.andreyasadchy.xtra.ui.main.MainActivity
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.getAlertDialogBuilder
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.time.Instant

private const val MODERATOR_ROLE_MAX_AGE_MS = 60_000L
private const val MODERATOR_REASON_MAX_LENGTH = 500

/** The outer sheet scrolls, so give the inner list a finite viewport even on an unbounded measure. */
class ChatHistoryLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val history by lazy { findViewById<RecyclerView>(R.id.recyclerView) }

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        if (child === history) {
            val maxDp = (resources.configuration.screenHeightDp * 0.44f).coerceIn(120f, 400f)
            val limit = (maxDp * resources.displayMetrics.density).toInt()
            child.measure(
                getChildMeasureSpec(widthSpec, paddingLeft + paddingRight + widthUsed, child.layoutParams.width),
                MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST),
            )
        } else {
            super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
        }
    }
}

class MessageClickedDialog : BottomSheetDialogFragment() {

    interface OnButtonClickListener {
        fun onCreateMessageClickedChatAdapter(): MessageClickedChatAdapter?
        fun onInitialMessageClickedChatMessage(): ChatMessage? = null
        fun onReplyClicked(replyId: String?, userLogin: String?, userName: String?, message: String?)
        fun onCopyMessageClicked(message: String)
        fun onViewProfileClicked(id: String?, login: String?, name: String?, channelImage: String?)
        fun onTranslateMessageClicked(chatMessage: ChatMessage, languageTag: String?)
        fun onWhisperClicked(userLogin: String, webRecipient: User?)
        fun onCurrentChatViewerRole(): kotlinx.coroutines.flow.StateFlow<ChatViewerRoleSnapshot>? = null
        fun onRequestCurrentChatViewerRoleVerification(force: Boolean = false) {}
        suspend fun onModeratorAction(request: ChatModeratorActionRequest): ChatModeratorActionResult =
            ChatModeratorActionResult.Failure("Moderator actions are unavailable in this chat.")
    }

    companion object {
        private const val KEY_MESSAGING = "messaging"
        private const val KEY_CHANNEL_ID = "channelId"
        private const val KEY_CHANNEL_LOGIN = "channelLogin"
        private data class SavedUserCard(
            val user: User,
            val targetKey: String,
            val viewerId: String?,
        )
        private val savedUsers = mutableListOf<SavedUserCard>()
        private var selectedLanguage: String? = null

        fun newInstance(messagingEnabled: Boolean, channelId: String?, channelLogin: String?): MessageClickedDialog {
            return MessageClickedDialog().apply {
                arguments = Bundle().apply {
                    putBoolean(KEY_MESSAGING, messagingEnabled)
                    putString(KEY_CHANNEL_ID, channelId)
                    putString(KEY_CHANNEL_LOGIN, channelLogin)
                }
            }
        }
    }

    private var _binding: DialogChatMessageClickBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MessageClickedViewModel by viewModels { MessageClickedViewModelFactory }

    private lateinit var listener: OnButtonClickListener
    var adapter: MessageClickedChatAdapter? = null
    private val badgeAdapter = UserCardBadgeAdapter()
    private var userCardUser: User? = null
    private var followRequestInFlight = false
    private var moderatorActionInFlight = false
    private var currentChatViewerRole = ChatViewerRoleSnapshot()

    override fun onAttach(context: Context) {
        super.onAttach(context)
        listener = parentFragment as OnButtonClickListener
    }

    private var initialMessage: ChatMessage? = null
    private var initialCard: SavedUserCard? = null

    private fun prepareUser(selectedMessage: ChatMessage): SavedUserCard? {
        if (selectedMessage.userId == null && selectedMessage.userLogin == null) return null
        val targetId = requireArguments().getString(KEY_CHANNEL_ID)
        val targetLogin = requireArguments().getString(KEY_CHANNEL_LOGIN)
        val targetKey = messageClickedChannelCacheKey(targetId, targetLogin)
        val viewerId = currentViewerId()
        val cachedUser = if (targetKey != null && selectedMessage.userId != null) {
            synchronized(savedUsers) {
                savedUsers.find {
                    it.user.id == selectedMessage.userId &&
                        it.targetKey == targetKey &&
                        it.viewerId == viewerId
                }
            }
        } else {
            null
        }

        if (cachedUser == null) {
            viewModel.loadUser(
                channelId = selectedMessage.userId,
                channelLogin = selectedMessage.userLogin,
                targetId = targetId,
                targetLogin = targetLogin,
                networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext(), true),
                helixHeaders = TwitchApiHelper.getHelixHeaders(requireContext()),
                isSubscribedHint = selectedMessage.badges.orEmpty().any {
                    it.setId.equals("subscriber", ignoreCase = true)
                },
            )
        }
        return cachedUser
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        // Start the lookup before inflating the sheet. History is already available locally.
        initialMessage = listener.onInitialMessageClickedChatMessage()
        initialCard = initialMessage?.let(::prepareUser)
        _binding = DialogChatMessageClickBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val behavior = BottomSheetBehavior.from(view.parent as View)
        behavior.skipCollapsed = true
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        val initialSelectedMessage = initialMessage
        with(binding) {
            cardTabs.addTab(cardTabs.newTab().setText(R.string.settings_chat_messages))
            cardTabs.addTab(cardTabs.newTab().setText(R.string.account_profile_section))
            cardTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    val messages = tab.position == 0
                    historyPanel.isVisible = messages
                    buttonLayout.isVisible = messages
                    cardDetails.isVisible = !messages
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
            badgesRecyclerView.apply {
                layoutManager = GridLayoutManager(requireContext(), 6)
                adapter = badgeAdapter
                itemAnimator = null
                isNestedScrollingEnabled = false
            }
            recyclerView.let {
                it.itemAnimator = null
                it.layoutManager = LinearLayoutManager(context).apply { stackFromEnd = true }
                it.setOnTouchListener(object : View.OnTouchListener {
                    override fun onTouch(v: View, event: MotionEvent): Boolean {
                        when (event.action) {
                            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> behavior.isDraggable = false
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> behavior.isDraggable = true
                        }
                        return false
                    }
                })
            }
            initialSelectedMessage?.let(::showSelectedMessage)
            showMessageHistory(initialSelectedMessage)
            if (requireContext().prefs().getBoolean(C.DEBUG_CHAT_FULL_MSG, false)) {
                copyFullMsg.visibility = View.VISIBLE
            }
        }
        val roleFlow = listener.onCurrentChatViewerRole()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (roleFlow != null) {
                    roleFlow.collectLatest { roleSnapshot ->
                            currentChatViewerRole = roleSnapshot
                            userCardUser?.let(::renderUserActions)
                        }
                }
            }
        }
        listener.onRequestCurrentChatViewerRoleVerification()
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.followResult.collectLatest { result ->
                    result?.let(::handleFollowResult)
                }
            }
        }
    }

    private fun sizeHistory(count: Int) {
        val views = _binding ?: return
        views.historyHeader.isVisible = count > 1 && !views.cardTabs.isVisible
        views.messageSelectionHint.isVisible = count > 0
        views.cardTabs.getTabAt(0)?.text = getString(R.string.settings_chat_messages) + " ($count)"
        views.historyCount.text = count.toString()
    }

    private fun showMessageHistory(initialSelectedMessage: ChatMessage?) {
        val currentBinding = _binding ?: return
        val historyAdapter = listener.onCreateMessageClickedChatAdapter()
        adapter = historyAdapter
        currentBinding.recyclerView.adapter = historyAdapter
        currentBinding.recyclerView.isVisible = historyAdapter != null
        val currentAdapter = historyAdapter ?: return
        sizeHistory(currentAdapter.itemCount)

        currentAdapter.messageClickListener = { selectedMessage, previousSelectedMessage ->
            updateButtons(selectedMessage)
            previousSelectedMessage?.let { previous ->
                synchronized(currentAdapter.messages) {
                    currentAdapter.messages.indexOfFirst { message ->
                        if (!previous.id.isNullOrBlank()) message.id == previous.id else message === previous
                    }.takeIf { it != -1 }
                }?.let(currentAdapter::notifyItemChanged)
            }
        }

        currentAdapter.selectedMessage?.let { selectedMessage ->
            val selectedPosition = synchronized(currentAdapter.messages) {
                currentAdapter.messages.indexOfFirst { message ->
                    if (!selectedMessage.id.isNullOrBlank()) message.id == selectedMessage.id
                    else message === selectedMessage
                }.takeIf { it != -1 }
            }
            selectedPosition?.let(currentBinding.recyclerView::scrollToPosition)
            if (initialSelectedMessage == null) showSelectedMessage(selectedMessage)
        }
    }

    private fun showSelectedMessage(selectedMessage: ChatMessage) {
        updateButtons(selectedMessage)
        if (selectedMessage.userId == null && selectedMessage.userLogin == null) return

        val targetId = requireArguments().getString(KEY_CHANNEL_ID)
        val targetLogin = requireArguments().getString(KEY_CHANNEL_LOGIN)
        val cachedUser = if (initialMessage != null) initialCard else prepareUser(selectedMessage)
        if (cachedUser != null) {
            userCardUser = cachedUser.user
            updateUserLayout(cachedUser.user, followDataLoaded = true)
        } else {
            previewUserFromMessage(selectedMessage)?.let { previewUser ->
                userCardUser = previewUser
                updateUserLayout(previewUser, isLoading = true)
            }
            binding.userDetailsProgress.isVisible = true
            viewLifecycleOwner.lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.user.collectLatest { result ->
                        val (user, error) = result ?: return@collectLatest
                        val currentBinding = _binding ?: return@collectLatest
                        currentBinding.userDetailsProgress.isVisible = false
                        if (user != null) {
                            userCardUser = user
                            replaceSavedUser(user, targetId, targetLogin, currentViewerId())
                            updateUserLayout(user, followDataLoaded = true)
                            viewModel.user.value = Pair(null, false)
                        } else if (error == true) {
                            userCardUser?.let { updateUserLayout(it) }
                            currentBinding.viewProfile.isVisible = true
                        }
                    }
                }
            }
        }

        binding.viewProfile.setOnClickListener {
            listener.onViewProfileClicked(
                selectedMessage.userId,
                selectedMessage.userLogin,
                selectedMessage.userName,
                null,
            )
            dismiss()
        }
    }

    private fun previewUserFromMessage(message: ChatMessage): User? {
        if (message.userId.isNullOrBlank() && message.userLogin.isNullOrBlank() && message.userName.isNullOrBlank()) {
            return null
        }
        return User(
            id = message.userId,
            login = message.userLogin,
            name = message.userName,
            isSubscribed = message.badges.orEmpty().any {
                it.setId.equals("subscriber", ignoreCase = true)
            },
        )
    }

    private fun updateButtons(chatMessage: ChatMessage?) {
        with(binding) {
            // Keep the sheet stable while the user clears or changes the action target.
            for (button in listOf(reply, copyMessage, copyClip, copyFullMsg, translateMessage, translateMessageSelectLanguage)) {
                button.isEnabled = chatMessage != null
                if (chatMessage == null) button.setOnClickListener(null)
            }
            if (chatMessage == null) return
            reply.isVisible = false
            copyMessage.isVisible = false
            if (requireArguments().getBoolean(KEY_MESSAGING) && (!chatMessage.userId.isNullOrBlank() || !chatMessage.userLogin.isNullOrBlank())) {
                if (!chatMessage.id.isNullOrBlank()) {
                    reply.visibility = View.VISIBLE
                    reply.setOnClickListener {
                        listener.onReplyClicked(chatMessage.id, chatMessage.userLogin, chatMessage.cardReplyName(userCardUser), chatMessage.message)
                        dismiss()
                    }
                } else {
                    reply.visibility = View.GONE
                }
                if (!chatMessage.message.isNullOrBlank() &&
                    requireContext().prefs().getBoolean(C.CHAT_SHOW_INSERT_BUTTON, true)
                ) {
                    copyMessage.visibility = View.VISIBLE
                    copyMessage.setOnClickListener {
                        listener.onCopyMessageClicked(chatMessage.message)
                        dismiss()
                    }
                } else {
                    copyMessage.visibility = View.GONE
                }
            }
            val clipboard = getSystemService(requireContext(), ClipboardManager::class.java)
            copyClip.isVisible = !chatMessage.message.isNullOrBlank()
            copyClip.setOnClickListener {
                clipboard?.setPrimaryClip(ClipData.newPlainText("label", chatMessage.message))
                dismiss()
            }
            copyFullMsg.setOnClickListener {
                clipboard?.setPrimaryClip(ClipData.newPlainText("label", chatMessage.fullMsg))
                dismiss()
            }
            if (requireContext().prefs().getBoolean(C.CHAT_TRANSLATE, false) && (chatMessage.message != null || chatMessage.systemMsg != null) && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a") {
                translateMessage.visibility = View.VISIBLE
                translateMessage.setOnClickListener {
                    listener.onTranslateMessageClicked(chatMessage, null)
                }
                translateMessageSelectLanguage.visibility = View.VISIBLE
                translateMessageSelectLanguage.setOnClickListener {
                    val languages = TranslateLanguage.getAllLanguages()
                    val names = languages.map { Locale.forLanguageTag(it).displayName }.toTypedArray()
                    requireContext().getAlertDialogBuilder()
                        .setSingleChoiceItems(names, languages.indexOf(selectedLanguage)) { _, which ->
                            languages.getOrNull(which)?.let { language ->
                                selectedLanguage = language
                            }
                        }
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            selectedLanguage?.let {
                                listener.onTranslateMessageClicked(chatMessage, it)
                            }
                        }
                        .setNegativeButton(getString(android.R.string.cancel), null)
                        .show()
                }
            } else {
                translateMessage.visibility = View.GONE
                translateMessageSelectLanguage.visibility = View.GONE
            }
        }
    }

    private fun updateUserLayout(
        user: User,
        followDataLoaded: Boolean = false,
        isLoading: Boolean = false,
    ) {
        with(binding) {
            userLayout.isVisible = true
            userCover.load(user.bannerImageURL?.takeIf { it.isNotBlank() } ?: R.drawable.profile_landscape) {
                placeholder(R.drawable.profile_landscape)
                error(R.drawable.profile_landscape)
            }
            userDetailsProgress.isVisible = isLoading
            viewProfile.isVisible = false

            user.profileImage?.let { imageUrl ->
                userImage.isVisible = true
                userImage.contentDescription = user.name?.let {
                    requireContext().getString(R.string.player_open_channel, it)
                }
                requireContext().imageLoader.enqueue(
                    ImageRequest.Builder(requireContext())
                        .data(imageUrl)
                        .apply {
                            if (requireContext().prefs().getBoolean(C.UI_ROUND_USER_IMAGE, true)) {
                                transformations(CircleCropTransformation())
                            }
                        }
                        .crossfade(false)
                        .target(userImage)
                        .build(),
                )
                userImage.setOnClickListener {
                    listener.onViewProfileClicked(user.id, user.login, user.name, imageUrl)
                    dismiss()
                }
            } ?: run {
                userImage.isVisible = isLoading
                userImage.contentDescription = null
                userImage.setOnClickListener(null)
            }

            val displayName = when (requireContext().prefs().getString(C.UI_NAME_DISPLAY, "0")) {
                "2" -> user.login ?: user.name
                else -> user.name ?: user.login
            }
            userName.isVisible = !displayName.isNullOrBlank()
            userName.text = displayName
            userName.setOnClickListener {
                listener.onViewProfileClicked(user.id, user.login, user.name, user.profileImage)
                dismiss()
            }

            val login = user.login?.takeIf { !it.equals(displayName, true) }
            userLogin.isVisible = !login.isNullOrBlank()
            userLogin.text = login?.let { "@$it" }

            val preferences = requireContext().prefs()
            formatTwitchDate(user.createdAt)
                ?.takeIf { preferences.getBoolean(C.UI_USER_CARD_SHOW_ACCOUNT_CREATED, true) }
                ?.let { date ->
                    userCreated.isVisible = true
                    userCreated.text = getString(R.string.user_card_created, date)
                } ?: run {
                    userCreated.isVisible = false
                }

            val roleLabels = buildList {
                if (user.type.equals("staff", ignoreCase = true)) {
                    add(getString(R.string.user_staff))
                }
                when (user.broadcasterType?.lowercase(Locale.ROOT)) {
                    "partner" -> add(getString(R.string.user_partner))
                    "affiliate" -> add(getString(R.string.user_affiliate))
                }
            }
            userRole.isVisible = preferences.getBoolean(C.UI_USER_CARD_SHOW_ROLES, false) && roleLabels.isNotEmpty()
            userRole.text = roleLabels.joinToString(" · ")

            val showFollowedSince = preferences.getBoolean(C.UI_USER_CARD_SHOW_FOLLOWED_SINCE, true)
            val followedDate = formatTwitchDate(user.followedAt)
            userFollowed.isVisible = showFollowedSince && followedDate != null
            userFollowed.text = followedDate?.let { getString(R.string.user_card_following_since, it) }
            userFollowedUnavailable.isVisible = showFollowedSince && followDataLoaded && followedDate == null

            if (isLoading) {
                // Measure the usual detail rows now so the sheet stays anchored as data arrives.
                if (preferences.getBoolean(C.UI_USER_CARD_SHOW_ACCOUNT_CREATED, true)) userCreated.visibility = View.INVISIBLE
                if (showFollowedSince) userFollowedUnavailable.visibility = View.INVISIBLE
            }

            val months = user.subscriptionMonths ?: 0
            userSubscription.isVisible = preferences.getBoolean(C.UI_USER_CARD_SHOW_SUBSCRIPTION, true) && (months > 0 || user.isSubscribed)
            if (months > 0) {
                userSubscription.text = resources.getQuantityString(
                    if (user.isSubscribed) {
                        R.plurals.user_card_subscribed_months
                    } else {
                        R.plurals.user_card_previously_subbed_months
                    },
                    months,
                    months,
                )
            } else if (user.isSubscribed) {
                userSubscription.setText(R.string.user_card_subscribed)
            }

            formatTwitchDate(user.lastBroadcast)
                ?.takeIf { preferences.getBoolean(C.UI_USER_CARD_SHOW_LAST_BROADCAST, false) }
                ?.let { date ->
                    userLastBroadcast.isVisible = true
                    userLastBroadcast.text = getString(R.string.last_broadcast_date, date)
                } ?: run {
                    userLastBroadcast.isVisible = false
                }

            val badges = user.displayBadges
            badgesTitle.isVisible = badges.isNotEmpty()
            badgesRecyclerView.isVisible = badges.isNotEmpty()
            badgesHeader.isVisible = badges.isNotEmpty()
            viewAllBadges.isVisible = badges.size > UserCardBadgeAdapter.COLLAPSED_COUNT
            val hasDetails = badges.isNotEmpty() || userCreated.isVisible || userFollowed.isVisible ||
                userFollowedUnavailable.isVisible || userSubscription.isVisible || userLastBroadcast.isVisible
            if (!hasDetails) cardTabs.getTabAt(0)?.select()
            cardTabs.isVisible = hasDetails
            sizeHistory(adapter?.itemCount ?: 0)
            badgeAdapter.submitBadges(badges)
            updateBadgeToggleText(badges.size)
            viewAllBadges.setOnClickListener {
                badgeAdapter.toggleExpanded()
                updateBadgeToggleText(badges.size)
            }

            renderUserActions(user)
        }
    }

    private fun formatTwitchDate(value: String?): String? {
        return value
            ?.let(Instant::parseOrNull)
            ?.toEpochMilliseconds()
            ?.takeIf { it > 0L }
            ?.let { TwitchApiHelper.formatDate(requireContext(), it) }
    }

    private fun updateBadgeToggleText(total: Int) {
        binding.viewAllBadges.text = if (badgeAdapter.expanded) {
            getString(R.string.user_card_show_less)
        } else {
            getString(R.string.user_card_view_all, total)
        }
    }

    private fun renderUserActions(user: User) = with(binding) {
        userActionRow.isVisible = true

        val viewerId = requireContext().tokenPrefs().getString(C.USER_ID, null)
        val isOwnAccount = !viewerId.isNullOrBlank() && viewerId == user.id
        followButton.isVisible = !isOwnAccount
        followButton.text = if (user.viewerFollowsUser) {
            getString(R.string.user_card_unfollow)
        } else {
            getString(R.string.user_card_follow)
        }
        followButton.isEnabled = !followRequestInFlight &&
            (user.viewerFollowsUser || user.viewerCanFollowUser)
        followButton.setOnClickListener {
            if (!followRequestInFlight && !user.id.isNullOrBlank()) {
                followRequestInFlight = true
                followButton.isEnabled = false
                viewModel.toggleFollowUser(
                    user = user,
                    networkLibrary = requireContext().prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    gqlHeaders = TwitchApiHelper.getGQLHeaders(requireContext(), true),
                )
            }
        }

        // A web login uses the inbox. The /w command only works with a Helix token.
        val login = user.login
        val webSession = !viewerId.isNullOrBlank() &&
            !requireContext().tokenPrefs().getString(C.GQL_TOKEN_WEB, null).isNullOrBlank()
        val canWhisper = requireArguments().getBoolean(KEY_MESSAGING) && !isOwnAccount &&
            !login.isNullOrBlank() && if (webSession) !user.id.isNullOrBlank()
            else !TwitchApiHelper.getHelixHeaders(requireContext())[C.HEADER_TOKEN].isNullOrBlank()
        whisperButton.isVisible = canWhisper
        userActionRow.isVisible = followButton.isVisible || canWhisper
        whisperButton.setOnClickListener {
            if (canWhisper && login != null) {
                listener.onWhisperClicked(login, user.takeIf { webSession })
                dismiss()
            }
        }

        moderatorToolsButton.isVisible = canShowModeratorTools(user)
        moderatorToolsButton.setText(R.string.user_card_moderator_tools)
        val roleContextMatches = currentChatViewerRole.channelId == requireArguments().getString(KEY_CHANNEL_ID) &&
            currentChatViewerRole.channelLogin.equals(requireArguments().getString(KEY_CHANNEL_LOGIN), ignoreCase = true) &&
            currentChatViewerRole.viewerId == requireContext().tokenPrefs().getString(C.USER_ID, null) &&
            currentChatViewerRole.viewerLogin == requireContext().tokenPrefs().getString(C.USERNAME, null)
                ?.trim()?.lowercase(Locale.ROOT) && currentChatViewerRole.sessionGeneration > 0L
        moderatorToolsStatus.isVisible = requireArguments().getBoolean(KEY_MESSAGING) &&
            user.id?.isNotBlank() == true && user.login?.isNotBlank() == true && roleContextMatches &&
            currentChatViewerRole.role == ChatViewerRole.UNKNOWN &&
            (currentChatViewerRole.verificationFailed ||
                (currentChatViewerRole.verificationInProgress && !viewAllBadges.isVisible))
        moderatorToolsStatus.setText(
            if (currentChatViewerRole.verificationFailed) R.string.moderator_role_retry
            else R.string.moderator_role_checking,
        )
        moderatorToolsStatus.isClickable = currentChatViewerRole.verificationFailed
        moderatorToolsStatus.isFocusable = currentChatViewerRole.verificationFailed
        moderatorToolsStatus.setOnClickListener {
            if (currentChatViewerRole.verificationFailed) {
                listener.onRequestCurrentChatViewerRoleVerification(force = true)
            }
        }
        moderatorToolsButton.setOnClickListener {
            if (!canShowModeratorTools(user)) {
                moderatorToolsButton.isVisible = false
                return@setOnClickListener
            }
            showModeratorActionScaffold(user)
        }
    }

    private fun canShowModeratorTools(user: User): Boolean {
        if (!requireArguments().getBoolean(KEY_MESSAGING) ||
            user.id.isNullOrBlank() || user.login.isNullOrBlank()
        ) return false
        val channelId = requireArguments().getString(KEY_CHANNEL_ID)?.takeIf(String::isNotBlank) ?: return false
        val channelLogin = requireArguments().getString(KEY_CHANNEL_LOGIN)?.takeIf(String::isNotBlank) ?: return false
        val viewerId = requireContext().tokenPrefs().getString(C.USER_ID, null)?.takeIf(String::isNotBlank) ?: return false
        val viewerLogin = requireContext().tokenPrefs().getString(C.USERNAME, null)
            ?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return false
        if (TwitchApiHelper.getWebGQLHeaders(requireContext(), true)[C.HEADER_TOKEN].isNullOrBlank()) return false
        val observedAgeMs = System.currentTimeMillis() - currentChatViewerRole.observedAtMs
        return currentChatViewerRole.channelId == channelId &&
            currentChatViewerRole.channelLogin.equals(channelLogin, ignoreCase = true) &&
            currentChatViewerRole.viewerId == viewerId &&
            currentChatViewerRole.viewerLogin == viewerLogin && currentChatViewerRole.sessionGeneration > 0L &&
            observedAgeMs in 0..MODERATOR_ROLE_MAX_AGE_MS &&
            currentChatViewerRole.role in setOf(ChatViewerRole.MODERATOR, ChatViewerRole.BROADCASTER)
    }

    private fun showModeratorActionScaffold(user: User) {
        val actions = arrayOf(
            getString(R.string.moderator_action_timeout),
            getString(R.string.moderator_action_ban),
            getString(R.string.moderator_action_remove),
        )
        requireContext().getAlertDialogBuilder()
            .setTitle(R.string.moderator_tools_title)
            .setItems(actions) { _, which ->
                if (userCardUser?.id != user.id) {
                    showModeratorVerificationError()
                    return@setItems
                }
                when (which) {
                    0 -> showTimeoutDurations(user)
                    1 -> showModeratorActionConfirmation(user, ChatModeratorAction.BAN)
                    2 -> showModeratorActionConfirmation(user, ChatModeratorAction.REMOVE)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showTimeoutDurations(user: User) {
        val durations = resources.getStringArray(R.array.moderator_timeout_durations)
        requireContext().getAlertDialogBuilder()
            .setTitle(R.string.moderator_action_timeout_title)
            .setItems(durations) { _, index ->
                if (userCardUser?.id == user.id) {
                    showModeratorActionConfirmation(user, ChatModeratorAction.TIMEOUT, durations[index])
                } else {
                    showModeratorVerificationError()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showModeratorActionConfirmation(
        user: User,
        action: ChatModeratorAction,
        duration: String? = null,
    ) {
        val displayName = user.name?.takeIf(String::isNotBlank) ?: user.login.orEmpty()
        val (title, message) = when (action) {
            ChatModeratorAction.BAN -> R.string.moderator_action_confirm_ban_title to
                getString(R.string.moderator_action_confirm_ban_message, displayName)
            ChatModeratorAction.TIMEOUT -> R.string.moderator_action_confirm_timeout_title to
                getString(R.string.moderator_action_confirm_timeout_message, displayName, duration.orEmpty())
            ChatModeratorAction.REMOVE -> R.string.moderator_action_confirm_remove_title to
                getString(R.string.moderator_action_confirm_remove_message, displayName)
        }
        val reasonInput = if (action == ChatModeratorAction.REMOVE) null else EditText(requireContext()).apply {
            hint = getString(R.string.moderator_action_reason_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(MODERATOR_REASON_MAX_LENGTH))
            maxLines = 3
        }
        val builder = requireContext().getAlertDialogBuilder()
            .setTitle(title)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val request = ChatModeratorActionRequest(
                    action = action,
                    targetId = user.id.orEmpty(),
                    targetLogin = user.login.orEmpty(),
                    duration = duration,
                    reason = reasonInput?.text?.toString()?.trim()?.takeIf(String::isNotEmpty),
                )
                dispatchModeratorAction(user, request)
            }
        if (reasonInput != null) {
            val container = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                val padding = (resources.displayMetrics.density * 24).toInt()
                setPadding(padding, 0, padding, 0)
                addView(android.widget.TextView(context).apply {
                    text = message
                })
                addView(reasonInput)
            }
            builder.setView(container)
        } else {
            builder.setMessage(message)
        }
        builder.show()
    }

    private fun dispatchModeratorAction(user: User, request: ChatModeratorActionRequest) {
        if (moderatorActionInFlight || userCardUser?.id != request.targetId || user.id != request.targetId) {
            showModeratorVerificationError()
            return
        }
        moderatorActionInFlight = true
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val currentUser = userCardUser
                if (currentUser == null || currentUser.id != request.targetId) {
                    showModeratorVerificationError()
                    return@launch
                }
                when (val result = listener.onModeratorAction(request)) {
                    ChatModeratorActionResult.Success ->
                        chatNotice(binding.root, R.string.moderator_action_success, Snackbar.LENGTH_LONG).show()
                    is ChatModeratorActionResult.Failure ->
                        chatNotice(
                            binding.root,
                            getString(R.string.moderator_action_failed, result.message),
                            Snackbar.LENGTH_LONG,
                        ).show()
                }
            } finally {
                moderatorActionInFlight = false
            }
        }
    }

    private fun showModeratorVerificationError() {
        if (_binding != null) {
            chatNotice(binding.root, R.string.moderator_action_could_not_verify, Snackbar.LENGTH_LONG).show()
        }
    }
    private fun handleFollowResult(result: MessageClickedViewModel.FollowResult) {
        if (result.userId.isBlank() || result.userId != userCardUser?.id) {
            viewModel.followResult.value = null
            return
        }
        followRequestInFlight = false
        val errorMessage = result.errorMessage
        if (result.failed) {
            chatNotice(
                binding.root,
                errorMessage ?: getString(R.string.user_card_follow_failed),
                Snackbar.LENGTH_LONG,
            ).show()
            userCardUser?.let(::renderUserActions)
        } else {
            userCardUser?.let { currentUser ->
                val updatedUser = currentUser.withViewerFollowState(result.isFollowing)
                userCardUser = updatedUser
                replaceSavedUser(
                    updatedUser,
                    requireArguments().getString(KEY_CHANNEL_ID),
                    requireArguments().getString(KEY_CHANNEL_LOGIN),
                    currentViewerId(),
                )
                renderUserActions(updatedUser)
            }
        }
        viewModel.followResult.value = null
    }

    private fun User.withViewerFollowState(isFollowing: Boolean): User {
        return User(
            id = id,
            login = login,
            name = name,
            profileImageURL = profileImageURL,
            type = type,
            broadcasterType = broadcasterType,
            createdAt = createdAt,
            followerCount = followerCount,
            bannerImageURL = bannerImageURL,
            lastBroadcast = lastBroadcast,
            isLive = isLive,
            followedAt = followedAt,
            accountFollow = accountFollow,
            localFollow = localFollow,
            displayBadges = displayBadges,
            subscriptionMonths = subscriptionMonths,
            isSubscribed = isSubscribed,
            viewerFollowsUser = isFollowing,
            viewerCanFollowUser = viewerCanFollowUser,
        )
    }

    private fun currentViewerId(): String? {
        return requireContext().tokenPrefs().getString(C.USER_ID, null)
    }

    private fun replaceSavedUser(user: User, targetId: String?, targetLogin: String?, viewerId: String?) {
        val targetKey = messageClickedChannelCacheKey(targetId, targetLogin) ?: return
        synchronized(savedUsers) {
            savedUsers.removeAll {
                it.user.id == user.id && it.targetKey == targetKey && it.viewerId == viewerId
            }
            if (savedUsers.size >= 64) savedUsers.removeAt(0)
            savedUsers.add(SavedUserCard(user, targetKey, viewerId))
        }
    }

    fun updateUserMessages(userId: String) {
        adapter?.let { adapter ->
            synchronized(adapter.messages) {
                adapter.messages.mapIndexedNotNull { index, message ->
                    if (message.userId != null && message.userId == userId) {
                        index
                    } else null
                }
            }.forEach {
                adapter.notifyItemChanged(it)
            }
        }
    }

    private var lastHistory: List<V2ChatMessage>? = null
    private var lastRows: List<ChatRowUiModel>? = null

    fun updateHistory(
        messages: List<V2ChatMessage>,
        rows: List<ChatRowUiModel>,
        toLegacy: (V2ChatMessage) -> ChatMessage,
    ) {
        val ids = messages.mapTo(HashSet()) { it.id }
        val visibleRows = rows.filter { it.id in ids }
        // Recompiled assets and moderation can change a row without replacing its source.
        if (messages == lastHistory && visibleRows == lastRows) return
        lastHistory = messages
        lastRows = visibleRows
        updateV2Messages(messages.map(toLegacy), visibleRows)
    }

    fun updateV2Messages(messages: List<ChatMessage>, rows: List<ChatRowUiModel>) {
        val current = adapter ?: return
        val previousCount = current.itemCount
        current.updateV2Messages(messages, rows)
        if (current.itemCount != previousCount) sizeHistory(current.itemCount)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        lastHistory = null
        lastRows = null
        _binding = null
    }
}

internal fun ChatMessage.cardReplyName(profile: User?): String? =
    userName?.takeIf { it.isNotBlank() }
        ?: profile?.takeIf { matchesCardOwner(it.id, it.login) }?.name?.takeIf { it.isNotBlank() }

internal fun messageClickedChannelCacheKey(targetId: String?, targetLogin: String?): String? {
    return targetId?.trim()?.takeIf { it.isNotEmpty() }?.let { "id:$it" }
        ?: targetLogin?.trim()?.takeIf { it.isNotEmpty() }?.let { "login:${it.lowercase(Locale.ROOT)}" }
}




