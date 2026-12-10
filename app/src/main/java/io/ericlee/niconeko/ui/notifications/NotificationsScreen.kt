package io.ericlee.niconeko.ui.notifications

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.notifications.NotificationItem
import io.ericlee.niconeko.data.notifications.NotificationsState
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationsScreen(
    state: NotificationsState, account: AccountState,
    notificationsAllowed: Boolean,
    onBack: () -> Unit, onLogin: () -> Unit,
    onRefresh: () -> Unit, onLoadMore: () -> Unit,
    onOpen: (NotificationItem) -> Unit, onRequestPermission: () -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(account.revision) { list.scrollToItem(0) }
    val canLoadMore = account.hasSession && !state.requiresLogin && state.hasMore &&
        !state.loading && !state.loadingMore && state.error == null
    LaunchedEffect(list, state.items.size, canLoadMore) {
        if (canLoadMore) snapshotFlow {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 3 } == true
        }.distinctUntilChanged().collect { if (it) onLoadMore() }
    }
    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = {
        TopAppBar(title = { Text("消息通知") }, windowInsets = WindowInsets(0, 0, 0, 0),
            navigationIcon = { IconButton(onClick = onBack) { NicoIcon(NicoSymbol.Back, "返回我的") } },
            actions = {
                IconButton(onClick = onRequestPermission, colors = IconButtonDefaults.iconButtonColors(
                    contentColor = if (notificationsAllowed) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)) {
                    NicoIcon(NicoSymbol.Bell, if (notificationsAllowed) "系统通知设置" else "开启系统通知")
                }
                IconButton(onClick = onRefresh, enabled = account.hasSession && !state.loading && !state.loadingMore) {
                    NicoIcon(NicoSymbol.Refresh, "刷新消息通知")
                }
            })
    }) { insets ->
        PullToRefreshBox(isRefreshing = state.loading, onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(insets)) {
            LazyColumn(state = list, contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!account.hasSession || state.requiresLogin) {
                    item {
                        EmptyPanel(NicoSymbol.Bell,
                            if (account.hasSession) "登录已失效" else "登录后查看消息通知",
                            state.error.orEmpty()) {
                            Button(onClick = onLogin, enabled = !account.loading) {
                                Text(if (account.loading) "验证中…" else "登录账号")
                            }
                        }
                    }
                } else {
                    items(state.items, key = { it.id }) { item ->
                        NotificationCard(item, enabled = item.id !in state.markingRead, onOpen = { onOpen(item) })
                    }
                    item {
                        when {
                            state.loading -> Unit
                            state.error != null -> EmptyPanel(NicoSymbol.Bell, "消息通知加载失败", state.error) {
                                Button(onClick = if (state.hasMore && state.items.isNotEmpty()) onLoadMore else onRefresh) {
                                    Text("重试")
                                }
                            }
                            state.items.isEmpty() -> EmptyPanel(NicoSymbol.Bell, "暂无消息通知")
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

@Composable
private fun NotificationCard(item: NotificationItem, enabled: Boolean, onOpen: () -> Unit) {
    val time = remember(item.createdAt) {
        runCatching {
            OffsetDateTime.parse(item.createdAt).atZoneSameInstant(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        }.getOrNull()
    }
    Card(onClick = onOpen, enabled = enabled, shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(44.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    NicoIcon(NicoSymbol.Bell)
                    item.iconUrl?.takeIf(String::isNotBlank)?.let {
                        AsyncImage(it, contentDescription = null,
                            modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (item.read) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.body.isNotBlank() && item.body != item.title) {
                    Text(item.body, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (time != null) Text(time, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!item.read) Badge()
        }
    }
}
