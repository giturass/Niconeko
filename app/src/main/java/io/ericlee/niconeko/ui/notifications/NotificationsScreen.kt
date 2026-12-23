package io.ericlee.niconeko.ui.notifications

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.notifications.NotificationErrorKind
import io.ericlee.niconeko.data.notifications.NotificationItem
import io.ericlee.niconeko.data.notifications.NotificationsState
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoPullToRefreshBox
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.TranslatedTitleText
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun NotificationsScreen(
    state: NotificationsState, account: AccountState,
    notificationsAllowed: Boolean,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onBack: () -> Unit, onLogin: () -> Unit,
    onRefresh: () -> Unit, onLoadMore: () -> Unit,
    onMarkRead: (String) -> Unit,
    onOpenTarget: (NotificationItem) -> Unit, onRequestPermission: () -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(account.revision) { list.scrollToItem(0) }
    val pagingError = state.error != null && state.errorKind == NotificationErrorKind.LoadMore
    val refreshError = state.error != null && state.errorKind == NotificationErrorKind.Refresh
    val actionError = state.error != null && state.errorKind == NotificationErrorKind.MarkRead
    val canLoadMore = account.hasSession && !state.requiresLogin && state.hasMore &&
        !state.loading && !state.loadingMore && !pagingError && !refreshError
    LaunchedEffect(list, state.items.size, canLoadMore) {
        if (canLoadMore) snapshotFlow {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index?.let { it >= layout.totalItemsCount - 3 } == true
        }.distinctUntilChanged().collect { if (it) onLoadMore() }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
        MediumFlexibleTopAppBar(title = { Text("消息通知") }, windowInsets = WindowInsets(0, 0, 0, 0),
            scrollBehavior = scrollBehavior,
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
        NicoPullToRefreshBox(isRefreshing = state.loading, onRefresh = onRefresh,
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
                    if (actionError) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = state.error.orEmpty(),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                        }
                    } else if (refreshError && state.items.isNotEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        text = state.error.orEmpty(),
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = onRefresh) {
                                        Text("重新刷新")
                                    }
                                }
                            }
                        }
                    }
                    items(state.items, key = { it.id }) { item ->
                        NotificationCard(
                            item = item,
                            enabled = item.id !in state.markingRead,
                            autoTranslate = autoTranslate,
                            translationModel = translationModel,
                            onOpen = {
                                if (!item.read) onMarkRead(item.id)
                                onOpenTarget(item)
                            },
                        )
                    }
                    item {
                        when {
                            state.loading -> Unit
                            pagingError -> EmptyPanel(NicoSymbol.Bell, "更多通知加载失败", state.error.orEmpty()) {
                                Button(onClick = if (state.hasMore) onLoadMore else onRefresh) {
                                    Text(if (state.hasMore) "重试加载更多" else "重新刷新")
                                }
                            }
                            refreshError && state.items.isEmpty() -> EmptyPanel(NicoSymbol.Bell, "消息通知加载失败", state.error.orEmpty()) {
                                Button(onClick = onRefresh) {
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
private fun NotificationCard(
    item: NotificationItem,
    enabled: Boolean,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onOpen: () -> Unit,
) {
    val time = remember(item.createdAt) { formatNotificationTime(item.createdAt) }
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
                TranslatedTitleText(
                    source = item.title,
                    autoTranslate = autoTranslate,
                    translationModel = translationModel,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (item.read) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = 2,
                    minLines = 1,
                    delayMillis = 300L,
                )
                if (item.body.isNotBlank() && item.body != item.title) {
                    TranslatedTitleText(
                        source = item.body,
                        autoTranslate = autoTranslate,
                        translationModel = translationModel,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        maxLines = 3,
                        minLines = 1,
                        delayMillis = 300L,
                    )
                }
                if (time != null) Text(time, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!item.read) Badge()
        }
    }
}

private fun formatNotificationTime(createdAt: String): String? = runCatching {
    OffsetDateTime.parse(createdAt).atZoneSameInstant(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
}.getOrNull()
