package io.ericlee.niconeko.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.community.*
import io.ericlee.niconeko.data.live.LiveProgram
import io.ericlee.niconeko.ui.components.*
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.delay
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
    onOpenLive: (LiveProgram) -> Unit,
    onLogin: () -> Unit, onSearch: () -> Unit, onOpenCreator: (Creator) -> Unit) {
    val state by model.activities.collectAsStateWithLifecycle()
    val followedLive by model.followedLive.collectAsStateWithLifecycle()
    val account by model.account.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, account.hasSession, account.revision) {
        if (!account.hasSession) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(60_000L)
                model.resumeFollowedLive()
            }
        }
    }
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    val grid = rememberLazyGridState()
    LoadNextPage(grid, account.hasSession && state.hasMore && !state.loading && !state.loadingMore && state.error == null, model::loadMoreActivities)
    NicoPullToRefreshBox(state.loading, model::refreshActivities, Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(360.dp), state = grid, contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { PageHeader("动态") }
            if (!account.hasSession || state.requiresLogin) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyPanel(NicoSymbol.Activity, if (state.requiresLogin) "登录已失效" else "登录后查看关注动态",
                    state.error ?: account.error.orEmpty()) {
                    Button(onClick = onLogin) { Text("登录 Niconico") }
                }
            } else {
                if (followedLive.programs.isNotEmpty() && !followedLive.requiresLogin) {
                    item(key = "followed_live_strip", span = { GridItemSpan(maxLineSpan) }, contentType = { "followed_live_strip" }) {
                        FollowedLiveStrip(programs = followedLive.programs, onOpenLive = onOpenLive)
                    }
                }
                followedLive.error?.let { error ->
                    item(key = "followed_live_error", span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(error, color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = if (followedLive.requiresLogin) onLogin else model::resumeFollowedLive) {
                                Text(if (followedLive.requiresLogin) "登录" else "重试")
                            }
                        }
                    }
                }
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
private fun FollowedLiveStrip(
    programs: List<LiveProgram>,
    onOpenLive: (LiveProgram) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(programs, key = { it.id }, contentType = { "followed_live_avatar" }) { program ->
                FollowedLiveAvatarItem(program = program, onClick = { onOpenLive(program) })
            }
        }
    }
}

@Composable
private fun FollowedLiveAvatarItem(
    program: LiveProgram,
    onClick: () -> Unit,
) {
    val label = program.providerName.ifBlank { program.title }
    val avatarUrl = program.providerIconUrl.ifBlank { program.thumbnailUrl }
    val stripColor = MaterialTheme.colorScheme.surfaceContainerLow
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .width(68.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        Box(
            modifier = Modifier.size(width = 60.dp, height = 62.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .border(2.dp, MaterialTheme.colorScheme.error, CircleShape)
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (avatarUrl.isNotBlank()) {
                    AsyncImage(
                        model = avatarUrl,
                        contentDescription = "$label 正在直播",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    NicoIcon(
                        NicoSymbol.Person,
                        description = "$label 正在直播",
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.error,
                border = BorderStroke(1.5.dp, stripColor),
            ) {
                Text(
                    text = "LIVE",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        letterSpacing = 0.5.sp,
                    ),
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onError,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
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
