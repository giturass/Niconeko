package io.ericlee.niconeko.ui.history

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.history.WatchHistoryState
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoLoadingIndicator
import io.ericlee.niconeko.ui.components.NicoPullToRefreshBox
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.TranslatedVideoCard
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged

private val WATCH_HISTORY_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WatchHistoryScreen(
    state: WatchHistoryState, account: AccountState, settings: AppSettings,
    translationModel: TranslationViewModel, favorites: List<Video>, watchLater: List<Video>,
    onBack: () -> Unit, onLogin: () -> Unit, onRefresh: () -> Unit, onLoadMore: () -> Unit,
    onOpen: (Video) -> Unit, onSave: (Video) -> Unit, onQueue: (Video) -> Unit,
) {
    val grid = rememberLazyGridState()
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    LaunchedEffect(account.revision) { grid.scrollToItem(0) }
    val canLoadMore = account.hasSession && !state.requiresLogin && state.hasMore &&
        !state.loading && !state.loadingMore && state.error == null
    LaunchedEffect(grid, state.items.size, canLoadMore) {
        if (canLoadMore) snapshotFlow {
            val layout = grid.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
        }.distinctUntilChanged().collect { if (it) onLoadMore() }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
        MediumFlexibleTopAppBar(title = { Text("观看记录") }, windowInsets = WindowInsets(0, 0, 0, 0),
            scrollBehavior = scrollBehavior,
            navigationIcon = { IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回我的") } },
            actions = {
                IconButton(onClick = onRefresh, enabled = account.hasSession && !state.loading && !state.loadingMore) {
                    NicoIcon(NicoSymbol.Refresh, "刷新观看记录")
                }
            })
    }) { insets ->
        NicoPullToRefreshBox(isRefreshing = state.loading, onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(insets)) {
            LazyVerticalGrid(columns = GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp), state = grid,
                contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!account.hasSession || state.requiresLogin) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyPanel(NicoSymbol.History,
                            if (account.hasSession) "登录已失效" else "登录后查看观看记录",
                            state.error.orEmpty()) {
                            Button(onClick = onLogin, enabled = !account.loading) {
                                Text(if (account.loading) "验证中…" else "登录账号")
                            }
                        }
                    }
                } else {
                    items(state.items, key = { it.video.id }, contentType = { "history_card" }) { item ->
                        val video = item.video
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val viewedAt = remember(item.viewedAt) {
                                runCatching {
                                    OffsetDateTime.parse(item.viewedAt).atZoneSameInstant(ZoneId.systemDefault())
                                        .format(WATCH_HISTORY_DATE_FORMATTER)
                                }.getOrNull()
                            }
                            if (viewedAt != null) Text(viewedAt, style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TranslatedVideoCard(video, video.id in savedIds, video.id in queuedIds,
                                settings.compactCards, settings.autoTranslate, translationModel,
                                { onOpen(video) }, { onSave(video) }, { onQueue(video) })
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        when {
                            state.loading -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                NicoLoadingIndicator()
                            }
                            state.error != null -> EmptyPanel(NicoSymbol.Refresh, "观看记录加载失败", state.error) {
                                Button(onClick = if (state.hasMore) onLoadMore else onRefresh) { Text("重试") }
                            }
                            state.items.isEmpty() -> EmptyPanel(NicoSymbol.History,
                                if (state.hasUnavailableItems) "记录中的视频暂不可用" else "暂无观看记录") {
                                if (state.hasMore) TextButton(onClick = onLoadMore, enabled = !state.loadingMore) {
                                    Text(if (state.loadingMore) "加载中…" else "加载更多")
                                }
                            }
                            state.hasMore -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = onLoadMore, enabled = !state.loadingMore) {
                                    Text(if (state.loadingMore) "加载中…" else "加载更多")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
