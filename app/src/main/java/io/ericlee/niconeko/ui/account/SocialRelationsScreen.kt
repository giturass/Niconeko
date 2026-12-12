package io.ericlee.niconeko.ui.account

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.account.SocialRelationItem
import io.ericlee.niconeko.data.account.SocialRelationsState
import io.ericlee.niconeko.data.account.SocialTab
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoLoadingIndicator
import io.ericlee.niconeko.ui.components.NicoPullToRefreshBox
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.SegmentedCardItem
import io.ericlee.niconeko.ui.components.compactCount
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SocialRelationsScreen(
    state: SocialRelationsState,
    account: AccountState,
    onBack: () -> Unit,
    onLogin: () -> Unit,
    onSelectTab: (SocialTab) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onUnfollow: (SocialRelationItem) -> Unit,
    onToggleFollow: (SocialRelationItem) -> Unit,
    onOpenCreator: (Creator) -> Unit,
    onDismissActionError: () -> Unit,
) {
    val activeTab = state.activeTab
    val tabState = state.tabState(activeTab)
    val listState = rememberLazyListState()
    LaunchedEffect(activeTab, account.revision) { listState.scrollToItem(0) }

    val canLoadMore = account.hasSession && !state.requiresLogin && tabState.hasMore &&
        !tabState.loading && !tabState.loadingMore && tabState.error == null
    LaunchedEffect(listState, tabState.items.size, canLoadMore) {
        if (canLoadMore) {
            snapshotFlow {
                val layout = listState.layoutInfo
                layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 4 } == true
            }.distinctUntilChanged().collect { nearEnd ->
                if (nearEnd) onLoadMore()
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.actionError) {
        val message = state.actionError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onDismissActionError()
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text("关注与粉丝") },
                windowInsets = WindowInsets(0, 0, 0, 0),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        NicoIcon(NicoSymbol.Back, "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = onRefresh,
                        enabled = account.hasSession && !tabState.loading && !tabState.loadingMore,
                    ) {
                        NicoIcon(NicoSymbol.Refresh, "刷新")
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets),
        ) {
            SocialTabBar(
                selected = activeTab,
                state = state,
                onSelect = onSelectTab,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            NicoPullToRefreshBox(
                isRefreshing = tabState.loading && tabState.items.isNotEmpty(),
                onRefresh = onRefresh,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (!account.hasSession || state.requiresLogin) {
                        item(key = "login") {
                            EmptyPanel(
                                symbol = NicoSymbol.Person,
                                title = if (account.hasSession) "登录已失效" else "请先登录",
                            ) {
                                Button(onClick = onLogin, enabled = !account.loading, shape = CircleShape) {
                                    Text(if (account.loading) "验证中…" else "登录账号")
                                }
                            }
                        }
                    } else if (tabState.loading && tabState.items.isEmpty()) {
                        item(key = "loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 64.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                NicoLoadingIndicator()
                            }
                        }
                    } else if (tabState.error != null && tabState.items.isEmpty()) {
                        item(key = "error") {
                            EmptyPanel(
                                symbol = NicoSymbol.Refresh,
                                title = tabState.error,
                            ) {
                                Button(onClick = onRefresh, shape = CircleShape) {
                                    Text("重试")
                                }
                            }
                        }
                    } else if (tabState.items.isEmpty() && tabState.loaded) {
                        item(key = "empty") {
                            EmptyPanel(
                                symbol = if (activeTab == SocialTab.Channels) NicoSymbol.Tv else NicoSymbol.Person,
                                title = when (activeTab) {
                                    SocialTab.Following -> "暂无关注"
                                    SocialTab.Followers -> "暂无粉丝"
                                    SocialTab.Channels -> "暂无关注频道"
                                },
                            )
                        }
                    } else {
                        val total = tabState.items.size
                        itemsIndexed(
                            items = tabState.items,
                            key = { _, item -> "${activeTab.name}:${item.creator.key}" },
                        ) { index, item ->
                            SocialRelationRow(
                                index = index,
                                count = total,
                                tab = activeTab,
                                item = item,
                                updating = item.creator.key in state.updatingKeys,
                                onOpen = { onOpenCreator(item.creator) },
                                onAction = {
                                    when (activeTab) {
                                        SocialTab.Following, SocialTab.Channels -> onUnfollow(item)
                                        SocialTab.Followers -> onToggleFollow(item)
                                    }
                                },
                            )
                        }
                        item(key = "footer") {
                            when {
                                tabState.error != null -> Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TextButton(onClick = onLoadMore) {
                                        Text("${tabState.error} · 重试")
                                    }
                                }
                                tabState.loadingMore -> Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    NicoLoadingIndicator(size = 28.dp)
                                }
                                tabState.hasMore -> Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TextButton(onClick = onLoadMore) {
                                        Text("加载更多")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SocialTabBar(
    selected: SocialTab,
    state: SocialRelationsState,
    onSelect: (SocialTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = SocialTab.entries
    val selectedIndex = tabs.indexOf(selected).coerceAtLeast(0)
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp)
                .selectableGroup(),
        ) {
            val slotWidth = maxWidth / tabs.size
            val indicatorOffset by animateDpAsState(
                targetValue = slotWidth * selectedIndex,
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                label = "socialTabIndicatorOffset",
            )
            Surface(
                shape = CircleShape,
                color = colors.primaryContainer,
                modifier = Modifier
                    .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                    .width(slotWidth)
                    .fillMaxHeight(),
            ) {}
            Row(modifier = Modifier.fillMaxSize()) {
                tabs.forEach { tab ->
                    val isSelected = tab == selected
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "socialTabTextColor",
                    )
                    val baseLabel = when (tab) {
                        SocialTab.Following -> "关注"
                        SocialTab.Followers -> "粉丝"
                        SocialTab.Channels -> "频道"
                    }
                    val count = state.tabState(tab).totalCount
                    val label = if (count != null) "$baseLabel ${compactCount(count)}" else baseLabel
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .selectable(
                                selected = isSelected,
                                onClick = { onSelect(tab) },
                                role = Role.Tab,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SocialRelationRow(
    index: Int,
    count: Int,
    tab: SocialTab,
    item: SocialRelationItem,
    updating: Boolean,
    onOpen: () -> Unit,
    onAction: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isChannel = item.creator.type == CreatorType.Channel
    val avatarShape = if (isChannel) RoundedCornerShape(14.dp) else CircleShape
    SegmentedCardItem(
        index = index,
        count = count,
        onClick = onOpen,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = avatarShape,
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                modifier = Modifier.size(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    NicoIcon(
                        symbol = if (isChannel) NicoSymbol.Tv else NicoSymbol.Person,
                        modifier = Modifier.size(22.dp),
                    )
                    if (item.creator.iconUrl.isNotBlank()) {
                        AsyncImage(
                            model = item.creator.iconUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(avatarShape),
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.creator.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (isChannel) "ch${item.creator.id}" else "UID ${item.creator.id}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                val showFollowBack = tab == SocialTab.Followers && !item.isFollowing
                if (showFollowBack) {
                    FilledTonalButton(
                        onClick = onAction,
                        enabled = !updating,
                        shape = CircleShape,
                        contentPadding = buttonPadding,
                        modifier = Modifier.height(34.dp),
                    ) {
                        if (updating) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            Text(
                                text = "回关",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = onAction,
                        enabled = !updating,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                        contentPadding = buttonPadding,
                        modifier = Modifier.height(34.dp),
                    ) {
                        if (updating) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            Text(
                                text = if (tab == SocialTab.Followers) "已关注" else "解除关注",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
