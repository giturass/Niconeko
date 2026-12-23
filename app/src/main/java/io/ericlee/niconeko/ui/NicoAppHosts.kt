package io.ericlee.niconeko.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.account.SocialTab
import io.ericlee.niconeko.data.live.LiveProgram
import io.ericlee.niconeko.data.notifications.NotificationItem
import io.ericlee.niconeko.ui.account.SocialRelationsScreen
import io.ericlee.niconeko.ui.actions.AccountLibraryScreen
import io.ericlee.niconeko.ui.actions.FavoritePickerSheet
import io.ericlee.niconeko.ui.actions.MyAccountScreen
import io.ericlee.niconeko.ui.actions.VideoActionLoginDialog
import io.ericlee.niconeko.ui.creator.CreatorPresentation
import io.ericlee.niconeko.ui.creator.CreatorProfileScreen
import io.ericlee.niconeko.ui.history.WatchHistoryScreen
import io.ericlee.niconeko.ui.live.LiveBrowseScreen
import io.ericlee.niconeko.ui.navigation.DeepLinkTarget
import io.ericlee.niconeko.ui.notifications.NotificationsScreen
import io.ericlee.niconeko.ui.player.VideoDetailScreen
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomeOrSearchPageHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    settings: AppSettings,
    account: AccountState,
    searching: Boolean,
    homeLive: Boolean,
    homeGrid: LazyGridState,
    searchGrid: LazyGridState,
    onHomeLiveChange: (Boolean) -> Unit,
    onOpenAccountSheet: () -> Unit,
    onOpenVideo: (Video) -> Unit,
    onOpenLive: (LiveProgram) -> Unit,
    onSearchVideo: (String) -> Unit,
    onSearchVideoAll: (String) -> Unit,
    onSearchLive: (String) -> Unit,
    onGoSearch: () -> Unit,
    onExitSearch: () -> Unit,
) {
    val pageEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Column(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = !searching) {
            HomeHeader(
                live = homeLive,
                onVideo = { translationModel.cancelPending(); onHomeLiveChange(false) },
                onLive = { translationModel.cancelPending(); onHomeLiveChange(true) },
                onAccount = onOpenAccountSheet,
                avatarUrl = account.profile?.avatarUrl,
            )
        }
        AnimatedContent(
            targetState = !searching && homeLive,
            transitionSpec = { fadeIn(pageEffectsSpec) togetherWith fadeOut(pageEffectsSpec) },
            label = "homeFeedModeTransition",
        ) { showLive ->
            if (showLive) {
                val liveFeed by model.liveFeed.collectAsStateWithLifecycle()
                LiveBrowseScreen(
                    state = liveFeed,
                    settings = settings,
                    translationModel = translationModel,
                    onRefresh = model::refreshLive,
                    onLoadMore = model::loadMoreLive,
                    onSearch = onSearchLive,
                    onOpen = onOpenLive,
                )
            } else {
                val feed by (if (searching) model.searchFeed else model.feed).collectAsStateWithLifecycle()
                val genres by model.genres.collectAsStateWithLifecycle()
                val favorites by model.favorites.collectAsStateWithLifecycle()
                val watchLater by model.watchLater.collectAsStateWithLifecycle()
                val searchHistory by model.searchHistory.collectAsStateWithLifecycle()
                FeedScreen(
                    searchMode = searching,
                    feed = feed,
                    favorites = favorites,
                    onSearch = onSearchVideo,
                    onSearchAll = onSearchVideoAll,
                    onCategory = model::selectSearchCategory,
                    onSort = model::selectSearchSort,
                    onRefresh = if (searching) model::refreshSearch else model::refresh,
                    onLoadMore = if (searching) model::loadMoreSearch else model::loadMore,
                    onOpen = onOpenVideo,
                    onSave = model::toggleFavorite,
                    onGoSearch = onGoSearch,
                    settings = settings,
                    translationModel = translationModel,
                    watchLater = watchLater,
                    onQueue = model::toggleWatchLater,
                    searches = searchHistory,
                    onClearSearches = model::clearSearchHistory,
                    gridState = if (searching) searchGrid else homeGrid,
                    onBack = onExitSearch,
                    genres = genres,
                    onRetryGenres = model::refreshGenres,
                    recommendations = !searching,
                )
            }
        }
    }
}

