package io.ericlee.niconeko.ui.actions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.account.AccountSocialState
import io.ericlee.niconeko.data.actions.RemoteLibraryState
import io.ericlee.niconeko.ui.AccountCard
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoPullToRefreshBox
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.SegmentedCardGroup
import io.ericlee.niconeko.ui.components.SegmentedCardItem
import io.ericlee.niconeko.ui.components.TranslatedVideoCard
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun MyAccountScreen(account: AccountState, social: AccountSocialState, onLogin: () -> Unit,
    onLogout: () -> Unit, onRefreshSocial: () -> Unit,
    onOpenProfile: () -> Unit, onOpenFollowers: () -> Unit, onOpenFollowing: () -> Unit,
    onNotifications: () -> Unit, onHistory: () -> Unit, onFavorites: () -> Unit,
    onWatchLater: () -> Unit, onSettings: () -> Unit, unreadCount: Int? = null, hasUnread: Boolean = false) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("我的", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        AccountCard(
            state = account,
            social = social,
            onLogin = onLogin,
            onLogout = onLogout,
            onRefreshSocial = onRefreshSocial,
            onOpenProfile = onOpenProfile,
            onOpenFollowers = onOpenFollowers,
            onOpenFollowing = onOpenFollowing,
        )
        SegmentedCardGroup {
            MyPageEntry(0, 4, NicoSymbol.Bell, "消息通知", onNotifications, unreadCount, hasUnread)
            MyPageEntry(1, 4, NicoSymbol.History, "观看记录", onHistory)
            MyPageEntry(2, 4, NicoSymbol.Bookmark, "收藏", onFavorites)
            MyPageEntry(3, 4, NicoSymbol.WatchLater, "稍后再看", onWatchLater)
        }
        SegmentedCardGroup {
            MyPageEntry(0, 1, NicoSymbol.Settings, "设置", onSettings)
        }
    }
}

