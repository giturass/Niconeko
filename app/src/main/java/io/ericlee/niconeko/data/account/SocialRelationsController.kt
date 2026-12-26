package io.ericlee.niconeko.data.account

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.creator.FollowException
import io.ericlee.niconeko.data.creator.FollowSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SocialTabState(
    val items: List<SocialRelationItem> = emptyList(),
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
    val totalCount: Long? = null,
    val error: String? = null,
)

data class SocialRelationsState(
    val accountRevision: Long = 0L,
    val activeTab: SocialTab = SocialTab.Following,
    val tabs: Map<SocialTab, SocialTabState> = SocialTab.entries.associateWith { SocialTabState() },
    val updatingKeys: Set<String> = emptySet(),
    val requiresLogin: Boolean = false,
    val actionError: String? = null,
) {
    fun tabState(tab: SocialTab): SocialTabState = tabs[tab] ?: SocialTabState()
}

/** Main-thread owner for Following / Followers / Channels lists and follow mutations. */
class SocialRelationsController(
    private val scope: CoroutineScope,
    private val source: SocialRelationsSource,
    private val followSource: FollowSource,
    private val onFollowUpdated: (Creator, Boolean) -> Unit = { _, _ -> },
    private val onChanged: () -> Unit = {},
) {
    private val mutableState = MutableStateFlow(SocialRelationsState())
    val state: StateFlow<SocialRelationsState> = mutableState.asStateFlow()

    private var accountRevision = -1L
    private var authenticated = false
    private var active = false
    private var accountGeneration = 0L
    private val tabJobs = HashMap<SocialTab, Job>()
    private val tabGenerations = HashMap<SocialTab, Long>()
    private val mutationJobs = HashMap<String, Job>()

    fun accountChanged(revision: Long, authenticated: Boolean) {
        if (this.accountRevision == revision && this.authenticated == authenticated) return
        cancelAll()
        this.accountRevision = revision
        this.authenticated = authenticated
        mutableState.value = SocialRelationsState(
            accountRevision = revision,
            activeTab = mutableState.value.activeTab,
            requiresLogin = !authenticated,
        )
        if (active && authenticated) refresh(mutableState.value.activeTab)
    }

    fun activate(active: Boolean, initialTab: SocialTab? = null) {
        this.active = active
        if (!active) {
            cancelFetches()
            return
        }
        val target = initialTab ?: mutableState.value.activeTab
        if (mutableState.value.activeTab != target) {
            mutableState.value = mutableState.value.copy(activeTab = target, actionError = null)
        }
        if (!authenticated) {
            mutableState.value = mutableState.value.copy(requiresLogin = true)
            return
        }
        val tabState = mutableState.value.tabState(target)
        if (!tabState.loaded && !tabState.loading) refresh(target)
    }

    fun selectTab(tab: SocialTab) {
        if (mutableState.value.activeTab != tab) {
            mutableState.value = mutableState.value.copy(activeTab = tab, actionError = null)
        }
        if (!active || !authenticated) return
        val tabState = mutableState.value.tabState(tab)
        if (!tabState.loaded && !tabState.loading) refresh(tab)
    }

    fun refresh(tab: SocialTab = mutableState.value.activeTab) {
        if (!authenticated) {
            mutableState.value = mutableState.value.copy(requiresLogin = true)
            return
        }
        val current = mutableState.value.tabState(tab)
        if (current.loading) return
        cancelTab(tab)
        val accGen = accountGeneration
        val tabGen = nextTabGeneration(tab)
        updateTab(tab) { it.copy(loading = true, loadingMore = false, error = null) }
        tabJobs[tab] = scope.launch {
            try {
                val page = source.load(tab = tab, cursor = null)
                if (accGen != accountGeneration || tabGen != tabGenerations[tab]) return@launch
                mutableState.value = mutableState.value.copy(requiresLogin = false)
                updateTab(tab) {
                    SocialTabState(
                        items = page.items,
                        loaded = true,
                        loading = false,
                        loadingMore = false,
                        hasMore = page.hasMore,
                        nextCursor = page.nextCursor,
                        totalCount = page.totalCount,
                        error = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accGen != accountGeneration || tabGen != tabGenerations[tab]) return@launch
                val relError = error as? SocialRelationsException
                if (relError?.requiresLogin == true) {
                    mutableState.value = mutableState.value.copy(requiresLogin = true)
                }
                updateTab(tab) {
                    it.copy(
                        loading = false,
                        loadingMore = false,
                        error = relError?.message ?: "加载失败，请重试",
                    )
                }
            } finally {
                if (accGen == accountGeneration && tabGen == tabGenerations[tab]) {
                    tabJobs.remove(tab)
                    updateTab(tab) { it.copy(loading = false) }
                }
            }
        }
    }

    fun loadMore(tab: SocialTab = mutableState.value.activeTab) {
        if (!authenticated) return
        val current = mutableState.value.tabState(tab)
        val cursor = current.nextCursor
        if (!current.hasMore || cursor.isNullOrBlank() || current.loading || current.loadingMore) return
        val accGen = accountGeneration
        val tabGen = nextTabGeneration(tab)
        updateTab(tab) { it.copy(loadingMore = true, error = null) }
        tabJobs[tab] = scope.launch {
            try {
                val page = source.load(tab = tab, cursor = cursor)
                if (accGen != accountGeneration || tabGen != tabGenerations[tab]) return@launch
                val existingKeys = mutableState.value.tabState(tab).items.mapTo(HashSet()) { it.creator.key }
                val merged = mutableState.value.tabState(tab).items + page.items.filter { existingKeys.add(it.creator.key) }
                val nextCursor = page.nextCursor?.takeIf { it != cursor }
                val hasMore = page.hasMore && !nextCursor.isNullOrBlank()
                updateTab(tab) {
                    it.copy(
                        items = merged,
                        loaded = true,
                        loadingMore = false,
                        hasMore = hasMore,
                        nextCursor = nextCursor,
                        totalCount = page.totalCount ?: it.totalCount,
                        error = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accGen != accountGeneration || tabGen != tabGenerations[tab]) return@launch
                val relError = error as? SocialRelationsException
                if (relError?.requiresLogin == true) {
                    mutableState.value = mutableState.value.copy(requiresLogin = true)
                }
                updateTab(tab) {
                    it.copy(
                        loadingMore = false,
                        error = relError?.message ?: "加载失败，请重试",
                    )
                }
            } finally {
                if (accGen == accountGeneration && tabGen == tabGenerations[tab]) {
                    tabJobs.remove(tab)
                    updateTab(tab) { it.copy(loadingMore = false) }
                }
            }
        }
    }

    fun unfollow(item: SocialRelationItem) {
        setFollowing(item, desired = false)
    }

    fun toggleFollow(item: SocialRelationItem) {
        setFollowing(item, desired = !item.isFollowing)
    }

    fun dismissActionError() {
        mutableState.value = mutableState.value.copy(actionError = null)
    }

    fun cancelFetches() {
        tabJobs.values.forEach { it.cancel() }
        tabJobs.clear()
        SocialTab.entries.forEach { tab ->
            nextTabGeneration(tab)
            updateTab(tab) { it.copy(loading = false, loadingMore = false) }
        }
    }

    private fun setFollowing(item: SocialRelationItem, desired: Boolean) {
        if (!authenticated) {
            mutableState.value = mutableState.value.copy(requiresLogin = true)
            return
        }
        val key = item.creator.key
        if (key in mutableState.value.updatingKeys) return
        val accGen = accountGeneration
        mutableState.value = mutableState.value.copy(
            updatingKeys = mutableState.value.updatingKeys + key,
            actionError = null,
        )
        mutationJobs[key] = scope.launch {
            try {
                val confirmed = followSource.setFollowing(item.creator, desired)
                if (accGen != accountGeneration) return@launch
                onFollowChanged(item.creator, confirmed)
                onFollowUpdated(item.creator, confirmed)
                onChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accGen != accountGeneration) return@launch
                val followError = error as? FollowException
                mutableState.value = mutableState.value.copy(
                    requiresLogin = mutableState.value.requiresLogin || followError?.requiresLogin == true,
                    actionError = followError?.message ?: "操作失败，请重试",
                )
            } finally {
                if (accGen == accountGeneration) {
                    mutationJobs.remove(key)
                    mutableState.value = mutableState.value.copy(
                        updatingKeys = mutableState.value.updatingKeys - key,
                    )
                }
            }
        }
    }

    fun onFollowChanged(creator: Creator, following: Boolean) {
        if (!authenticated) return
        val affected = if (creator.type == CreatorType.Channel) listOf(SocialTab.Channels)
            else listOf(SocialTab.Following, SocialTab.Followers)
        affected.forEach { tab ->
            cancelTab(tab)
            updateTab(tab) { it.copy(loading = false, loadingMore = false) }
        }
        applyFollowChange(SocialRelationItem(creator, following), following)
        val current = mutableState.value.activeTab
        if (active && current in affected && !mutableState.value.tabState(current).loaded) refresh(current)
    }

    private fun applyFollowChange(item: SocialRelationItem, following: Boolean) {
        val key = item.creator.key
        when (item.creator.type) {
            CreatorType.User -> {
                if (!following) {
                    updateTab(SocialTab.Following) { tab ->
                        val removed = tab.items.any { it.creator.key == key }
                        if (!removed) tab.copy(loaded = false)
                        else tab.copy(
                            items = tab.items.filterNot { it.creator.key == key },
                            totalCount = tab.totalCount?.let { (it - 1L).coerceAtLeast(0L) },
                        )
                    }
                } else {
                    updateTab(SocialTab.Following) { tab ->
                        if (tab.items.any { it.creator.key == key }) tab
                        else tab.copy(
                            loaded = false,
                            totalCount = tab.totalCount?.let { it + 1L },
                        )
                    }
                }
                updateTab(SocialTab.Followers) { tab ->
                    if (tab.items.none { it.creator.key == key }) tab
                    else tab.copy(
                        items = tab.items.map { existing ->
                            if (existing.creator.key == key) existing.copy(isFollowing = following)
                            else existing
                        },
                    )
                }
            }
            CreatorType.Channel -> {
                updateTab(SocialTab.Channels) { tab ->
                    if (following) tab.copy(loaded = false)
                    else {
                        val removed = tab.items.count { it.creator.key == key }
                        if (removed == 0) tab.copy(loaded = false)
                        else tab.copy(
                            items = tab.items.filterNot { it.creator.key == key },
                            totalCount = tab.totalCount?.let { (it - removed).coerceAtLeast(0L) },
                            nextCursor = tab.nextCursor?.toIntOrNull()?.let { (it - removed).coerceAtLeast(0).toString() },
                        )
                    }
                }
            }
        }
    }

    private fun cancelTab(tab: SocialTab) {
        nextTabGeneration(tab)
        tabJobs.remove(tab)?.cancel()
    }

    private fun cancelAll() {
        accountGeneration += 1
        tabJobs.values.forEach { it.cancel() }
        tabJobs.clear()
        tabGenerations.clear()
        mutationJobs.values.forEach { it.cancel() }
        mutationJobs.clear()
    }

    private fun nextTabGeneration(tab: SocialTab): Long {
        val next = (tabGenerations[tab] ?: 0L) + 1L
        tabGenerations[tab] = next
        return next
    }

    private fun updateTab(tab: SocialTab, transform: (SocialTabState) -> SocialTabState) {
        val current = mutableState.value
        val updated = transform(current.tabState(tab))
        mutableState.value = current.copy(tabs = current.tabs + (tab to updated))
    }
}
