package io.ericlee.niconeko.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.community.RankingTerm
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.TranslatedTitleText
import io.ericlee.niconeko.ui.components.VideoThumbnail
import io.ericlee.niconeko.ui.components.compactCount
import io.ericlee.niconeko.ui.components.formatVideoDuration
import io.ericlee.niconeko.ui.creator.creatorName
import io.ericlee.niconeko.ui.creator.rememberCreator
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RankingScreen(
    model: NicoViewModel,
    settings: AppSettings,
    translationModel: TranslationViewModel,
    favorites: List<Video>,
    watchLater: List<Video>,
    onOpen: (Video) -> Unit,
    onSearch: () -> Unit,
) {
    val state by model.ranking.collectAsStateWithLifecycle()
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    val grid = rememberLazyGridState()
    var previousSelection by rememberSaveable { mutableStateOf("${state.term}|${state.featuredKey}") }
    LaunchedEffect(state.term, state.featuredKey) {
        val selected = "${state.term}|${state.featuredKey}"
        if (selected != previousSelection) {
            previousSelection = selected
            grid.scrollToItem(0)
        }
    }
    LoadNextPage(
        state = grid,
        enabled = state.hasMore && !state.loading && !state.loadingMore && state.error == null,
        onLoad = model::loadMoreRanking,
    )

    val topOne = state.videos.firstOrNull()
    val podiumPair = remember(state.videos) {
        if (state.videos.size > 1) state.videos.subList(1, minOf(3, state.videos.size)) else emptyList()
    }
    val rankedRest = remember(state.videos) {
        if (state.videos.size > 3) state.videos.subList(3, state.videos.size) else emptyList()
    }

    PullToRefreshBox(
        isRefreshing = state.loading,
        onRefresh = model::refreshRanking,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(360.dp),
            state = grid,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = { "ranking_header" }) {
                RankingHeader(onSearch = onSearch)
            }
            item(span = { GridItemSpan(maxLineSpan) }, contentType = { "ranking_terms" }) {
                RankingTermSwitcher(
                    selected = state.term,
                    onSelect = model::selectRankingTerm,
                )
            }
            if (state.genres.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, contentType = { "ranking_genres" }) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.genres, key = { it.featuredKey }) { genre ->
                            RankingGenrePill(
                                label = genre.label,
                                selected = genre.featuredKey == state.featuredKey,
                                autoTranslate = settings.autoTranslate,
                                translationModel = translationModel,
                                onClick = { model.selectRankingGenre(genre.featuredKey) },
                            )
                        }
                    }
                }
            }
            if (topOne != null) {
                item(
                    key = "top1_${topOne.id}",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = { "ranking_hero" },
                ) {
                    RankingHeroCard(
                        video = topOne,
                        saved = topOne.id in savedIds,
                        queued = topOne.id in queuedIds,
                        autoTranslate = settings.autoTranslate,
                        translationModel = translationModel,
                        onOpen = { onOpen(topOne) },
                        onSave = { model.toggleFavorite(topOne) },
                        onQueue = { model.toggleWatchLater(topOne) },
                    )
                }
            }
            if (podiumPair.isNotEmpty()) {
                item(
                    key = "podium_${podiumPair.joinToString("_") { it.id }}",
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = { "ranking_podium" },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        podiumPair.forEachIndexed { index, video ->
                            RankingPodiumCard(
                                rank = index + 2,
                                video = video,
                                saved = video.id in savedIds,
                                queued = video.id in queuedIds,
                                autoTranslate = settings.autoTranslate,
                                translationModel = translationModel,
                                onOpen = { onOpen(video) },
                                onSave = { model.toggleFavorite(video) },
                                onQueue = { model.toggleWatchLater(video) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (podiumPair.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
            itemsIndexed(
                items = rankedRest,
                key = { _, video -> video.id },
                contentType = { _, _ -> "ranking_row" },
            ) { index, video ->
                RankingListCard(
                    rank = index + 4,
                    video = video,
                    saved = video.id in savedIds,
                    queued = video.id in queuedIds,
                    autoTranslate = settings.autoTranslate,
                    translationModel = translationModel,
                    onOpen = { onOpen(video) },
                    onSave = { model.toggleFavorite(video) },
                    onQueue = { model.toggleWatchLater(video) },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }, contentType = { "ranking_footer" }) {
                FeedFooter(
                    loading = state.loading,
                    loadingMore = state.loadingMore,
                    error = state.error,
                    empty = state.videos.isEmpty(),
                    hasMore = state.hasMore,
                    emptyText = "当前分区暂无上榜视频",
                    onRefresh = model::refreshRanking,
                    onMore = model::loadMoreRanking,
                )
            }
        }
    }
}

@Composable
private fun RankingHeader(onSearch: () -> Unit) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "排行榜",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text = "Niconico 官方榜单",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        Surface(
            onClick = onSearch,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.72f),
            ),
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                NicoIcon(
                    symbol = NicoSymbol.Search,
                    description = "搜索",
                    modifier = Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun RankingTermSwitcher(
    selected: RankingTerm,
    onSelect: (RankingTerm) -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val terms = RankingTerm.entries
    val selectedIndex = terms.indexOf(selected).coerceAtLeast(0)
    val indicatorColor = if (isDark) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.primary
    }
    val activeTextColor = if (isDark) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onPrimary
    }

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
                .selectableGroup(),
        ) {
            val slotWidth = maxWidth / terms.size
            val indicatorOffset by animateDpAsState(
                targetValue = slotWidth * selectedIndex,
                animationSpec = spring(
                    dampingRatio = 0.8f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "rankingTermIndicatorOffset",
            )
            Surface(
                shape = CircleShape,
                color = indicatorColor,
                shadowElevation = if (isDark) 0.dp else 2.dp,
                modifier = Modifier
                    .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                    .width(slotWidth)
                    .fillMaxHeight(),
            ) {}
            Row(modifier = Modifier.fillMaxSize()) {
                terms.forEach { term ->
                    val isSelected = term == selected
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) activeTextColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "rankingTermTextColor",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .selectable(
                                selected = isSelected,
                                onClick = { onSelect(term) },
                                role = Role.Tab,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = term.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RankingGenrePill(
    label: String,
    selected: Boolean,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onClick: () -> Unit,
) {
    val translation = if (autoTranslate) {
        remember(label, translationModel) {
            translationModel.stateFor(label)
        }.collectAsStateWithLifecycle().value
    } else null
    LaunchedEffect(label, autoTranslate) {
        if (autoTranslate) translationModel.translate(label)
    }
    val displayText = if (autoTranslate) translation?.translated ?: label else label
    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow,
        label = "rankingGenreContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "rankingGenreContent",
    )
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor,
        border = if (selected) null else BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        ),
    ) {
        Text(
            text = displayText,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun RankingHeroCard(
    video: Video,
    saved: Boolean,
    queued: Boolean,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onQueue: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val creator = rememberCreator(video, waitMillis = 350)
    val authorName = resolveAuthorName(video, creator.creator, creator.loading, creator.error)
    val durationText = remember(video.durationSeconds) { formatVideoDuration(video.durationSeconds) }
    val metaText = remember(authorName, video.countsKnown, video.viewCount, video.commentCount) {
        buildRankingMeta(authorName, video, compact = false)
    }
    var menu by remember(video.id) { mutableStateOf(false) }

    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.32f else 0.24f),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(20.dp)),
            ) {
                VideoThumbnail(video.thumbnailUrl, Modifier.fillMaxSize())
                Surface(
                    shape = CircleShape,
                    color = if (isDark) Color(0xFFF6C358) else Color(0xFFF5B841),
                    contentColor = Color(0xFF2B1700),
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NicoIcon(
                            symbol = NicoSymbol.Crown,
                            modifier = Modifier.size(13.dp),
                            tint = Color(0xFF2B1700),
                        )
                        Text(
                            text = "TOP 1",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (queued) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp),
                    ) {
                        Text(
                            text = "稍后再看",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                DurationBadge(
                    text = durationText,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(9.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TranslatedTitleText(
                        source = video.title,
                        autoTranslate = autoTranslate,
                        translationModel = translationModel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        minLines = 1,
                    )
                    if (metaText.isNotEmpty()) {
                        Text(
                            text = metaText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                RankingVideoMenu(
                    expanded = menu,
                    onExpand = { menu = true },
                    onDismiss = { menu = false },
                    saved = saved,
                    queued = queued,
                    onRetryCreator = creator.retry.takeIf { creator.error != null },
                    onSave = onSave,
                    onQueue = onQueue,
                )
            }
        }
    }
}

@Composable
private fun RankingPodiumCard(
    rank: Int,
    video: Video,
    saved: Boolean,
    queued: Boolean,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val creator = rememberCreator(video, waitMillis = 350)
    val authorName = resolveAuthorName(video, creator.creator, creator.loading, creator.error)
    val durationText = remember(video.durationSeconds) { formatVideoDuration(video.durationSeconds) }
    val metaText = remember(authorName, video.countsKnown, video.viewCount, video.commentCount) {
        buildRankingMeta(authorName, video, compact = true)
    }
    var menu by remember(video.id) { mutableStateOf(false) }

    val badgeBg = when {
        rank == 2 && isDark -> Color(0xFF464B5E)
        rank == 2 -> Color(0xFFDCE1F2)
        isDark -> Color(0xFF78441B)
        else -> Color(0xFFF4C49B)
    }
    val badgeFg = when {
        rank == 2 && isDark -> Color(0xFFE6ECFF)
        rank == 2 -> Color(0xFF20263A)
        isDark -> Color(0xFFFFE0C7)
        else -> Color(0xFF331600)
    }

    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(6.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(16.dp)),
            ) {
                VideoThumbnail(video.thumbnailUrl, Modifier.fillMaxSize())
                Surface(
                    shape = CircleShape,
                    color = badgeBg,
                    contentColor = badgeFg,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                ) {
                    Text(
                        text = "TOP $rank",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                DurationBadge(
                    text = durationText,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                TranslatedTitleText(
                    source = video.title,
                    autoTranslate = autoTranslate,
                    translationModel = translationModel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    minLines = 2,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = metaText.ifEmpty { if (queued) "稍后再看" else "" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    RankingVideoMenu(
                        expanded = menu,
                        onExpand = { menu = true },
                        onDismiss = { menu = false },
                        saved = saved,
                        queued = queued,
                        onRetryCreator = creator.retry.takeIf { creator.error != null },
                        onSave = onSave,
                        onQueue = onQueue,
                        buttonSize = 28.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RankingListCard(
    rank: Int,
    video: Video,
    saved: Boolean,
    queued: Boolean,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onQueue: () -> Unit,
) {
    val creator = rememberCreator(video, waitMillis = 350)
    val authorName = resolveAuthorName(video, creator.creator, creator.loading, creator.error)
    val durationText = remember(video.durationSeconds) { formatVideoDuration(video.durationSeconds) }
    val statsText = remember(video.countsKnown, video.viewCount, video.commentCount) {
        if (video.countsKnown) "${compactCount(video.viewCount)} 播放 · ${compactCount(video.commentCount)} 弹幕" else ""
    }
    val rankLabel = remember(rank) { String.format(Locale.ROOT, "%02d", rank) }
    var menu by remember(video.id) { mutableStateOf(false) }

    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = rankLabel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.width(30.dp),
            )
            Box(
                modifier = Modifier
                    .width(120.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(13.dp)),
            ) {
                VideoThumbnail(video.thumbnailUrl, Modifier.fillMaxSize())
                if (queued) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp),
                    ) {
                        Text(
                            text = "稍后",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                DurationBadge(
                    text = durationText,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                TranslatedTitleText(
                    source = video.title,
                    autoTranslate = autoTranslate,
                    translationModel = translationModel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    minLines = 1,
                )
                if (authorName.isNotBlank()) {
                    Text(
                        text = authorName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (statsText.isNotEmpty()) {
                    Text(
                        text = statsText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            RankingVideoMenu(
                expanded = menu,
                onExpand = { menu = true },
                onDismiss = { menu = false },
                saved = saved,
                queued = queued,
                onRetryCreator = creator.retry.takeIf { creator.error != null },
                onSave = onSave,
                onQueue = onQueue,
            )
        }
    }
}

@Composable
private fun DurationBadge(text: String, modifier: Modifier = Modifier) {
    Surface(
        color = Color(0xCC17131D),
        contentColor = Color.White,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RankingVideoMenu(
    expanded: Boolean,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    saved: Boolean,
    queued: Boolean,
    onRetryCreator: (() -> Unit)?,
    onSave: () -> Unit,
    onQueue: () -> Unit,
    buttonSize: androidx.compose.ui.unit.Dp = 36.dp,
) {
    Box {
        IconButton(onClick = onExpand, modifier = Modifier.size(buttonSize)) {
            NicoIcon(NicoSymbol.MoreVertical, "视频选项", Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
            if (onRetryCreator != null) {
                DropdownMenuItem(
                    text = { Text("重试 UP 主信息") },
                    onClick = { onDismiss(); onRetryCreator() },
                )
            }
            DropdownMenuItem(
                text = { Text(if (saved) "管理收藏" else "收藏视频") },
                onClick = { onDismiss(); onSave() },
            )
            DropdownMenuItem(
                text = { Text(if (queued) "移出稍后再看" else "稍后再看") },
                onClick = { onDismiss(); onQueue() },
            )
        }
    }
}

private fun resolveAuthorName(
    video: Video,
    creator: io.ericlee.niconeko.data.Creator?,
    loading: Boolean,
    error: String?,
): String = video.creatorName(creator).ifBlank {
    when {
        loading -> "UP 主加载中…"
        error != null -> "UP 主信息加载失败"
        else -> ""
    }
}

private fun buildRankingMeta(authorName: String, video: Video, compact: Boolean): String {
    val parts = mutableListOf<String>()
    if (authorName.isNotBlank()) parts += authorName
    if (video.countsKnown) {
        parts += "${compactCount(video.viewCount)} 播放"
        if (!compact) parts += "${compactCount(video.commentCount)} 弹幕"
    }
    return parts.joinToString(" · ")
}