@Composable
private fun MyPageEntry(index: Int, count: Int, symbol: NicoSymbol, title: String, onClick: () -> Unit,
    unreadCount: Int? = null, hasUnread: Boolean = false) {
    SegmentedCardItem(index = index, count = count, onClick = onClick) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    NicoIcon(symbol, modifier = Modifier.size(20.dp))
                }
            }
            Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (unreadCount != null && unreadCount > 0) Badge(containerColor = MaterialTheme.colorScheme.error) {
                Text(if (unreadCount > 99) "99+" else unreadCount.toString())
            } else if (hasUnread) Badge(containerColor = MaterialTheme.colorScheme.error)
            NicoIcon(NicoSymbol.Arrow, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AccountLibraryScreen(
    kind: String, state: RemoteLibraryState, account: AccountState,
    settings: AppSettings, translationModel: TranslationViewModel,
    favorites: List<Video>, watchLater: List<Video>,
    onBack: () -> Unit, onLogin: () -> Unit, onRefresh: () -> Unit, onLoadMore: () -> Unit,
    onSelectList: (String) -> Unit, onOpen: (Video) -> Unit,
    onSave: (Video) -> Unit, onQueue: (Video) -> Unit,
    onDeleteList: (String) -> Unit,
) {
    val current = state.takeIf { it.kind == kind } ?: RemoteLibraryState(kind = kind, loading = account.hasSession)
    val isFavorites = kind == "Favorites"
    val title = if (isFavorites) "收藏" else "稍后再看"
    val selectedList = current.lists.firstOrNull { it.id == current.selectedListId }
    var listMenu by remember(account.revision, current.selectedListId) { mutableStateOf(false) }
    var deletingId by remember(account.revision, kind) { mutableStateOf<String?>(null) }
    val busy = current.loading || current.loadingMore || current.updating
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    val grid = rememberLazyGridState()
    LaunchedEffect(current.selectedListId, account.revision) { grid.scrollToItem(0) }
    val canLoadMore = account.hasSession && !current.requiresLogin && current.hasMore &&
        !current.loading && !current.loadingMore && !current.updating && current.error == null
    LaunchedEffect(grid, canLoadMore) {
        if (canLoadMore) snapshotFlow {
            val layout = grid.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) onLoadMore() }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
        MediumFlexibleTopAppBar(
            title = { Text(title) },
            windowInsets = WindowInsets(0, 0, 0, 0),
            scrollBehavior = scrollBehavior,
            navigationIcon = { IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回我的") } },
            actions = {
                IconButton(onClick = onRefresh, enabled = account.hasSession && !busy) {
                    NicoIcon(NicoSymbol.Refresh, "刷新$title")
                }
                if (isFavorites && selectedList != null && account.hasSession && !current.requiresLogin) Box {
                    IconButton(onClick = { listMenu = true }, enabled = !busy && current.error == null) {
                        NicoIcon(NicoSymbol.MoreVertical, "收藏夹操作")
                    }
                    DropdownMenu(expanded = listMenu, onDismissRequest = { listMenu = false }) {
                        DropdownMenuItem(text = { Text("删除收藏夹", color = MaterialTheme.colorScheme.error) },
                            onClick = { listMenu = false; deletingId = selectedList.id })
                    }
                }
            })
    }) { insets ->
        NicoPullToRefreshBox(isRefreshing = current.loading, onRefresh = { if (!current.updating) onRefresh() },
            modifier = Modifier.fillMaxSize().padding(insets)) {
            LazyVerticalGrid(columns = GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp), state = grid,
                contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!account.hasSession || current.requiresLogin) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyPanel(if (isFavorites) NicoSymbol.Bookmark else NicoSymbol.History,
                            if (account.hasSession && current.requiresLogin) "登录已失效" else "登录后查看账号$title",
                            current.error ?: account.error ?: "使用 Niconico 账号读取和同步$title。") {
                            if (account.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            Button(onClick = onLogin, enabled = !account.loading) {
                                Text(if (account.loading) "正在验证登录…" else "登录 Niconico")
                            }
                        }
                    }
                } else {
                    if (isFavorites && current.lists.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(current.lists, key = { it.id }) { list ->
                                FilterChip(selected = list.id == current.selectedListId,
                                    onClick = { onSelectList(list.id) }, enabled = !current.updating, label = {
                                        Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 220.dp))
                                    })
                            }
                        }
                    }
                    if (current.updating) item(span = { GridItemSpan(maxLineSpan) }) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    items(current.videos, key = { it.id }, contentType = { "video_card" }) { video ->
                        TranslatedVideoCard(video,
                            saved = isFavorites || video.id in savedIds,
                            queued = !isFavorites || video.id in queuedIds,
                            compact = settings.compactCards, autoTranslate = settings.autoTranslate,
                            translationModel = translationModel, onOpen = { onOpen(video) },
                            onSave = { onSave(video) }, onQueue = { onQueue(video) })
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (current.hasUnavailableItems && current.videos.isNotEmpty()) {
                                Text("部分视频无法显示，可能已删除、未公开或受到账号访问权限限制。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            when {
                                current.loading -> {
                                    if (current.videos.isEmpty()) Text("正在读取账号$title…",
                                        Modifier.padding(24.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                                current.error != null -> EmptyPanel(NicoSymbol.Refresh, "账号${title}暂时无法读取", current.error) {
                                    Button(onClick = if (current.hasMore) onLoadMore else onRefresh) { Text("重试") }
                                }
                                isFavorites && current.lists.isEmpty() -> EmptyPanel(NicoSymbol.Bookmark,
                                    "还没有账号收藏夹", "可以在视频的收藏入口新建收藏夹。")
                                current.videos.isEmpty() -> EmptyPanel(if (isFavorites) NicoSymbol.Bookmark else NicoSymbol.History,
                                    when {
                                        current.hasUnavailableItems -> "列表中的视频暂不可显示"
                                        current.hasMore -> "继续读取账号列表"
                                        isFavorites -> "这个收藏夹还没有视频"
                                        else -> "稍后再看还没有视频"
                                    }, when {
                                        current.hasUnavailableItems -> "列表含有不可显示的视频，可能已删除、未公开或受到账号访问权限限制。"
                                        current.hasMore -> "当前页没有可显示的视频，可继续读取后续页面。"
                                        else -> "在视频菜单中添加后，下拉刷新即可查看。"
                                    }) {
                                    if (current.hasMore) Button(onClick = onLoadMore, enabled = !current.loadingMore) {
                                        Text(if (current.loadingMore) "加载中…" else "加载更多")
                                    } else if (current.hasUnavailableItems) TextButton(onClick = onRefresh) { Text("刷新列表") }
                                }
                                current.hasMore -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    TextButton(onClick = onLoadMore, enabled = !current.loadingMore) {
                                        Text(if (current.loadingMore) "加载中…" else "加载更多")
                                    }
                                }
                                else -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                    Text("已经看到最后了", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    current.lists.firstOrNull { it.id == deletingId }?.let { list ->
        FavoriteDeleteDialog(list, enabled = account.hasSession && !current.requiresLogin && !busy && current.error == null,
            onConfirm = { deletingId = null; onDeleteList(list.id) }, onDismiss = { deletingId = null })
    }
}
