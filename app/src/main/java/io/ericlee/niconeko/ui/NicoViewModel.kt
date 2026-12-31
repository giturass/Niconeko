package io.ericlee.niconeko.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ericlee.niconeko.data.FeedController
import io.ericlee.niconeko.data.preferences.AppPreferences
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.SearchScope
import io.ericlee.niconeko.data.VideoSearchRepository
import io.ericlee.niconeko.data.SearchSuggestionController
import io.ericlee.niconeko.data.SearchSuggestionRepository
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.VideoSort
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.creator.FollowController
import io.ericlee.niconeko.data.creator.FollowRepository
import io.ericlee.niconeko.data.account.AccountRepository
import io.ericlee.niconeko.data.account.AccountSocialController
import io.ericlee.niconeko.data.account.AccountSocialService
import io.ericlee.niconeko.data.account.AccountSocialState
import io.ericlee.niconeko.data.account.SocialRelationItem
import io.ericlee.niconeko.data.account.SocialRelationsController
import io.ericlee.niconeko.data.account.SocialRelationsRepository
import io.ericlee.niconeko.data.account.SocialRelationsState
import io.ericlee.niconeko.data.account.SocialTab
import io.ericlee.niconeko.data.notifications.NotificationsController
import io.ericlee.niconeko.data.notifications.NotificationsRepository
import io.ericlee.niconeko.data.notifications.NotificationsState
import io.ericlee.niconeko.data.notifications.SystemNotifications
import io.ericlee.niconeko.data.notifications.SystemNotificationMessage
import io.ericlee.niconeko.data.account.OfficialLoginSession
import io.ericlee.niconeko.data.account.AccountCookieJar
import io.ericlee.niconeko.data.actions.VideoActionController
import io.ericlee.niconeko.data.actions.VideoActionRepository
import io.ericlee.niconeko.data.actions.RemoteLibraryController
import io.ericlee.niconeko.data.live.FollowedLiveController
import io.ericlee.niconeko.data.live.FollowedLiveRepository
import io.ericlee.niconeko.data.live.FollowedLiveState
import io.ericlee.niconeko.data.live.LiveDiscoveryRepository
import io.ericlee.niconeko.data.live.LiveFeedController
import io.ericlee.niconeko.data.recommendations.RecommendationsController
import io.ericlee.niconeko.data.recommendations.RecommendationsRepository
import io.ericlee.niconeko.data.history.WatchHistoryController
import io.ericlee.niconeko.data.history.WatchHistoryRepository
import io.ericlee.niconeko.data.history.WatchHistoryState
import io.ericlee.niconeko.data.FeedState
import io.ericlee.niconeko.data.live.LiveFeedState
import io.ericlee.niconeko.data.community.*
import io.ericlee.niconeko.data.genres.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class NicoViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = AppPreferences(application.getSharedPreferences("niconeko", Context.MODE_PRIVATE))
    private val accountRepository = AccountRepository(application)
    private val searchRepository = VideoSearchRepository(sessionCookie = accountRepository::sessionCookie)
    private val searchController = FeedController(searchRepository, viewModelScope)
    private val searchSuggestionController = SearchSuggestionController(SearchSuggestionRepository(), viewModelScope)
    val searchSuggestions = searchSuggestionController.state
    private val socialController = AccountSocialController(viewModelScope, AccountSocialService())
    private val systemNotifications = SystemNotifications(application)
    private val notificationsController = NotificationsController(viewModelScope,
        NotificationsRepository(accountRepository::sessionCookie)) { userId, revision, items ->
        val messages = items.map {
            SystemNotificationMessage(it.id, it.title, it.body, unread = !it.read)
        }
        viewModelScope.launch { systemNotifications.deliver(userId, revision, messages) }
    }
    private val liveController = LiveFeedController(viewModelScope, LiveDiscoveryRepository(), accountRepository::sessionCookie)
    private val recommendationsController = RecommendationsController(viewModelScope,
        RecommendationsRepository(accountRepository::sessionCookie))
    private val historyController = WatchHistoryController(viewModelScope,
        WatchHistoryRepository(accountRepository::sessionCookie))
    private val actionRepository = VideoActionRepository(accountRepository::sessionCookie)
    private val remoteLibraryController: RemoteLibraryController = RemoteLibraryController(viewModelScope,
        actionRepository, ::onRemoteLibraryChanged)
    val remoteLibrary = remoteLibraryController.state
    private val actionController: VideoActionController = VideoActionController(viewModelScope, actionRepository, remoteLibraryController::changed)
    val videoActions = actionController.state
    val favoriteDialog = actionController.favoriteDialog
    val actionFeedback = actionController.feedback
    private val community = CommunityRepository(NetworkClient.newBuilder()
        .cookieJar(AccountCookieJar(accountRepository::sessionCookie))
        .retryOnConnectionFailure(false).build())
    private val rankingController = RankingController(viewModelScope, community)
    private val activityController = ActivityController(viewModelScope, community)
    private val followedLiveController = FollowedLiveController(viewModelScope, FollowedLiveRepository(), accountRepository::sessionCookie)
    private val followRepository = FollowRepository(accountRepository::sessionCookie)
    private val followController = FollowController(
        scope = viewModelScope,
        source = followRepository,
        onFollowUpdated = ::onCreatorFollowUpdated,
        onChanged = ::onFollowChanged,
    )
    private val socialRelationsController = SocialRelationsController(
        scope = viewModelScope,
        source = SocialRelationsRepository(accountRepository::sessionCookie),
        followSource = followRepository,
        onFollowUpdated = { creator, following -> followedLiveController.onFollowChanged(creator, following) },
        onChanged = ::onFollowChanged,
    )
    private var selectedCreator: Creator? = null
    val follow = followController.state
    private var accountJob: Job? = null
    private var activePage: AppPage = AppPage.None
    private var browseForeground = true
    private var resumeSearch = false
    private var resumeSearchMore = false
    private var resumeRanking = false
    private var resumeRankingMore = false
    private var resumeActivity = false
    private var resumeActivityMore = false
    private var resumeGenres = false

    fun setBrowseForeground(active: Boolean) {
        if (browseForeground == active) return
        browseForeground = active
        if (!active) {
            resumeSearch = searchFeed.value.loading
            resumeSearchMore = searchFeed.value.loadingMore
            resumeRanking = ranking.value.loading
            resumeRankingMore = ranking.value.loadingMore
            resumeActivity = activities.value.loading
            resumeActivityMore = activities.value.loadingMore
            resumeGenres = genres.value.loading
            searchController.cancel(); rankingController.cancel(); activityController.cancel()
            searchSuggestionController.cancel()
            genresJob?.cancel()
            mutableGenres.value = mutableGenres.value.copy(loading = false)
        } else {
            when (activePage) {
                AppPage.Search -> if (resumeSearchMore && searchFeed.value.hasMore) searchController.loadMore()
                    else if (resumeSearch || searchRequested && searchFeed.value.videos.isEmpty()) searchController.refresh()
                AppPage.Ranking -> if (resumeRankingMore) rankingController.loadMore()
                    else if (resumeRanking || ranking.value.videos.isEmpty()) rankingController.refresh()
                AppPage.Activity -> if (account.value.hasSession) {
                    if (resumeActivityMore) activityController.loadMore()
                    else if (resumeActivity || activities.value.activities.isEmpty()) activityController.refresh()
                }
                else -> Unit
            }
            if (resumeGenres) refreshGenres()
            resumeSearch = false; resumeSearchMore = false; resumeRanking = false; resumeRankingMore = false
            resumeActivity = false; resumeActivityMore = false; resumeGenres = false
        }
    }
    private var homePaused = false
    private var searchRequested = false
    private val genresRepository = GenresRepository()
    private val mutableGenres = MutableStateFlow(GenresState())
    val genres = mutableGenres.asStateFlow()
    private var genresJob: Job? = null
    val account = accountRepository.state
    val notifications = combine(account, notificationsController.state) { account, notifications ->
        if (account.revision == notifications.accountRevision) notifications
        else NotificationsState(accountRevision = account.revision, requiresLogin = !account.hasSession)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, NotificationsState())
    val accountSocial = combine(account, socialController.state) { account, social ->
        if (account.hasSession && account.profile?.userId == social.userId && account.revision == social.accountRevision) social
        else AccountSocialState(accountRevision = account.revision)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AccountSocialState())
    val socialRelations = combine(account, socialRelationsController.state) { account, relations ->
        if (account.revision == relations.accountRevision) relations
        else SocialRelationsState(
            accountRevision = account.revision,
            activeTab = relations.activeTab,
            requiresLogin = !account.hasSession,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SocialRelationsState())
    val ranking = rankingController.state
    val activities = activityController.state
    val followedLive = combine(account, followedLiveController.state) { account, live ->
        if (account.revision == live.accountRevision) live
        else FollowedLiveState(requiresLogin = !account.hasSession, accountRevision = account.revision)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FollowedLiveState())

    val feed = combine(account, recommendationsController.state) { account, recommendations ->
        if (account.revision == recommendations.accountRevision) recommendations.feed else FeedState(loading = true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FeedState(loading = true))
    val liveFeed = combine(account, liveController.state) { account, live ->
        if (account.revision == live.accountRevision) live else LiveFeedState(loading = true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LiveFeedState())
    val watchHistory = combine(account, historyController.state) { account, history ->
        if (account.revision == history.accountRevision) history
        else WatchHistoryState(loading = account.hasSession, requiresLogin = !account.hasSession)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, WatchHistoryState())
    val searchFeed = combine(account, searchController.state) { account, search ->
        if (account.revision == search.accountRevision) search
        else search.copy(accountRevision = account.revision, videos = emptyList(), totalCount = 0,
            hasMore = false, loading = false, loadingMore = false, error = null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FeedState())
    val favorites = videoActions.map { states -> states.values.filter { it.favorite == true }.map { it.video } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val watchLater = videoActions.map { states -> states.values.filter { it.watchLater == true }.map { it.video } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val searchHistory = preferences.searchHistory
    val settings = preferences.settings

    init {
        refreshAccount()
        refreshGenres()
        viewModelScope.launch {
            account.map { it.revision }.distinctUntilChanged().collect {
                val snapshot = account.value
                val notificationUser = snapshot.profile?.userId.takeIf { snapshot.hasSession }
                systemNotifications.accountChanged(notificationUser, snapshot.revision)
                notificationsController.accountChanged(notificationUser, snapshot.revision)
                socialController.select(snapshot.profile?.userId.takeIf { snapshot.hasSession }, snapshot.revision)
                socialRelationsController.accountChanged(snapshot.revision, snapshot.hasSession)
                actionController.accountChanged(snapshot.revision, snapshot.hasSession)
                remoteLibraryController.accountChanged(snapshot.revision, snapshot.hasSession)
                liveController.accountChanged(snapshot.revision, snapshot.hasSession)
                recommendationsController.accountChanged(snapshot.revision, snapshot.hasSession)
                historyController.accountChanged(snapshot.revision, snapshot.hasSession)
                searchController.accountChanged(snapshot.revision)
                searchSuggestionController.cancel()
                resumeSearchMore = false
                if (browseForeground && activePage == AppPage.Search && searchRequested) searchController.refresh()
                if (browseForeground && activePage == AppPage.Home && !homePaused) {
                    recommendationsController.activate()
                }
                activityController.reset()
                followedLiveController.accountChanged(snapshot.revision, snapshot.hasSession)
                followController.select(selectedCreator, snapshot.revision, snapshot.hasSession)
                if (browseForeground && activePage == AppPage.Activity && snapshot.hasSession) {
                    activityController.refresh()
                    followedLiveController.refresh()
                }
            }
        }
    }

    fun refreshGenres() {
        genresJob?.cancel()
        mutableGenres.value = mutableGenres.value.copy(loading = true, error = null)
        genresJob = viewModelScope.launch {
            try { mutableGenres.value = GenresState(items = genresRepository.load()) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutableGenres.value = mutableGenres.value.copy(loading = false, error = "分区加载失败，请检查网络后重试。") }
        }
    }
    private fun validCategory(category: String) = category == "全部" || genres.value.items.any { it.key == category }

    fun sessionCookie(): String? = accountRepository.sessionCookie()
    private var webLoginPending = false
    fun beginWebLogin(): Boolean {
        if (webLoginPending) return false
        cancelLogin()
        webLoginPending = true
        return true
    }
    fun completeWebLogin(attemptId: Long) {
        webLoginPending = false
        val session = OfficialLoginSession.take(attemptId) ?: return
        accountJob?.cancel()
        accountJob = viewModelScope.launch { accountRepository.completeLogin(session) }
    }
    fun cancelWebLogin(attemptId: Long) {
        webLoginPending = false
        OfficialLoginSession.cancel(attemptId)
    }
    fun cancelLogin() {
        OfficialLoginSession.discard()
        accountRepository.cancelPending()
        accountJob?.cancel()
    }
    fun refreshAccount() {
        accountJob?.cancel()
        accountJob = viewModelScope.launch { accountRepository.refresh() }
    }
    fun switchAccount(userId: String) {
        cancelLogin()
        accountJob = viewModelScope.launch { accountRepository.switchAccount(userId) }
    }
    fun refreshAccountSocial() {
        val snapshot = account.value
        socialController.select(snapshot.profile?.userId.takeIf { snapshot.hasSession }, snapshot.revision)
        socialController.refresh()
    }
    fun cancelAccountSocial() = socialController.cancel()
    fun selectSocialRelations(active: Boolean, initialTab: SocialTab? = null) {
        val snapshot = account.value
        socialRelationsController.accountChanged(snapshot.revision, snapshot.hasSession)
        socialRelationsController.activate(active, initialTab)
    }
    fun selectSocialTab(tab: SocialTab) = socialRelationsController.selectTab(tab)
    fun refreshSocialRelations() = socialRelationsController.refresh()
    fun loadMoreSocialRelations() = socialRelationsController.loadMore()
    fun unfollowRelation(item: SocialRelationItem) = socialRelationsController.unfollow(item)
    fun toggleFollowRelation(item: SocialRelationItem) = socialRelationsController.toggleFollow(item)
    fun dismissSocialActionError() = socialRelationsController.dismissActionError()
    fun cancelSocialRelations() = socialRelationsController.cancelFetches()
    fun notificationsAllowed(): Boolean = systemNotifications.permissionAvailable()
    fun onNotificationPermissionChanged() { viewModelScope.launch { systemNotifications.permissionChanged() } }
    fun setNotificationsForeground(active: Boolean) {
        systemNotifications.foregroundActive(active)
        notificationsController.foregroundActive(active)
        if (active) onNotificationPermissionChanged()
    }
    fun selectNotifications(active: Boolean) {
        val snapshot = account.value
        notificationsController.accountChanged(snapshot.profile?.userId.takeIf { snapshot.hasSession }, snapshot.revision)
        notificationsController.select(active)
    }
    fun refreshNotifications() { notificationsController.refreshUnread(); notificationsController.refresh() }
    fun loadMoreNotifications() = notificationsController.loadMore()
    fun markNotificationRead(id: String) {
        val snapshot = account.value
        notificationsController.accountChanged(snapshot.profile?.userId.takeIf { snapshot.hasSession }, snapshot.revision)
        notificationsController.markRead(id)
    }
    fun logout() {
        accountJob?.cancel()
        accountJob = viewModelScope.launch { accountRepository.logout() }
    }
    fun activatePage(page: AppPage) {
        activePage = page
        val currentAccount = account.value
        if (page != AppPage.Home) recommendationsController.cancel()
        if (page != AppPage.Search) {
            searchController.cancel()
            searchSuggestionController.cancel()
        }
        searchController.accountChanged(currentAccount.revision)
        if (page != AppPage.Ranking) rankingController.cancel()
        if (page != AppPage.Activity) {
            activityController.cancel()
            followedLiveController.cancel()
        }
        if (page != AppPage.Live) liveController.cancel()
        if (!browseForeground) return
        when (page) {
            AppPage.Home -> {
                homePaused = false
                recommendationsController.accountChanged(currentAccount.revision, currentAccount.hasSession)
                recommendationsController.activate()
            }
            AppPage.Ranking -> if (ranking.value.videos.isEmpty() && !ranking.value.loading) rankingController.refresh()
            AppPage.Activity -> if (currentAccount.hasSession) {
                if (activities.value.activities.isEmpty() && !activities.value.loading) activityController.refresh()
                followedLiveController.accountChanged(currentAccount.revision, currentAccount.hasSession)
                followedLiveController.refresh()
            }
            AppPage.Search -> if (searchRequested && searchFeed.value.videos.isEmpty() && !searchFeed.value.loading) searchController.refresh()
            AppPage.Live -> resumeLive()
            AppPage.My -> refreshAccountSocial()
            else -> Unit
        }
    }
    fun selectRankingTerm(term: RankingTerm) = rankingController.selectTerm(term)
    fun selectRankingGenre(key: String) = rankingController.selectGenre(key)
    fun refreshRanking() = rankingController.refresh()
    fun loadMoreRanking() = rankingController.loadMore()
    fun refreshActivities() {
        val currentAccount = account.value
        if (currentAccount.hasSession) {
            activityController.refresh()
            followedLiveController.accountChanged(currentAccount.revision, currentAccount.hasSession)
            followedLiveController.refresh()
        } else refreshAccount()
    }
    fun loadMoreActivities() = activityController.loadMore()
    fun resumeFollowedLive() {
        val currentAccount = account.value
        if (activePage == AppPage.Activity && currentAccount.hasSession) {
            followedLiveController.accountChanged(currentAccount.revision, currentAccount.hasSession)
            followedLiveController.refresh()
        }
    }
    fun cancelFollowedLive() = followedLiveController.cancel()
    fun onLiveProgramEnded(programId: String) {
        followedLiveController.onProgramEnded(programId)
        val currentAccount = account.value
        if (activePage == AppPage.Activity && currentAccount.hasSession) {
            followedLiveController.accountChanged(currentAccount.revision, currentAccount.hasSession)
            followedLiveController.refresh()
        }
    }

    private fun onCreatorFollowUpdated(creator: Creator, following: Boolean) {
        socialRelationsController.onFollowChanged(creator, following)
        followedLiveController.onFollowChanged(creator, following)
    }

    private fun onFollowChanged() {
        refreshAccountSocial()
        activityController.reset()
        if (activePage == AppPage.Activity && account.value.hasSession) {
            activityController.refresh()
            followedLiveController.accountChanged(account.value.revision, account.value.hasSession)
            followedLiveController.refresh()
        } else {
            followedLiveController.cancel()
        }
    }

    fun selectCreator(creator: Creator?) {
        selectedCreator = creator
        followController.select(creator, account.value.revision, account.value.hasSession)
    }
    fun clearCreator() {
        selectedCreator = null
        followController.reset()
    }
    fun toggleFollow() {
        // A click queued before an account change must never use the old relation state.
        followController.select(selectedCreator, account.value.revision, account.value.hasSession)
        followController.toggle()
    }
    fun refreshFollow() {
        followController.select(selectedCreator, account.value.revision, account.value.hasSession)
        followController.refresh()
    }

    fun search(query: String, scope: SearchScope? = null) {
        searchController.accountChanged(account.value.revision)
        searchSuggestionController.cancel()
        val trimmed = query.trim()
        searchRequested = trimmed.isNotEmpty()
        if (trimmed.isNotEmpty()) preferences.recordSearch(trimmed)
        searchController.search(trimmed, resetFilters = true, scope = scope)
    }
    fun suggestSearch(query: String) = searchSuggestionController.submit(query)
    fun selectSearchScope(scope: SearchScope) {
        searchController.accountChanged(account.value.revision)
        searchController.selectScope(scope)
    }
    fun selectSearchCategory(category: String) {
        searchController.accountChanged(account.value.revision)
        if (validCategory(category)) searchController.selectCategory(category)
    }
    private fun syncLiveAccount() {
        val currentAccount = account.value
        liveController.accountChanged(currentAccount.revision, currentAccount.hasSession)
    }
    fun searchLive(query: String) { syncLiveAccount(); liveController.submit(query) }
    fun refreshLive() { syncLiveAccount(); liveController.refresh() }
    fun loadMoreLive() { syncLiveAccount(); liveController.loadMore() }
    fun cancelLive() = liveController.cancel()
    fun resumeLive() { syncLiveAccount(); liveController.activate() }
    fun selectSearchSort(sort: VideoSort) {
        searchController.accountChanged(account.value.revision)
        searchController.selectSort(sort)
    }
    fun refreshSearch() {
        searchController.accountChanged(account.value.revision)
        searchController.refresh()
    }
    fun loadMoreSearch() {
        searchController.accountChanged(account.value.revision)
        searchController.loadMore()
    }
    fun refresh() {
        val currentAccount = account.value
        recommendationsController.accountChanged(currentAccount.revision, currentAccount.hasSession)
        recommendationsController.refresh()
    }
    fun loadMore() = recommendationsController.loadMore()
    fun cancelHome() { homePaused = true; recommendationsController.cancel() }
    fun resumeHome() { if (activePage == AppPage.Home) activatePage(AppPage.Home) }
    fun selectVideoActions(video: Video?) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        actionController.select(video)
    }
    fun refreshVideoActions(video: Video) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        actionController.refresh(video)
    }
    fun cancelVideoActions() = actionController.cancel()
    private fun onRemoteLibraryChanged() = actionController.invalidateFavorites()
    fun selectRemoteLibrary(kind: String?) {
        remoteLibraryController.accountChanged(account.value.revision, account.value.hasSession)
        remoteLibraryController.select(kind)
    }
    fun selectLibraryList(id: String) = remoteLibraryController.selectList(id)
    fun refreshRemoteLibrary() = remoteLibraryController.refresh()
    fun resumeRemoteLibrary() = remoteLibraryController.resume()
    fun loadMoreRemoteLibrary() = remoteLibraryController.loadMore()
    fun cancelRemoteLibrary() = remoteLibraryController.cancel()
    fun selectWatchHistory(active: Boolean) {
        val currentAccount = account.value
        historyController.accountChanged(currentAccount.revision, currentAccount.hasSession)
        historyController.select(active)
    }
    fun refreshWatchHistory() = historyController.refresh()
    fun loadMoreWatchHistory() = historyController.loadMore()
    fun cancelWatchHistory() = historyController.select(false)
    fun toggleLike(video: Video) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        actionController.toggleLike(video)
    }
    fun toggleFavorite(video: Video) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        actionController.openFavorites(video)
    }
    fun toggleFavoriteList(listId: String) = actionController.toggleFavoriteList(listId)
    fun createFavoriteList(name: String) = actionController.createFavoriteList(name)
    fun deleteFavoriteList(id: String) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        remoteLibraryController.accountChanged(account.value.revision, account.value.hasSession)
        if (favoriteDialog.value != null) actionController.deleteFavoriteList(id)
        else remoteLibraryController.deleteFavoriteList(id)
    }
    fun dismissFavoriteDialog() = actionController.dismissFavoriteDialog()
    fun dismissFeedback() = actionController.dismissFeedback()
    fun toggleWatchLater(video: Video) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        actionController.toggleWatchLater(video)
    }
    fun clearSearchHistory() = preferences.clearSearchHistory()
    fun setThemeMode(mode: ThemeMode) = preferences.setThemeMode(mode)
    fun setDynamicColor(enabled: Boolean) = preferences.setDynamicColor(enabled)
    fun setAutoTranslate(enabled: Boolean) = preferences.setAutoTranslate(enabled)
    fun setTranslateComments(enabled: Boolean) = preferences.setTranslateComments(enabled)
    fun setTranslateOutgoingToJapanese(enabled: Boolean) = preferences.setTranslateOutgoingToJapanese(enabled)
    fun setCompactCards(enabled: Boolean) = preferences.setCompactCards(enabled)
}

data class GenresState(val items: List<VideoGenre> = emptyList(), val loading: Boolean = false, val error: String? = null)
