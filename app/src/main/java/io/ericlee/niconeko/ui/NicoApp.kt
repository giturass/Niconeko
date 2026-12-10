package io.ericlee.niconeko.ui

import android.app.Activity
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.ericlee.niconeko.data.account.OfficialLoginPolicy
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import io.ericlee.niconeko.data.translation.TranslationApiConfig
import io.ericlee.niconeko.data.translation.TranslationRepository
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import io.ericlee.niconeko.BuildConfig
import io.ericlee.niconeko.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.ericlee.niconeko.data.*
import io.ericlee.niconeko.data.live.LiveProgram
import io.ericlee.niconeko.data.live.parseLiveProgramId
import io.ericlee.niconeko.data.live.toPlaybackItem
import io.ericlee.niconeko.ui.live.LiveBrowseScreen
import io.ericlee.niconeko.data.actions.*
import io.ericlee.niconeko.ui.components.*
import io.ericlee.niconeko.ui.actions.FavoritePickerSheet
import io.ericlee.niconeko.ui.actions.VideoActionLoginDialog
import io.ericlee.niconeko.ui.actions.MyAccountScreen
import io.ericlee.niconeko.ui.actions.AccountLibraryScreen
import io.ericlee.niconeko.ui.history.WatchHistoryScreen
import io.ericlee.niconeko.ui.notifications.NotificationsScreen
import io.ericlee.niconeko.ui.notifications.NotificationTarget
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import io.ericlee.niconeko.ui.creator.rememberCreator
import io.ericlee.niconeko.ui.creator.CreatorPresentation
import io.ericlee.niconeko.ui.creator.CreatorProfileScreen
import io.ericlee.niconeko.ui.player.VideoDetailScreen
import io.ericlee.niconeko.ui.player.rememberPictureInPictureMode
import io.ericlee.niconeko.data.player.PlaybackService
import io.ericlee.niconeko.ui.theme.NicoTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val SaveableJson = Json { ignoreUnknownKeys = true }

private enum class Destination(val label: String, val symbol: NicoSymbol) {
    Home("首页", NicoSymbol.Home), Ranking("排行榜", NicoSymbol.Ranking),
    Activity("动态", NicoSymbol.Activity), My("我的", NicoSymbol.Person),
}

private enum class MyPage { Account, Notifications, History, Favorites, WatchLater, Settings }

@Composable
private fun DestinationIcon(destination: Destination, hasUnread: Boolean) {
    if (destination == Destination.My && hasUnread) BadgedBox(badge = { Badge() }) {
        NicoIcon(destination.symbol, "我的，有未读消息")
    } else NicoIcon(destination.symbol)
}

