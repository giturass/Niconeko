package io.ericlee.niconeko.ui.player

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.creator.FollowState
import io.ericlee.niconeko.data.actions.VideoActionState
import io.ericlee.niconeko.ui.creator.CreatorPanel
import io.ericlee.niconeko.ui.creator.CreatorPresentation
import io.ericlee.niconeko.data.player.PlaybackService
import io.ericlee.niconeko.data.translation.TranslationState
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.components.compactCount
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import kotlinx.coroutines.flow.combine

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideoDetailScreen(
    video: Video,
    isFavorite: Boolean,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    translationModel: TranslationViewModel,
    autoTranslate: Boolean,
    onTagClick: (String) -> Unit = {},
    isWatchLater: Boolean = false,
    onToggleWatchLater: () -> Unit = {},
    sessionCookie: String? = null,
    retainExistingSession: Boolean = false,
    minimized: Boolean = false,
    onExpand: () -> Unit = {},
    onCloseMini: () -> Unit = {},
    creator: CreatorPresentation = CreatorPresentation(),
    follow: FollowState = FollowState(),
    onToggleFollow: () -> Unit = {},
    onRefreshFollow: () -> Unit = {},
    onLogin: () -> Unit = {},
    onOpenCreator: (Creator) -> Unit = {},
    actionState: VideoActionState? = null,
    onToggleLike: () -> Unit = {},
    onRefreshActions: () -> Unit = {},
    onLiveMetadata: (Video) -> Unit = {},
) {
    val context = LocalContext.current
    var liveInfo by remember(video.id) { mutableStateOf(video) }
    val displayVideo = if (video.isLive) liveInfo else video
    val inPictureInPicture = rememberPictureInPictureMode()
    val screenController = remember(video.id) { PlayerScreenController() }
    val fullscreen by screenController.fullscreen.collectAsState()
    var portraitVideo by remember(video.id) { mutableStateOf(false) }
    DisposableEffect(screenController) { onDispose { screenController.close() } }
    val mini = minimized && !inPictureInPicture
    LaunchedEffect(minimized) {
        if (minimized) screenController.exitFullscreen()
    }
    PlayerWindow(fullscreen, inPictureInPicture, portraitVideo)
    fun backFromPlayer() {
        if (!screenController.back()) onBack()
    }
    val watchUrl = remember(video.id) { PlayerUrls.watch(video.id) }
    val description = remember(displayVideo.description) {
        HtmlCompat.fromHtml(displayVideo.description, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
    }
    val showChinese = autoTranslate
    var detailsExpanded by rememberSaveable(video.id) { mutableStateOf(false) }
    var reload by remember(video.id) { mutableIntStateOf(PlaybackService.currentReloadToken(video.id)) }
    val commentBridge = remember(video.id, reload, sessionCookie) { PlayerCommentBridge() }
    var showingComments by rememberSaveable(video.id) { mutableStateOf(false) }
    var danmaku by rememberDanmakuSettings()
    val introductionScroll = rememberSaveable(video.id, saver = LazyListState.Saver) { LazyListState() }
    val titleState by remember(displayVideo.title, translationModel) {
        translationModel.stateFor(displayVideo.title)
    }.collectAsStateWithLifecycle()
    val displayedTitle = if (showChinese) titleState?.translated ?: displayVideo.title else displayVideo.title

    LaunchedEffect(video.id, displayVideo.title, description, showChinese, detailsExpanded) {
        if (showChinese) {
            translationModel.translate(displayVideo.title, priority = true)
            if (detailsExpanded && description.isNotBlank()) translationModel.translate(description, priority = true)
        }
    }
    BackHandler(enabled = !mini) { backFromPlayer() }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = if (inPictureInPicture || fullscreen || mini) WindowInsets(0, 0, 0, 0)
            else WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        // PiliPala keeps the video immediately below the status bar; no separate page toolbar.
        topBar = {
            if (!inPictureInPicture && !fullscreen && !mini) Box(Modifier.fillMaxWidth().background(Color.Black).windowInsetsTopHeight(WindowInsets.statusBars))
        },
    ) { innerPadding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
            val contentWidth = if (fullscreen || inPictureInPicture) maxWidth else minOf(maxWidth, 900.dp)
            val playerHeight = if (inPictureInPicture || fullscreen || mini) maxHeight else
                minOf(contentWidth * 9f / 16f, maxHeight * 0.65f)
            Column(Modifier.width(contentWidth).fillMaxHeight()) {
                // Metadata and settings changes never replace the active player.
                key(video.id, reload, sessionCookie) {
                    NativePlayer(
                        videoId = video.id,
                        playbackVideo = video,
                        reloadToken = reload,
                        minimized = mini, onExpand = onExpand, onCloseMini = onCloseMini,
                        onRetry = { reload++ },
                        onBack = ::backFromPlayer,
                        fullscreen = fullscreen,
                        onToggleFullscreen = screenController::toggleFullscreen,
                        onExitFullscreen = screenController::exitFullscreen,
                        onPortraitVideoChanged = { portraitVideo = it },
                        sessionCookie = sessionCookie,
                        onLogin = onLogin,
                        onLiveMetadata = { title, descriptionText, provider, liveCreator ->
                            val updated = liveInfo.copy(title = title.ifBlank { liveInfo.title },
                                description = descriptionText.ifBlank { liveInfo.description },
                                author = provider.ifBlank { liveInfo.author },
                                creator = liveCreator?.takeIf(Creator::isValid) ?: liveInfo.creator)
                            liveInfo = updated
                            onLiveMetadata(updated)
                        },
                        retainExistingSession = retainExistingSession,
                        videoTitle = displayedTitle,
                        danmaku = danmaku,
                        onDanmakuChange = { danmaku = it },
                        commentBridge = commentBridge,
                        translationModel = translationModel,
                        modifier = Modifier.fillMaxWidth().height(playerHeight),
                    )
                }
                if (!inPictureInPicture && !fullscreen && !mini) {
                    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showingComments = false },
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("简介", color = if (!showingComments) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { showingComments = true },
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("评论", color = if (showingComments) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (video.isLive) {
                            TextButton(
                                onClick = { watchUrl?.let { shareVideo(context, displayedTitle, it) } },
                                enabled = watchUrl != null,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text("分享", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        FilledTonalButton(onClick = { commentBridge.actions?.openComposer?.invoke() },
                            enabled = commentBridge.actions != null,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) { Text("发弹幕") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    if (showingComments) PlayerCommentList(
                        comments = commentBridge.state.comments,
                        loading = commentBridge.state.loading, error = commentBridge.state.error,
                        onRefresh = { commentBridge.actions?.refresh?.invoke() }, isLive = video.isLive,
                        onSeek = commentBridge.actions?.seek,
                        translationModel = translationModel,
                        translateComments = danmaku.translateComments,
                        onToggleTranslateComments = { enabled -> danmaku = danmaku.copy(translateComments = enabled) },
                        nicoruBusyIds = commentBridge.state.nicoruBusyIds,
                        onNicoru = commentBridge.actions?.nicoru,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    ) else LazyColumn(
                        state = introductionScroll,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "author") {
                            if (video.isLive) Text("直播", color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelMedium)
                            CreatorPanel(displayVideo, creator, follow, onToggleFollow, onRefreshFollow, onLogin, onOpenCreator)
                        }
                        item(key = "title") {
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Row(Modifier.fillMaxWidth().combinedClickable(
                                    onClick = { detailsExpanded = !detailsExpanded },
                                    onLongClick = { copyVideoText(context, "视频标题", displayedTitle) },
                                ),
                                    verticalAlignment = Alignment.Top) {
                                    Text(displayedTitle, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                                        fontWeight = FontWeight.Bold, maxLines = if (detailsExpanded) Int.MAX_VALUE else 2,
                                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(top = 5.dp))
                                    TextButton(onClick = { detailsExpanded = !detailsExpanded },
                                        contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = 36.dp)) {
                                        Text(if (detailsExpanded) "收起" else "展开", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (video.countsKnown && !video.isLive) {
                                        MetadataCount(NicoSymbol.Play, video.viewCount, "播放")
                                        MetadataCount(NicoSymbol.Comment, video.commentCount, "弹幕")
                                    }
                                    video.publishedAt.take(10).takeIf(String::isNotBlank)?.let {
                                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (showChinese) TranslationFeedback(
                                    state = titleState, label = "标题", onRetry = { translationModel.retry(displayVideo.title) },
                                )
                            }
                        }
                        if (detailsExpanded) item(key = "description") {
                            TranslatedDescriptionSection(
                                video = video,
                                description = description,
                                showChinese = showChinese,
                                translationModel = translationModel,
                                onCopy = { text -> copyVideoText(context, "视频简介", text) },
                            )
                        }
                        if (!video.isLive) item(key = "actions") {
                            val busy = actionState?.loading == true || actionState?.updating == true
                            val liked = actionState?.liked == true
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DetailAction(if (liked) "已点赞" else "点赞", onToggleLike,
                                    modifier = Modifier.weight(1f), selected = liked, enabled = !busy) {
                                    Icon(
                                        Icons.Default.Favorite,
                                        null,
                                        tint = if (liked) LIKE_ACTIVE_COLOR.copy(alpha = if (!busy) 1f else 0.38f)
                                            else LocalContentColor.current,
                                    )
                                }
                                DetailAction(if (isFavorite) "已收藏" else "收藏", onToggleFavorite,
                                    modifier = Modifier.weight(1f), selected = isFavorite, enabled = !busy) {
                                    NicoIcon(if (isFavorite) NicoSymbol.Bookmark else NicoSymbol.BookmarkOutline)
                                }
                                DetailAction(if (isWatchLater) "已加入" else "稍后看", onToggleWatchLater,
                                    modifier = Modifier.weight(1f), selected = isWatchLater, enabled = !busy) { NicoIcon(NicoSymbol.History) }
                                DetailAction("分享", { watchUrl?.let { shareVideo(context, displayedTitle, it) } },
                                    modifier = Modifier.weight(1f), enabled = watchUrl != null) { Icon(Icons.Default.Share, null) }
                            }
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (actionState?.error != null) {
                                Text(actionState.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = if (actionState.requiresLogin) onLogin else onRefreshActions) {
                                    Text(if (actionState.requiresLogin) "登录" else "重试加载操作状态")
                                }
                            }
                        }
                        if (video.tags.isNotEmpty()) item(key = "tags") {
                            TranslatedTagsSection(
                                videoId = video.id,
                                tags = video.tags,
                                showChinese = showChinese,
                                translationModel = translationModel,
                                onTagClick = onTagClick,
                            )
                        }
                    }

                }
            }
        }
    }
}

@Composable
private fun TranslatedDescriptionSection(
    video: Video,
    description: String,
    showChinese: Boolean,
    translationModel: TranslationViewModel,
    onCopy: (String) -> Unit,
) {
    val descriptionState by remember(description, translationModel) {
        translationModel.stateFor(description)
    }.collectAsStateWithLifecycle()
    val displayedDescription = if (showChinese) descriptionState?.translated ?: description else description
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(video.id, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (description.isNotBlank()) TextButton(onClick = {
                onCopy(displayedDescription)
            }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("复制简介", style = MaterialTheme.typography.labelSmall) }
        }
        if (showChinese && description.isNotBlank()) TranslationFeedback(
            state = descriptionState, label = "简介", onRetry = { translationModel.retry(description) },
        )
        SelectionContainer {
            Text(displayedDescription.ifBlank { if (video.isLive) "暂未获取到直播简介" else "暂未获取到视频简介" },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (video.countsKnown && !video.isLive) Text("${compactCount(video.likeCount)} 点赞", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranslatedTagsSection(
    videoId: String,
    tags: List<String>,
    showChinese: Boolean,
    translationModel: TranslationViewModel,
    onTagClick: (String) -> Unit,
) {
    val distinctTags = remember(tags) { tags.distinct() }
    LaunchedEffect(videoId, distinctTags, showChinese) {
        if (showChinese) distinctTags.forEach(translationModel::translate)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            distinctTags.forEach { tag ->
                TranslatedTagChip(tag, showChinese, translationModel, onTagClick)
            }
        }
        if (showChinese) TagTranslationRetry(distinctTags, translationModel)
    }
}

@Composable
private fun TranslatedTagChip(
    tag: String,
    showChinese: Boolean,
    translationModel: TranslationViewModel,
    onTagClick: (String) -> Unit,
) {
    val state = if (showChinese) {
        remember(tag, translationModel) {
            translationModel.stateFor(tag)
        }.collectAsStateWithLifecycle().value
    } else null
    SuggestionChip(onClick = { onTagClick(tag) }, label = {
        Text(if (showChinese) state?.translated ?: tag else tag, maxLines = 1, overflow = TextOverflow.Ellipsis)
    })
}

@Composable
private fun TagTranslationRetry(tags: List<String>, translationModel: TranslationViewModel) {
    val failedTags by remember(tags, translationModel) {
        combine(tags.map(translationModel::stateFor)) { states ->
            tags.filterIndexed { index, _ -> states[index]?.error != null }
        }
    }.collectAsStateWithLifecycle(emptyList())
    if (failedTags.isNotEmpty()) TextButton(onClick = {
        failedTags.forEach(translationModel::retry)
    }) { Text("重试标签翻译") }
}

@Composable
private fun DetailAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    selected: Boolean = false, enabled: Boolean = true, icon: @Composable () -> Unit) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.semantics { this.selected = selected }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CompositionLocalProvider(LocalContentColor provides tint.copy(alpha = if (enabled) 1f else 0.38f)) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { icon() }
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TranslationFeedback(state: TranslationState?, label: String, onRetry: () -> Unit) {
    if (state?.error != null) Column {
        Text(state.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text("重试${label}翻译") }
    }
}

@Composable
private fun MetadataCount(symbol: NicoSymbol, count: Long, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        NicoIcon(symbol, modifier = Modifier.size(14.dp))
        Text("${compactCount(count)} $label", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val LIKE_ACTIVE_COLOR = Color(0xFFE53935)

private fun copyVideoText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    if (android.os.Build.VERSION.SDK_INT < 33) {
        Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
    }
}

private fun shareVideo(context: Context, title: String, url: String) {
    try {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "$title\n$url")
        }, "分享视频"))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "没有可用于分享的应用", Toast.LENGTH_SHORT).show()
    }
}
