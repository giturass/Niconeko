package io.ericlee.niconeko.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.community.*
import io.ericlee.niconeko.ui.components.*
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun OfficialGenreChip(label: String, selected: Boolean, autoTranslate: Boolean,
    translationModel: TranslationViewModel, onClick: () -> Unit, showLanguageAction: Boolean = true) {
    val translation by remember(label, translationModel) {
        translationModel.stateFor(label)
    }.collectAsStateWithLifecycle()
    var original by rememberSaveable(label) { mutableStateOf(false) }
    LaunchedEffect(label, autoTranslate) { if (autoTranslate) translationModel.translate(label) }
    Column {
        FilterChip(selected, onClick, label = { Text(if (autoTranslate && !(showLanguageAction && original)) translation?.translated ?: label else label) })
        if (selected && autoTranslate && showLanguageAction) TextButton(onClick = {
            if (translation?.error != null) translationModel.retry(label) else original = !original
        }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
            Text(if (translation?.error != null) "重试翻译" else if (original) "查看中文" else "查看原文", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun LoadNextPage(state: LazyGridState, enabled: Boolean, onLoad: () -> Unit) {
    LaunchedEffect(state, enabled) {
        if (enabled) snapshotFlow {
            val layout = state.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
        }.distinctUntilChanged().collect { if (it) onLoad() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RankingScreen(model: NicoViewModel, settings: AppSettings, translationModel: TranslationViewModel,
    favorites: List<Video>, watchLater: List<Video>, onOpen: (Video) -> Unit, onSearch: () -> Unit) {
    val state by model.ranking.collectAsStateWithLifecycle()
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    val grid = rememberLazyGridState()
    var previousSelection by rememberSaveable { mutableStateOf("${state.term}|${state.featuredKey}") }
    LaunchedEffect(state.term, state.featuredKey) {
        val selected = "${state.term}|${state.featuredKey}"
        if (selected != previousSelection) { previousSelection = selected; grid.scrollToItem(0) }
    }
    LoadNextPage(grid, state.hasMore && !state.loading && !state.loadingMore && state.error == null, model::loadMoreRanking)
    PullToRefreshBox(state.loading, model::refreshRanking, Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp), state = grid,
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { PageHeader("排行榜", "Niconico 官方榜单", onSearch) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.genres, key = { it.featuredKey }) { genre ->
                        OfficialGenreChip(genre.label, genre.featuredKey == state.featuredKey, settings.autoTranslate,
                            translationModel, { model.selectRankingGenre(genre.featuredKey) }, showLanguageAction = false)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(RankingTerm.entries) { term -> FilterChip(state.term == term, { model.selectRankingTerm(term) }, label = { Text(term.label) }) }
                }
            }
            items(state.videos, key = { it.id }) { video ->
                TranslatedVideoCard(video, video.id in savedIds, video.id in queuedIds, settings.compactCards,
                    settings.autoTranslate, translationModel, { onOpen(video) }, { model.toggleFavorite(video) }, { model.toggleWatchLater(video) })
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                FeedFooter(state.loading, state.loadingMore, state.error, state.videos.isEmpty(), state.hasMore,
                    "当前分区暂无上榜视频", model::refreshRanking, model::loadMoreRanking)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActivityScreen(model: NicoViewModel, settings: AppSettings, translationModel: TranslationViewModel,
    favorites: List<Video>, watchLater: List<Video>, onOpen: (Video) -> Unit,
    onLogin: () -> Unit, onSearch: () -> Unit, onOpenCreator: (Creator) -> Unit) {
    val state by model.activities.collectAsStateWithLifecycle()
    val account by model.account.collectAsStateWithLifecycle()
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    val grid = rememberLazyGridState()
    LoadNextPage(grid, account.hasSession && state.hasMore && !state.loading && !state.loadingMore && state.error == null, model::loadMoreActivities)
    PullToRefreshBox(state.loading, model::refreshActivities, Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(360.dp), state = grid, contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { PageHeader("动态", "关注创作者的新投稿", onSearch) }
            if (!account.hasSession || state.requiresLogin) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyPanel(NicoSymbol.Activity, if (state.requiresLogin) "登录已失效" else "登录后查看关注动态",
                    state.error ?: account.error ?: "在 Niconico 关注的创作者发布视频后，会显示在这里。") {
                    Button(onClick = onLogin) { Text("登录 Niconico") }
                }
            } else {
                items(state.activities, key = { it.id }) { activity ->
                    ActivityCard(activity, settings.autoTranslate, translationModel, activity.video.id in savedIds,
                        activity.video.id in queuedIds, { onOpen(activity.video) },
                        { model.toggleFavorite(activity.video) }, { model.toggleWatchLater(activity.video) }, onOpenCreator)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    FeedFooter(state.loading, state.loadingMore, state.error, state.activities.isEmpty(), state.hasMore,
                        "关注的创作者暂时没有新投稿", model::refreshActivities, model::loadMoreActivities)
                }
            }
        }
    }
}

@Composable
private fun ActivityCard(activity: FollowActivity, autoTranslate: Boolean, translationModel: TranslationViewModel,
    saved: Boolean, queued: Boolean, onOpen: () -> Unit, onSave: () -> Unit, onQueue: () -> Unit,
    onOpenCreator: (Creator) -> Unit) {
    val video = activity.video
    val actor = activity.actor?.takeIf { it.isValid }
    val translation by remember(video.title, translationModel) {
        translationModel.stateFor(video.title)
    }.collectAsStateWithLifecycle()
    var menu by remember(activity.id) { mutableStateOf(false) }
    LaunchedEffect(video.title, autoTranslate) {
        if (autoTranslate) { delay(500); translationModel.translate(video.title) }
    }
    Card(onClick = onOpen, shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AsyncImage(activity.actorIconUrl, if (actor != null) "${activity.actorName}的个人主页" else null,
                Modifier.size(40.dp).clip(CircleShape).clickable(enabled = actor != null) {
                    actor?.let(onOpenCreator)
                }, contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f).clickable(enabled = actor != null) { actor?.let(onOpenCreator) }) {
                Text(activity.actorName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("发布了视频 · ${activity.createdAt.replace('T', ' ').take(16)}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }) { NicoIcon(NicoSymbol.MoreVertical, "视频选项") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (saved) "管理收藏" else "收藏视频") },
                        onClick = { menu = false; onSave() })
                    DropdownMenuItem(text = { Text(if (queued) "移出稍后再看" else "稍后再看") },
                        onClick = { menu = false; onQueue() })
                }
            }
        }
        AsyncImage(video.thumbnailUrl, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentScale = ContentScale.Crop)
        Text(if (autoTranslate) translation?.translated ?: video.title else video.title,
            Modifier.padding(14.dp), style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FeedFooter(loading: Boolean, loadingMore: Boolean, error: String?, empty: Boolean, hasMore: Boolean,
    emptyText: String, onRefresh: () -> Unit, onMore: () -> Unit) {
    if (loading) return
    when {
        error != null -> EmptyPanel(NicoSymbol.Tv, "暂时无法加载", error) {
            Button(onClick = if (empty) onRefresh else onMore) { Text("重试") }
        }
        empty -> EmptyPanel(NicoSymbol.Tv, emptyText, "下拉刷新，稍后再来看看。")
        hasMore -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onMore, enabled = !loadingMore) { Text(if (loadingMore) "加载中…" else "加载更多") }
        }
        else -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            Text("已经看到最后了", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