@Composable
internal fun CreatorProfilePageHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    profile: Creator,
    settings: AppSettings,
    isSelf: Boolean,
    onBack: () -> Unit,
    onOpen: (Video) -> Unit,
    onLogin: () -> Unit,
) {
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val watchLater by model.watchLater.collectAsStateWithLifecycle()
    val follow by model.follow.collectAsStateWithLifecycle()
    CreatorProfileScreen(
        creator = profile,
        settings = settings,
        translationModel = translationModel,
        favorites = favorites,
        watchLater = watchLater,
        onBack = onBack,
        onOpen = onOpen,
        onSave = model::toggleFavorite,
        onQueue = model::toggleWatchLater,
        follow = follow,
        onToggleFollow = model::toggleFollow,
        onRefreshFollow = model::refreshFollow,
        onLogin = onLogin,
        isSelf = isSelf,
    )
}

@Composable
internal fun SettingsPageHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    settings: AppSettings,
    onBack: () -> Unit,
) {
    val clearingTranslations by translationModel.clearingCache.collectAsStateWithLifecycle()
    SettingsScreen(
        settings = settings,
        onTheme = model::setThemeMode,
        onDynamic = model::setDynamicColor,
        onTranslate = model::setAutoTranslate,
        onTranslateComments = model::setTranslateComments,
        onTranslateOutgoingToJapanese = model::setTranslateOutgoingToJapanese,
        onCompact = model::setCompactCards,
        onTranslationApi = model::setTranslationApi,
        onTestTranslationApi = translationModel::testApiConnection,
        onClearTranslations = translationModel::clearCache,
        clearingTranslations = clearingTranslations,
        onBack = onBack,
    )
}

@Composable
internal fun WatchHistoryPageHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    account: AccountState,
    settings: AppSettings,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onOpen: (Video) -> Unit,
) {
    val watchHistory by model.watchHistory.collectAsStateWithLifecycle()
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val watchLater by model.watchLater.collectAsStateWithLifecycle()
    WatchHistoryScreen(
        state = watchHistory,
        account = account,
        settings = settings,
        translationModel = translationModel,
        favorites = favorites,
        watchLater = watchLater,
        onBack = onBack,
        onLogin = onLogin,
        onRefresh = model::refreshWatchHistory,
        onLoadMore = model::loadMoreWatchHistory,
        onOpen = onOpen,
        onSave = model::toggleFavorite,
        onQueue = model::toggleWatchLater,
    )
}

@Composable
internal fun NotificationsPageHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    account: AccountState,
    notificationsAllowed: Boolean,
    autoTranslate: Boolean,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onOpenTarget: (NotificationItem) -> Unit,
    onRequestPermission: () -> Unit,
) {
    val notifications by model.notifications.collectAsStateWithLifecycle()
    NotificationsScreen(
        state = notifications,
        account = account,
        notificationsAllowed = notificationsAllowed,
        autoTranslate = autoTranslate,
        translationModel = translationModel,
        onBack = onBack,
        onLogin = onLogin,
        onRefresh = model::refreshNotifications,
        onLoadMore = model::loadMoreNotifications,
        onMarkRead = model::markNotificationRead,
        onOpenTarget = onOpenTarget,
        onRequestPermission = onRequestPermission,
    )
}

@Composable
internal fun SocialRelationsPageHost(
    model: NicoViewModel,
    account: AccountState,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onSelectTab: (SocialTab) -> Unit,
    onOpenCreator: (Creator) -> Unit,
) {
    val socialRelations by model.socialRelations.collectAsStateWithLifecycle()
    SocialRelationsScreen(
        state = socialRelations,
        account = account,
        onBack = onBack,
        onLogin = onLogin,
        onSelectTab = onSelectTab,
        onRefresh = model::refreshSocialRelations,
        onLoadMore = model::loadMoreSocialRelations,
        onUnfollow = model::unfollowRelation,
        onToggleFollow = model::toggleFollowRelation,
        onOpenCreator = onOpenCreator,
        onDismissActionError = model::dismissSocialActionError,
    )
}

