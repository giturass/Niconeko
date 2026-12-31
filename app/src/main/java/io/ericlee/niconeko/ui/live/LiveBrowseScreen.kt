package io.ericlee.niconeko.ui.live

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.live.LiveFeedState
import io.ericlee.niconeko.data.live.LiveProgram
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoPullToRefreshBox
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.NicoSearchField
import io.ericlee.niconeko.ui.components.TranslatedTitleText
import io.ericlee.niconeko.ui.components.VideoThumbnail
import io.ericlee.niconeko.ui.components.compactCount
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveBrowseScreen(
    state: LiveFeedState,
    settings: AppSettings,
    translationModel: TranslationViewModel,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onSearch: (String) -> Unit,
    onOpen: (LiveProgram) -> Unit,
    modifier: Modifier = Modifier,
) {
    val searchInput = rememberTextFieldState(state.query)
    var displayedQuery by rememberSaveable { mutableStateOf(state.query) }
    val grid = rememberLazyGridState()
    LaunchedEffect(state.query) {
        if (searchInput.text.toString() != state.query) searchInput.setTextAndPlaceCursorAtEnd(state.query)
        if (displayedQuery != state.query) {
            displayedQuery = state.query
            grid.scrollToItem(0)
        }
    }
    val canLoadMore = state.hasMore && !state.loading && !state.loadingMore && state.error == null
    LaunchedEffect(grid, canLoadMore) {
        if (canLoadMore) snapshotFlow {
            val layout = grid.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) onLoadMore() }
    }
    NicoPullToRefreshBox(isRefreshing = state.loading, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) {
        LazyVerticalGrid(columns = GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp), state = grid,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NicoSearchField(
                        state = searchInput,
                        placeholder = "搜索直播、编号或链接",
                        onSearch = onSearch,
                        showSubmitButton = false,
                        tonal = true,
                        trailingBadgeText = "lv 直达",
                    )
                    if (state.query.isNotBlank()) Text("“${state.query}”的正在直播结果",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(state.programs, key = { it.id }, contentType = { "live_card" }) { program ->
                LiveProgramCard(title = program.title, thumbnailUrl = program.thumbnailUrl,
                    broadcasterName = program.providerName,
                    statusLabel = when (program.status) {
                        "ON_AIR" -> "直播中"
                        "RESERVED", "BEFORE_OPEN", "BEFORE_RELEASE" -> "未开播"
                        "ENDED" -> "已结束"
                        else -> null
                    }, viewerCount = program.viewerCount,
                    compact = settings.compactCards, autoTranslate = settings.autoTranslate, translationModel = translationModel,
                    onOpen = { onOpen(program) })
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    state.loading -> Unit
                    state.error != null -> EmptyPanel(NicoSymbol.Tv, "直播暂时无法读取", state.error) {
                        Button(onClick = if (state.hasMore) onLoadMore else onRefresh) { Text("重试") }
                    }
                    state.programs.isEmpty() -> EmptyPanel(NicoSymbol.Tv,
                        when {
                            state.hasMore -> "当前页没有可显示的直播"
                            state.query.isBlank() -> "暂时没有推荐直播"
                            else -> "没有找到正在直播的节目"
                        },
                        ) {
                        if (state.hasMore) TextButton(onClick = onLoadMore, enabled = !state.loadingMore) {
                            Text(if (state.loadingMore) "加载中…" else "加载更多")
                        }
                    }
                    state.hasMore -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = onLoadMore, enabled = !state.loadingMore) {
                            Text(if (state.loadingMore) "加载中…" else "加载更多")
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

@Composable
private fun LiveProgramCard(title: String, thumbnailUrl: String, broadcasterName: String,
    statusLabel: String?, viewerCount: Long?, compact: Boolean, autoTranslate: Boolean,
    translationModel: TranslationViewModel, onOpen: () -> Unit) {
    Card(onClick = onOpen, shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium)) {
            VideoThumbnail(thumbnailUrl, Modifier.fillMaxSize())
            statusLabel?.takeIf { it.isNotBlank() }?.let { status ->
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = MaterialTheme.shapes.extraSmall, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Text(status, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
        }
        TranslatedTitleText(
            source = title,
            autoTranslate = autoTranslate,
            translationModel = translationModel,
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            minLines = 2,
            delayMillis = 350L,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp),
        )
        Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (broadcasterName.isNotBlank()) Text(broadcasterName,
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            viewerCount?.takeIf { it >= 0 }?.let { viewers ->
                Text("${compactCount(viewers)} 观看", style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
