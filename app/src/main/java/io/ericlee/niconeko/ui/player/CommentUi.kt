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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.ericlee.niconeko.data.comments.CommentPostRepository
import io.ericlee.niconeko.data.comments.COMMENT_COLOR_COMMANDS
import io.ericlee.niconeko.data.comments.COMMENT_POSITION_COMMANDS
import io.ericlee.niconeko.data.comments.COMMENT_SIZE_COMMANDS
import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.commentBodyCodePointCount
import io.ericlee.niconeko.data.translation.isNonTranslatableComment
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun PlayerCommentList(
    comments: List<DanmakuComment>,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    isLive: Boolean,
    modifier: Modifier = Modifier,
    onSeek: ((Long) -> Unit)? = null,
    translationModel: TranslationViewModel? = null,
    translateComments: Boolean = false,
    onToggleTranslateComments: ((Boolean) -> Unit)? = null,
    nicoruBusyIds: Set<String> = emptySet(),
    onNicoru: ((DanmakuComment) -> Unit)? = null,
) {
    val displayed = remember(comments, isLive) { if (isLive) comments.asReversed() else comments }
    Column(modifier) {
        if (onToggleTranslateComments != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (displayed.isEmpty()) "评论" else "共 ${displayed.size} 条",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = translateComments,
                    onClick = { onToggleTranslateComments(!translateComments) },
                    label = { Text(if (translateComments) "已开启中文翻译" else "翻译为中文") },
                )
            }
        }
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
        } else {
            val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(displayed, key = { it.id }, contentType = { "comment" }) { comment ->
                    CommentListItem(
                        comment = comment,
                        isLive = isLive,
                        onSeek = onSeek,
                        translationModel = translationModel,
                        translateComments = translateComments,
                        nicoruBusy = comment.id in nicoruBusyIds,
                        onNicoru = onNicoru,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = dividerColor)
                }
            }
        }
    }
}

