package io.ericlee.niconeko.ui.notifications

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import io.ericlee.niconeko.data.account.AccountState
import io.ericlee.niconeko.data.notifications.NotificationItem
import io.ericlee.niconeko.data.notifications.NotificationsState
import io.ericlee.niconeko.ui.components.EmptyPanel
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.TranslatedTitleText
import io.ericlee.niconeko.ui.navigation.parseNiconicoDeepLink
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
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
    var detailItem by remember(account.revision) { mutableStateOf<NotificationItem?>(null) }
    LaunchedEffect(account.revision) { list.scrollToItem(0) }
    val activeDetail = detailItem?.let { current ->
        state.items.firstOrNull { it.id == current.id } ?: current
    }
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
                        NotificationCard(
                            item = item,
                            enabled = item.id !in state.markingRead,
                            autoTranslate = autoTranslate,
                            translationModel = translationModel,
                            onOpen = {
                                if (!item.read) onMarkRead(item.id)
                                detailItem = item
                            },
                        )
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
    activeDetail?.let { item ->
        NotificationDetailDialog(
            item = item,
            autoTranslate = autoTranslate,
            translationModel = translationModel,
            onDismiss = { detailItem = null },
            onOpenTarget = {
                detailItem = null
                onOpenTarget(item)
            },
        )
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

@Composable
private fun NotificationDetailDialog(
    item: NotificationItem,
    autoTranslate: Boolean,
    translationModel: TranslationViewModel,
    onDismiss: () -> Unit,
    onOpenTarget: () -> Unit,
) {
    val hasDistinctBody = item.body.isNotBlank() && item.body != item.title
    val hasInAppTarget = remember(item.targetUrl) { parseNiconicoDeepLink(item.targetUrl) != null }
    val time = remember(item.createdAt) { formatNotificationTime(item.createdAt) }
    val titleState by remember(item.title, translationModel) {
        translationModel.stateFor(item.title)
    }.collectAsStateWithLifecycle()
    val bodyState by remember(item.body, hasDistinctBody, translationModel) {
        translationModel.stateFor(if (hasDistinctBody) item.body else "")
    }.collectAsStateWithLifecycle()
    LaunchedEffect(item.id, autoTranslate, translationModel) {
        if (autoTranslate) {
            translationModel.translate(item.title, priority = true)
            if (hasDistinctBody) translationModel.translate(item.body, priority = true)
        }
    }
    val displayTitle = if (autoTranslate) titleState?.translated ?: item.title else item.title
    val displayBody = if (autoTranslate) bodyState?.translated ?: item.body else item.body
    val translating = autoTranslate && (titleState?.loading == true || (hasDistinctBody && bodyState?.loading == true))
    val translationError = if (autoTranslate) titleState?.error ?: bodyState?.error else null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(displayTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (time != null) {
                    Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hasDistinctBody) {
                    Text(
                        text = displayBody,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (translating) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("翻译中…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (translationError != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            translationError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            translationModel.retry(item.title)
                            if (hasDistinctBody) translationModel.retry(item.body)
                        }) {
                            Text("重试")
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (hasInAppTarget) {
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        confirmButton = {
            if (hasInAppTarget) {
                TextButton(onClick = onOpenTarget) { Text("打开") }
            } else {
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}

private fun formatNotificationTime(createdAt: String): String? = runCatching {
    OffsetDateTime.parse(createdAt).atZoneSameInstant(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
}.getOrNull()
