package io.ericlee.niconeko.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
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
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun OfficialGenreChip(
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
    LaunchedEffect(label, autoTranslate) { if (autoTranslate) translationModel.translate(label) }
    val displayText = if (autoTranslate) translation?.translated ?: label else label
    GenrePill(text = displayText, selected = selected, onClick = onClick)
}

@Composable
internal fun GenrePill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow,
        label = "genrePillContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "genrePillContent",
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
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
internal fun LoadNextPage(state: LazyGridState, enabled: Boolean, onLoad: () -> Unit) {
    LaunchedEffect(state, enabled) {
        if (enabled) snapshotFlow {
            val layout = state.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
        }.distinctUntilChanged().collect { if (it) onLoad() }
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
                items(state.activities, key = { it.id }, contentType = { "activity_card" }) { activity ->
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
    var menu by remember(activity.id) { mutableStateOf(false) }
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
        TranslatedTitleText(
            source = video.title,
            autoTranslate = autoTranslate,
            translationModel = translationModel,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            minLines = 1,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
internal fun FeedFooter(loading: Boolean, loadingMore: Boolean, error: String?, empty: Boolean, hasMore: Boolean,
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
