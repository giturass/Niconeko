package io.ericlee.niconeko.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.ericlee.niconeko.data.comments.CommentRepository
import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.CommentPostRepository
import io.ericlee.niconeko.data.comments.commentBodyCodePointCount
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.player.PlaybackService
import io.ericlee.niconeko.data.player.PlaybackSession
import io.ericlee.niconeko.data.player.PlaybackQualityPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NativePlayer(videoId: String, onRetry: () -> Unit, modifier: Modifier = Modifier,
    onPlaybackStarted: () -> Unit = {}, sessionCookie: String? = null,
    onLogin: () -> Unit = {},
    onLiveMetadata: (String, String, String, Creator?) -> Unit = { _, _, _, _ -> },
    videoTitle: String = "",
    onBack: () -> Unit = {}, onHome: () -> Unit = onBack,
    fullscreen: Boolean, onToggleFullscreen: () -> Unit, onExitFullscreen: () -> Unit,
    onPortraitVideoChanged: (Boolean) -> Unit,
    danmaku: DanmakuSettings, onDanmakuChange: (DanmakuSettings) -> Unit,
    minimized: Boolean = false, onExpand: () -> Unit = {}, onCloseMini: () -> Unit = {},
    reloadToken: Int = 0,
    retainExistingSession: Boolean = false,
    playbackVideo: Video = Video(videoId, videoTitle, "", countsKnown = false)) {
    val context = LocalContext.current
    var session by remember(videoId, sessionCookie, reloadToken) { mutableStateOf<PlaybackSession?>(null) }
    var connectionError by remember(videoId, sessionCookie, reloadToken) { mutableStateOf(false) }
    val currentTitle by rememberUpdatedState(videoTitle)
    DisposableEffect(videoId, sessionCookie, reloadToken, retainExistingSession) {
        val appContext = context.applicationContext
        var disposed = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (!disposed) {
                    session = runCatching { (binder as? PlaybackService.LocalBinder)?.open(playbackVideo, sessionCookie, currentTitle, reloadToken, retainExistingSession) }.getOrNull()
                    connectionError = session == null
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                session = null
                connectionError = true
            }
        }
        val bound = runCatching { appContext.bindService(
            Intent(appContext, PlaybackService::class.java).setAction(PlaybackService.ACTION_LOCAL_BIND),
            connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) connectionError = true
        onDispose {
            disposed = true
            if (bound) appContext.unbindService(connection)
        }
    }
    val currentSession = session
    val commentPostRepository = remember(sessionCookie) { CommentPostRepository(sessionCookie = { sessionCookie }) }
    if (currentSession == null) {
        Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            if (minimized) Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!connectionError) CircularProgressIndicator(Modifier.size(24.dp))
                Text(if (connectionError) "播放服务连接失败" else "正在连接播放器", modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1)
                TextButton(onClick = onExpand) { Text("展开") }
                IconButton(onClick = onCloseMini) { NicoIcon(NicoSymbol.Close, "关闭播放器") }
            } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (connectionError) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("无法连接播放服务，请重试")
                    TextButton(onClick = onRetry) { Text("重新连接") }
                    TextButton(onClick = onBack) { Text("返回") }
                } else {
                    CircularProgressIndicator()
                    TextButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart)) { Text("返回") }
                }
            }
        }
        return
    }
    LaunchedEffect(currentSession, videoTitle) { currentSession.updateTitle(videoTitle) }
    key(currentSession) {
        NativePlayerContent(videoId, onRetry, modifier, onPlaybackStarted, videoTitle,
            onBack, onHome, fullscreen, onToggleFullscreen, onExitFullscreen,
            onPortraitVideoChanged, danmaku, onDanmakuChange,
            minimized, onExpand, onCloseMini, currentSession, commentPostRepository, !sessionCookie.isNullOrBlank(), onLogin, onLiveMetadata)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NativePlayerContent(videoId: String, onRetry: () -> Unit, modifier: Modifier = Modifier,
    onPlaybackStarted: () -> Unit = {},
    videoTitle: String = "",
    onBack: () -> Unit = {}, onHome: () -> Unit = onBack,
    fullscreen: Boolean, onToggleFullscreen: () -> Unit, onExitFullscreen: () -> Unit,
    onPortraitVideoChanged: (Boolean) -> Unit,
    danmaku: DanmakuSettings, onDanmakuChange: (DanmakuSettings) -> Unit,
    minimized: Boolean = false, onExpand: () -> Unit = {}, onCloseMini: () -> Unit = {},
    session: PlaybackSession,
    commentPostRepository: CommentPostRepository,
    authenticated: Boolean,
    onLogin: () -> Unit,
    onLiveMetadata: (String, String, String, Creator?) -> Unit) {
    val context = LocalContext.current
    val activity = context.activity()
    val inPictureInPicture = rememberPictureInPictureMode()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val repository = session.repository
    val loadState by session.loadState.collectAsState()
    val preferences = remember { context.getSharedPreferences("playback", Context.MODE_PRIVATE) }
    val qualityPreferences = remember(preferences) { PlaybackQualityPreferences(preferences) }
    val source = loadState.source
    val error = loadState.error
    var comments by remember(videoId) { mutableStateOf(emptyList<DanmakuComment>()) }
    var acknowledgedPosts by remember(videoId) { mutableStateOf(emptyList<DanmakuComment>()) }
    var commentError by remember(videoId) { mutableStateOf(false) }
    var commentReload by remember(videoId) { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var fit by remember { mutableStateOf(runCatching {
        PlayerVideoFit.valueOf(preferences.getString("video_fit", PlayerVideoFit.Contain.name).orEmpty())
    }.getOrDefault(PlayerVideoFit.Contain)) }
    val playbackStartedCallback by rememberUpdatedState(onPlaybackStarted)
    var playbackReported by remember(videoId) { mutableStateOf(false) }
    var speed by remember(session) { mutableFloatStateOf(session.player.playbackParameters.speed) }
    var quality by remember(session) { mutableIntStateOf(
        session.player.trackSelectionParameters.maxVideoHeight.takeUnless { it == Int.MAX_VALUE } ?: 0) }
    val resumePosition = remember(videoId) { if (session.isLive) 0L else preferences.getLong(videoId, 0L).coerceAtLeast(0L) }
    val progress = remember(session, videoId) { PlayerProgressState(resumePosition) }
    var videoGeometry by remember { mutableStateOf(session.player.videoSize) }
    var playing by remember { mutableStateOf(session.player.isPlaying) }
    var buffering by remember { mutableStateOf(session.player.playbackState == Player.STATE_BUFFERING || session.player.mediaItemCount == 0) }
    var videoBounds by remember { mutableStateOf<Rect?>(null) }
    var requestPictureInPicture by remember { mutableStateOf(false) }
    val supportsPictureInPicture = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    val sleepTimer by session.timer.collectAsState()
    val sleepMinutes = sleepTimer.minutes
    val player = session.player
    val isLive = session.isLive
    val metadataCallback by rememberUpdatedState(onLiveMetadata)
    LaunchedEffect(source) {
        if (isLive && source != null) metadataCallback(source.title.orEmpty(), source.description.orEmpty(),
            source.providerName.orEmpty(), source.creator)
    }

    // One view stays attached for inline, fullscreen and PiP; detach it before releasing Media3.
    val playerView = remember(player) { PlayerView(context).apply { useController = false; this.player = player } }
    val interactionScope = rememberCoroutineScope()
    val currentPostTarget by rememberUpdatedState(source?.commentPostTarget)
    val sender = remember(session, commentPostRepository) {
        CommentSendController(interactionScope, post = { body, timestamp ->
            val target = currentPostTarget ?: throw java.io.IOException("这个视频没有提供可发送的弹幕线程。")
            commentPostRepository.post(videoId, target, body, timestamp)
        }, onPosted = { comment ->
            acknowledgedPosts = (acknowledgedPosts + comment).distinctBy { it.id }.takeLast(200)
            comments = (comments + comment).distinctBy { it.id }.sortedBy { it.positionMs }
        })
    }
    val sendState by sender.state.collectAsState()
    DisposableEffect(sender) { onDispose { sender.cancel() } }
    LaunchedEffect(source, minimized, inPictureInPicture) { sender.cancel() }
    LaunchedEffect(sendState.notice) {
        sendState.notice?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); sender.clearNotice() }
    }
    val interaction = remember(player) {
        PlayerInteractionController(interactionScope,
            seek = { if (!player.isReleased) player.seekTo(it) },
            setSpeed = { if (!player.isReleased) player.setPlaybackSpeed(it) }, initialSpeed = speed, isLive = isLive)
    }
    LaunchedEffect(speed) { interaction.updateBaseSpeed(speed) }

    fun savePosition() { session.savePosition() }

    LaunchedEffect(source, commentReload) {
        val metadata = source?.takeUnless { isLive } ?: return@LaunchedEffect
        commentError = false
        try {
            val fetched = metadata.comments?.let { CommentRepository(repository.client).load(it) }.orEmpty()
            comments = (fetched + acknowledgedPosts).distinctBy { it.id }.sortedBy { it.positionMs }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { commentError = true }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying && !playbackReported && !isLive) {
                    playbackReported = true
                    playbackStartedCallback()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (!isLive) {
                    progress.duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
                    progress.position = player.currentPosition.coerceAtLeast(0)
                    progress.bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
                }
                if (state == Player.STATE_ENDED) interaction.onPlaybackEnded()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (!isLive) {
                    progress.position = player.currentPosition.coerceAtLeast(0)
                    progress.bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
                }
                // Media3 repeats without STATE_ENDED. Mirror the reference's completed callback each loop.
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && player.repeatMode == Player.REPEAT_MODE_ONE) {
                    interaction.onPlaybackEnded()
                }
            }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) { videoGeometry = videoSize }
            override fun onPlayerError(failure: PlaybackException) {
                buffering = false
            }
        }
        player.addListener(listener)
        onDispose {
            savePosition()
            player.removeListener(listener)
            interaction.close()
            playerView.player = null
        }
    }
    // An owner change only moves lifecycle observation; it cannot release a remembered player.
    DisposableEffect(player, lifecycle, sender) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) sender.cancel()
            if (player.isReleased) return@LifecycleEventObserver
            if (event == Lifecycle.Event.ON_STOP) {
                savePosition()
                interaction.endBoost()
                interaction.cancelScrub()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(player, progress, isLive, playing, buffering) {
        if (isLive) return@LaunchedEffect
        while (!player.isReleased) {
            progress.position = player.currentPosition.coerceAtLeast(0)
            progress.bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
            progress.duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
            if (!playing && !buffering) break
            delay(100)
        }
    }
    LaunchedEffect(minimized) {
        if (minimized) {
            panel = null
            interaction.endBoost()
            interaction.cancelScrub()
            interaction.setLocked(false)
        }
    }
    LaunchedEffect(player) {
        if (player.isPlaying && !playbackReported && !isLive) {
            playbackReported = true
            playbackStartedCallback()
        }
    }
    DisposableEffect(playing, activity) {
        if (playing) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(videoGeometry) {
        if (videoGeometry.width > 0 && videoGeometry.height > 0) {
            onPortraitVideoChanged(videoGeometry.height > videoGeometry.width * videoGeometry.pixelWidthHeightRatio)
        }
    }

    fun pictureInPictureParams() = PictureInPictureParams.Builder()
        .setAspectRatio(android.util.Rational(pictureInPictureNumerator(player.videoSize.width, player.videoSize.height, player.videoSize.pixelWidthHeightRatio), 10_000))
        .apply {
            videoBounds?.takeUnless { it.isEmpty }?.let { setSourceRectHint(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(false)
        }.build()

    LaunchedEffect(activity, videoBounds, videoGeometry, inPictureInPicture) {
        if (supportsPictureInPicture && !inPictureInPicture) {
            runCatching { activity?.setPictureInPictureParams(pictureInPictureParams()) }
        }
    }
    DisposableEffect(activity) {
        onDispose {
            if (supportsPictureInPicture && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()) }
            }
        }
    }
    LaunchedEffect(requestPictureInPicture) {
        if (requestPictureInPicture) {
            // Orientation/layout can take more than two frames. Wait for the actual inline surface.
            val measured = withTimeoutOrNull(2000) {
                snapshotFlow { videoBounds }.first { it != null && !it.isEmpty }
            }
            withFrameNanos { }
            val entered = measured != null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                runCatching { activity?.enterPictureInPictureMode(pictureInPictureParams()) == true }.getOrDefault(false)
            if (!entered) Toast.makeText(context, "当前无法开启画中画，请检查系统授权", Toast.LENGTH_SHORT).show()
            requestPictureInPicture = false
        }
    }

    fun enterPictureInPicture() {
        panel = null
        interaction.endBoost()
        interaction.cancelScrub()
        if (fullscreen) videoBounds = null
        onExitFullscreen()
        requestPictureInPicture = true
    }
    fun changeSpeed(value: Float) {
        speed = value
        interaction.updateBaseSpeed(value)
        preferences.edit().putFloat("speed", value).apply()
    }
    fun changeQuality(height: Int) {
        qualityPreferences.height = height
        quality = height
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, if (height == 0) Int.MAX_VALUE else height).build()
    }

    PlayerSurface(
        player = player, playerView = playerView, interaction = interaction,
        progress = progress, playing = playing, buffering = (buffering || loadState.reconnecting) && error == null,
        error = error, comments = comments,
        danmaku = danmaku, speed = speed, fullscreen = fullscreen, inPictureInPicture = inPictureInPicture,
        title = videoTitle, fit = fit, onChangeFit = { value ->
            fit = value
            preferences.edit().putString("video_fit", value.name).apply()
        }, window = activity?.window, onRetry = onRetry,
        onToggleFullscreen = onToggleFullscreen,
        onOpenSettings = { panel = PlayerPanel.More },
        onOpenSpeed = { panel = PlayerPanel.Speed },
        onToggleDanmaku = { onDanmakuChange(danmaku.copy(enabled = !danmaku.enabled)) },
        onBack = onBack, onHome = onHome,
        onPictureInPicture = if (supportsPictureInPicture) ({ enterPictureInPicture() }) else null,
        onVideoBounds = { if (!fullscreen) videoBounds = it }, modifier = modifier,
        minimized = minimized, onExpand = onExpand, onCloseMini = onCloseMini,
        isLive = isLive,
        onReturnToLive = { if (!player.isReleased) player.seekToDefaultPosition() },
    )
    if (sendState.open && !minimized && !inPictureInPicture) {
        val count = commentBodyCodePointCount(sendState.body)
        AlertDialog(onDismissRequest = sender::cancel,
            title = { Text("发送弹幕") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("匿名弹幕 · 发送到 ${formatCommentPosition(sendState.positionMs)}", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = sendState.body, onValueChange = sender::edit,
                        label = { Text("弹幕内容") }, enabled = !sendState.sending,
                        minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth(),
                        isError = count > CommentPostRepository.MAX_BODY_CODE_POINTS,
                        supportingText = { Text("$count / ${CommentPostRepository.MAX_BODY_CODE_POINTS}") })
                    if (sendState.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                    sendState.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = sender::send,
                enabled = !sendState.sending && sendState.body.isNotBlank() && count <= CommentPostRepository.MAX_BODY_CODE_POINTS) {
                Text(if (sendState.sending) "发送中" else "发送")
            } },
            dismissButton = { TextButton(onClick = sender::cancel) { Text(if (sendState.sending) "取消请求" else "取消") } })
    }
    if (!isLive && !minimized && panel == PlayerPanel.Speed) AlertDialog(onDismissRequest = { panel = null },
        title = { Text("播放速度") }, text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..8).map { it * 0.25f }.forEach { value ->
                    FilterChip(speed == value, { changeSpeed(value); panel = null },
                        label = { Text("${String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')}×") })
                }
            }
        }, confirmButton = { TextButton(onClick = { changeSpeed(1f); panel = null }) { Text("默认速度") } },
        dismissButton = { TextButton(onClick = { panel = null }) { Text("取消") } })
    else panel?.takeUnless { minimized }?.let { currentPanel ->
        ModalBottomSheet(onDismissRequest = { panel = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)) {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(currentPanel.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { panel = null }) { Text("完成") }
                }
                when (currentPanel) {
                    PlayerPanel.More -> {
                        if (!isLive) PlayerSettingRow("发送弹幕", if (authenticated) "发送到当前播放位置" else "登录后发送", NicoSymbol.Comment) {
                            panel = null
                            if (!authenticated) onLogin()
                            else if (source?.commentPostTarget == null || error != null || player.isReleased || player.playbackState == Player.STATE_IDLE) {
                                Toast.makeText(context, "当前没有可发送的弹幕线程，请等待播放加载或重新打开视频。", Toast.LENGTH_SHORT).show()
                            } else sender.open(player.currentPosition)
                        }
                        PlayerSettingRow("选择画质", if (quality == 0) "自动" else "最高 ${quality}p", NicoSymbol.Tv) { panel = PlayerPanel.Quality }
                        if (!isLive) PlayerSettingRow("弹幕设置", if (danmaku.enabled) "已开启" else "已关闭", NicoSymbol.Comment) { panel = PlayerPanel.Danmaku }
                        PlayerSettingRow("定时暂停", if (sleepMinutes == 0) "关闭" else "$sleepMinutes 分钟", NicoSymbol.History) { panel = PlayerPanel.Timer }
                        if (!isLive) PlayerSettingRow("播放顺序", if (player.repeatMode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停", NicoSymbol.Refresh) { panel = PlayerPanel.Repeat }
                        if (isLive) Text("直播弹幕读取与发送暂未接入。", style = MaterialTheme.typography.bodySmall)
                    }
                    PlayerPanel.Quality -> {
                        Text("自动选择实际可用码率，指定分辨率作为上限。", style = MaterialTheme.typography.bodySmall)
                        val heights = (source?.heights.orEmpty() + quality)
                            .filter { it > 0 && it < Int.MAX_VALUE }.distinct().sortedDescending()
                        (listOf(0) + heights).forEach { height ->
                            ListItem(headlineContent = { Text(if (height == 0) "自动画质" else "最高 ${height}p") },
                                trailingContent = { RadioButton(quality == height, null) },
                                modifier = Modifier.clickable { changeQuality(height); panel = null })
                        }
                    }
                    PlayerPanel.Danmaku -> {
                        if (commentError) {
                            Text("弹幕暂未加载成功，视频仍可继续播放", style = MaterialTheme.typography.bodySmall)
                            if (source?.comments != null) TextButton(onClick = { commentReload++ }) { Text("重试加载弹幕") }
                        }
                        DanmakuSettingsPanel(danmaku, onDanmakuChange)
                    }
                    PlayerPanel.Timer -> listOf(0, 15, 30, 60).forEach { minutes ->
                        ListItem(headlineContent = { Text(if (minutes == 0) "关闭" else "$minutes 分钟后暂停") },
                            trailingContent = { RadioButton(sleepMinutes == minutes, null) }, modifier = Modifier.clickable {
                                session.setSleepTimer(minutes)
                                panel = null
                            })
                    }
                    PlayerPanel.Repeat -> listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE).forEach { mode ->
                        ListItem(headlineContent = { Text(if (mode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停") },
                            trailingContent = { RadioButton(player.repeatMode == mode, null) },
                            modifier = Modifier.clickable { player.repeatMode = mode; preferences.edit().putInt("repeat_mode", mode).apply(); panel = null })
                    }
                    PlayerPanel.Speed -> Unit
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

}

private fun formatCommentPosition(positionMs: Long): String {
    val seconds = positionMs / 1000
    return "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
internal fun rememberPictureInPictureMode(): Boolean {
    val activity = LocalContext.current.activity() as? ComponentActivity
    var active by remember(activity) {
        mutableStateOf(activity?.isInPictureInPictureMode == true)
    }
    DisposableEffect(activity) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { active = it.isInPictureInPictureMode }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    return active
}


private enum class PlayerPanel(val label: String) {
    More("播放设置"), Speed("播放速度"), Quality("选择画质"), Danmaku("弹幕设置"), Timer("定时暂停"), Repeat("播放顺序"),
}

@Composable
private fun PlayerSettingRow(title: String, value: String, icon: NicoSymbol, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(value) },
        leadingContent = { NicoIcon(icon) }, modifier = Modifier.clickable(onClick = onClick))
}
