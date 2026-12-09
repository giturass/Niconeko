package io.ericlee.niconeko.ui.creator

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.creator.FollowState
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol

@Composable
fun CreatorPanel(video: Video, presentation: CreatorPresentation, follow: FollowState,
    onToggleFollow: () -> Unit, onRefreshFollow: () -> Unit, onLogin: () -> Unit,
    onOpenCreator: (Creator) -> Unit = {}) {
    val creator = presentation.creator
    // A previous video's relation must never flash on a newly opened video.
    val relation = follow.takeIf { creator != null && it.creator?.id == creator.id && it.creator.type == creator.type }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.clip(CircleShape).clickable(enabled = creator?.isValid == true) {
                    creator?.let(onOpenCreator)
                }) {
                if (creator?.iconUrl?.isNotBlank() == true) {
                    AsyncImage(creator.iconUrl, null, Modifier.size(42.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                } else Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { NicoIcon(NicoSymbol.Person) }
            }
            Column(Modifier.weight(1f).clickable(enabled = creator?.isValid == true) {
                creator?.let(onOpenCreator)
            }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(video.creatorName(creator).ifBlank {
                    if (presentation.loading) "正在加载 UP 主…" else "暂无 UP 主信息"
                }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (creator != null) Text(if (creator.type == CreatorType.Channel) "频道" else "UP 主",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            CreatorFollowButton(relation, onToggleFollow, onRefreshFollow, onLogin)
        }
        presentation.error?.let { error ->
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = presentation.retry) { Text("重试 UP 主信息") }
        }
        relation?.error?.let { error ->
            Text(error, style = MaterialTheme.typography.bodySmall,
                color = if (relation.supported) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun CreatorFollowButton(relation: FollowState?, onToggleFollow: () -> Unit,
    onRefreshFollow: () -> Unit, onLogin: () -> Unit) {
    if (relation?.supported != true) return
    val busy = relation.loading || relation.updating
    val label = when {
        relation.requiresLogin -> "登录后关注"
        relation.updating -> "提交中…"
        relation.loading -> "查询中…"
        relation.following == true -> "已关注"
        relation.following == false -> "+ 关注"
        else -> "重试关注状态"
    }
    FilledTonalButton(onClick = {
        when {
            relation.requiresLogin -> onLogin()
            relation.following == null -> onRefreshFollow()
            else -> onToggleFollow()
        }
    }, enabled = !busy, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