@Composable
internal fun AccountLibraryPageHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    kind: String,
    account: AccountState,
    settings: AppSettings,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onOpen: (Video) -> Unit,
) {
    val remoteLibrary by model.remoteLibrary.collectAsStateWithLifecycle()
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val watchLater by model.watchLater.collectAsStateWithLifecycle()
    AccountLibraryScreen(
        kind = kind,
        state = remoteLibrary,
        account = account,
        settings = settings,
        translationModel = translationModel,
        favorites = favorites,
        watchLater = watchLater,
        onBack = onBack,
        onLogin = onLogin,
        onRefresh = model::refreshRemoteLibrary,
        onLoadMore = model::loadMoreRemoteLibrary,
        onSelectList = model::selectLibraryList,
        onOpen = onOpen,
        onSave = model::toggleFavorite,
        onQueue = if (kind == "Favorites") model::toggleWatchLater else model::removeWatchLater,
        onDeleteList = model::deleteFavoriteList,
    )
}

@Composable
internal fun MyAccountPageHost(
    model: NicoViewModel,
    account: AccountState,
    hasUnread: Boolean,
    onLogin: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenFollowers: () -> Unit,
    onOpenFollowing: () -> Unit,
    onNotifications: () -> Unit,
    onHistory: () -> Unit,
    onFavorites: () -> Unit,
    onWatchLater: () -> Unit,
    onSettings: () -> Unit,
) {
    val accountSocial by model.accountSocial.collectAsStateWithLifecycle()
    MyAccountScreen(
        account = account,
        social = accountSocial,
        onLogin = onLogin,
        onLogout = model::logout,
        onRefreshSocial = model::refreshAccountSocial,
        onOpenProfile = onOpenProfile,
        onOpenFollowers = onOpenFollowers,
        onOpenFollowing = onOpenFollowing,
        onNotifications = onNotifications,
        onHistory = onHistory,
        onFavorites = onFavorites,
        onWatchLater = onWatchLater,
        onSettings = onSettings,
        hasUnread = hasUnread,
    )
}

@Composable
internal fun RankingPageHost(
    model: NicoViewModel,
    settings: AppSettings,
    translationModel: TranslationViewModel,
    onOpenVideo: (Video) -> Unit,
    onSearch: () -> Unit,
) {
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val watchLater by model.watchLater.collectAsStateWithLifecycle()
    RankingScreen(model, settings, translationModel, favorites, watchLater, onOpenVideo, onSearch = onSearch)
}

@Composable
internal fun ActivityPageHost(
    model: NicoViewModel,
    settings: AppSettings,
    translationModel: TranslationViewModel,
    onOpenVideo: (Video) -> Unit,
    onOpenLive: (LiveProgram) -> Unit,
    onLogin: () -> Unit,
    onSearch: () -> Unit,
    onOpenCreator: (Creator) -> Unit,
) {
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val watchLater by model.watchLater.collectAsStateWithLifecycle()
    ActivityScreen(
        model = model,
        settings = settings,
        translationModel = translationModel,
        favorites = favorites,
        watchLater = watchLater,
        onOpen = onOpenVideo,
        onOpenLive = onOpenLive,
        onLogin = onLogin,
        onSearch = onSearch,
        onOpenCreator = onOpenCreator,
    )
}

