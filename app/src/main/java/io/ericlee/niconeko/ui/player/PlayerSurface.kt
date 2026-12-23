package io.ericlee.niconeko.ui.player

import android.content.Context
import android.graphics.Rect
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Window
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.media3.common.VideoSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.ericlee.niconeko.data.comments.DanmakuComment
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val TopScrimBrush = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent))
private val BottomScrimBrush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)))

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PlayerSurface(
    player: ExoPlayer,
    playerView: PlayerView,
    interaction: PlayerInteractionController,
    progress: PlayerProgressState,
    playing: Boolean,
    playRequested: Boolean,
    videoSize: VideoSize,
    buffering: Boolean,
    error: String?,
    comments: List<DanmakuComment>,
    danmaku: DanmakuSettings,
    speed: Float,
    title: String,
    fit: PlayerVideoFit,
    fullscreen: Boolean,
    inPictureInPicture: Boolean,
    window: Window?,
    onRetry: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDanmakuSettings: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onBack: () -> Unit,
    onPictureInPicture: (() -> Unit)?,
    onShare: (() -> Unit)? = null,
    onOpenSpeed: () -> Unit,
    onVideoBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
    minimized: Boolean = false,
    onExpand: () -> Unit = {},
    onCloseMini: () -> Unit = {},
    isLive: Boolean = false,
    commentState: CommentSendState,
    onCommentBodyChange: (String) -> Unit,
    onSendComment: () -> Unit,
    onOpenCommentCommands: () -> Unit,
    onCommentFocusChanged: (Boolean) -> Unit,
    onCancelComment: () -> Unit,
    commentPositionProvider: (() -> Long)? = null,
    translateCommentText: ((String) -> String?)? = null,
    translationRevisionProvider: () -> Long = { 0L },
    onRequestCommentTranslationBatch: ((List<String>) -> Unit)? = null,
    danmakuLayoutCache: DanmakuLayoutCache = remember { DanmakuLayoutCache() },
    uiActive: Boolean = true,
) {
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    val interactionState by interaction.state.collectAsState()
    val controls = interactionState.controls
    val locked = interactionState.locked
    val boosting = interactionState.boosting
    var dragging by remember { mutableStateOf(false) }
    var miniControlsVisible by remember { mutableStateOf(false) }
    var miniControlsVersion by remember { mutableIntStateOf(0) }

    var gestureHint by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val screenDensity = LocalDensity.current.density
    val currentFullscreen by rememberUpdatedState(fullscreen)
    val toggleFullscreen by rememberUpdatedState(onToggleFullscreen)
    val currentDensity by rememberUpdatedState(screenDensity)
    val commentActive by rememberUpdatedState(fullscreen && (commentState.open || interactionState.editingComment))
    val cancelComment by rememberUpdatedState(onCancelComment)
    val originalBrightness = remember(window) { window?.attributes?.screenBrightness }
    fun togglePlayback() {
        if (player.isReleased) return
        when (resolveTogglePlaybackAction(player.playbackState == Player.STATE_ENDED, player.playWhenReady, isLive)) {
            TogglePlaybackAction.RetryLive -> onRetry()
            TogglePlaybackAction.ReplayFromStart -> {
                player.seekTo(0)
                player.play()
            }
            TogglePlaybackAction.Pause -> player.pause()
            TogglePlaybackAction.Play -> player.play()
        }
    }
    LaunchedEffect(window, minimized) {
        if (minimized && window != null && originalBrightness != null) {
            window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
        }
    }
    DisposableEffect(window) {
        onDispose {
            if (window != null && originalBrightness != null) {
                window.attributes = window.attributes.apply { screenBrightness = originalBrightness }
            }
        }
    }
    LaunchedEffect(speed) { interaction.updateBaseSpeed(speed) }
    DisposableEffect(interaction, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                interaction.endBoost()
                interaction.cancelScrub()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); interaction.endBoost(); interaction.cancelScrub() }
    }
    LaunchedEffect(inPictureInPicture, minimized) {
        if (inPictureInPicture || minimized) {
            interaction.endBoost()
            interaction.cancelScrub()
            interaction.setLocked(false)
            gestureHint = null
            dragging = false
        }
        if (minimized && !inPictureInPicture) {
            miniControlsVisible = true
            miniControlsVersion++
        } else {
            miniControlsVisible = false
        }
    }
    LaunchedEffect(minimized, miniControlsVisible, miniControlsVersion, playRequested, buffering, error) {
        if (minimized && miniControlsVisible && playRequested && !buffering && error == null) {
            delay(2600)
            miniControlsVisible = false
        }
    }
    LaunchedEffect(gestureHint, dragging) {
        if (gestureHint != null && !dragging) { delay(1200); gestureHint = null }
    }
    Box(modifier.background(Color.Black).onGloballyPositioned {
        if (!inPictureInPicture) {
            val rect = it.boundsInWindow()
            onVideoBounds(Rect(rect.left.roundToInt(), rect.top.roundToInt(), rect.right.roundToInt(), rect.bottom.roundToInt()))
        }
    }) {
        BoxWithConstraints(
            Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
        ) {
            val density = LocalDensity.current
            val scaleDown = fit == PlayerVideoFit.ScaleDown && videoSize.width > 0 && videoSize.height > 0
            val videoModifier = if (scaleDown) with(density) {
                Modifier.width(minOf(maxWidth, (videoSize.width * videoSize.pixelWidthHeightRatio).toDp()))
                    .height(minOf(maxHeight, videoSize.height.toDp()))
            } else Modifier.fillMaxSize()
            val resizeMode = when (fit) {
                PlayerVideoFit.Cover -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                PlayerVideoFit.Fill -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                PlayerVideoFit.FitHeight -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
                PlayerVideoFit.FitWidth -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            AndroidView(
                factory = { playerView },
                modifier = videoModifier,
                update = {
                    if (!player.isReleased && it.player !== player) it.player = player
                    if (it.resizeMode != resizeMode) it.resizeMode = resizeMode
                }, onRelease = { it.player = null },
            )
        }
        if (!minimized) DanmakuOverlay(
            comments = comments,
            isPlaying = playing,
            settings = danmaku,
            modifier = Modifier.fillMaxSize(),
            isLive = isLive,
            positionProvider = commentPositionProvider ?: { if (player.isReleased) progress.position else player.currentPosition },
            pausedPositionProvider = { progress.position },
            translateText = translateCommentText,
            translationRevisionProvider = translationRevisionProvider,
            onRequestTranslationBatch = onRequestCommentTranslationBatch,
            layoutCache = danmakuLayoutCache,
            uiActive = uiActive,
        )
        if (!inPictureInPicture && !minimized) Box(Modifier.fillMaxSize()
            .semantics {
                contentDescription = if (locked) "播放器已锁定" else if (isLive)
                    "直播画面，双击播放暂停，中间纵滑全屏，左右纵滑调亮度音量" else
                    "视频画面，中间双击播放暂停，两侧双击快进退，长按两倍速，中间纵滑全屏，左右纵滑调亮度音量"
                onClick(label = if (commentActive) "取消发送弹幕" else "显示播放控制") {
                    if (commentActive) cancelComment() else interaction.toggleControls()
                    true
                }
            }
            .pointerInput(player, locked) {
                detectTapGestures(
                    onPress = {
                        try { tryAwaitRelease() } finally {
                            interaction.endBoost()
                        }
                    },
                    onLongPress = { if (!commentActive) interaction.beginBoost() },
                    onTap = { if (commentActive) cancelComment() else interaction.toggleControls() },
                    onDoubleTap = { offset ->
                        if (commentActive) cancelComment()
                        else if (!locked && !player.isReleased) {
                            when (if (isLive) PlayerTapZone.Center else playerTapZone(offset.x, size.width.toFloat())) {
                                PlayerTapZone.Left -> { player.seekBack(); gestureHint = "后退 10 秒" }
                                PlayerTapZone.Right -> { player.seekForward(); gestureHint = "前进 10 秒" }
                                PlayerTapZone.Center -> togglePlayback()
                            }
                        }
                    },
                )
            }
            .pointerInput(player, locked, window, audio) {
                var startPosition = 0L
                var startLevel = 0f
                var startPoint = Offset.Zero
                var delta = Offset.Zero
                var mode = 0 // 1 seek, 2 brightness, 3 media volume, 4 fullscreen
                var fullscreenGestureDone = false
                var previousVerticalDelta = 0f
                detectDragGestures(
                    onDragStart = {
                        startPoint = it
                        startPosition = if (player.isReleased) progress.position else player.currentPosition
                        delta = Offset.Zero
                        mode = 0
                        fullscreenGestureDone = false
                        previousVerticalDelta = 0f
                        if (!locked && !commentActive) { dragging = true }
                    },
                    onDragCancel = { interaction.cancelScrub(); dragging = false; gestureHint = null },
                    onDragEnd = {
                        if (!locked && !commentActive && mode == 1) interaction.state.value.scrubPosition?.let(interaction::finishScrub)
                        dragging = false
                    },
                    onDrag = { change, amount ->
                        if (!locked && !commentActive) {
                            change.consume()
                            delta += amount
                            if (mode == 0) {
                                mode = if (abs(delta.x) >= abs(delta.y)) 1 else when (playerTapZone(startPoint.x, size.width.toFloat())) {
                                    PlayerTapZone.Left -> 2
                                    PlayerTapZone.Center -> 4
                                    PlayerTapZone.Right -> 3
                                }
                                startLevel = when (mode) {
                                    2 -> window?.attributes?.screenBrightness?.takeIf { it >= 0 } ?: runCatching {
                                        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                                    }.getOrDefault(0.5f)
                                    3 -> audio?.let { it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                                        it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) } ?: 0f
                                    else -> 0f
                                }
                            }
                            if (mode == 1 || interaction.acceptsVerticalGesture(SystemClock.elapsedRealtime())) when (mode) {
                                1 -> {
                                    val currentDuration = progress.duration
                                    if (!isLive && currentDuration > 0) {
                                        val target = referenceDraggedPosition(startPosition, delta.x, size.width.toFloat(), currentDuration)
                                        interaction.scrubTo(target)
                                        val seconds = (target - startPosition) / 1000
                                        gestureHint = "${timeText(target)} / ${timeText(currentDuration)}\n${if (seconds >= 0) "+" else ""}${seconds}s"
                                    }
                                }
                                2 -> if (window != null) {
                                    val level = referenceDraggedLevel(startLevel, delta.y, size.height.toFloat(), brightness = true)
                                    window.attributes = window.attributes.apply { screenBrightness = level }
                                    gestureHint = "亮度 ${(level * 100).roundToInt()}%"
                                }
                                4 -> if (!fullscreenGestureDone) {
                                    val target = fullscreenGestureTarget(currentFullscreen, amount.y / currentDensity, previousVerticalDelta)
                                    previousVerticalDelta = amount.y / currentDensity
                                    if (target != null && interaction.markFullscreenGesture(SystemClock.elapsedRealtime())) {
                                        fullscreenGestureDone = true
                                        dragging = false
                                        toggleFullscreen()
                                    }
                                }
                                3 -> if (audio != null) {
                                    if (audio.isVolumeFixed) gestureHint = "系统音量"
                                    else {
                                        val level = referenceDraggedLevel(startLevel, delta.y, size.height.toFloat(), brightness = false)
                                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                        val next = (level * max).roundToInt()
                                        val changed = runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0) }.isSuccess
                                        gestureHint = if (changed) "音量 ${(next * 100f / max.coerceAtLeast(1)).roundToInt()}%" else "请使用音量键"
                                    }
                                }
                            }
                        }
                    },
                )
            })
        if (buffering && error == null && !minimized) {
            io.ericlee.niconeko.ui.components.NicoLoadingIndicator(
                modifier = Modifier.align(Alignment.Center),
                size = 36.dp,
                color = Color.White,
            )
        }
        gestureHint?.let { hint ->
            PlayerGesturePill(hint = hint, modifier = Modifier.align(Alignment.Center))
        }
        if (boosting) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                contentColor = Color.White,
                shape = CircleShape,
                border = androidx.compose.foundation.BorderStroke(0.8.dp, Color.White.copy(alpha = 0.16f)),
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                    Text("2×", style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
            }
        }
        if (locked && controls && !inPictureInPicture && !minimized) {
            Surface(color = Color.Black.copy(alpha = 0.7f), shape = CircleShape,
                border = androidx.compose.foundation.BorderStroke(0.8.dp, Color.White.copy(alpha = 0.14f)),
                modifier = Modifier.align(Alignment.CenterStart).padding(12.dp)) {
                PlayerAction(PlayerGlyph.Lock, "解除屏幕锁定", { interaction.setLocked(false) })
            }
        }
        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
        val overlayFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        @OptIn(ExperimentalMaterial3ExpressiveApi::class)
        val overlaySlideSpec = MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntOffset>()
        val barsVisible = controls && !locked && !inPictureInPicture && !minimized && error == null
        AnimatedVisibility(visible = barsVisible, modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(overlayFadeSpec) + slideInVertically(overlaySlideSpec) { -it },
            exit = fadeOut(overlayFadeSpec) + slideOutVertically(overlaySlideSpec) { -it }) {
            Row(Modifier.fillMaxWidth()
                .background(TopScrimBrush)
                .then(if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)) else Modifier)
                .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayerAction(PlayerGlyph.Back, if (fullscreen) "退出全屏" else "返回", onBack, enabled = barsVisible)
                if (fullscreen) Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                else Spacer(Modifier.weight(1f))
                onPictureInPicture?.let { PlayerAction(PlayerGlyph.PictureInPicture, "画中画", it, enabled = barsVisible) }
                if (isLive && onShare != null) IconButton(onShare, Modifier.size(44.dp), enabled = barsVisible) {
                    Icon(Icons.Default.Share, "分享", tint = Color.White, modifier = Modifier.size(20.dp))
                }
                if (!isLive) TextButton(onClick = onOpenSpeed, enabled = barsVisible, contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.widthIn(min = 48.dp)) {
                    Text("${speedLabel(speed)}X", color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
                PlayerAction(PlayerGlyph.More, "更多播放设置", onOpenSettings, enabled = barsVisible)
            }
        }
        if (fullscreen && barsVisible) Surface(color = Color.Black.copy(alpha = 0.45f), shape = CircleShape,
            border = androidx.compose.foundation.BorderStroke(0.8.dp, Color.White.copy(alpha = 0.14f)),
            modifier = Modifier.align(Alignment.CenterStart).padding(16.dp)) {
            PlayerAction(PlayerGlyph.Unlock, "锁定屏幕", { interaction.setLocked(true) })
        }
        AnimatedVisibility(visible = barsVisible, modifier = Modifier.align(Alignment.BottomCenter)
            .then(if (fullscreen) Modifier.imePadding() else Modifier),
            enter = fadeIn(overlayFadeSpec) + slideInVertically(overlaySlideSpec) { it },
            exit = fadeOut(overlayFadeSpec) + slideOutVertically(overlaySlideSpec) { it }) {
            Column(Modifier.fillMaxWidth()
                .background(BottomScrimBrush)
                .then(if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)) else Modifier)
                .padding(start = 18.dp, end = 18.dp, bottom = 6.dp)) {
                if (!isLive) PlayerProgressBar(progress, interactionState.scrubPosition,
                    onScrub = { if (barsVisible) interaction.scrubTo(it) },
                    onCommit = { if (barsVisible) interaction.finishScrub(it) },
                    onCancel = interaction::cancelScrub,
                    enabled = barsVisible,
                )
                if (fullscreen && !isLive) PlayerTimeLabel(progress, interactionState.scrubPosition)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PlayerAction(if (playRequested) PlayerGlyph.Pause else PlayerGlyph.Play, if (playRequested) "暂停" else "播放", ::togglePlayback, enabled = barsVisible)
                    if (fullscreen) BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                        val inputWidth = (maxWidth * 0.375f).coerceAtLeast(minOf(156.dp, (maxWidth - 96.dp).coerceAtLeast(0.dp)))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FullscreenCommentInput(
                                body = commentState.body, sending = commentState.sending,
                                translating = commentState.translating,
                                onBodyChange = onCommentBodyChange, onSend = onSendComment,
                                onOpenCommands = onOpenCommentCommands, onFocusChanged = onCommentFocusChanged,
                                enabled = barsVisible, modifier = Modifier.width(inputWidth),
                                translateToJapanese = danmaku.translateOutgoingToJapanese,
                            )
                            PlayerAction(
                                if (danmaku.enabled) PlayerGlyph.Comment else PlayerGlyph.CommentOff,
                                if (danmaku.enabled) "关闭弹幕" else "开启弹幕",
                                onToggleDanmaku,
                                enabled = barsVisible,
                            )
                            PlayerAction(
                                PlayerGlyph.Settings,
                                "弹幕设置",
                                onOpenDanmakuSettings,
                                enabled = barsVisible,
                            )
                        }
                    } else {
                        if (isLive) Text("直播", color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        else PlayerTimeLabel(progress, interactionState.scrubPosition)
                        Spacer(Modifier.weight(1f))
                    }
                    PlayerAction(if (fullscreen) PlayerGlyph.Collapse else PlayerGlyph.Fullscreen,
                        if (fullscreen) "退出全屏" else "全屏播放", onToggleFullscreen, enabled = barsVisible)
                }
                if (fullscreen) commentState.error?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!isLive && !controls && !inPictureInPicture && !minimized && error == null) {
            PlayerProgressBar(progress, null, {}, {}, {},
                Modifier.align(Alignment.BottomCenter), interactive = false)
        }
        if (!minimized) error?.let { message ->
            Column(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.9f)).padding(16.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(message, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Button(onClick = onRetry) { Text("重新连接") }
            }
            Row(Modifier.align(Alignment.TopStart).padding(horizontal = 8.dp)) {
                PlayerAction(PlayerGlyph.Back, if (fullscreen) "退出全屏" else "返回", onBack)
            }
        }
        if (minimized) {
            val showMiniOverlay = miniControlsVisible || !playRequested || error != null
            Box(
                Modifier.fillMaxSize()
                    .semantics {
                        contentDescription = title
                        onClick(label = "展开播放器") { onExpand(); true }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                miniControlsVisible = !miniControlsVisible
                                if (miniControlsVisible) miniControlsVersion++
                            },
                            onDoubleTap = { onExpand() },
                        )
                    },
            )
            if (buffering && error == null && !showMiniOverlay) {
                io.ericlee.niconeko.ui.components.NicoLoadingIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    size = 26.dp,
                    color = Color.White,
                )
            }
            AnimatedVisibility(
                visible = showMiniOverlay,
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(140)),
            ) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))) {
                    IconButton(
                        onClick = onExpand,
                        modifier = Modifier.align(Alignment.TopStart).size(36.dp),
                    ) {
                        Icon(PlayerGlyph.Fullscreen.vector, "展开播放器", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = onCloseMini,
                        modifier = Modifier.align(Alignment.TopEnd).size(36.dp),
                    ) {
                        io.ericlee.niconeko.ui.components.NicoIcon(
                            io.ericlee.niconeko.ui.components.NicoSymbol.Close,
                            "关闭播放器",
                            modifier = Modifier.size(18.dp),
                            tint = Color.White,
                        )
                    }
                    when {
                        error != null -> IconButton(
                            onClick = onRetry,
                            modifier = Modifier.align(Alignment.Center).size(44.dp),
                        ) {
                            io.ericlee.niconeko.ui.components.NicoIcon(
                                io.ericlee.niconeko.ui.components.NicoSymbol.Refresh,
                                "重新连接",
                                modifier = Modifier.size(26.dp),
                                tint = Color.White,
                            )
                        }
                        buffering -> io.ericlee.niconeko.ui.components.NicoLoadingIndicator(
                            modifier = Modifier.align(Alignment.Center),
                            size = 26.dp,
                            color = Color.White,
                        )
                        else -> IconButton(
                            onClick = { togglePlayback(); miniControlsVersion++ },
                            modifier = Modifier.align(Alignment.Center).size(44.dp),
                        ) {
                            Icon(
                                (if (playRequested) PlayerGlyph.Pause else PlayerGlyph.Play).vector,
                                if (playRequested) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
            if (!isLive) MiniPlayerProgress(
                progress = progress,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
            )
        }
    }
}

@Composable
private fun PlayerGesturePill(hint: String, modifier: Modifier = Modifier) {
    val percent = remember(hint) {
        if (hint.endsWith("%")) hint.substringAfterLast(' ').removeSuffix("%").toIntOrNull()?.coerceIn(0, 100)
        else null
    }
    Surface(
        color = Color.Black.copy(alpha = 0.74f),
        contentColor = Color.White,
        shape = MaterialTheme.shapes.medium,
        border = androidx.compose.foundation.BorderStroke(0.8.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = hint,
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (percent != null) {
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(4.dp)
                        .background(Color.White.copy(alpha = 0.22f), CircleShape),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(percent / 100f)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerTimeLabel(progress: PlayerProgressState, scrubPosition: Long?) {
    val displayedSecond by remember(progress, scrubPosition) {
        derivedStateOf { (scrubPosition ?: progress.position).coerceAtLeast(0L) / 1000L }
    }
    val durationSecond by remember(progress) {
        derivedStateOf { progress.duration.coerceAtLeast(0L) / 1000L }
    }
    Text(
        "${timeText(displayedSecond * 1000L)} / ${timeText(durationSecond * 1000L)}",
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
    )
}

@Composable
private fun MiniPlayerProgress(progress: PlayerProgressState, modifier: Modifier = Modifier) {
    val duration = progress.duration
    if (duration <= 0L) return
    LinearProgressIndicator(
        progress = { (progress.position.toFloat() / duration).coerceIn(0f, 1f) },
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        trackColor = Color.White.copy(alpha = 0.2f),
        drawStopIndicator = {},
    )
}

@Composable
private fun PlayerAction(symbol: PlayerGlyph, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick, Modifier.size(44.dp), enabled = enabled) { Icon(symbol.vector, description, tint = Color.White, modifier = Modifier.size(20.dp)) }
}

private enum class PlayerGlyph(private val path: String) {
    Play("M8,5 L19,12 L8,19 Z"), Pause("M6,4 L10,4 L10,20 L6,20 Z M14,4 L18,4 L18,20 L14,20 Z"),
    Fullscreen("M3,3 L9,3 L9,5 L5,5 L5,9 L3,9 Z M15,3 L21,3 L21,9 L19,9 L19,5 L15,5 Z M3,15 L5,15 L5,19 L9,19 L9,21 L3,21 Z M19,15 L21,15 L21,21 L15,21 L15,19 L19,19 Z"),
    Collapse("M7,3 L9,3 L9,9 L3,9 L3,7 L7,7 Z M15,3 L17,3 L17,7 L21,7 L21,9 L15,9 Z M3,15 L9,15 L9,21 L7,21 L7,17 L3,17 Z M15,15 L21,15 L21,17 L17,17 L17,21 L15,21 Z"),
    Lock("M6,10 L6,7 A6,6 0,0 1,18 7 L18,10 L20,10 L20,22 L4,22 L4,10 Z M8,10 L16,10 L16,7 A4,4 0,0 0,8 7 Z M11,14 L13,14 L13,18 L11,18 Z"),
    Unlock("M6,10 L6,7 A6,6 0,0 1,17 4 L15.3,5 A4,4 0,0 0,8 7 L8,10 L20,10 L20,22 L4,22 L4,10 Z M11,14 L13,14 L13,18 L11,18 Z"),
    Back("M12,4 L4,12 L12,20 L13.4,18.6 L7.8,13 L21,13 L21,11 L7.8,11 L13.4,5.4 Z"),
    More("M10,5 A2,2 0,1 0,14 5 A2,2 0,1 0,10 5 M10,12 A2,2 0,1 0,14 12 A2,2 0,1 0,10 12 M10,19 A2,2 0,1 0,14 19 A2,2 0,1 0,10 19"),
    PictureInPicture("M2,3 L22,3 L22,21 L2,21 Z M4,5 L4,19 L20,19 L20,5 Z M11,11 L18,11 L18,17 L11,17 Z"),
    Comment("M3,3 L21,3 L21,18 L8,18 L3,22 Z M6,7 L6,9 L18,9 L18,7 Z M6,12 L6,14 L15,14 L15,12 Z"),
    CommentOff("M2,1 L23,22 L21.6,23.4 L17,18 L8,18 L3,22 L3,5 L0.6,2.6 Z M6,8 L6,9 L7,9 Z M6,12 L6,14 L12,14 L10,12 Z M8,3 L21,3 L21,16 L19,14 L19,5 L10,5 Z"),
    Settings("M11,2 L13,2 L14,5 L17,6 L20,5 L22,9 L20,11 L20,13 L22,15 L20,19 L17,18 L14,19 L13,22 L11,22 L10,19 L7,18 L4,19 L2,15 L4,13 L4,11 L2,9 L4,5 L7,6 L10,5 Z M12,8 A4,4 0,1 0,12 16 A4,4 0,1 0,12 8");
    val vector: ImageVector by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black),
                pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd).build()
    }
}

private fun speedLabel(speed: Float): String = String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.')

internal fun timeText(value: Long): String {
    val seconds = value.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
