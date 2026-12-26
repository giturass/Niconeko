package io.ericlee.niconeko.ui.creator

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.creator.CreatorProfileController
import io.ericlee.niconeko.data.creator.CreatorProfileRepository
import io.ericlee.niconeko.data.creator.FollowState
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoPullToRefreshBox
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.TranslatedVideoCard
import io.ericlee.niconeko.ui.components.compactCount
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CreatorProfileScreen(creator: Creator, settings: AppSettings, translationModel: TranslationViewModel,
    favorites: List<Video>, watchLater: List<Video>, onBack: () -> Unit, onOpen: (Video) -> Unit,
    onSave: (Video) -> Unit, onQueue: (Video) -> Unit, follow: FollowState = FollowState(),
    onToggleFollow: () -> Unit = {}, onRefreshFollow: () -> Unit = {}, onLogin: () -> Unit = {},
    isSelf: Boolean = false) {
    val scope = rememberCoroutineScope()
    val source = remember { CreatorProfileRepository() }
    val controller = remember(creator.key) { CreatorProfileController(creator, scope, source) }
    val state by controller.state.collectAsStateWithLifecycle()
    val grid = rememberLazyGridState()
    val profileCreator = state.profile?.creator ?: creator
    val description = remember(state.profile?.description) {
        HtmlCompat.fromHtml(state.profile?.description.orEmpty(), HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
    }
    val relation = follow.takeIf { it.creator?.key == creator.key }
    val savedIds = remember(favorites) { favorites.map { it.id }.toSet() }
    val queuedIds = remember(watchLater) { watchLater.map { it.id }.toSet() }
    BackHandler(onBack = onBack)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> controller.resume()
                Lifecycle.Event.ON_STOP -> controller.pause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.resume()
        onDispose { lifecycle.removeObserver(observer); controller.cancel() }
    }
    val loadMoreEnabled = state.hasMore && !state.loading && !state.loadingMore && state.error == null
    LaunchedEffect(grid, loadMoreEnabled) {
        if (loadMoreEnabled) snapshotFlow {
            val layout = grid.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
        }.distinctUntilChanged().collect { if (it) controller.loadMore() }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
        MediumFlexibleTopAppBar(
            title = {
                Text(
                    when {
                        isSelf -> "我的主页"
                        creator.type == CreatorType.Channel -> "频道主页"
                        else -> "UP 主主页"
                    },
                )
            },
            scrollBehavior = scrollBehavior,
            navigationIcon = { IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回") } })
    }) { insets ->
        NicoPullToRefreshBox(isRefreshing = state.loading || state.profileLoading,
            onRefresh = controller::refresh, modifier = Modifier.fillMaxSize().padding(insets)) {
            LazyVerticalGrid(GridCells.Adaptive(if (settings.compactCards) 150.dp else 300.dp), state = grid,
                contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(64.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    NicoIcon(NicoSymbol.Person, modifier = Modifier.size(32.dp))
                                    if (profileCreator.iconUrl.isNotBlank()) AsyncImage(profileCreator.iconUrl, null,
                                        Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(profileCreator.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text("${if (creator.type == CreatorType.Channel) "频道" else "UID"} ${creator.id}",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                state.profile?.followerCount?.let { Text("${compactCount(it)} 粉丝",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            if (!isSelf) {
                                CreatorFollowButton(relation, onToggleFollow, onRefreshFollow, onLogin)
                            }
                        }
                        if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        relation?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                            color = if (relation.supported) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                        state.profileError?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = controller::retryProfile) { Text("重试资料") }
                        }
                        Text("投稿", style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                    }
                }
                items(state.videos, key = { it.id }, contentType = { "video_card" }) { video ->
                    TranslatedVideoCard(video, video.id in savedIds, video.id in queuedIds, settings.compactCards,
                        settings.autoTranslate, translationModel, { onOpen(video) }, { onSave(video) }, { onQueue(video) })
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        state.loading -> Spacer(Modifier.height(48.dp))
                        state.error != null -> EmptyPanel(NicoSymbol.Tv, "投稿暂时无法加载", state.error.orEmpty()) {
                            Button(onClick = if (state.videos.isEmpty()) controller::refresh else controller::loadMore) { Text("重试") }
                        }
                        state.videos.isEmpty() && !state.hasMore -> EmptyPanel(NicoSymbol.Tv, "暂无公开投稿")
                        state.hasMore -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = controller::loadMore, enabled = !state.loadingMore) {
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
}
