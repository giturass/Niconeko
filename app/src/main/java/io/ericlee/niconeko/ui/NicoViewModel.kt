package io.ericlee.niconeko.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ericlee.niconeko.data.FeedController
import io.ericlee.niconeko.data.preferences.AppPreferences
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.SnapshotRepository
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
    private val repository = SnapshotRepository()
    private val controller = FeedController(repository, viewModelScope)
    private val searchController = FeedController(repository, viewModelScope)
    private val accountRepository = AccountRepository(application)
    private val socialController = AccountSocialController(viewModelScope, AccountSocialService())
    private val systemNotifications = SystemNotifications(application)
    private val notificationsController = NotificationsController(viewModelScope,
        NotificationsRepository(accountRepository::sessionCookie)) { userId, items ->
        systemNotifications.deliver(userId, items.map {
            SystemNotificationMessage(it.id, it.title, it.body, unread = !it.read)
        })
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
    private val followController = FollowController(viewModelScope,
        FollowRepository(accountRepository::sessionCookie), onChanged = ::onFollowChanged)
    private var selectedCreator: Creator? = null
    val follow = followController.state
    private var accountJob: Job? = null
    private var activePage: AppPage = AppPage.None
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
    val ranking = rankingController.state
    val activities = activityController.state

    val feed = combine(account, controller.state, recommendationsController.state) { account, publicFeed, recommendations ->
        if (!account.hasSession) publicFeed
        else if (account.revision == recommendations.accountRevision) recommendations.feed else FeedState(loading = true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, controller.state.value)
    val liveFeed = combine(account, liveController.state) { account, live ->
        if (account.revision == live.accountRevision) live else LiveFeedState(loading = true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LiveFeedState())
    val watchHistory = combine(account, historyController.state) { account, history ->
        if (account.revision == history.accountRevision) history
        else WatchHistoryState(loading = account.hasSession, requiresLogin = !account.hasSession)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, WatchHistoryState())
    val searchFeed = searchController.state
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
                actionController.accountChanged(snapshot.revision, snapshot.hasSession)
                remoteLibraryController.accountChanged(snapshot.revision, snapshot.hasSession)
                liveController.accountChanged(snapshot.revision, snapshot.hasSession)
                recommendationsController.accountChanged(snapshot.revision, snapshot.hasSession)
                historyController.accountChanged(snapshot.revision, snapshot.hasSession)
                if (activePage == AppPage.Home && !homePaused) {
                    if (snapshot.hasSession) {
                        controller.cancel()
                        recommendationsController.activate()
                    } else {
                        recommendationsController.cancel()
                        if (controller.state.value.videos.isEmpty() && !controller.state.value.loading) controller.refresh()
                    }
                }
                activityController.reset()
                followController.select(selectedCreator, snapshot.revision, snapshot.hasSession)
                if (activePage == AppPage.Activity && snapshot.hasSession) activityController.refresh()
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
    private fun validCategory(category: String) = category == "全部" || genres.value.items.any { it.label == category }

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
    fun notificationsAllowed(): Boolean = systemNotifications.permissionAvailable()
    fun onNotificationPermissionChanged() = systemNotifications.permissionChanged()
    fun setNotificationsForeground(active: Boolean) {
        systemNotifications.foregroundActive(active)
        notificationsController.foregroundActive(active)
        if (active) systemNotifications.permissionChanged()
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
        accountRepository.logout()
    }
    fun activatePage(page: AppPage) {
        activePage = page
        val currentAccount = account.value
        if (page != AppPage.Home) { controller.cancel(); recommendationsController.cancel() }
        if (page != AppPage.Search) searchController.cancel()
        if (page != AppPage.Ranking) rankingController.cancel()
        if (page != AppPage.Activity) activityController.cancel()
        if (page != AppPage.Live) liveController.cancel()
        when (page) {
            AppPage.Home -> {
                homePaused = false
                if (currentAccount.hasSession) {
                    controller.cancel()
                    recommendationsController.accountChanged(currentAccount.revision, true)
                    recommendationsController.activate()
                } else {
                    recommendationsController.cancel()
                    if (controller.state.value.videos.isEmpty() && !controller.state.value.loading) controller.refresh()
                }
            }
            AppPage.Ranking -> if (ranking.value.videos.isEmpty() && !ranking.value.loading) rankingController.refresh()
            AppPage.Activity -> if (account.value.hasSession && activities.value.activities.isEmpty() && !activities.value.loading) activityController.refresh()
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
        if (account.value.hasSession) activityController.refresh() else refreshAccount()
    }
    fun loadMoreActivities() = activityController.loadMore()

    private fun onFollowChanged() {
        refreshAccountSocial()
        activityController.reset()
        if (activePage == AppPage.Activity && account.value.hasSession) activityController.refresh()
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

    fun search(query: String) {
        searchRequested = true
        preferences.recordSearch(query)
        searchController.search(query)
    }
    fun searchAll(query: String) {
        searchRequested = true
        preferences.recordSearch(query)
        searchController.search(query, resetCategory = true)
    }
    fun selectSearchCategory(category: String) { if (validCategory(category)) searchController.selectCategory(category) }
    private fun syncLiveAccount() {
        val currentAccount = account.value
        liveController.accountChanged(currentAccount.revision, currentAccount.hasSession)
    }
    fun searchLive(query: String) { syncLiveAccount(); liveController.submit(query) }
    fun refreshLive() { syncLiveAccount(); liveController.refresh() }
    fun loadMoreLive() { syncLiveAccount(); liveController.loadMore() }
    fun cancelLive() = liveController.cancel()
    fun resumeLive() { syncLiveAccount(); liveController.activate() }
    fun selectSearchSort(sort: VideoSort) = searchController.selectSort(sort)
    fun refreshSearch() = searchController.refresh()
    fun loadMoreSearch() = searchController.loadMore()
    fun selectCategory(category: String) { if (!account.value.hasSession && validCategory(category)) controller.selectCategory(category) }
    fun selectSort(sort: VideoSort) { if (!account.value.hasSession) controller.selectSort(sort) }
    fun refresh() {
        val currentAccount = account.value
        if (currentAccount.hasSession) {
            recommendationsController.accountChanged(currentAccount.revision, true)
            recommendationsController.refresh()
        } else controller.refresh()
    }
    fun loadMore() { if (account.value.hasSession) recommendationsController.loadMore() else controller.loadMore() }
    fun cancelHome() { homePaused = true; controller.cancel(); recommendationsController.cancel() }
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
    fun setTranslationApi(endpoint: String, apiKey: String, model: String = "") =
        preferences.setTranslationApi(endpoint, apiKey, model)
}

data class GenresState(val items: List<VideoGenre> = emptyList(), val loading: Boolean = false, val error: String? = null)
