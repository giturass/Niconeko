package io.ericlee.niconeko.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    nicoruBusyIds: Set<String> = emptySet(),
    onNicoru: ((DanmakuComment) -> Unit)? = null,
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
    val cacheRevision = activeTranslationModel?.cacheRevision?.collectAsStateWithLifecycle()?.value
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
    LaunchedEffect(comment.body, activeTranslationModel, cacheRevision) {
        if (activeTranslationModel != null && translationOutcome?.first == null) {
            activeTranslationModel.translateComment(comment.body)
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
                        onClick = { onNicoru(comment) },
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
) {
    val busy = sending || translating
    val count = commentBodyCodePointCount(body)
    val willAutoTranslate = translateBeforeSend && !alreadyTranslated && onTranslateToJapanese != null
    val isOverLimit = !willAutoTranslate && count > CommentPostRepository.MAX_BODY_CODE_POINTS
    val canSend = !busy && body.isNotBlank() && !isOverLimit
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 440.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isLive) "发送评论" else "发送弹幕",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "$count / ${CommentPostRepository.MAX_BODY_CODE_POINTS}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isOverLimit) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = body,
                    onValueChange = onBodyChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    label = { Text("内容") },
                    enabled = !busy,
                    minLines = 2,
                    maxLines = 4,
                    isError = isOverLimit,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                )

                OutlinedTextField(
                    value = commands,
                    onValueChange = onCommandsChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("命令") },
                    enabled = !busy,
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )

                CommentCommandChoices(
                    commands = commands,
                    sending = busy,
                    onChange = onCommandsChange,
                )

                if (busy) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape),
                    )
                }

                error?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消")
                    }
                    Button(
                        onClick = onSend,
                        enabled = canSend,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                    ) {
                        Text(
                            when {
                                translating -> "转换中"
                                sending -> "发送中"
                                else -> "发送"
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CommentCommandChoices(commands: String, sending: Boolean, onChange: (String) -> Unit) {
    val selected = remember(commands) {
        commands.split(WHITESPACE_REGEX).map { it.lowercase(Locale.ROOT) }.toSet()
    }
    val hasExplicitColor = remember(selected) {
        selected.any { it in COMMENT_COLOR_COMMANDS || it.startsWith('#') }
    }
    val hasExplicitSize = remember(selected) {
        selected.any { it in COMMENT_SIZE_COMMANDS }
    }
    val hasExplicitPosition = remember(selected) {
        selected.any { it in COMMENT_POSITION_COMMANDS }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Row 1: 颜色
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "颜色",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    COMMENT_COLOR_PALETTE.forEach { (value, rgb) ->
                        val isSelected = value in selected || (value == "white" && !hasExplicitColor)
                        val swatchColor = Color(0xFF000000.toInt() or rgb)
                        val checkTint = if (swatchColor.luminance() > 0.5f) Color(0xFF1D1A21) else Color.White
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .then(
                                    if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                    else Modifier,
                                )
                                .padding(if (isSelected) 3.dp else 1.dp)
                                .clip(CircleShape)
                                .background(swatchColor)
                                .border(
                                    width = 0.8.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                                    shape = CircleShape,
                                )
                                .semantics { this.selected = isSelected }
                                .clickable(enabled = !sending, role = Role.RadioButton) {
                                    onChange(selectCommentCommand(commands, value))
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = value,
                                    tint = checkTint,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Row 2: 字号
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "字号",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            CommentSegmentedRow(
                options = COMMENT_SIZE_OPTIONS,
                isSelected = { value -> value in selected || (value == "medium" && !hasExplicitSize) },
                enabled = !sending,
                onSelect = { value -> onChange(selectCommentCommand(commands, value)) },
            )
        }

        // Row 3: 位置
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "位置",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            CommentSegmentedRow(
                options = COMMENT_POSITION_OPTIONS,
                isSelected = { value -> value in selected || (value == "naka" && !hasExplicitPosition) },
                enabled = !sending,
                onSelect = { value -> onChange(selectCommentCommand(commands, value)) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CommentSegmentedRow(
    options: List<Pair<String, String>>,
    isSelected: (String) -> Boolean,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, (value, label) ->
            val selected = isSelected(value)
            val shape = when {
                options.size <= 1 -> RoundedCornerShape(18.dp)
                index == 0 -> RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp, topEnd = 6.dp, bottomEnd = 6.dp)
                index == options.lastIndex -> RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp, topEnd = 18.dp, bottomEnd = 18.dp)
                else -> RoundedCornerShape(6.dp)
            }
            val containerColor by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh,
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "commentOptionContainer",
            )
            val contentColor by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "commentOptionContent",
            )
            Surface(
                onClick = { onSelect(value) },
                enabled = enabled,
                shape = shape,
                color = containerColor,
                contentColor = contentColor,
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .semantics { this.selected = selected },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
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
    input: TextFieldState,
    sending: Boolean,
    onSend: () -> Unit,
    onOpenCommands: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    translating: Boolean = false,
    translateToJapanese: Boolean = false,
) {
    val busy = sending || translating
    val active = enabled && !busy
    val body = input.text.toString()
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
        BasicTextField(state = input, enabled = active, lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MaterialTheme.typography.labelMedium.copy(color = Color.White), cursorBrush = SolidColor(Color.White),
            modifier = Modifier.weight(1f).padding(vertical = 10.dp).onFocusChanged { onFocusChanged(it.isFocused) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            onKeyboardAction = { if (canSend) onSend() },
            decorator = { inner ->
                Box {
                    if (input.text.isEmpty()) Text(
                        if (translateToJapanese) "发个弹幕（转日语）…" else "发个弹幕…",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                    inner()
                }
            })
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
private val COMMENT_COLOR_PALETTE = listOf(
    "white" to 0xFFFFFF,
    "red" to 0xFF0000,
    "pink" to 0xFF8080,
    "orange" to 0xFFC000,
    "yellow" to 0xFFFF00,
    "green" to 0x00FF00,
    "cyan" to 0x00FFFF,
    "blue" to 0x0000FF,
    "purple" to 0xC000FF,
    "black" to 0x000000,
)
private val COMMENT_SIZE_OPTIONS = listOf(
    "medium" to "标准",
    "small" to "小字",
    "big" to "大字",
)
private val COMMENT_POSITION_OPTIONS = listOf(
    "naka" to "滚动",
    "ue" to "顶部",
    "shita" to "底部",
)
private val COMMENT_CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

private fun commentClockText(postedAt: String): String? = runCatching {
    Instant.parse(postedAt).atZone(ZoneId.systemDefault()).format(COMMENT_CLOCK_FORMATTER)
}.getOrNull()
