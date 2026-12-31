package io.ericlee.niconeko.ui

import android.app.Activity
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.ericlee.niconeko.data.account.OfficialLoginPolicy
import io.ericlee.niconeko.data.account.SocialTab
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import io.ericlee.niconeko.ui.navigation.DeepLinkRequest
import io.ericlee.niconeko.ui.navigation.DeepLinkTarget
import io.ericlee.niconeko.ui.navigation.parseNiconicoDeepLink
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import io.ericlee.niconeko.R
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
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
import io.ericlee.niconeko.ui.components.*
import io.ericlee.niconeko.ui.account.SocialRelationsScreen
import io.ericlee.niconeko.ui.actions.FavoritePickerSheet
import io.ericlee.niconeko.ui.actions.VideoActionLoginDialog
import io.ericlee.niconeko.ui.actions.MyAccountScreen
import io.ericlee.niconeko.ui.actions.AccountLibraryScreen
import io.ericlee.niconeko.ui.history.WatchHistoryScreen
import io.ericlee.niconeko.ui.notifications.NotificationAction
import io.ericlee.niconeko.ui.notifications.NotificationsScreen
import io.ericlee.niconeko.ui.notifications.NotificationTarget
import io.ericlee.niconeko.ui.notifications.resolveNotificationAction
import io.ericlee.niconeko.ui.creator.rememberCreator
import io.ericlee.niconeko.ui.creator.CreatorPresentation
import io.ericlee.niconeko.ui.creator.CreatorProfileScreen
import io.ericlee.niconeko.ui.player.MINI_PLAYER_EDGE_MARGIN
import io.ericlee.niconeko.ui.player.VideoDetailScreen
import io.ericlee.niconeko.ui.player.floatingMiniPlayer
import io.ericlee.niconeko.ui.player.rememberFloatingMiniPlayerState
import io.ericlee.niconeko.ui.player.rememberPictureInPictureMode
import io.ericlee.niconeko.data.player.PlaybackService
import io.ericlee.niconeko.ui.theme.NicoTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val SaveableJson = Json { ignoreUnknownKeys = true }

private enum class Destination(val label: String, val symbol: NicoSymbol) {
    Home("首页", NicoSymbol.Home), Ranking("榜单", NicoSymbol.Ranking),
    Activity("动态", NicoSymbol.Activity), My("我的", NicoSymbol.Person),
}

private enum class MyPage { Account, Notifications, History, Favorites, WatchLater, Social, Settings }

private data class AppPageSnapshot(
    val destination: Destination,
    val myPage: MyPage,
    val searching: Boolean,
    val profile: Creator?,
    val homeLive: Boolean,
    val profileIsSelf: Boolean,
    val remoteLibrary: io.ericlee.niconeko.data.actions.RemoteLibraryState,
) {
    val key: String get() = profile?.let { "Creator:${it.key}" }
        ?: if (searching) "Search"
        else if (destination == Destination.My) "My:${myPage.name}"
        else destination.name
}