@Composable
fun NicoApp(model: NicoViewModel = viewModel(), translationModel: TranslationViewModel = viewModel(),
    notificationTarget: NotificationTarget? = null, onNotificationHandled: () -> Unit = {}) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val homeFeed by model.feed.collectAsStateWithLifecycle()
    val liveFeed by model.liveFeed.collectAsStateWithLifecycle()
    val genres by model.genres.collectAsStateWithLifecycle()
    val searchFeed by model.searchFeed.collectAsStateWithLifecycle()
    val watchLater by model.watchLater.collectAsStateWithLifecycle()
    val searchHistory by model.searchHistory.collectAsStateWithLifecycle()
    val stateHolder = rememberSaveableStateHolder()
    val clearingTranslations by translationModel.clearingCache.collectAsStateWithLifecycle()
    val homeGrid = rememberLazyGridState()
    val searchGrid = rememberLazyGridState()
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val favoriteIds = remember(favorites) { favorites.mapTo(HashSet(favorites.size)) { it.id } }
    val watchLaterIds = remember(watchLater) { watchLater.mapTo(HashSet(watchLater.size)) { it.id } }
    var destination by rememberSaveable { mutableStateOf(Destination.Home) }
    var myPage by rememberSaveable { mutableStateOf(MyPage.Account) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var homeLive by rememberSaveable { mutableStateOf(false) }
    var showAccountSheet by remember { mutableStateOf(false) }
    var showSwitcherSheet by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var switchingTo by remember { mutableStateOf<String?>(null) }
    val account by model.account.collectAsStateWithLifecycle()
    val accountSocial by model.accountSocial.collectAsStateWithLifecycle()
    val notifications by model.notifications.collectAsStateWithLifecycle()
    val openAccountLogin: () -> Unit = {
        if (account.savedAccounts.isNotEmpty()) showSwitcherSheet = true else showLogin = true
    }
    LaunchedEffect(account.loading, account.profile?.userId, switchingTo) {
        if (!account.loading && switchingTo != null && account.hasSession && account.profile?.userId == switchingTo) {
            switchingTo = null
            showSwitcherSheet = false
        }
    }
    LaunchedEffect(account.revision) { homeGrid.scrollToItem(0) }
    val follow by model.follow.collectAsStateWithLifecycle()
    val videoActions by model.videoActions.collectAsStateWithLifecycle()
    val favoriteDialog by model.favoriteDialog.collectAsStateWithLifecycle()
    val actionFeedback by model.actionFeedback.collectAsStateWithLifecycle()
    val remoteLibrary by model.remoteLibrary.collectAsStateWithLifecycle()
    val watchHistory by model.watchHistory.collectAsStateWithLifecycle()
    val actionSnackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val permissionPreferences = remember(context) { context.getSharedPreferences("niconeko_notification_ui", android.content.Context.MODE_PRIVATE) }
    var notificationsAllowed by remember { mutableStateOf(model.notificationsAllowed()) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = model.notificationsAllowed()
        model.onNotificationPermissionChanged()
    }
    val notificationSettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        notificationsAllowed = model.notificationsAllowed()
        model.onNotificationPermissionChanged()
    }
    val requestNotificationPermission: () -> Unit = {
        val denied = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
            Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        val activity = context as? Activity
        val canAsk = !permissionPreferences.getBoolean("requested", false) ||
            (Build.VERSION.SDK_INT >= 33 && activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true)
        if (denied && canAsk) {
            permissionPreferences.edit { putBoolean("requested", true) }
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            notificationSettingsLauncher.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }
    val loginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val attemptId = result.data?.getLongExtra(OfficialLoginPolicy.EXTRA_ATTEMPT_ID, 0L) ?: 0L
            model.completeWebLogin(attemptId)
        } else {
            val attemptId = result.data?.getLongExtra(OfficialLoginPolicy.EXTRA_ATTEMPT_ID, 0L) ?: 0L
            model.cancelWebLogin(attemptId)
        }
    }
    LaunchedEffect(showLogin) {
        if (showLogin) {
            showLogin = false
            if (model.beginWebLogin()) {
                try { loginLauncher.launch(Intent(context, AccountLoginActivity::class.java)) }
                catch (_: Exception) {
                    model.cancelWebLogin(0L)
                    android.widget.Toast.makeText(context, "无法打开登录页面。", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val inPictureInPicture = rememberPictureInPictureMode()
    val actionLifecycle = LocalLifecycleOwner.current.lifecycle
    val restoredVideoId = remember { PlaybackService.currentVideo.value?.id }
    var minimized by rememberSaveable { mutableStateOf(false) }
    var bottomNavigationHeight by remember { mutableIntStateOf(0) }
    var selectedVideo by rememberSaveable { mutableStateOf(PlaybackService.currentVideo.value?.let { SaveableJson.encodeToString(it) }) }
    val video = remember(selectedVideo) { selectedVideo?.let { runCatching { SaveableJson.decodeFromString<Video>(it) }.getOrNull() } }
    var selectedProfile by rememberSaveable { mutableStateOf<String?>(null) }
    var profileReturnVideoId by rememberSaveable { mutableStateOf<String?>(null) }
    val profile = remember(selectedProfile) { selectedProfile?.let { runCatching { SaveableJson.decodeFromString<Creator>(it) }.getOrNull() } }
    val mySubpage = destination == Destination.My && myPage != MyPage.Account
    val showNavigation = !searching && profile == null && !mySubpage
    val activeLibraryKind = when {
        searching || profile != null || (video != null && !minimized) || inPictureInPicture -> null
        destination != Destination.My -> null
        myPage == MyPage.Favorites -> "Favorites"
        myPage == MyPage.WatchLater -> "WatchLater"
        else -> null
    }
    val showingHistory = destination == Destination.My && myPage == MyPage.History &&
        !searching && profile == null && (video == null || minimized) && !inPictureInPicture
    val showingNotifications = destination == Destination.My && myPage == MyPage.Notifications &&
        !searching && profile == null && (video == null || minimized) && !inPictureInPicture
    LaunchedEffect(showingNotifications, account.hasSession) {
        if (showingNotifications && account.hasSession && Build.VERSION.SDK_INT >= 33 &&
            !permissionPreferences.getBoolean("requested", false) && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestNotificationPermission()
    }
    LaunchedEffect(notificationTarget, account.loading, account.profile?.userId) {
        val target = notificationTarget
        if (target != null && !account.loading) {
            searching = false
            selectedProfile = null
            profileReturnVideoId = null
            minimized = video != null
            destination = Destination.My
            myPage = MyPage.Notifications
            if (!account.hasSession || account.profile?.userId != target.userId) {
                if (account.savedAccounts.isNotEmpty()) showSwitcherSheet = true else showLogin = true
            }
            onNotificationHandled()
        }
    }
    val creator = video?.let {
        if (it.isLive) CreatorPresentation(creator = it.creator?.takeIf(Creator::isValid))
        else rememberCreator(it, enabled = !minimized && !inPictureInPicture)
    }
    LaunchedEffect(profile, creator?.creator, video?.id, minimized, inPictureInPicture) {
        when {
            inPictureInPicture -> model.clearCreator()
            video != null && !minimized -> model.selectCreator(creator?.creator)
            profile != null -> model.selectCreator(profile)
            else -> model.clearCreator()
        }
    }
    LaunchedEffect(video?.id, minimized, inPictureInPicture, account.revision) {
        model.selectVideoActions(video?.takeIf { !it.isLive && !minimized && !inPictureInPicture })
    }
    LaunchedEffect(activeLibraryKind, account.revision) {
        model.selectRemoteLibrary(activeLibraryKind)
    }
    LaunchedEffect(showingHistory, account.revision) { model.selectWatchHistory(showingHistory) }
    LaunchedEffect(showingNotifications, account.revision) { model.selectNotifications(showingNotifications) }
    val activeActionsVideo by rememberUpdatedState(video?.takeIf { !it.isLive && !minimized && !inPictureInPicture })
    val showingLiveFeed by rememberUpdatedState(destination == Destination.Home && homeLive && !searching && profile == null && (video == null || minimized))
    val showingHomeFeed by rememberUpdatedState(destination == Destination.Home && !homeLive && !searching && profile == null && (video == null || minimized))
    val resumedHistory by rememberUpdatedState(showingHistory)
    val resumedLibraryKind by rememberUpdatedState(activeLibraryKind)
    val accountSheetVisible by rememberUpdatedState(showAccountSheet || showSwitcherSheet)
    val showingMyAccount by rememberUpdatedState(destination == Destination.My && myPage == MyPage.Account &&
        !searching && profile == null && (video == null || minimized))
    DisposableEffect(model, actionLifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    model.cancelVideoActions(); model.cancelRemoteLibrary(); model.cancelLive()
                    model.cancelHome(); model.cancelWatchHistory()
                    model.cancelAccountSocial()
                    model.setNotificationsForeground(false)
                }
                Lifecycle.Event.ON_START -> {
                    notificationsAllowed = model.notificationsAllowed()
                    model.setNotificationsForeground(true)
                    activeActionsVideo?.let(model::refreshVideoActions)
                    if (resumedLibraryKind != null) model.refreshRemoteLibrary()
                    if (showingLiveFeed) model.resumeLive()
                    if (showingHomeFeed) model.resumeHome()
                    if (resumedHistory) model.selectWatchHistory(true)
                    if (showingMyAccount || accountSheetVisible) model.refreshAccountSocial()
                }
                else -> Unit
            }
        }
        actionLifecycle.addObserver(observer)
        if (actionLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.setNotificationsForeground(true)
        onDispose { actionLifecycle.removeObserver(observer); model.setNotificationsForeground(false) }
    }
    LaunchedEffect(actionFeedback) {
        actionFeedback?.takeIf { !it.requiresLogin }?.let {
            actionSnackbar.showSnackbar(it.message)
            model.dismissFeedback()
        }
    }
    DisposableEffect(model) { onDispose {
        model.clearCreator(); model.selectVideoActions(null); model.selectRemoteLibrary(null); model.cancelLive()
        model.cancelHome(); model.cancelWatchHistory()
        model.cancelAccountSocial()
        model.selectNotifications(false)
    } }
    val openVideo: (Video) -> Unit = {
        translationModel.cancelPending()
        profileReturnVideoId = null
        selectedVideo = Json.encodeToString(it)
        minimized = false
    }
    val openLive: (LiveProgram) -> Unit = { program ->
        openVideo(program.toPlaybackItem())
    }
    val searchLive: (String) -> Unit = { input ->
        val id = parseLiveProgramId(input)
        if (id == null) model.searchLive(input)
        else openLive(LiveProgram(id = id, title = id))
    }
    val openCreator: (Creator) -> Unit = {
        if (it.isValid) {
            translationModel.cancelPending()
            profileReturnVideoId = video?.takeIf { !minimized }?.id
            selectedProfile = Json.encodeToString(it)
            minimized = video != null
        }
    }
    val closeCreator: () -> Unit = {
        translationModel.cancelPending()
        selectedProfile = null
        if (video != null && video.id == profileReturnVideoId) minimized = false
        profileReturnVideoId = null
    }
    val openNotification: (io.ericlee.niconeko.data.notifications.NotificationItem) -> Unit = { item ->
        model.markNotificationRead(item.id)
        val url = item.targetUrl?.toHttpUrlOrNull()
        val path = url?.pathSegments.orEmpty()
        val id = path.getOrNull(1)
        when {
            url?.isHttps == true && url.host in setOf("www.nicovideo.jp", "nicovideo.jp") &&
                path.size == 2 && path.firstOrNull() == "watch" && id != null && videoIdPattern.matches(id) ->
                openVideo(Video(id, item.body.ifBlank { item.title }, "", countsKnown = false))
            url?.isHttps == true && url.host == "live.nicovideo.jp" && path.size == 2 &&
                path.firstOrNull() == "watch" && id != null && parseLiveProgramId(id) != null ->
                openLive(LiveProgram(id = id, title = item.body.ifBlank { item.title }))
            url?.isHttps == true && url.host in setOf("www.nicovideo.jp", "nicovideo.jp") &&
                path.size == 2 && path.firstOrNull() == "user" && id != null && Creator(id, "").isValid ->
                openCreator(Creator(id, ""))
            item.targetUrl != null -> android.widget.Toast.makeText(context, "该消息暂不支持应用内打开。", android.widget.Toast.LENGTH_SHORT).show()
            else -> Unit
        }
    }
    val navigate: (Destination) -> Unit = { target ->
        translationModel.cancelPending()
        selectedProfile = null
        profileReturnVideoId = null
        searching = false
        destination = target
        myPage = MyPage.Account
    }
    LaunchedEffect(settings.autoTranslate, settings.translateComments) {
        if (!settings.autoTranslate && !settings.translateComments) translationModel.cancelPending()
    }
    LaunchedEffect(settings.translationApi) {
        translationModel.updateApiConfig(settings.translationApi)
    }
    BackHandler((video == null || minimized) && (profile != null || searching || destination != Destination.Home)) {
        when {
            profile != null -> closeCreator()
            searching -> searching = false
            mySubpage -> myPage = MyPage.Account
            else -> navigate(Destination.Home)
        }
    }
    LaunchedEffect(destination, myPage, homeLive, searching, video?.id, minimized, profile?.key) {
        model.activatePage(when {
            video != null && !minimized -> "Overlay"
            profile != null -> "Creator"
            searching -> "Search"
            destination == Destination.Home && homeLive -> "Live"
            destination == Destination.My -> if (myPage == MyPage.Account) "My" else myPage.name
            else -> destination.name
        })
    }
    NicoTheme(settings) {
        val view = LocalView.current
        val isLight = MaterialTheme.colorScheme.background.red > 0.5f
        SideEffect {
            (view.context as? Activity)?.window?.let {
                WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = isLight && (video == null || minimized)
                    isAppearanceLightNavigationBars = isLight
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints {
                val expanded = maxWidth >= 840.dp
                val mini = video != null && minimized && !inPictureInPicture
                val systemBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val navigationHeight = with(LocalDensity.current) { bottomNavigationHeight.toDp() }
                if (video == null || mini) {
                    Row(Modifier.fillMaxSize()) {
                        if (expanded && showNavigation) NavigationRail(Modifier.fillMaxHeight(), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Spacer(Modifier.height(24.dp))
                            Image(painterResource(R.drawable.niconeko_logo), stringResource(R.string.app_name),
                                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)))
                            Spacer(Modifier.height(40.dp))
                            Destination.entries.forEach { target ->
                                NavigationRailItem(destination == target, { navigate(target) },
                                    icon = { DestinationIcon(target, notifications.hasUnread == true) }, label = { Text(target.label) })
                            }
                        }
                        Scaffold(
                            modifier = Modifier.weight(1f),
                            containerColor = MaterialTheme.colorScheme.background,
                            bottomBar = {
                                Column {
                                if (mini) Spacer(Modifier.height(72.dp))
                                if (!expanded && showNavigation) NavigationBar(
                                    modifier = Modifier.onSizeChanged { bottomNavigationHeight = it.height },
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ) {
                                    Destination.entries.forEach { target ->
                                        NavigationBarItem(destination == target, { navigate(target) },
                                            icon = { DestinationIcon(target, notifications.hasUnread == true) }, label = { Text(target.label) })
                                    }
                                } else if (mini) Spacer(Modifier.height(systemBottom))
                                }
                            },
                        ) { insets ->
                            Box(Modifier.padding(insets)) {
                                stateHolder.SaveableStateProvider(profile?.let { "Creator:${it.key}" }
                                    ?: if (searching) "Search" else if (destination == Destination.My) "My:${myPage.name}" else destination.name) {
                                    when {
                                        profile != null -> CreatorProfileScreen(profile, settings, translationModel, favorites, watchLater,
                                            onBack = closeCreator, onOpen = openVideo,
                                            onSave = model::toggleFavorite, onQueue = model::toggleWatchLater,
                                            follow = follow, onToggleFollow = model::toggleFollow,
                                            onRefreshFollow = model::refreshFollow, onLogin = openAccountLogin)
                                        searching || destination == Destination.Home -> {
                                            Column(Modifier.fillMaxSize()) {
                                            if (!searching) HomeHeader(homeLive,
                                                onVideo = { translationModel.cancelPending(); homeLive = false },
                                                onLive = { translationModel.cancelPending(); homeLive = true },
                                                onAccount = { showAccountSheet = true }, avatarUrl = account.profile?.avatarUrl)
                                            if (!searching && homeLive) LiveBrowseScreen(liveFeed, settings, translationModel,
                                                onRefresh = model::refreshLive, onLoadMore = model::loadMoreLive,
                                                onSearch = searchLive, onOpen = openLive)
                                            else
                                            FeedScreen(
                                                searchMode = searching, feed = if (searching) searchFeed else homeFeed,
                                                favorites = favorites, onSearch = model::search,
                                                onSearchAll = model::searchAll,
                                                onCategory = if (searching) model::selectSearchCategory else model::selectCategory,
                                                onSort = if (searching) model::selectSearchSort else model::selectSort,
                                                onRefresh = if (searching) model::refreshSearch else model::refresh,
                                                onLoadMore = if (searching) model::loadMoreSearch else model::loadMore,
                                                onOpen = openVideo, onSave = model::toggleFavorite,
                                                onGoSearch = { searching = true },
                                                settings = settings, translationModel = translationModel,
                                                watchLater = watchLater, onQueue = model::toggleWatchLater,
                                                searches = searchHistory, onClearSearches = model::clearSearchHistory,
                                                gridState = if (searching) searchGrid else homeGrid,
                                                onBack = { searching = false },
                                                genres = genres, onRetryGenres = model::refreshGenres,
                                                recommendations = !searching && account.hasSession,
                                            )
                                            }
                                        }
                                        destination == Destination.My && myPage == MyPage.Settings -> SettingsScreen(settings,
                                            model::setThemeMode, model::setDynamicColor, model::setAutoTranslate,
                                            model::setTranslateComments, model::setTranslateOutgoingToJapanese,
                                            model::setCompactCards, model::setTranslationApi,
                                            translationModel::clearCache, clearingTranslations,
                                            onBack = { myPage = MyPage.Account })
                                        destination == Destination.My && myPage == MyPage.History -> WatchHistoryScreen(
                                            state = watchHistory, account = account, settings = settings,
                                            translationModel = translationModel, favorites = favorites, watchLater = watchLater,
                                            onBack = { myPage = MyPage.Account }, onLogin = openAccountLogin,
                                            onRefresh = model::refreshWatchHistory, onLoadMore = model::loadMoreWatchHistory,
                                            onOpen = openVideo, onSave = model::toggleFavorite, onQueue = model::toggleWatchLater,
                                        )
                                        destination == Destination.My && myPage == MyPage.Notifications -> NotificationsScreen(
                                            state = notifications, account = account, notificationsAllowed = notificationsAllowed,
                                            onBack = { myPage = MyPage.Account }, onLogin = openAccountLogin,
                                            onRefresh = model::refreshNotifications, onLoadMore = model::loadMoreNotifications,
                                            onOpen = openNotification, onRequestPermission = requestNotificationPermission,
                                        )
                                        destination == Destination.My && myPage != MyPage.Account -> AccountLibraryScreen(
                                            kind = myPage.name, state = remoteLibrary,
                                            account = account, settings = settings, translationModel = translationModel,
                                            favorites = favorites, watchLater = watchLater,
                                            onBack = { myPage = MyPage.Account }, onLogin = openAccountLogin,
                                            onRefresh = model::refreshRemoteLibrary, onLoadMore = model::loadMoreRemoteLibrary,
                                            onSelectList = model::selectLibraryList, onOpen = openVideo,
                                            onSave = model::toggleFavorite, onQueue = model::toggleWatchLater,
                                            onDeleteList = model::deleteFavoriteList,
                                        )
                                        destination == Destination.My -> MyAccountScreen(account, accountSocial,
                                            onLogin = openAccountLogin, onLogout = model::logout,
                                            onRefreshSocial = model::refreshAccountSocial,
                                            onNotifications = { myPage = MyPage.Notifications },
                                            onHistory = { myPage = MyPage.History },
                                            onFavorites = { myPage = MyPage.Favorites },
                                            onWatchLater = { myPage = MyPage.WatchLater },
                                            onSettings = { myPage = MyPage.Settings }, hasUnread = notifications.hasUnread == true)
                                        destination == Destination.Ranking -> RankingScreen(model, settings, translationModel, favorites, watchLater, openVideo,
                                            onSearch = { searching = true })
                                        destination == Destination.Activity -> ActivityScreen(model, settings, translationModel, favorites, watchLater, openVideo,
                                            onLogin = openAccountLogin, onSearch = { searching = true }, onOpenCreator = openCreator)

                                    }
                                }
                            }
                        }
                    }
                }
                if (video != null) {
                    // Keep this call site alive when the detail shrinks; the PlayerView never moves owners.
                    VideoDetailScreen(video, video.id in favoriteIds,
                        modifier = if (mini) Modifier.align(Alignment.BottomEnd)
                            .padding(start = if (expanded && showNavigation) 80.dp else 0.dp,
                                bottom = if (!expanded && showNavigation) maxOf(navigationHeight, systemBottom + 80.dp) else systemBottom)
                            .fillMaxWidth().height(72.dp) else Modifier.fillMaxSize(),
                        minimized = mini,
                        onExpand = { minimized = false },
                        onCloseMini = { PlaybackService.stopPlayback(context); selectedVideo = null; minimized = false },
                        onBack = { minimized = true },
                        onToggleFavorite = { model.toggleFavorite(video) },
                        actionState = videoActions[video.id],
                        onToggleLike = { model.toggleLike(video) },
                        onRefreshActions = { model.refreshVideoActions(video) },
                        translationModel = translationModel, autoTranslate = settings.autoTranslate,
                        translateComments = settings.translateComments,
                        translateOutgoingToJapanese = settings.translateOutgoingToJapanese,
                        isWatchLater = video.id in watchLaterIds,
                        onToggleWatchLater = { model.toggleWatchLater(video) },
                        sessionCookie = model.sessionCookie(),
                        retainExistingSession = video.id == restoredVideoId && account.revision == 0L,
                        creator = creator ?: CreatorPresentation(), follow = follow,
                        onToggleFollow = model::toggleFollow, onRefreshFollow = model::refreshFollow,
                        onLogin = openAccountLogin,
                        onOpenCreator = openCreator,
                        onLiveMetadata = { updated ->
                            val current = selectedVideo?.let { Json.decodeFromString<Video>(it) }
                            if (current != null && current.id == updated.id && current.isLive) {
                                selectedVideo = Json.encodeToString(updated)
                            }
                        },
                        onTagClick = { tag ->
                            selectedProfile = null
                            profileReturnVideoId = null
                            minimized = true
                            searching = true
                            model.searchAll(tag)
                        })
                }
                if (!inPictureInPicture) SnackbarHost(actionSnackbar,
                    Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp,
                        bottom = if (video == null || mini) maxOf(navigationHeight, systemBottom) + 16.dp else 16.dp))
            }
        }
        if (showAccountSheet) ProfileSheet(account, { showAccountSheet = false },
            onLogin = { showAccountSheet = false; openAccountLogin() }, onLogout = model::logout,
            social = accountSocial, onRefreshSocial = model::refreshAccountSocial)
        if (showSwitcherSheet) AccountSwitcherSheet(account, {
                if (switchingTo != null) model.cancelLogin()
                switchingTo = null
                showSwitcherSheet = false
            },
            { switchingTo = null; showSwitcherSheet = false; showLogin = true },
            onSwitch = { userId ->
                if (account.hasSession && userId == account.profile?.userId) showSwitcherSheet = false
                else { switchingTo = userId; model.switchAccount(userId) }
            }, onLogout = { switchingTo = null; model.logout() })
        favoriteDialog?.let { picker ->
            FavoritePickerSheet(picker, model::toggleFavoriteList, model::createFavoriteList,
                onDeleteList = model::deleteFavoriteList,
                onRetry = { model.toggleFavorite(picker.video) }, onDismiss = model::dismissFavoriteDialog)
        }
        actionFeedback?.takeIf { it.requiresLogin }?.let { feedback ->
            VideoActionLoginDialog(feedback,
                onLogin = { model.dismissFeedback(); model.dismissFavoriteDialog(); openAccountLogin() },
                onDismiss = model::dismissFeedback)
        }
    }
}

@Composable
private fun HomeHeader(live: Boolean, onVideo: () -> Unit, onLive: () -> Unit,
    onAccount: () -> Unit, avatarUrl: String?) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(painterResource(R.drawable.niconeko_logo), stringResource(R.string.app_name),
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)))
            Text(stringResource(R.string.app_name), fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            AccountAvatar(avatarUrl, onAccount)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            FilterChip(selected = !live, onClick = onVideo, label = { Text("视频") })
            FilterChip(selected = live, onClick = onLive, label = { Text("直播") })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedScreen(
    searchMode: Boolean, feed: FeedState, favorites: List<Video>,
    onSearch: (String) -> Unit, onCategory: (String) -> Unit, onSort: (VideoSort) -> Unit,
    onRefresh: () -> Unit, onLoadMore: () -> Unit, onOpen: (Video) -> Unit,
    onSave: (Video) -> Unit, onGoSearch: () -> Unit,
    onSearchAll: (String) -> Unit, settings: AppSettings, translationModel: TranslationViewModel,
    watchLater: List<Video>, onQueue: (Video) -> Unit, searches: List<String>, onClearSearches: () -> Unit,
    gridState: LazyGridState,
    onBack: () -> Unit,
    genres: GenresState, onRetryGenres: () -> Unit,
    recommendations: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf(feed.query) }
    var sortMenu by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    var previousSelection by rememberSaveable { mutableStateOf("${feed.query}|${feed.category}|${feed.sort}") }
    LaunchedEffect(feed.query, feed.category, feed.sort) {
        val selection = "${feed.query}|${feed.category}|${feed.sort}"
        if (selection != previousSelection) { previousSelection = selection; gridState.scrollToItem(0) }
    }
    var lastSyncedQuery by rememberSaveable { mutableStateOf(feed.query) }
    LaunchedEffect(feed.query) {
        if (feed.query != lastSyncedQuery) { query = feed.query; lastSyncedQuery = feed.query }
    }
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    LaunchedEffect(gridState, feed.videos.size, feed.hasMore, feed.loading, feed.loadingMore, feed.error) {
        if (feed.hasMore && !feed.loading && !feed.loadingMore && feed.error == null) {
            snapshotFlow {
                val layout = gridState.layoutInfo
                layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
            }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) onLoadMore() }
        }
    }
    PullToRefreshBox(isRefreshing = feed.loading, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
    LazyVerticalGrid(columns = GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp), state = gridState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (searchMode) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (searchMode) IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回") }
                Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.niconeko_logo), stringResource(R.string.app_name),
                        Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.app_name), fontWeight = FontWeight.ExtraBold, style = MaterialTheme.typography.titleLarge)
                    if (searchMode) Text("搜索你喜欢的作品", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            if (searchMode) {
                NicoSearchField(query, { query = it }, "搜索视频、标题或日文标签", onSearch)
            } else {
                Surface(onClick = onGoSearch, shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        NicoIcon(NicoSymbol.Search)
                        Text("发现下一个喜欢的视频", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (searchMode && searches.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索历史", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearSearches) { Text("清空") }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(searches, key = { it }, contentType = { "search_history" }) { term ->
                        SuggestionChip(onClick = { query = term; onSearchAll(term); focusManager.clearFocus() }, label = {
                            Text(term, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                        })
                    }
                }
            }
        }
        if (searchMode) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("中文找兴趣 · 点击使用对应日文关键词", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(suggestedSearchTopics, key = { it.label }, contentType = { "topic" }) { topic ->
                        SuggestionChip(onClick = {
                            query = queryForTopic(topic)
                            onSearchAll(query)
                            focusManager.clearFocus()
                        }, label = { Text(topic.label) })
                    }
                }
            }
        }
        if (!recommendations) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box {
                    AssistChip(onClick = { sortMenu = true }, label = { Text("筛选") },
                        leadingIcon = { NicoIcon(NicoSymbol.Tune, modifier = Modifier.size(18.dp)) })
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        VideoSort.entries.forEach { sort ->
                            DropdownMenuItem(text = { Text(sort.label) },
                                trailingIcon = { if (sort == feed.sort) Text("当前", style = MaterialTheme.typography.labelSmall) },
                                onClick = { sortMenu = false; onSort(sort) })
                        }
                    }
                }
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(feed.category == "全部", { onCategory("全部") }, label = { Text("全部") }) }
                    items(genres.items, key = { it.key }) { genre ->
                        OfficialGenreChip(genre.label, feed.category == genre.label, settings.autoTranslate,
                            translationModel, { onCategory(genre.label) }, showLanguageAction = searchMode)
                    }
                    if (genres.loading) item { Text("分区加载中…", Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium) }
                    if (genres.error != null) item { TextButton(onClick = onRetryGenres) { Text("分区加载失败 · 重试") } }
                }
            }
        }
        if (searchMode && feed.query.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("搜索结果", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold)
                    Text("“${feed.query}” · ${compactCount(feed.totalCount.toLong())} 个结果",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { query = ""; onSearch("") }) { NicoIcon(NicoSymbol.Close, "清除搜索") }
            }
        }
        if (!feed.loading && feed.videos.isEmpty() && feed.error == null) item(span = { GridItemSpan(maxLineSpan) }) {
            EmptyPanel(NicoSymbol.Search,
                if (recommendations) "暂无推荐" else if (searchMode && feed.query.isBlank()) "想看点什么？" else "还没有找到",
                if (recommendations) "" else if (searchMode && feed.query.isBlank()) "输入关键词，或选择上方的中文兴趣词。" else "试试日文原标题，或切换到「全部」分类。")
        }
        items(feed.videos, key = { it.id }, contentType = { "video_card" }) { item ->
            TranslatedVideoCard(item, item.id in savedIds, item.id in queuedIds, settings.compactCards,
                settings.autoTranslate, translationModel, { onOpen(item) }, { onSave(item) }, { onQueue(item) })
        }
        if (feed.error != null) item(span = { GridItemSpan(maxLineSpan) }) {
            EmptyPanel(NicoSymbol.Tv, if (recommendations) "推荐加载失败" else "暂时无法获取视频", feed.error) {
                Button(onClick = if (feed.videos.isEmpty()) onRefresh else onLoadMore) { Text("重试") }
            }
        } else if (feed.hasMore && !feed.loading) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                FilledTonalButton(onClick = onLoadMore, enabled = !feed.loadingMore) {
                    if (feed.loadingMore) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("再看一些")
                }
            }
        }
    }
    }
}