@Composable
private fun CommentListItem(
    comment: DanmakuComment,
    isLive: Boolean,
    onSeek: ((Long) -> Unit)?,
    translationModel: TranslationViewModel?,
    translateComments: Boolean,
    nicoruBusy: Boolean = false,
    onNicoru: ((DanmakuComment) -> Unit)? = null,
) {
    val nonTranslatable = remember(comment.body) { isNonTranslatableComment(comment.body) }
    val activeTranslationModel = if (translateComments && !nonTranslatable) translationModel else null
    val translationOutcome = if (activeTranslationModel != null) {
        val initial = remember(comment.body, activeTranslationModel) {
            activeTranslationModel.peekCached(comment.body) to null
        }
        remember(comment.body, activeTranslationModel) {
            activeTranslationModel.stateFor(comment.body)
                .map { state -> state?.translated to state?.error }
                .distinctUntilChanged()
        }.collectAsStateWithLifecycle(initialValue = initial).value
    } else null
    LaunchedEffect(comment.body, activeTranslationModel) {
        if (activeTranslationModel != null && translationOutcome?.first == null) {
            activeTranslationModel.translate(comment.body)
        }
    }
    val translatedText = translationOutcome?.first?.trim()?.takeIf { it.isNotEmpty() && it != comment.body }
    val translationError = translationOutcome?.second
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top) {
        if (!isLive) {
            val formattedTime = remember(comment.positionMs) { timeText(comment.positionMs) }
            Text(formattedTime, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 12.dp).then(if (onSeek != null)
                    Modifier.clickable(onClickLabel = "跳转到评论位置") { onSeek(comment.positionMs) } else Modifier))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(translatedText ?: comment.body, style = MaterialTheme.typography.bodyMedium)
            if (translatedText != null) {
                Text(
                    comment.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (activeTranslationModel != null && translationError != null) {
                Text(
                    "翻译失败 · 点击重试",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.clickable { activeTranslationModel.retry(comment.body) },
                )
            }
            if (isLive) {
                val posted = remember(comment.postedAt) { commentClockText(comment.postedAt) }
                if (posted != null) {
                    Text(posted, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val canNicoru = !isLive && onNicoru != null &&
            comment.threadId.isNotEmpty() && comment.fork.isNotEmpty() && comment.commentNo > 0L
        if (canNicoru) {
            val nicorued = comment.nicoruId != null
            val nicoruColor = if (nicorued) NICORU_ACTIVE_COLOR
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (comment.nicoruCount > 0) 0.9f else 0.65f)
            Row(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .clickable(
                        enabled = !nicoruBusy,
                        role = Role.Button,
                        onClickLabel = if (nicorued) "已微笑" else "微笑",
                        onClick = { onNicoru?.invoke(comment) },
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (nicoruBusy) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = nicoruColor)
                } else {
                    Icon(
                        NicoSymbol.Smile.vector,
                        contentDescription = if (nicorued) "已微笑" else "微笑",
                        tint = nicoruColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (comment.nicoruCount > 0) {
                    Text(
                        text = comment.nicoruCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = nicoruColor,
                    )
                }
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
    translating: Boolean = false,
    originalBody: String? = null,
    alreadyTranslated: Boolean = false,
    translateBeforeSend: Boolean = false,
    onTranslateToJapanese: (() -> Unit)? = null,
    onRestoreOriginal: (() -> Unit)? = null,
    onToggleTranslateBeforeSend: ((Boolean) -> Unit)? = null,
) {
    val busy = sending || translating
    val count = commentBodyCodePointCount(body)
    val willAutoTranslate = translateBeforeSend && !alreadyTranslated && onTranslateToJapanese != null
    val canSend = !busy && body.isNotBlank() && (willAutoTranslate || count <= CommentPostRepository.MAX_BODY_CODE_POINTS)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (isLive) "发送评论" else "发送弹幕") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(body, onBodyChange, Modifier.fillMaxWidth().focusRequester(focusRequester),
                    label = { Text("内容") }, enabled = !busy, minLines = 2, maxLines = 4,
                    isError = !willAutoTranslate && count > CommentPostRepository.MAX_BODY_CODE_POINTS,
                    supportingText = {
                        Text(
                            if (originalBody != null && alreadyTranslated) "$count / ${CommentPostRepository.MAX_BODY_CODE_POINTS} · 已转为日语"
                            else "$count / ${CommentPostRepository.MAX_BODY_CODE_POINTS}",
                        )
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }))
                if (onTranslateToJapanese != null || onToggleTranslateBeforeSend != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (onTranslateToJapanese != null) {
                            OutlinedButton(
                                onClick = onTranslateToJapanese,
                                enabled = !busy && body.isNotBlank(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text(if (translating) "转换中…" else "转为日语")
                            }
                        }
                        if (originalBody != null && onRestoreOriginal != null) {
                            TextButton(
                                onClick = onRestoreOriginal,
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("还原原文")
                            }
                        }
                        if (onToggleTranslateBeforeSend != null) {
                            FilterChip(
                                selected = translateBeforeSend,
                                enabled = !busy,
                                onClick = { onToggleTranslateBeforeSend(!translateBeforeSend) },
                                label = { Text("发送前转日语") },
                            )
                        }
                    }
                }
                OutlinedTextField(commands, onCommandsChange, Modifier.fillMaxWidth(), label = { Text("命令") },
                    enabled = !busy, singleLine = true)
                CommentCommandChoices(commands, busy, onCommandsChange)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = onSend, enabled = canSend) {
                Text(
                    when {
                        translating -> "转换中"
                        sending -> "发送中"
                        willAutoTranslate -> "转日语并发送"
                        else -> "发送"
                    },
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommentCommandChoices(commands: String, sending: Boolean, onChange: (String) -> Unit) {
    val selected = remember(commands) {
        commands.split(WHITESPACE_REGEX).map { it.lowercase(Locale.ROOT) }.toSet()
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        COMMENT_COMMAND_CHOICES.forEach { (value, label) ->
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
    val tokens = input.split(WHITESPACE_REGEX).filter(String::isNotBlank)
    val group = when (value) {
        in COMMENT_POSITION_COMMANDS -> COMMENT_POSITION_COMMANDS
        in COMMENT_SIZE_COMMANDS -> COMMENT_SIZE_COMMANDS
        "184" -> setOf("184")
        else -> COMMENT_COLOR_COMMANDS.keys
    }
    val filtered = tokens.filterNot { token -> token.lowercase(Locale.ROOT) in group ||
        (value !in NON_COLOR_COMMAND_VALUES && token.startsWith('#')) }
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
    translating: Boolean = false,
    translateToJapanese: Boolean = false,
    onToggleTranslateToJapanese: (() -> Unit)? = null,
) {
    val busy = sending || translating
    val active = enabled && !busy
    val canSend = active && body.isNotBlank() &&
        (translateToJapanese || commentBodyCodePointCount(body) <= CommentPostRepository.MAX_BODY_CODE_POINTS)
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
                Box {
                    if (body.isEmpty()) Text(
                        if (translateToJapanese) "发个弹幕（转日语）…" else "发个弹幕…",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                    inner()
                }
            })
        if (onToggleTranslateToJapanese != null) {
            Surface(
                onClick = onToggleTranslateToJapanese,
                enabled = active,
                shape = RoundedCornerShape(12.dp),
                color = if (translateToJapanese) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.16f),
                contentColor = if (translateToJapanese) MaterialTheme.colorScheme.onPrimary else Color.White.copy(alpha = 0.85f),
                modifier = Modifier.padding(end = 2.dp),
            ) {
                Text(
                    text = "日",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        IconButton(onClick = onSend, enabled = canSend, modifier = Modifier.size(40.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
            else Icon(NicoSymbol.Arrow.vector, if (translateToJapanese) "转为日语并发送弹幕" else "发送弹幕",
                tint = if (canSend) Color.White else Color.White.copy(alpha = 0.4f),
                modifier = Modifier.size(18.dp))
        }
    }
}

private val NICORU_ACTIVE_COLOR = Color(0xFFF5A623)
private val WHITESPACE_REGEX = Regex("\\s+")
private val NON_COLOR_COMMAND_VALUES = setOf("ue", "shita", "naka", "big", "medium", "small", "184")
private val COMMENT_COMMAND_CHOICES = listOf(
    "white" to "白色", "red" to "红色", "blue" to "蓝色",
    "naka" to "滚动", "ue" to "顶部", "shita" to "底部",
    "medium" to "标准", "small" to "小字", "big" to "大字", "184" to "匿名",
)
private val COMMENT_CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

private fun commentClockText(postedAt: String): String? = runCatching {
    Instant.parse(postedAt).atZone(ZoneId.systemDefault()).format(COMMENT_CLOCK_FORMATTER)
}.getOrNull()