@Composable
private fun DestinationIcon(
    destination: Destination,
    hasUnread: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    if (destination == Destination.My && hasUnread) BadgedBox(
        badge = {
            Badge(containerColor = MaterialTheme.colorScheme.error)
        },
    ) {
        NicoIcon(destination.symbol, "我的，有未读消息", modifier = modifier, tint = tint)
    } else NicoIcon(destination.symbol, modifier = modifier, tint = tint)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FloatingNicoBottomBar(
    current: Destination,
    hasUnread: Boolean,
    onSelect: (Destination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val destinations = Destination.entries
    val selectedIndex = destinations.indexOf(current).coerceAtLeast(0)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.background.copy(alpha = 0f),
                        MaterialTheme.colorScheme.background.copy(alpha = 0.88f),
                        MaterialTheme.colorScheme.background,
                    ),
                ),
            )
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f),
            ),
            shadowElevation = if (isDark) 0.dp else 6.dp,
            tonalElevation = if (isDark) 2.dp else 0.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .height(64.dp),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
                    .selectableGroup(),
            ) {
                val slotWidth = maxWidth / destinations.size
                val indicatorOffset by animateDpAsState(
                    targetValue = slotWidth * selectedIndex,
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    label = "bottomBarIndicatorOffset",
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                        .width(slotWidth)
                        .fillMaxHeight(),
                ) {}
                Row(modifier = Modifier.fillMaxSize()) {
                    destinations.forEach { target ->
                        val selected = target == current
                        val contentColor by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                            label = "bottomBarItemColor",
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .selectable(
                                    selected = selected,
                                    onClick = { onSelect(target) },
                                    role = Role.Tab,
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        ) {
                            DestinationIcon(
                                destination = target,
                                hasUnread = hasUnread,
                                tint = contentColor,
                                modifier = Modifier.size(21.dp),
                            )
                            Text(
                                text = target.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NicoApp(
    model: NicoViewModel = viewModel(),
    translationModel: TranslationViewModel = viewModel(),
    notificationTarget: NotificationTarget? = null,
    onNotificationHandled: () -> Unit = {},
    deepLinkRequest: DeepLinkRequest? = null,
    onDeepLinkHandled: () -> Unit = {},
) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val homeFeed by model.feed.collectAsStateWithLifecycle()
    val liveFeed by model.liveFeed.collectAsStateWithLifecycle()
    val genres by model.genres.collectAsStateWithLifecycle()
    val searchFeed by model.searchFeed.collectAsStateWithLifecycle()
    val searchSuggestions by model.searchSuggestions.collectAsStateWithLifecycle()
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
    var socialInitialTab by rememberSaveable { mutableStateOf(SocialTab.Following) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var homeLive by rememberSaveable { mutableStateOf(false) }
    var showAccountSheet by remember { mutableStateOf(false) }
    var showSwitcherSheet by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var switchingTo by remember { mutableStateOf<String?>(null) }
    val account by model.account.collectAsStateWithLifecycle()
    val accountSocial by model.accountSocial.collectAsStateWithLifecycle()
    val socialRelations by model.socialRelations.collectAsStateWithLifecycle()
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
    val showingSocialRelations = destination == Destination.My && myPage == MyPage.Social &&
        !searching && profile == null && (video == null || minimized) && !inPictureInPicture
    val profileIsSelf = profile != null && account.hasSession &&
        profile.type == CreatorType.User && profile.id == account.profile?.userId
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
    LaunchedEffect(profile, profileIsSelf, creator?.creator, video?.id, minimized, inPictureInPicture) {
        when {
            inPictureInPicture -> model.clearCreator()
            video != null && !minimized -> model.selectCreator(creator?.creator)
            profile != null && !profileIsSelf -> model.selectCreator(profile)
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
    LaunchedEffect(showingSocialRelations, socialInitialTab, account.revision) {
        model.selectSocialRelations(showingSocialRelations, if (showingSocialRelations) socialInitialTab else null)
    }
    val activeActionsVideo by rememberUpdatedState(video?.takeIf { !it.isLive && !minimized && !inPictureInPicture })
    val showingLiveFeed by rememberUpdatedState(destination == Destination.Home && homeLive && !searching && profile == null && (video == null || minimized))
    val showingHomeFeed by rememberUpdatedState(destination == Destination.Home && !homeLive && !searching && profile == null && (video == null || minimized))
    val showingActivity by rememberUpdatedState(destination == Destination.Activity && !searching && profile == null && (video == null || minimized))
    val resumedHistory by rememberUpdatedState(showingHistory)
    val resumedSocialRelations by rememberUpdatedState(showingSocialRelations)
    val resumedLibraryKind by rememberUpdatedState(activeLibraryKind)
    val accountSheetVisible by rememberUpdatedState(showAccountSheet || showSwitcherSheet)
    val showingMyAccount by rememberUpdatedState(destination == Destination.My && myPage == MyPage.Account &&
        !searching && profile == null && (video == null || minimized))
    DisposableEffect(model, actionLifecycle, translationModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    model.setBrowseForeground(false)
                    translationModel.setForeground(false)
                    model.cancelVideoActions(); model.cancelRemoteLibrary(); model.cancelLive()
                    model.cancelHome(); model.cancelFollowedLive(); model.cancelWatchHistory()
                    model.cancelAccountSocial()
                    model.cancelSocialRelations()
                    model.setNotificationsForeground(false)
                }
                Lifecycle.Event.ON_START -> {
                    model.setBrowseForeground(true)
                    translationModel.setForeground(true)
                    notificationsAllowed = model.notificationsAllowed()
                    model.setNotificationsForeground(true)
                    activeActionsVideo?.let(model::refreshVideoActions)
                    if (resumedLibraryKind != null) model.resumeRemoteLibrary()
                    if (showingLiveFeed) model.resumeLive()
                    if (showingHomeFeed) model.resumeHome()
                    if (showingActivity) model.resumeFollowedLive()
                    if (resumedHistory) model.selectWatchHistory(true)
                    if (resumedSocialRelations) model.selectSocialRelations(true)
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
        model.cancelHome(); model.cancelFollowedLive(); model.cancelWatchHistory()
        model.cancelAccountSocial()
        model.cancelSocialRelations()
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
    val searchVideo: (String) -> Unit = { input ->
        val id = parseDirectVideoId(input)
        if (id == null) model.search(input)
        else openVideo(Video(id, id, "", countsKnown = false))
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
    val openSelfProfile: () -> Unit = {
        val currentProfile = account.profile
        if (account.hasSession && currentProfile != null) {
            openCreator(
                Creator(
                    id = currentProfile.userId,
                    name = currentProfile.nickname,
                    type = CreatorType.User,
                    iconUrl = currentProfile.avatarUrl.orEmpty(),
                ),
            )
        }
    }
    val openSocialRelations: (SocialTab) -> Unit = { tab ->
        if (account.hasSession) {
            translationModel.cancelPending()
            selectedProfile = null
            profileReturnVideoId = null
            searching = false
            destination = Destination.My
            socialInitialTab = tab
            myPage = MyPage.Social
            model.selectSocialTab(tab)
        }
    }
    val openDeepLink: (DeepLinkTarget) -> Unit = { target ->
        when (target) {
            is DeepLinkTarget.Video -> openVideo(Video(target.id, target.id, "", countsKnown = false))
            is DeepLinkTarget.Live -> openLive(LiveProgram(id = target.id, title = target.id))
            is DeepLinkTarget.User -> openCreator(target.creator)
        }
    }
    LaunchedEffect(deepLinkRequest) {
        val request = deepLinkRequest ?: return@LaunchedEffect
        openDeepLink(request.target)
        onDeepLinkHandled()
    }
    val navigate: (Destination) -> Unit = { target ->
        translationModel.cancelPending()
        selectedProfile = null
        profileReturnVideoId = null
        searching = false
        destination = target
        myPage = MyPage.Account
    }
    val openNotification: (io.ericlee.niconeko.data.notifications.NotificationItem) -> Unit = { item ->
        if (!item.read) model.markNotificationRead(item.id)
        when (val action = resolveNotificationAction(item)) {
            is NotificationAction.OpenVideo ->
                openVideo(Video(action.id, action.title, "", countsKnown = false))
            is NotificationAction.OpenLive ->
                openLive(LiveProgram(id = action.id, title = action.title))
            is NotificationAction.OpenCreator ->
                openCreator(action.creator)
            is NotificationAction.OpenSearch -> {
                selectedProfile = null
                profileReturnVideoId = null
                searching = true
                model.search(action.query, action.scope)
            }
            NotificationAction.OpenRanking -> navigate(Destination.Ranking)
            NotificationAction.OpenLiveFeed -> {
                navigate(Destination.Home)
                homeLive = true
            }
            NotificationAction.OpenActivity -> navigate(Destination.Activity)
            NotificationAction.OpenHistory -> {
                selectedProfile = null
                profileReturnVideoId = null
                searching = false
                destination = Destination.My
                myPage = MyPage.History
            }
            NotificationAction.OpenWatchLater -> {
                selectedProfile = null
                profileReturnVideoId = null
                searching = false
                destination = Destination.My
                myPage = MyPage.WatchLater
            }
            NotificationAction.OpenFavorites -> {
                selectedProfile = null
                profileReturnVideoId = null
                searching = false
                destination = Destination.My
                myPage = MyPage.Favorites
            }
            is NotificationAction.OpenWebPage -> {
                val opened = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, action.url.toUri()))
                }.isSuccess
                if (!opened) {
                    android.widget.Toast.makeText(context, "没有可打开该链接的应用", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            null -> Unit
        }
    }
    LaunchedEffect(settings.autoTranslate, settings.translateComments) {
        if (!settings.autoTranslate && !settings.translateComments) translationModel.cancelPending()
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
            video != null && !minimized -> AppPage.Overlay
            profile != null -> AppPage.Creator
            searching -> AppPage.Search
            destination == Destination.Home && homeLive -> AppPage.Live
            destination == Destination.My -> when (myPage) {
                MyPage.Account -> AppPage.My
                MyPage.Notifications -> AppPage.Notifications
                MyPage.History -> AppPage.History
                MyPage.Favorites -> AppPage.Favorites
                MyPage.WatchLater -> AppPage.WatchLater
                MyPage.Social -> AppPage.Social
                MyPage.Settings -> AppPage.Settings
            }
            destination == Destination.Home -> AppPage.Home
            destination == Destination.Ranking -> AppPage.Ranking
            destination == Destination.Activity -> AppPage.Activity
            else -> AppPage.None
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
                val miniPlayerState = rememberFloatingMiniPlayerState()
                val systemTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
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
                                if (!expanded && showNavigation) FloatingNicoBottomBar(
                                    current = destination,
                                    hasUnread = notifications.hasUnread == true,
                                    onSelect = navigate,
                                    modifier = Modifier.onSizeChanged { bottomNavigationHeight = it.height },
                                )
                            },
                        ) { insets ->
                            val page = AppPageSnapshot(destination, myPage, searching, profile, homeLive, profileIsSelf, remoteLibrary)
                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                            val pageEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                            AnimatedContent(
                                targetState = page,
                                contentKey = { it.key },
                                transitionSpec = { fadeIn(pageEffectsSpec) togetherWith fadeOut(pageEffectsSpec) },
                                modifier = Modifier.padding(insets),
                                label = "nicoAppPageTransition",
                            ) { activePage ->
                                stateHolder.SaveableStateProvider(activePage.key) {
                                    when {
                                        activePage.profile != null -> CreatorProfileScreen(activePage.profile, settings, translationModel, favorites, watchLater,
                                            onBack = closeCreator, onOpen = openVideo,
                                            onSave = model::toggleFavorite, onQueue = model::toggleWatchLater,
                                            follow = follow, onToggleFollow = model::toggleFollow,
                                            onRefreshFollow = model::refreshFollow, onLogin = openAccountLogin,
                                            isSelf = activePage.profileIsSelf)
                                        activePage.searching || activePage.destination == Destination.Home -> {
                                            Column(Modifier.fillMaxSize()) {
                                            androidx.compose.animation.AnimatedVisibility(visible = !activePage.searching) {
                                                HomeHeader(activePage.homeLive,
                                                    onVideo = { translationModel.cancelPending(); homeLive = false },
                                                    onLive = { translationModel.cancelPending(); homeLive = true },
                                                    onAccount = { showAccountSheet = true }, avatarUrl = account.profile?.avatarUrl)
                                            }
                                            AnimatedContent(
                                                targetState = !activePage.searching && activePage.homeLive,
                                                transitionSpec = { fadeIn(pageEffectsSpec) togetherWith fadeOut(pageEffectsSpec) },
                                                label = "homeFeedModeTransition",
                                            ) { showLive ->
                                                if (showLive) LiveBrowseScreen(liveFeed, settings, translationModel,
                                                    onRefresh = model::refreshLive, onLoadMore = model::loadMoreLive,
                                                    onSearch = searchLive, onOpen = openLive)
                                                else
                                                FeedScreen(
                                                    searchMode = activePage.searching, feed = if (activePage.searching) searchFeed else homeFeed,
                                                    favorites = favorites, onSearch = searchVideo,
                                                    suggestions = searchSuggestions,
                                                    onSuggest = model::suggestSearch,
                                                    onSuggestion = { model.search(it) },
                                                    onScope = model::selectSearchScope,
                                                    onCategory = model::selectSearchCategory,
                                                    onSort = model::selectSearchSort,
                                                    onRefresh = if (activePage.searching) model::refreshSearch else model::refresh,
                                                    onLoadMore = if (activePage.searching) model::loadMoreSearch else model::loadMore,
                                                    onOpen = openVideo, onSave = model::toggleFavorite,
                                                    onGoSearch = { searching = true },
                                                    settings = settings, translationModel = translationModel,
                                                    watchLater = watchLater, onQueue = model::toggleWatchLater,
                                                    searches = searchHistory, onClearSearches = model::clearSearchHistory,
                                                    gridState = if (activePage.searching) searchGrid else homeGrid,
                                                    onBack = { searching = false },
                                                    genres = genres, onRetryGenres = model::refreshGenres,
                                                    recommendations = !activePage.searching,
                                                )
                                            }
                                            }
                                        }
                                        activePage.destination == Destination.My && activePage.myPage == MyPage.Settings -> SettingsScreen(
                                            settings = settings,
                                            onTheme = model::setThemeMode,
                                            onDynamic = model::setDynamicColor,
                                            onTranslate = model::setAutoTranslate,
                                            onTranslateComments = model::setTranslateComments,
                                            onTranslateOutgoingToJapanese = model::setTranslateOutgoingToJapanese,
                                            onCompact = model::setCompactCards,
                                            onClearTranslations = translationModel::clearCache,
                                            clearingTranslations = clearingTranslations,
                                            onBack = { myPage = MyPage.Account },
                                        )
                                        activePage.destination == Destination.My && activePage.myPage == MyPage.History -> WatchHistoryScreen(
                                            state = watchHistory, account = account, settings = settings,
                                            translationModel = translationModel, favorites = favorites, watchLater = watchLater,
                                            onBack = { myPage = MyPage.Account }, onLogin = openAccountLogin,
                                            onRefresh = model::refreshWatchHistory, onLoadMore = model::loadMoreWatchHistory,
                                            onOpen = openVideo, onSave = model::toggleFavorite, onQueue = model::toggleWatchLater,
                                        )
                                        activePage.destination == Destination.My && activePage.myPage == MyPage.Notifications -> NotificationsScreen(
                                            state = notifications, account = account, notificationsAllowed = notificationsAllowed,
                                            autoTranslate = settings.autoTranslate, translationModel = translationModel,
                                            onBack = { myPage = MyPage.Account }, onLogin = openAccountLogin,
                                            onRefresh = model::refreshNotifications, onLoadMore = model::loadMoreNotifications,
                                            onMarkRead = model::markNotificationRead,
                                            onOpenTarget = openNotification, onRequestPermission = requestNotificationPermission,
                                        )
                                        activePage.destination == Destination.My && activePage.myPage == MyPage.Social -> SocialRelationsScreen(
                                            state = socialRelations,
                                            account = account,
                                            onBack = { myPage = MyPage.Account },
                                            onLogin = openAccountLogin,
                                            onSelectTab = { tab ->
                                                socialInitialTab = tab
                                                model.selectSocialTab(tab)
                                            },
                                            onRefresh = model::refreshSocialRelations,
                                            onLoadMore = model::loadMoreSocialRelations,
                                            onUnfollow = model::unfollowRelation,
                                            onToggleFollow = model::toggleFollowRelation,
                                            onOpenCreator = openCreator,
                                            onDismissActionError = model::dismissSocialActionError,
                                        )
                                        activePage.destination == Destination.My && activePage.myPage != MyPage.Account -> AccountLibraryScreen(
                                            kind = activePage.myPage.name, state = activePage.remoteLibrary,
                                            account = account, settings = settings, translationModel = translationModel,
                                            favorites = favorites, watchLater = watchLater,
                                            onBack = { myPage = MyPage.Account }, onLogin = openAccountLogin,
                                            onRefresh = model::refreshRemoteLibrary, onLoadMore = model::loadMoreRemoteLibrary,
                                            onSelectList = model::selectLibraryList, onOpen = openVideo,
                                            onSave = model::toggleFavorite, onQueue = model::toggleWatchLater,
                                            onDeleteList = model::deleteFavoriteList,
                                        )
                                        activePage.destination == Destination.My -> MyAccountScreen(account, accountSocial,
                                            onLogin = openAccountLogin, onLogout = model::logout,
                                            onRefreshSocial = model::refreshAccountSocial,
                                            onOpenProfile = openSelfProfile,
                                            onOpenFollowers = { openSocialRelations(SocialTab.Followers) },
                                            onOpenFollowing = { openSocialRelations(SocialTab.Following) },
                                            onNotifications = { myPage = MyPage.Notifications },
                                            onHistory = { myPage = MyPage.History },
                                            onFavorites = { myPage = MyPage.Favorites },
                                            onWatchLater = { myPage = MyPage.WatchLater },
                                            onSettings = { myPage = MyPage.Settings }, hasUnread = notifications.hasUnread == true)
                                        activePage.destination == Destination.Ranking -> RankingScreen(model, settings, translationModel, favorites, watchLater, openVideo,
                                            onSearch = { searching = true })
                                        activePage.destination == Destination.Activity -> ActivityScreen(model, settings, translationModel, favorites, watchLater, openVideo,
                                            onOpenLive = openLive,
                                            onLogin = openAccountLogin, onSearch = { searching = true }, onOpenCreator = openCreator)

                                    }
                                }
                            }
                        }
                    }
                }
                if (video != null) {
                    // Keep this call site alive when the detail shrinks; the PlayerView never moves owners.
                    val miniShape = MaterialTheme.shapes.medium
                    VideoDetailScreen(video, video.id in favoriteIds,
                        modifier = if (mini) Modifier
                            .floatingMiniPlayer(
                                state = miniPlayerState,
                                containerWidth = maxWidth,
                                containerHeight = maxHeight,
                                leftInset = if (expanded && showNavigation) 92.dp else MINI_PLAYER_EDGE_MARGIN,
                                rightInset = MINI_PLAYER_EDGE_MARGIN,
                                topInset = systemTop + MINI_PLAYER_EDGE_MARGIN,
                                bottomInset = if (!expanded && showNavigation) maxOf(navigationHeight, systemBottom + 80.dp) + 8.dp
                                    else systemBottom + MINI_PLAYER_EDGE_MARGIN,
                            )
                            .shadow(elevation = 8.dp, shape = miniShape)
                            .clip(miniShape)
                            .border(
                                1.dp,
                                Color.White.copy(alpha = 0.16f),
                                miniShape,
                            )
                        else Modifier.fillMaxSize(),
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
                        onVideoMetadata = { updated ->
                            val current = selectedVideo?.let { Json.decodeFromString<Video>(it) }
                            if (current != null && current.id == updated.id && !current.isLive) {
                                selectedVideo = Json.encodeToString(updated)
                            }
                        },
                        onLiveMetadata = { updated ->
                            val current = selectedVideo?.let { Json.decodeFromString<Video>(it) }
                            if (current != null && current.id == updated.id && current.isLive) {
                                selectedVideo = Json.encodeToString(updated)
                            }
                        },
                        onLiveEnded = {
                            if (video.isLive) model.onLiveProgramEnded(video.id)
                        },
                        onTagClick = { tag ->
                            selectedProfile = null
                            profileReturnVideoId = null
                            minimized = true
                            searching = true
                            model.search(tag, io.ericlee.niconeko.data.SearchScope.Tag)
                        },
                        onOpenVideo = openVideo,
                        onOpenDeepLink = openDeepLink,
                    )
                }
                if (!inPictureInPicture) SnackbarHost(actionSnackbar,
                    Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp,
                        bottom = if (video == null || mini) maxOf(navigationHeight, systemBottom) + 16.dp else 16.dp))
            }
        }
        if (showAccountSheet) ProfileSheet(account, { showAccountSheet = false },
            onLogin = { showAccountSheet = false; openAccountLogin() }, onLogout = model::logout,
            social = accountSocial, onRefreshSocial = model::refreshAccountSocial,
            onOpenProfile = { showAccountSheet = false; openSelfProfile() },
            onOpenFollowers = { showAccountSheet = false; openSocialRelations(SocialTab.Followers) },
            onOpenFollowing = { showAccountSheet = false; openSocialRelations(SocialTab.Following) })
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
