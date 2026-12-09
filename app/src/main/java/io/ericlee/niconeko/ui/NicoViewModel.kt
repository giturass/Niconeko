package io.ericlee.niconeko.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ericlee.niconeko.data.FeedController
import io.ericlee.niconeko.data.LocalLibrary
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.SnapshotRepository
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.VideoSort
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.creator.FollowController
import io.ericlee.niconeko.data.creator.FollowRepository
import io.ericlee.niconeko.data.account.AccountRepository
import io.ericlee.niconeko.data.account.AccountCookieJar
import io.ericlee.niconeko.data.actions.VideoActionController
import io.ericlee.niconeko.data.actions.VideoActionRepository
import io.ericlee.niconeko.data.actions.RemoteLibraryController
import io.ericlee.niconeko.data.live.LiveDiscoveryRepository
import io.ericlee.niconeko.data.live.LiveFeedController
import io.ericlee.niconeko.data.community.*
import io.ericlee.niconeko.data.genres.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class NicoViewModel(application: Application) : AndroidViewModel(application) {
    private val library = LocalLibrary(application.getSharedPreferences("niconeko", Context.MODE_PRIVATE))
    private val repository = SnapshotRepository()
    private val controller = FeedController(repository, viewModelScope)
    private val searchController = FeedController(repository, viewModelScope)
    private val liveController = LiveFeedController(viewModelScope, LiveDiscoveryRepository())
    val liveFeed = liveController.state

    private val accountRepository = AccountRepository(application)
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
    private var activePage = ""
    private var searchRequested = false
    private val genresRepository = GenresRepository()
    private val mutableGenres = MutableStateFlow(GenresState())
    val genres = mutableGenres.asStateFlow()
    private var genresJob: Job? = null
    val account = accountRepository.state
    val ranking = rankingController.state
    val activities = activityController.state

    val feed = controller.state
    val searchFeed = searchController.state
    // Old device-only bookmarks are retained on disk, but never shown as account confirmations.
    val favorites = videoActions.map { states -> states.values.filter { it.favorite == true }.map { it.video } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val history = library.history
    val watchLater = videoActions.map { states -> states.values.filter { it.watchLater == true }.map { it.video } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val searchHistory = library.searchHistory
    val settings = library.settings

    init {
        refreshAccount()
        refreshGenres()
        viewModelScope.launch {
            account.map { it.revision }.distinctUntilChanged().collect {
                actionController.accountChanged(account.value.revision, account.value.hasSession)
                remoteLibraryController.accountChanged(account.value.revision, account.value.hasSession)
                activityController.reset()
                followController.select(selectedCreator, account.value.revision, account.value.hasSession)
                if (activePage == "Activity" && account.value.hasSession) activityController.refresh()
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
    fun login(cookie: String) {
        accountJob?.cancel()
        accountJob = viewModelScope.launch { accountRepository.login(cookie) }
    }
    fun cancelLogin() { accountRepository.cancelPending(); accountJob?.cancel() }
    fun refreshAccount() {
        accountJob?.cancel()
        accountJob = viewModelScope.launch { accountRepository.refresh() }
    }
    fun logout() {
        accountJob?.cancel()
        accountRepository.logout()
        activityController.reset()
    }
    fun activatePage(page: String) {
        activePage = page
        if (page != "Home") controller.cancel()
        if (page != "Search") searchController.cancel()
        if (page != "Ranking") rankingController.cancel()
        if (page != "Activity") activityController.cancel()
        if (page != "Live") liveController.cancel()
        when (page) {
            "Home" -> if (feed.value.videos.isEmpty() && !feed.value.loading) controller.refresh()
            "Ranking" -> if (ranking.value.videos.isEmpty() && !ranking.value.loading) rankingController.refresh()
            "Activity" -> if (account.value.hasSession && activities.value.activities.isEmpty() && !activities.value.loading) activityController.refresh()
            "Search" -> if (searchRequested && searchFeed.value.videos.isEmpty() && !searchFeed.value.loading) searchController.refresh()
            "Live" -> liveController.activate()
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
        activityController.reset()
        if (activePage == "Activity" && account.value.hasSession) activityController.refresh()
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
        library.recordSearch(query)
        searchController.search(query)
    }
    fun searchAll(query: String) {
        searchRequested = true
        library.recordSearch(query)
        searchController.search(query, resetCategory = true)
    }
    fun selectSearchCategory(category: String) { if (validCategory(category)) searchController.selectCategory(category) }
    fun searchLive(query: String) = liveController.submit(query)
    fun refreshLive() = liveController.refresh()
    fun loadMoreLive() = liveController.loadMore()
    fun cancelLive() = liveController.cancel()
    fun resumeLive() = liveController.activate()
    fun selectSearchSort(sort: VideoSort) = searchController.selectSort(sort)
    fun refreshSearch() = searchController.refresh()
    fun loadMoreSearch() = searchController.loadMore()
    fun selectCategory(category: String) { if (validCategory(category)) controller.selectCategory(category) }
    fun selectSort(sort: VideoSort) = controller.selectSort(sort)
    fun refresh() = controller.refresh()
    fun loadMore() = controller.loadMore()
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
    fun recordWatch(video: Video) = library.recordWatch(video)
    fun clearHistory() = library.clearHistory()
    fun toggleWatchLater(video: Video) {
        actionController.accountChanged(account.value.revision, account.value.hasSession)
        actionController.toggleWatchLater(video)
    }
    fun clearSearchHistory() = library.clearSearchHistory()
    fun setThemeMode(mode: ThemeMode) = library.setThemeMode(mode)
    fun setDynamicColor(enabled: Boolean) = library.setDynamicColor(enabled)
    fun setAutoTranslate(enabled: Boolean) = library.setAutoTranslate(enabled)
    fun setCompactCards(enabled: Boolean) = library.setCompactCards(enabled)
}

data class GenresState(val items: List<VideoGenre> = emptyList(), val loading: Boolean = false, val error: String? = null)
