package io.ericlee.niconeko.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.FeedState
import io.ericlee.niconeko.data.SearchScope
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.VideoSort
import io.ericlee.niconeko.data.queryForTopic
import io.ericlee.niconeko.data.suggestedSearchTopics
import io.ericlee.niconeko.ui.components.AutoLoadMoreEffect
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.niconeko_logo),
            contentDescription = stringResource(R.string.app_name),
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp)),
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            HomeModeSwitcher(live = live, onVideo = onVideo, onLive = onLive)
        }
        AccountAvatar(avatarUrl, onAccount)
    }
}

@Composable
private fun HomeModeSwitcher(
    live: Boolean,
    onVideo: () -> Unit,
    onLive: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val indicatorColor = if (isDark) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.primary
    }
    val activeContentColor = if (isDark) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onPrimary
    }
    val inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant
    val videoContentColor by animateColorAsState(
        targetValue = if (!live) activeContentColor else inactiveContentColor,
        label = "videoTabColor",
    )
    val liveContentColor by animateColorAsState(
        targetValue = if (live) activeContentColor else inactiveContentColor,
        label = "liveTabColor",
    )
    val liveDotColor = when {
        isDark -> MaterialTheme.colorScheme.tertiary
        live -> Color(0xFFFFB496)
        else -> Color(0xFFE25B3A)
    }

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .width(184.dp)
            .height(40.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
                .selectableGroup(),
        ) {
            val segmentWidth = maxWidth / 2
            val indicatorOffset by animateDpAsState(
                targetValue = if (live) segmentWidth else 0.dp,
                animationSpec = spring(
                    dampingRatio = 0.8f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "homeTabIndicatorOffset",
            )
            Surface(
                shape = CircleShape,
                color = indicatorColor,
                shadowElevation = if (isDark) 0.dp else 2.dp,
                modifier = Modifier
                    .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                    .width(segmentWidth)
                    .fillMaxHeight(),
            ) {}
            Row(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .selectable(
                            selected = !live,
                            onClick = onVideo,
                            role = Role.Tab,
                        ),
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NicoIcon(
                        symbol = NicoSymbol.Play,
                        modifier = Modifier.size(14.dp),
                        tint = videoContentColor,
                    )
                    Text(
                        text = "视频",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (!live) FontWeight.Bold else FontWeight.Medium,
                        color = videoContentColor,
                        maxLines = 1,
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .selectable(
                            selected = live,
                            onClick = onLive,
                            role = Role.Tab,
                        ),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(liveDotColor.copy(alpha = if (live) 0.32f else 0.18f)),
                        )
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(liveDotColor),
                        )
                    }
                    Text(
                        text = "直播",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (live) FontWeight.Bold else FontWeight.Medium,
                        color = liveContentColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun FeedScreen(
    searchMode: Boolean,
    feed: FeedState,
    favorites: List<Video>,
    onSearch: (String) -> Unit,
    onScope: (SearchScope) -> Unit,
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
    val searchFocusRequester = remember { FocusRequester() }
    var previousSelection by rememberSaveable {
        mutableStateOf("${feed.query}|${feed.scope}|${feed.category}|${feed.sort}")
    }
    LaunchedEffect(feed.query, feed.scope, feed.category, feed.sort) {
        val selection = "${feed.query}|${feed.scope}|${feed.category}|${feed.sort}"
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
    LaunchedEffect(searchMode) {
        if (searchMode && feed.query.isBlank()) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    val showingSearchDiscovery = searchMode && feed.query.isBlank()

    AutoLoadMoreEffect(
        gridState = gridState,
        hasMore = feed.hasMore,
        loading = feed.loading,
        loadingMore = feed.loadingMore,
        hasError = feed.error != null,
        itemCount = feed.videos.size,
        onLoadMore = onLoadMore,
    )

    PullToRefreshBox(
        isRefreshing = feed.loading,
        onRefresh = { if (!showingSearchDiscovery) onRefresh() },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp),
            state = gridState,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = if (searchMode) 10.dp else 0.dp,
                bottom = 24.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                if (searchMode) {
                    InlineSearchBar(
                        value = query,
                        onValueChange = { query = it },
                        hasResults = feed.query.isNotBlank(),
                        focusRequester = searchFocusRequester,
                        onBack = {
                            focusManager.clearFocus()
                            onBack()
                        },
                        onClear = {
                            query = ""
                            onSearch("")
                            runCatching { searchFocusRequester.requestFocus() }
                        },
                        onSubmit = {
                            focusManager.clearFocus()
                            onSearch(query)
                        },
                    )
                } else {
                    HomeSearchTrigger(onClick = onGoSearch)
                }
            }

            if (showingSearchDiscovery) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SearchScopeSwitcher(scope = feed.scope, onSelect = onScope)
                    }
                }
                if (searches.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "最近搜索",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = onClearSearches,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    NicoIcon(
                                        symbol = NicoSymbol.Delete,
                                        description = "清空最近搜索",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                searches.forEach { term ->
                                    Surface(
                                        onClick = {
                                            query = term
                                            onSearchAll(term)
                                            focusManager.clearFocus()
                                        },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                        ),
                                    ) {
                                        Text(
                                            text = term,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .widthIn(max = 200.dp)
                                                .padding(horizontal = 14.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "推荐关键词标签",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            suggestedSearchTopics.forEach { topic ->
                                Surface(
                                    onClick = {
                                        query = queryForTopic(topic)
                                        onSearchAll(query)
                                        focusManager.clearFocus()
                                    },
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    ),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = topic.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = " · ${topic.query}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (searchMode && feed.query.isNotBlank()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box {
                                Surface(
                                    onClick = { sortMenu = true },
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        NicoIcon(
                                            symbol = NicoSymbol.Tune,
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                        Text(
                                            text = feed.sort.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                    VideoSort.entries.forEach { sort ->
                                        DropdownMenuItem(
                                            text = { Text(sort.label) },
                                            trailingIcon = {
                                                if (sort == feed.sort) {
                                                    Text(
                                                        "当前",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                sortMenu = false
                                                onSort(sort)
                                            },
                                        )
                                    }
                                }
                            }
                            Surface(
                                onClick = {
                                    onScope(
                                        if (feed.scope == SearchScope.Keyword) SearchScope.Tag
                                        else SearchScope.Keyword,
                                    )
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f),
                            ) {
                                Text(
                                    text = feed.scope.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item {
                                    FilterChip(
                                        selected = feed.category == "全部",
                                        onClick = { onCategory("全部") },
                                        label = { Text("全部") },
                                    )
                                }
                                items(genres.items, key = { it.key }) { genre ->
                                    OfficialGenreChip(
                                        genre.label,
                                        feed.category == genre.key,
                                        settings.autoTranslate,
                                        translationModel,
                                        { onCategory(genre.key) },
                                        showLanguageAction = true,
                                    )
                                }
                                if (genres.loading) item {
                                    Text(
                                        "分区加载中…",
                                        Modifier.padding(12.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                if (genres.error != null) item {
                                    TextButton(onClick = onRetryGenres) { Text("分区加载失败 · 重试") }
                                }
                            }
                        }
                        if (!feed.loading && feed.error == null) {
                            Text(
                                text = "找到 ${compactCount(feed.totalCount.toLong())} 个结果 · ${feed.scope.label}模式",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                        }
                    }
                }
            }

            if (!showingSearchDiscovery && !feed.loading && feed.videos.isEmpty() && feed.error == null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyPanel(
                        NicoSymbol.Search,
                        if (recommendations) "暂无推荐" else "还没有找到",
                        if (recommendations) "" else "试试日文原标题，或切换到「全部」分区与关键词模式。",
                    )
                }
            }

            if (!showingSearchDiscovery) {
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
            }

            if (!showingSearchDiscovery && feed.error != null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    EmptyPanel(
                        NicoSymbol.Tv,
                        if (recommendations) "推荐加载失败" else "暂时无法获取视频",
                        feed.error,
                    ) {
                        Button(onClick = if (feed.videos.isEmpty()) onRefresh else onLoadMore) { Text("重试") }
                    }
                }
            } else if (!showingSearchDiscovery && feed.hasMore && !feed.loading) {
                item(span = { GridItemSpan(maxLineSpan) }) {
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
}

@Composable
private fun HomeSearchTrigger(onClick: () -> Unit) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (isDark) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        ),
        shadowElevation = if (isDark) 0.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 15.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NicoIcon(
                symbol = NicoSymbol.Search,
                modifier = Modifier.size(19.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "搜索视频、标题或标签",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            ) {
                Text(
                    text = "找兴趣",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun InlineSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    hasResults: Boolean,
    focusRequester: FocusRequester,
    onBack: () -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    var focused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (focused) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        },
        label = "searchBarBorder",
    )
    val containerColor = when {
        focused && !isDark -> MaterialTheme.colorScheme.surface
        isDark -> MaterialTheme.colorScheme.surfaceContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = if (hasResults && !focused) FontWeight.Medium else FontWeight.Normal,
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
        decorationBox = { input ->
            Surface(
                shape = CircleShape,
                color = containerColor,
                border = BorderStroke(if (focused) 1.6.dp else 1.dp, borderColor),
                shadowElevation = if (focused && !isDark) 2.dp else 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 4.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(38.dp),
                    ) {
                        NicoIcon(
                            symbol = NicoSymbol.Back,
                            description = "返回",
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = "搜索视频、标题或标签",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        input()
                    }
                    if (value.isNotEmpty()) {
                        IconButton(
                            onClick = onClear,
                            modifier = Modifier.size(32.dp),
                        ) {
                            NicoIcon(
                                symbol = NicoSymbol.Close,
                                description = "清除搜索",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (hasResults && !focused) {
                        IconButton(
                            onClick = onSubmit,
                            modifier = Modifier.size(34.dp),
                        ) {
                            NicoIcon(
                                symbol = NicoSymbol.Search,
                                description = "执行搜索",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(onClick = onSubmit),
                        ) {
                            Text(
                                text = "搜索",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun SearchScopeSwitcher(
    scope: SearchScope,
    onSelect: (SearchScope) -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.height(34.dp),
    ) {
        Row(
            modifier = Modifier
                .padding(3.dp)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchScope.entries.forEach { item ->
                val selected = item == scope
                Surface(
                    shape = CircleShape,
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    modifier = Modifier
                        .clip(CircleShape)
                        .selectable(
                            selected = selected,
                            onClick = { onSelect(item) },
                            role = Role.Tab,
                        ),
                ) {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}