@Composable
private fun SettingsScreen(settings: AppSettings, onTheme: (ThemeMode) -> Unit, onDynamic: (Boolean) -> Unit,
    onTranslate: (Boolean) -> Unit, onTranslateComments: (Boolean) -> Unit,
    onTranslateOutgoingToJapanese: (Boolean) -> Unit, onCompact: (Boolean) -> Unit,
    onTranslationApi: (String, String) -> Unit,
    onClearTranslations: () -> Unit, clearingTranslations: Boolean, onBack: () -> Unit) {
    var showThemePicker by rememberSaveable { mutableStateOf(false) }
    var showTranslationApiDialog by rememberSaveable { mutableStateOf(false) }
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回我的") }
            Text("设置", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 8.dp))
        }
        SettingsSection("外观") {
            SettingsRow(NicoSymbol.Tune, "主题", "选择应用的明暗风格",
                Modifier.clickable { showThemePicker = true }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(settings.themeMode.label, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp))
                }
            }
            HorizontalDivider(Modifier.padding(start = 56.dp))
            SettingsRow(NicoSymbol.Spark, "壁纸取色",
                if (supportsDynamicColor) "跟随系统壁纸的配色" else "需要 Android 12 或更高版本",
                Modifier.toggleable(value = supportsDynamicColor && settings.dynamicColor, enabled = supportsDynamicColor,
                    role = Role.Switch, onValueChange = onDynamic)) {
                Switch(checked = supportsDynamicColor && settings.dynamicColor, onCheckedChange = null,
                    enabled = supportsDynamicColor)
            }
        }
        SettingsSection("浏览") {
            SettingsRow(NicoSymbol.Library, "紧凑视频卡片", "在同一屏幕展示更多视频",
                Modifier.toggleable(value = settings.compactCards, role = Role.Switch, onValueChange = onCompact)) {
                Switch(checked = settings.compactCards, onCheckedChange = null)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsSection("翻译") {
                SettingsRow(NicoSymbol.Comment, "自动翻译为中文", "翻译标题、简介与标签",
                    Modifier.toggleable(value = settings.autoTranslate, role = Role.Switch, onValueChange = onTranslate)) {
                    Switch(checked = settings.autoTranslate, onCheckedChange = null)
                }
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(NicoSymbol.Comment, "弹幕评论翻译", "自动将日文弹幕与评论翻译为中文",
                    Modifier.toggleable(value = settings.translateComments, role = Role.Switch, onValueChange = onTranslateComments)) {
                    Switch(checked = settings.translateComments, onCheckedChange = null)
                }
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(NicoSymbol.Comment, "发送评论转日语", "发送弹幕或评论前自动翻译为日语",
                    Modifier.toggleable(value = settings.translateOutgoingToJapanese, role = Role.Switch, onValueChange = onTranslateOutgoingToJapanese)) {
                    Switch(checked = settings.translateOutgoingToJapanese, onCheckedChange = null)
                }
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(NicoSymbol.Link, "自定义翻译 API", settings.translationApi.summaryText(),
                    Modifier.clickable { showTranslationApiDialog = true }) {
                    NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp))
                }
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsRow(NicoSymbol.Refresh, if (clearingTranslations) "正在清除缓存…" else "清除翻译缓存",
                    if (clearingTranslations) "请稍候" else "删除本机保存的译文",
                    Modifier.clickable(enabled = !clearingTranslations, onClick = onClearTranslations)) {
                    if (clearingTranslations) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp))
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsSection("关于") {
                SettingsRow(NicoSymbol.Tv, stringResource(R.string.app_name), "非官方 Niconico 客户端",
                    leading = { ApplicationIcon(Modifier.size(36.dp)) }) {
                    Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (showThemePicker) AlertDialog(onDismissRequest = { showThemePicker = false },
        title = { Text("主题") },
        text = {
            Column(Modifier.selectableGroup()) {
                ThemeMode.entries.forEach { mode ->
                    Row(Modifier.fillMaxWidth().selectable(selected = settings.themeMode == mode,
                        role = Role.RadioButton, onClick = { onTheme(mode); showThemePicker = false })
                        .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        RadioButton(selected = settings.themeMode == mode, onClick = null)
                        Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showThemePicker = false }) { Text("取消") } })
    if (showTranslationApiDialog) TranslationApiDialog(
        current = settings.translationApi,
        onDismiss = { showTranslationApiDialog = false },
        onSave = { endpoint, apiKey ->
            onTranslationApi(endpoint, apiKey)
            showTranslationApiDialog = false
        },
    )
}

@Composable
private fun TranslationApiDialog(
    current: TranslationApiConfig,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var endpoint by rememberSaveable(current.endpoint) { mutableStateOf(current.endpoint) }
    var apiKey by remember(current.apiKey) { mutableStateOf(current.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    val draft = TranslationApiConfig(endpoint = endpoint, apiKey = apiKey)
    val endpointError = draft.endpointError()
    val apiKeyError = draft.apiKeyError()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义翻译 API") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "留空请求地址将使用默认的 Bilibili Index-Translate 服务。支持 OpenAI Chat Completions 兼容接口。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("请求地址") },
                    placeholder = { Text(TranslationRepository.ENDPOINT, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    isError = endpointError != null,
                    supportingText = if (endpointError != null) { { Text(endpointError) } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    placeholder = { Text("可选，留空则不发送") },
                    singleLine = true,
                    isError = apiKeyError != null,
                    supportingText = if (apiKeyError != null) { { Text(apiKeyError) } } else null,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { showApiKey = !showApiKey }) {
                            Text(if (showApiKey) "隐藏" else "显示")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (draft.isCustomEndpoint || draft.hasApiKey) {
                    TextButton(
                        onClick = { endpoint = ""; apiKey = "" },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("恢复默认")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft.normalizedEndpoint, draft.normalizedApiKey) },
                enabled = draft.isValid,
            ) {
                Text("保存")
            }
        },
    )
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun SettingsRow(symbol: NicoSymbol, title: String, summary: String, modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = { NicoIcon(symbol, modifier = Modifier.size(24.dp)) },
    trailing: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 76.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        leading()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun ApplicationIcon(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon = remember(context) {
        context.applicationInfo.loadIcon(context.packageManager).toBitmap(192, 192).asImageBitmap()
    }
    Image(icon, contentDescription = stringResource(R.string.app_name), modifier = modifier)
}