@Composable
internal fun VideoDetailHost(
    model: NicoViewModel,
    translationModel: TranslationViewModel,
    video: Video,
    settings: AppSettings,
    modifier: Modifier,
    minimized: Boolean,
    retainExistingSession: Boolean,
    creator: CreatorPresentation,
    onExpand: () -> Unit,
    onCloseMini: () -> Unit,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onOpenCreator: (Creator) -> Unit,
    onVideoMetadata: (Video) -> Unit,
    onLiveEnded: () -> Unit,
    onTagClick: (String) -> Unit,
    onOpenVideo: (Video) -> Unit,
    onOpenDeepLink: (DeepLinkTarget) -> Unit,
) {
    val actionState by remember(model, video.id) {
        model.videoActions.map { it[video.id] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    val follow by model.follow.collectAsStateWithLifecycle()
    VideoDetailScreen(
        video = video,
        isFavorite = actionState?.favorite == true,
        modifier = modifier,
        minimized = minimized,
        onExpand = onExpand,
        onCloseMini = onCloseMini,
        onBack = onBack,
        onToggleFavorite = { model.toggleFavorite(video) },
        actionState = actionState,
        onToggleLike = { model.toggleLike(video) },
        onRefreshActions = { model.refreshVideoActions(video) },
        translationModel = translationModel,
        autoTranslate = settings.autoTranslate,
        translateComments = settings.translateComments,
        translateOutgoingToJapanese = settings.translateOutgoingToJapanese,
        isWatchLater = actionState?.watchLater == true,
        onToggleWatchLater = { model.toggleWatchLater(video) },
        sessionCookie = model.sessionCookie(),
        retainExistingSession = retainExistingSession,
        creator = creator,
        follow = follow,
        onToggleFollow = model::toggleFollow,
        onRefreshFollow = model::refreshFollow,
        onLogin = onLogin,
        onOpenCreator = onOpenCreator,
        onVideoMetadata = onVideoMetadata,
        onPlaybackLikeKnown = { liked -> model.onPlaybackLikeKnown(video, liked) },
        onLiveEnded = onLiveEnded,
        onTagClick = onTagClick,
        onOpenVideo = onOpenVideo,
        onOpenDeepLink = onOpenDeepLink,
    )
}

@Composable
internal fun ProfileSheetHost(
    model: NicoViewModel,
    account: AccountState,
    onDismiss: () -> Unit,
    onLogin: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenFollowers: () -> Unit,
    onOpenFollowing: () -> Unit,
) {
    val accountSocial by model.accountSocial.collectAsStateWithLifecycle()
    ProfileSheet(
        state = account,
        onDismiss = onDismiss,
        onLogin = onLogin,
        onLogout = model::logout,
        social = accountSocial,
        onRefreshSocial = model::refreshAccountSocial,
        onOpenProfile = onOpenProfile,
        onOpenFollowers = onOpenFollowers,
        onOpenFollowing = onOpenFollowing,
    )
}

@Composable
internal fun FavoriteDialogHost(model: NicoViewModel) {
    val favoriteDialog by model.favoriteDialog.collectAsStateWithLifecycle()
    favoriteDialog?.let { picker ->
        FavoritePickerSheet(
            state = picker,
            onToggleList = model::toggleFavoriteList,
            onCreateList = model::createFavoriteList,
            onDeleteList = model::deleteFavoriteList,
            onRetry = { model.toggleFavorite(picker.video) },
            onDismiss = model::dismissFavoriteDialog,
        )
    }
}

@Composable
internal fun ActionFeedbackHost(
    model: NicoViewModel,
    snackbarHostState: SnackbarHostState,
    onOpenLogin: () -> Unit,
) {
    val actionFeedback by model.actionFeedback.collectAsStateWithLifecycle()
    LaunchedEffect(actionFeedback) {
        actionFeedback?.takeIf { !it.requiresLogin }?.let {
            snackbarHostState.showSnackbar(it.message)
            model.dismissFeedback()
        }
    }
    actionFeedback?.takeIf { it.requiresLogin }?.let { feedback ->
        VideoActionLoginDialog(
            feedback = feedback,
            onLogin = { model.dismissFeedback(); model.dismissFavoriteDialog(); onOpenLogin() },
            onDismiss = model::dismissFeedback,
        )
    }
}
