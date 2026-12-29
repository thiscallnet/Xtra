package com.github.andreyasadchy.xtra.ui.main

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavOptions
import androidx.navigation.Navigator
import androidx.navigation.fragment.FragmentNavigator
import androidx.navigation.ui.R as NavigationUiR
import com.github.andreyasadchy.xtra.R

/**
 * Fragment navigator used by the main screen.
 *
 * The stock navigator replaces the host's fragment on every destination change. That is a poor fit
 * for the six long-lived bottom tabs: replacing a tab destroys its entire view hierarchy and makes
 * the next click synchronously rebuild nested pagers and shelves. Keep those fragments attached and
 * switch them with hide/show instead. Detail destinations are removed when navigation moves past
 * them so a long browsing session does not retain every detail view; the parent tab remains alive.
 */
@Navigator.Name("fragment")
class KeepStateFragmentNavigator(
    private val appContext: Context,
    private val fragmentManager: FragmentManager,
    private val hostContainerId: Int,
) : FragmentNavigator(appContext, fragmentManager, hostContainerId) {

    var onNavigationTransactionCommitted: ((destinationId: Int?) -> Unit)? = null
    var onAsyncTransactionSettled: (() -> Unit)? = null

    private val entryFragments = mutableMapOf<String, Fragment>()
    private val pendingFragments = mutableMapOf<String, Fragment>()
    private val preservedFragments = mutableMapOf<Int, Fragment>()
    private val lastUsedTabAt = mutableMapOf<Int, Long>()
    private val destinationByTag = mutableMapOf<String, Int>()
    private var usageSequence = 0L
    private var hiddenTabTrimPending = false
    private var pendingAsyncTransactions = 0
    private var bottomRootSelectionDestinationId: Int? = null
    private var outgoingTab: Fragment? = null
    private var bottomRootSelectionMutationCount = 0
    private var bottomRootSelectionFinalDestinationId: Int? = null

    private val lowRam = appContext.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true

    private val tabDestinationIds = setOf(
        R.id.rootGamesFragment,
        R.id.rootDiscoverFragment,
        R.id.rootTopFragment,
        R.id.followPagerFragment,
        R.id.savedPagerFragment,
        R.id.statisticsFragment,
        R.id.dropsFragment,
    )

    fun beginBottomRootSelection(destinationId: Int): Boolean {
        val blocked = !isTabDestination(destinationId) ||
            bottomRootSelectionDestinationId != null ||
            fragmentManager.isStateSaved ||
            fragmentManager.isDestroyed ||
            hiddenTabTrimPending ||
            pendingAsyncTransactions != 0 ||
            pendingFragments.isNotEmpty()
        if (blocked) {
            return false
        }

        preservedFragments[destinationId]?.takeIf { !it.isAdded && !isPending(it) }?.let { stale ->
            preservedFragments.remove(destinationId)
            lastUsedTabAt.remove(destinationId)
            forget(stale)
        }
        outgoingTab = fragmentManager.primaryNavigationFragment
        bottomRootSelectionDestinationId = destinationId
        bottomRootSelectionMutationCount = 0
        bottomRootSelectionFinalDestinationId = null
        return true
    }

    internal fun navigateToBottomRoot(controller: NavController, destinationId: Int) {
        // Search is opened over a tab. Saving it together with that tab makes
        // restoreState reopen Search when the user explicitly selects the tab.
        if (controller.currentDestination?.id == R.id.searchPagerFragment &&
            controller.previousBackStackEntry?.destination?.id in tabDestinationIds
        ) {
            controller.popBackStack()
            if (controller.currentDestination?.id == destinationId) return
        }
        val options = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setRestoreState(true)
            .setEnterAnim(NavigationUiR.animator.nav_default_enter_anim)
            .setExitAnim(NavigationUiR.animator.nav_default_exit_anim)
            .setPopEnterAnim(NavigationUiR.animator.nav_default_pop_enter_anim)
            .setPopExitAnim(NavigationUiR.animator.nav_default_pop_exit_anim)
            .setPopUpTo(controller.graph.findStartDestination().id, false, true)
            .build()
        controller.navigate(destinationId, null, options)
    }

    fun endBottomRootSelection(navControllerDestinationId: Int?): Boolean {
        val requestedRootId = bottomRootSelectionDestinationId ?: return false
        val backStack = state.backStack.value
        val activeRootId = backStack.asReversed()
            .firstOrNull { isTabDestination(it.destination.id) }
            ?.destination
            ?.id
        val finalEntry = backStack.lastOrNull()
        val finalFragment = finalEntry?.let(::findFragment)
        val visibleFragments = fragmentManager.fragments.filter { it.isAdded && !it.isHidden }
        val committed = bottomRootSelectionMutationCount > 0 &&
            activeRootId == requestedRootId &&
            finalEntry != null &&
            finalEntry.destination.id == bottomRootSelectionFinalDestinationId &&
            finalEntry.destination.id == navControllerDestinationId &&
            finalFragment?.isAdded == true &&
            !finalFragment.isHidden &&
            fragmentManager.primaryNavigationFragment === finalFragment &&
            visibleFragments == listOf(finalFragment) &&
            pendingAsyncTransactions == 0 &&
            pendingFragments.isEmpty() &&
            !hiddenTabTrimPending &&
            !fragmentManager.isStateSaved
        outgoingTab = null
        bottomRootSelectionDestinationId = null
        bottomRootSelectionMutationCount = 0
        bottomRootSelectionFinalDestinationId = null
        return committed
    }

    private val isBottomRootSelectionActive: Boolean
        get() = bottomRootSelectionDestinationId != null

    private fun commitAsynchronously(transaction: FragmentTransaction, onCommitted: () -> Unit) {
        pendingAsyncTransactions++
        transaction.runOnCommit {
            pendingAsyncTransactions--
            onCommitted()
            onAsyncTransactionSettled?.invoke()
        }
        try {
            transaction.commit()
        } catch (exception: RuntimeException) {
            pendingAsyncTransactions--
            throw exception
        }
    }

    private fun completeTransitionsIntroducedAfter(previous: Set<NavBackStackEntry>) {
        (state.transitionsInProgress.value - previous).forEach(state::markTransitionComplete)
    }

    private fun recordBottomRootSelectionMutation() {
        if (!isBottomRootSelectionActive) return
        bottomRootSelectionMutationCount++
        bottomRootSelectionFinalDestinationId = state.backStack.value.lastOrNull()?.destination?.id
    }

    override fun navigate(
        entries: List<NavBackStackEntry>,
        navOptions: NavOptions?,
        navigatorExtras: Navigator.Extras?,
    ) {
        if (fragmentManager.isStateSaved || entries.isEmpty()) {
            if (fragmentManager.isStateSaved) {
                Log.i(TAG, "Ignoring navigate() because FragmentManager has already saved state")
            }
            return
        }

        val currentEntry = state.backStack.value.lastOrNull()
        var outgoing = currentEntry?.let(::findFragment)
            ?: fragmentManager.primaryNavigationFragment
        val transaction = fragmentManager.beginTransaction().setReorderingAllowed(true)
        val outgoingDestinationId = currentEntry?.destination?.id
        var transactionOutgoingDestinationId = outgoingDestinationId
        // The loop already hides or removes the outgoing fragment. Don't enqueue
        // a second lifecycle change for it during the final visibility sweep.
        val handled = mutableSetOf<Fragment>()
        val createdInThisNavigation = mutableSetOf<Fragment>()
        val addedInThisTransaction = mutableSetOf<Fragment>()

        entries.forEach { entry ->
            val destinationId = entry.destination.id
            val fragment = findFragment(entry) ?: createFragment(entry).also {
                registerNewFragment(entry, it)
                createdInThisNavigation += it
            }

            if (outgoing != null && outgoing !== fragment) {
                handled += outgoing
                if (transactionOutgoingDestinationId == R.id.searchPagerFragment) {
                    // Search is scoped to this back-stack entry, never to the bottom tab.
                    // Release its views but keep the query, pager state and result models for Back.
                    transaction.hide(outgoing)
                    transaction.setMaxLifecycle(outgoing, Lifecycle.State.CREATED)
                } else if (transactionOutgoingDestinationId != null && isTabDestination(transactionOutgoingDestinationId)) {
                    transaction.hide(outgoing)
                    transaction.setMaxLifecycle(outgoing, hiddenState(outgoing, transactionOutgoingDestinationId))
                } else {
                    // A restored stack can create several detail pages in this transaction.
                    // Only its last page should remain attached, including newly added pages
                    // that FragmentManager.fragments cannot see until the commit.
                    transaction.remove(outgoing)
                    forget(outgoing)
                }
            }

            if (
                fragment.isAdded ||
                fragment in addedInThisTransaction ||
                (fragment !in createdInThisNavigation && isPending(fragment)) ||
                fragment.tag?.let { fragmentManager.findFragmentByTag(it) === fragment } == true
            ) {
                transaction.show(fragment)
            } else {
                transaction.add(hostContainerId, fragment, fragment.tag ?: entry.id)
                addedInThisTransaction += fragment
            }

            outgoing = fragment
            transactionOutgoingDestinationId = destinationId
        }

        val incoming = requireNotNull(outgoing)
        val incomingDestinationId = entries.last().destination.id
        // A tab can be reached through a global action as well as through the bottom bar. Keep
        // the two cases separate in the graph, but still enforce the invariant here that only the
        // incoming fragment is visible after every transaction.
        hideOrRemoveOtherFragments(transaction, incoming, handled)
        evictLeastRecentlyUsedTabIfNeeded(
            transaction = transaction,
            incomingDestinationId = incomingDestinationId,
            outgoing = outgoing,
        )
        if (shouldAnimate(outgoingDestinationId, incomingDestinationId, navOptions)) {
            transaction.setCustomAnimations(
                navOptions?.enterAnim ?: 0,
                navOptions?.exitAnim ?: 0,
                navOptions?.popEnterAnim ?: 0,
                navOptions?.popExitAnim ?: 0,
            )
        }
        transaction.setPrimaryNavigationFragment(incoming)
        transaction.setMaxLifecycle(incoming, Lifecycle.State.RESUMED)

        val entriesToComplete = entries.toList()
        val synchronousRootNavigation = isBottomRootSelectionActive
        if (synchronousRootNavigation) {
            transaction.commitNow()
            val transitionsBefore = state.transitionsInProgress.value
            entries.forEach { entry ->
                state.pushWithTransition(entry)
            }
            entriesToComplete.forEach { entry -> pendingFragments.remove(entry.id) }
            completeTransitionsIntroducedAfter(transitionsBefore)
            recordBottomRootSelectionMutation()
        } else {
            commitAsynchronously(transaction) {
                entriesToComplete.forEach { entry ->
                    pendingFragments.remove(entry.id)
                    state.markTransitionComplete(entry)
                }
                onNavigationTransactionCommitted?.invoke(incomingDestinationId)
            }
            entries.forEach { entry ->
                state.pushWithTransition(entry)
            }
        }
    }

    override fun onLaunchSingleTop(backStackEntry: NavBackStackEntry) {
        if (fragmentManager.isStateSaved) {
            Log.i(TAG, "Ignoring onLaunchSingleTop() because FragmentManager has already saved state")
            return
        }

        val currentEntry = state.backStack.value.lastOrNull()
        val currentFragment = currentEntry?.let(::findFragment)
        if (currentEntry?.destination?.id == backStackEntry.destination.id) {
            val transaction = fragmentManager.beginTransaction().setReorderingAllowed(true)
            val incoming = if (currentFragment != null) {
                if (isTabDestination(backStackEntry.destination.id)) {
                    transaction.show(currentFragment)
                } else {
                    transaction.remove(currentFragment)
                }
                currentFragment.takeIf { isTabDestination(backStackEntry.destination.id) }
                    ?: createFragment(backStackEntry).also { replacement ->
                        registerNewFragment(backStackEntry, replacement)
                        transaction.add(hostContainerId, replacement, backStackEntry.id)
                    }
            } else {
                createFragment(backStackEntry).also { replacement ->
                    registerNewFragment(backStackEntry, replacement)
                    transaction.add(hostContainerId, replacement, backStackEntry.id)
                }
            }
            hideOrRemoveOtherFragments(
                transaction = transaction,
                incoming = incoming,
                excluded = currentFragment?.takeUnless { incoming === it }?.let(::setOf).orEmpty(),
            )
            currentFragment?.takeUnless { incoming === it }?.let(::forget)
            transaction.setPrimaryNavigationFragment(incoming)
            transaction.setMaxLifecycle(incoming, Lifecycle.State.RESUMED)
            if (isBottomRootSelectionActive) {
                transaction.commitNow()
                pendingFragments.remove(backStackEntry.id)
            } else {
                commitAsynchronously(transaction) {
                    pendingFragments.remove(backStackEntry.id)
                    onNavigationTransactionCommitted?.invoke(backStackEntry.destination.id)
                }
            }
            entryFragments[backStackEntry.id] = incoming
            destinationByTag[backStackEntry.id] = backStackEntry.destination.id
            if (isTabDestination(backStackEntry.destination.id)) {
                preservedFragments[backStackEntry.destination.id] = incoming
                markTabUsed(backStackEntry.destination.id)
            }
            state.onLaunchSingleTop(backStackEntry)
            recordBottomRootSelectionMutation()
            return
        }

        // This is only a fallback for callers that use launchSingleTop outside the bottom bar. The
        // stock implementation remains the safest behavior when there is no reusable fragment.
        super.onLaunchSingleTop(backStackEntry)
    }

    override fun popBackStack(popUpTo: NavBackStackEntry, savedState: Boolean) {
        if (fragmentManager.isStateSaved) {
            Log.i(TAG, "Ignoring popBackStack() because FragmentManager has already saved state")
            return
        }

        val backStack = state.backStack.value
        val popUpToIndex = backStack.indexOf(popUpTo)
        if (popUpToIndex < 0) {
            Log.w(TAG, "Ignoring popBackStack() for an entry not in the navigator back stack")
            return
        }

        val poppedEntries = backStack.subList(popUpToIndex, backStack.size).toList()
        // popUpTo traverses the start tab before navigating to the selected root.
        // Leave that intermediate tab hidden instead of inflating and resuming it
        // for the duration of a single synchronous navigation call.
        val incomingEntry = backStack.getOrNull(popUpToIndex - 1)?.takeUnless {
            isBottomRootSelectionActive && isTabDestination(it.destination.id) &&
                it.destination.id != bottomRootSelectionDestinationId
        }
        val transaction = fragmentManager.beginTransaction().setReorderingAllowed(true)
        val handled = mutableSetOf<Fragment>()

        poppedEntries.asReversed().forEach { entry ->
            val fragment = findFragment(entry) ?: return@forEach
            handled += fragment
            if (savedState && isTabDestination(entry.destination.id)) {
                transaction.hide(fragment)
                transaction.setMaxLifecycle(fragment, hiddenState(fragment, entry.destination.id))
            } else {
                transaction.remove(fragment)
                forget(fragment)
                if (isTabDestination(entry.destination.id)) {
                    preservedFragments.remove(entry.destination.id)
                    lastUsedTabAt.remove(entry.destination.id)
                }
            }
        }

        val incomingFragment = incomingEntry?.let { entry ->
            val existingFragment = findFragment(entry)
            val fragment = existingFragment ?: createFragment(entry).also { registerNewFragment(entry, it) }
            if (
                fragment.isAdded ||
                (existingFragment != null && isPending(fragment)) ||
                fragment.tag?.let { fragmentManager.findFragmentByTag(it) === fragment } == true
            ) {
                transaction.show(fragment)
            } else {
                transaction.add(hostContainerId, fragment, fragment.tag ?: entry.id)
                if (fragment.isHidden) transaction.show(fragment)
            }
            fragment
        }

        hideOrRemoveOtherFragments(
            transaction = transaction,
            incoming = incomingFragment,
            excluded = handled,
        )
        incomingFragment?.let {
            transaction.setPrimaryNavigationFragment(it)
            transaction.setMaxLifecycle(it, Lifecycle.State.RESUMED)
        }

        if (isBottomRootSelectionActive) {
            transaction.commitNow()
            val transitionsBefore = state.transitionsInProgress.value
            state.popWithTransition(popUpTo, savedState)
            poppedEntries.forEach { entry -> pendingFragments.remove(entry.id) }
            incomingEntry?.let { pendingFragments.remove(it.id) }
            completeTransitionsIntroducedAfter(transitionsBefore)
            recordBottomRootSelectionMutation()
        } else {
            commitAsynchronously(transaction) {
                poppedEntries.forEach { entry ->
                    pendingFragments.remove(entry.id)
                    state.markTransitionComplete(entry)
                }
                incomingEntry?.let {
                    pendingFragments.remove(it.id)
                    state.markTransitionComplete(it)
                }
                onNavigationTransactionCommitted?.invoke(incomingEntry?.destination?.id)
            }
            state.popWithTransition(popUpTo, savedState)
        }
    }

    override fun onSaveState(): Bundle? {
        val state = super.onSaveState() ?: Bundle()
        val tags = ArrayList<String>()
        val destinationIds = ArrayList<Int>()
        destinationByTag.forEach { (tag, destinationId) ->
            if (fragmentManager.findFragmentByTag(tag) != null) {
                tags += tag
                destinationIds += destinationId
            }
        }
        state.putStringArrayList(KEY_DESTINATION_TAGS, tags)
        state.putIntegerArrayList(KEY_DESTINATION_IDS, destinationIds)
        return state
    }

    override fun onRestoreState(savedState: Bundle) {
        super.onRestoreState(savedState)
        val tags = savedState.getStringArrayList(KEY_DESTINATION_TAGS).orEmpty()
        val destinationIds = savedState.getIntegerArrayList(KEY_DESTINATION_IDS).orEmpty()
        tags.zip(destinationIds).forEach { (tag, destinationId) ->
            destinationByTag[tag] = destinationId
        }
    }

    private fun createFragment(entry: NavBackStackEntry): Fragment {
        val destination = entry.destination as Destination
        var className = destination.className
        if (className.startsWith('.')) {
            className = appContext.packageName + className
        }
        return instantiateFragment(appContext, fragmentManager, className, entry.arguments).apply {
            arguments = entry.arguments
        }
    }

    private fun registerNewFragment(entry: NavBackStackEntry, fragment: Fragment) {
        pendingFragments[entry.id] = fragment
        entryFragments[entry.id] = fragment
        destinationByTag[entry.id] = entry.destination.id
        if (isTabDestination(entry.destination.id)) {
            preservedFragments[entry.destination.id] = fragment
            markTabUsed(entry.destination.id)
        }
    }

    private fun isPending(fragment: Fragment): Boolean = pendingFragments.values.any { it === fragment }

    // Only the outgoing root stays warm after a switch. During popUpTo, also
    // preserve the requested root until navigate() shows it in the next transaction.
    private fun hiddenState(fragment: Fragment, destinationId: Int?): Lifecycle.State {
        if (lowRam || !isBottomRootSelectionActive || fragment.view == null) return Lifecycle.State.CREATED
        return if (fragment === outgoingTab || destinationId == bottomRootSelectionDestinationId) {
            Lifecycle.State.STARTED
        } else Lifecycle.State.CREATED
    }

    /** Keep FragmentManager's attached fragments in sync with the navigation destination. */
    private fun hideOrRemoveOtherFragments(
        transaction: FragmentTransaction,
        incoming: Fragment?,
        excluded: Set<Fragment> = emptySet(),
    ) {
        fragmentManager.fragments
            .filter { it.isAdded && it !== incoming && it !in excluded }
            .forEach { fragment ->
                val destinationId = fragment.tag?.let(destinationByTag::get)
                if (destinationId == R.id.searchPagerFragment &&
                    state.backStack.value.any { it.id == fragment.tag }
                ) {
                    transaction.hide(fragment)
                    transaction.setMaxLifecycle(fragment, Lifecycle.State.CREATED)
                } else if (fragment in preservedFragments.values || destinationId?.let(::isTabDestination) == true) {
                    transaction.hide(fragment)
                    transaction.setMaxLifecycle(fragment, hiddenState(fragment, destinationId))
                } else {
                    transaction.remove(fragment)
                    forget(fragment)
                }
            }
    }

    private fun forget(fragment: Fragment) {
        entryFragments.filterValues { it === fragment }.keys.forEach(entryFragments::remove)
        pendingFragments.filterValues { it === fragment }.keys.forEach(pendingFragments::remove)
        fragment.tag?.let(destinationByTag::remove)
    }

    private fun findFragment(entry: NavBackStackEntry): Fragment? {
        entryFragments[entry.id]?.let { fragment ->
            if (isTabDestination(entry.destination.id)) markTabUsed(entry.destination.id)
            return fragment
        }
        fragmentManager.findFragmentByTag(entry.id)?.let { fragment ->
            remember(entry, fragment)
            return fragment
        }
        if (isTabDestination(entry.destination.id)) {
            preservedFragments[entry.destination.id]?.let { fragment ->
                remember(entry, fragment)
                return fragment
            }
            destinationByTag.entries.firstOrNull { it.value == entry.destination.id }
                ?.key
                ?.let(fragmentManager::findFragmentByTag)
                ?.let { fragment ->
                    remember(entry, fragment)
                    return fragment
                }
        }
        return null
    }

    private fun remember(entry: NavBackStackEntry, fragment: Fragment) {
        entryFragments[entry.id] = fragment
        destinationByTag[fragment.tag ?: entry.id] = entry.destination.id
        if (isTabDestination(entry.destination.id)) {
            preservedFragments[entry.destination.id] = fragment
            markTabUsed(entry.destination.id)
        }
    }

    private fun markTabUsed(destinationId: Int) {
        usageSequence++
        lastUsedTabAt[destinationId] = usageSequence
    }

    private fun evictLeastRecentlyUsedTabIfNeeded(
        transaction: FragmentTransaction,
        incomingDestinationId: Int,
        outgoing: Fragment?,
    ) {
        if (!isTabDestination(incomingDestinationId) ||
            preservedFragments.size <= MAX_PRESERVED_TABS
        ) {
            return
        }

        val candidate = preservedFragments.entries
            .asSequence()
            .filter { (destinationId, fragment) ->
                destinationId != incomingDestinationId &&
                    fragment !== outgoing &&
                    fragment.isAdded &&
                    fragment.isHidden &&
                    fragment.lifecycle.currentState == Lifecycle.State.CREATED &&
                    !isPending(fragment)
            }
            .minByOrNull { (destinationId, _) -> lastUsedTabAt[destinationId] ?: Long.MIN_VALUE }
            ?: return

        transaction.remove(candidate.value)
        preservedFragments.remove(candidate.key)
        lastUsedTabAt.remove(candidate.key)
        forget(candidate.value)
    }

    /** Drop hidden root views when Android reports process memory pressure. */
    fun trimHiddenTabs() {
        if (fragmentManager.isStateSaved || fragmentManager.isDestroyed || hiddenTabTrimPending) return
        val hiddenTabs = preservedFragments.entries.filter { (_, fragment) ->
            fragment.isAdded && fragment.isHidden
        }
        if (hiddenTabs.isEmpty()) return

        hiddenTabTrimPending = true
        val transaction = fragmentManager.beginTransaction().setReorderingAllowed(true)
        hiddenTabs.forEach { (destinationId, fragment) ->
            if (fragment.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                transaction.setMaxLifecycle(fragment, Lifecycle.State.CREATED)
                return@forEach
            }
            transaction.remove(fragment)
            preservedFragments.remove(destinationId)
            lastUsedTabAt.remove(destinationId)
            forget(fragment)
        }
        commitAsynchronously(transaction) { hiddenTabTrimPending = false }
    }

    private fun isTabDestination(destinationId: Int): Boolean = destinationId in tabDestinationIds

    private fun shouldAnimate(
        outgoingDestinationId: Int?,
        incomingDestinationId: Int,
        navOptions: NavOptions?,
    ): Boolean {
        if (navOptions == null) return false
        return !(outgoingDestinationId != null &&
            isTabDestination(outgoingDestinationId) &&
            isTabDestination(incomingDestinationId))
    }

    private companion object {
        const val TAG = "KeepStateNavigator"
        const val KEY_DESTINATION_TAGS = "xtra:destinationTags"
        const val KEY_DESTINATION_IDS = "xtra:destinationIds"
        const val MAX_PRESERVED_TABS = 3
    }
}
