package io.ericlee.niconeko.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.data.comments.CommentPostRepository
import io.ericlee.niconeko.data.comments.COMMENT_COLOR_COMMANDS
import io.ericlee.niconeko.data.comments.COMMENT_POSITION_COMMANDS
import io.ericlee.niconeko.data.comments.COMMENT_SIZE_COMMANDS
import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.commentBodyCodePointCount
import io.ericlee.niconeko.ui.components.NicoSymbol
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun PlayerCommentList(
    comments: List<DanmakuComment>,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    isLive: Boolean,
    modifier: Modifier = Modifier,
    onSeek: ((Long) -> Unit)? = null,
) {
    val displayed = remember(comments, isLive) { if (isLive) comments.asReversed() else comments }
    Column(modifier) {
        if (loading && displayed.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = onRefresh, enabled = !loading) { Text("重试") }
            }
        }
        if (displayed.isEmpty()) {
            if (loading) Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            } else if (error == null) Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("暂无评论", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
        } else LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(displayed, key = { it.id }) { comment ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top) {
                    if (!isLive) Text(timeText(comment.positionMs), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(end = 12.dp).then(if (onSeek != null)
                            Modifier.clickable(onClickLabel = "跳转到评论位置") { onSeek(comment.positionMs) } else Modifier))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(comment.body, style = MaterialTheme.typography.bodyMedium)
                        if (isLive) commentClockText(comment.postedAt)?.let { posted ->
                            Text(posted, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerCommentDialog(
    body: String,
    commands: String,
    sending: Boolean,
    error: String?,
    isLive: Boolean,
    onBodyChange: (String) -> Unit,
    onCommandsChange: (String) -> Unit,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val count = commentBodyCodePointCount(body)
    val canSend = !sending && body.isNotBlank() && count <= CommentPostRepository.MAX_BODY_CODE_POINTS
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (isLive) "发送评论" else "发送弹幕") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(body, onBodyChange, Modifier.fillMaxWidth().focusRequester(focusRequester),
                    label = { Text("内容") }, enabled = !sending, minLines = 2, maxLines = 4,
                    isError = count > CommentPostRepository.MAX_BODY_CODE_POINTS,
                    supportingText = { Text("$count / ${CommentPostRepository.MAX_BODY_CODE_POINTS}") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }))
                OutlinedTextField(commands, onCommandsChange, Modifier.fillMaxWidth(), label = { Text("命令") },
                    enabled = !sending, singleLine = true)
                CommentCommandChoices(commands, sending, onCommandsChange)
                if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = onSend, enabled = canSend) { Text(if (sending) "发送中" else "发送") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommentCommandChoices(commands: String, sending: Boolean, onChange: (String) -> Unit) {
    val selected = commands.split(Regex("\\s+")).map { it.lowercase(Locale.ROOT) }.toSet()
    val choices = listOf(
        "white" to "白色", "red" to "红色", "blue" to "蓝色",
        "naka" to "滚动", "ue" to "顶部", "shita" to "底部",
        "medium" to "标准", "small" to "小字", "big" to "大字", "184" to "匿名",
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        choices.forEach { (value, label) ->
            val defaultSelected = when (value) {
                "white" -> selected.none { it in COMMENT_COLOR_COMMANDS || it.startsWith('#') }
                "naka" -> selected.none { it in COMMENT_POSITION_COMMANDS }
                "medium" -> selected.none { it in COMMENT_SIZE_COMMANDS }
                else -> false
            }
            FilterChip(selected = value in selected || defaultSelected, enabled = !sending,
                onClick = { onChange(selectCommentCommand(commands, value)) }, label = { Text(label) })
        }
    }
}

internal fun selectCommentCommand(input: String, value: String): String {
    val tokens = input.split(Regex("\\s+")).filter(String::isNotBlank)
    val group = when (value) {
        in COMMENT_POSITION_COMMANDS -> COMMENT_POSITION_COMMANDS
        in COMMENT_SIZE_COMMANDS -> COMMENT_SIZE_COMMANDS
        "184" -> setOf("184")
        else -> COMMENT_COLOR_COMMANDS.keys
    }
    val filtered = tokens.filterNot { token -> token.lowercase(Locale.ROOT) in group ||
        (value !in setOf("ue", "shita", "naka", "big", "medium", "small", "184") && token.startsWith('#')) }
    return (filtered + if (value == "184" && tokens.any { it == "184" }) emptyList() else listOf(value)).joinToString(" ")
}

@Composable
internal fun FullscreenCommentInput(
    body: String,
    sending: Boolean,
    onBodyChange: (String) -> Unit,
    onSend: () -> Unit,
    onOpenCommands: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val active = enabled && !sending
    val canSend = active && body.isNotBlank() && commentBodyCodePointCount(body) <= CommentPostRepository.MAX_BODY_CODE_POINTS
    Row(modifier.heightIn(min = 44.dp)
        .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onOpenCommands, enabled = active, modifier = Modifier.size(40.dp)) {
            Icon(NicoSymbol.Tune.vector, "弹幕命令", tint = if (active) Color.White else Color.White.copy(alpha = 0.4f),
                modifier = Modifier.size(18.dp))
        }
        BasicTextField(value = body, onValueChange = onBodyChange, enabled = active, singleLine = true,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = Color.White), cursorBrush = SolidColor(Color.White),
            modifier = Modifier.weight(1f).padding(vertical = 10.dp).onFocusChanged { onFocusChanged(it.isFocused) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
            decorationBox = { inner ->
                Box { if (body.isEmpty()) Text("发个弹幕…", style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.65f)); inner() }
            })
        IconButton(onClick = onSend, enabled = canSend, modifier = Modifier.size(40.dp)) {
            if (sending) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
            else Icon(NicoSymbol.Arrow.vector, "发送弹幕", tint = if (canSend) Color.White else Color.White.copy(alpha = 0.4f),
                modifier = Modifier.size(18.dp))
        }
    }
}

private fun commentClockText(postedAt: String): String? = runCatching {
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(Instant.parse(postedAt))
}.getOrNull()
