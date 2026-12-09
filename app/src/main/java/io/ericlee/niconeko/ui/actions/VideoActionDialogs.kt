package io.ericlee.niconeko.ui.actions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.data.actions.ActionFeedback
import io.ericlee.niconeko.data.actions.FavoriteDialogState
import io.ericlee.niconeko.data.actions.FavoriteList
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoritePickerSheet(
    state: FavoriteDialogState,
    onToggleList: (String) -> Unit,
    onCreateList: (String) -> Unit,
    onDeleteList: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    var creating by remember(state.video.id) { mutableStateOf(false) }
    var name by remember(state.video.id) { mutableStateOf("") }
    var deletingId by remember(state.video.id) { mutableStateOf<String?>(null) }
    val busy = state.loading || state.updating
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .imePadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("收藏到 Niconico 收藏夹", style = MaterialTheme.typography.titleLarge)
            Text(state.video.title, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { error ->
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRetry, enabled = !busy) { Text("重新读取收藏夹") }
            }
            if (!state.loading && state.error == null && state.lists.isEmpty()) {
                Text("账号还没有收藏夹，可以在下方新建。", style = MaterialTheme.typography.bodyMedium)
            }
            state.lists.forEach { list ->
                val checked = list.id in state.memberships
                var listMenu by remember(list.id) { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(Modifier.weight(1f).toggleable(value = checked, enabled = !busy && state.error == null,
                        role = Role.Checkbox, onValueChange = { onToggleList(list.id) }).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = !busy && state.error == null)
                        Column(Modifier.weight(1f)) {
                            Text(list.name, style = MaterialTheme.typography.bodyLarge)
                            Text("${if (list.isPublic) "公开" else "私密"} · ${if (checked) "已收藏 · 点击移出" else "点击收藏到此收藏夹"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Box {
                        IconButton(onClick = { listMenu = true }, enabled = !busy && state.error == null) {
                            NicoIcon(NicoSymbol.MoreVertical, "${list.name}的操作")
                        }
                        DropdownMenu(expanded = listMenu, onDismissRequest = { listMenu = false }) {
                            DropdownMenuItem(text = { Text("删除收藏夹", color = MaterialTheme.colorScheme.error) },
                                onClick = { listMenu = false; deletingId = list.id })
                        }
                    }
                }
            }
            HorizontalDivider()
            if (creating || (!state.loading && state.error == null && state.lists.isEmpty())) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(100) },
                    label = { Text("新收藏夹名称") }, singleLine = true,
                    enabled = !busy, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onCreateList(name.trim()) }, enabled = name.isNotBlank() && !busy) {
                        Text("新建私密收藏夹")
                    }
                    if (state.lists.isNotEmpty()) TextButton(onClick = { creating = false; name = "" }, enabled = !busy) {
                        Text("取消新建")
                    }
                }
            } else {
                TextButton(onClick = { creating = true }, enabled = !busy) { Text("新建收藏夹") }
            }
            Text("勾选状态以 Niconico 服务返回为准。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("完成") }
        }
    }
    state.lists.firstOrNull { it.id == deletingId }?.let { list ->
        FavoriteDeleteDialog(list, enabled = !busy && state.error == null,
            onConfirm = { deletingId = null; onDeleteList(list.id) }, onDismiss = { deletingId = null })
    }
}

@Composable
internal fun FavoriteDeleteDialog(list: FavoriteList, enabled: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("删除收藏夹") },
        text = { Text("确定删除「${list.name}」？\n\n其中的视频收藏也会从这个收藏夹移除，无法撤销。") },
        confirmButton = { TextButton(onClick = onConfirm, enabled = enabled) {
            Text("删除", color = MaterialTheme.colorScheme.error)
        } }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
internal fun VideoActionLoginDialog(feedback: ActionFeedback, onLogin: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("需要登录") },
        text = { Text(feedback.message) },
        confirmButton = { TextButton(onClick = onLogin) { Text("登录 Niconico") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}
