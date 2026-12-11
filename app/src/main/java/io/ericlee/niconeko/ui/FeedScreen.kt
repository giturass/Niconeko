package io.ericlee.niconeko.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.FeedState
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.VideoSort
import io.ericlee.niconeko.data.queryForTopic
import io.ericlee.niconeko.data.suggestedSearchTopics
import io.ericlee.niconeko.ui.components.AutoLoadMoreEffect
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSearchField
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.TranslatedVideoCard
import io.ericlee.niconeko.ui.components.compactCount
import io.ericlee.niconeko.ui.translation.TranslationViewModel

@Composable
internal fun HomeHeader(
    live: Boolean,
    onVideo: () -> Unit,
    onLive: () -> Unit,
    onAccount: () -> Unit,
    avatarUrl: String?,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Image(
                painterResource(R.drawable.niconeko_logo),
                stringResource(R.string.app_name),
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)),
            )
            Text(
                stringResource(R.string.app_name),
                fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            AccountAvatar(avatarUrl, onAccount)
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            FilterChip(selected = !live, onClick = onVideo, label = { Text("视频") })
            FilterChip(selected = live, onClick = onLive, label = { Text("直播") })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeedScreen(
    searchMode: Boolean,
    feed: FeedState,
    favorites: List<Video>,
    onSearch: (String) -> Unit,
    onCategory: (String) -> Unit,
    onSort: (VideoSort) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (Video) -> Unit,
    onSave: (Video) -> Unit,
    onGoSearch: () -> Unit,
    onSearchAll: (String) -> Unit,
    settings: AppSettings,
    translationModel: TranslationViewModel,
    watchLater: List<Video>,
    onQueue: (Video) -> Unit,
    searches: List<String>,
    onClearSearches: () -> Unit,
    gridState: LazyGridState,
    onBack: () -> Unit,
    genres: GenresState,
    onRetryGenres: () -> Unit,
    recommendations: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf(feed.query) }
    var sortMenu by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    var previousSelection by rememberSaveable { mutableStateOf("${feed.query}|${feed.category}|${feed.sort}") }
    LaunchedEffect(feed.query, feed.category, feed.sort) {
        val selection = "${feed.query}|${feed.category}|${feed.sort}"
        if (selection != previousSelection) {
            previousSelection = selection
            gridState.scrollToItem(0)
        }
    }
    var lastSyncedQuery by rememberSaveable { mutableStateOf(feed.query) }
    LaunchedEffect(feed.query) {
        if (feed.query != lastSyncedQuery) {
            query = feed.query
            lastSyncedQuery = feed.query
        }
    }
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    AutoLoadMoreEffect(
        gridState = gridState,
        hasMore = feed.hasMore,
        loading = feed.loading,
        loadingMore = feed.loadingMore,
        hasError = feed.error != null,
        itemCount = feed.videos.size,
        onLoadMore = onLoadMore,
    )
    PullToRefreshBox(isRefreshing = feed.loading, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp),
            state = gridState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (searchMode) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回") }
                    Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                        Image(
                            painterResource(R.drawable.niconeko_logo),
                            stringResource(R.string.app_name),
                            Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.app_name),
                            fontWeight = FontWeight.ExtraBold,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            "搜索你喜欢的作品",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                if (searchMode) {
                    NicoSearchField(query, { query = it }, "搜索视频、标题或日文标签", onSearch)
                } else {
                    Surface(
                        onClick = onGoSearch,
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(18.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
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
                            SuggestionChip(
                                onClick = { query = term; onSearchAll(term); focusManager.clearFocus() },
                                label = {
                                    Text(
                                        term,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 200.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }
            if (searchMode) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "中文找兴趣 · 点击使用对应日文关键词",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(suggestedSearchTopics, key = { it.label }, contentType = { "topic" }) { topic ->
                            SuggestionChip(
                                onClick = {
                                    query = queryForTopic(topic)
                                    onSearchAll(query)
                                    focusManager.clearFocus()
                                },
                                label = { Text(topic.label) },
                            )
                        }
                    }
                }
            }
            if (!recommendations) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        AssistChip(
                            onClick = { sortMenu = true },
                            label = { Text("筛选") },
                            leadingIcon = { NicoIcon(NicoSymbol.Tune, modifier = Modifier.size(18.dp)) },
                        )
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            VideoSort.entries.forEach { sort ->
                                DropdownMenuItem(
                                    text = { Text(sort.label) },
                                    trailingIcon = {
                                        if (sort == feed.sort) Text("当前", style = MaterialTheme.typography.labelSmall)
                                    },
                                    onClick = { sortMenu = false; onSort(sort) },
                                )
                            }
                        }
                    }
                    LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(feed.category == "全部", { onCategory("全部") }, label = { Text("全部") }) }
                        items(genres.items, key = { it.key }) { genre ->
                            OfficialGenreChip(
                                genre.label,
                                feed.category == genre.label,
                                settings.autoTranslate,
                                translationModel,
                                { onCategory(genre.label) },
                                showLanguageAction = searchMode,
                            )
                        }
                        if (genres.loading) item {
                            Text("分区加载中…", Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium)
                        }
                        if (genres.error != null) item {
                            TextButton(onClick = onRetryGenres) { Text("分区加载失败 · 重试") }
                        }
                    }
                }
            }
            if (searchMode && feed.query.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("搜索结果", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "“${feed.query}” · ${compactCount(feed.totalCount.toLong())} 个结果",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { query = ""; onSearch("") }) { NicoIcon(NicoSymbol.Close, "清除搜索") }
                }
            }
            if (!feed.loading && feed.videos.isEmpty() && feed.error == null) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyPanel(
                    NicoSymbol.Search,
                    if (recommendations) "暂无推荐" else if (searchMode && feed.query.isBlank()) "想看点什么？" else "还没有找到",
                    if (recommendations) "" else if (searchMode && feed.query.isBlank()) "输入关键词，或选择上方的中文兴趣词。" else "试试日文原标题，或切换到「全部」分类。",
                )
            }
            items(feed.videos, key = { it.id }, contentType = { "video_card" }) { item ->
                TranslatedVideoCard(
                    item,
                    item.id in savedIds,
                    item.id in queuedIds,
                    settings.compactCards,
                    settings.autoTranslate,
                    translationModel,
                    { onOpen(item) },
                    { onSave(item) },
                    { onQueue(item) },
                )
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
