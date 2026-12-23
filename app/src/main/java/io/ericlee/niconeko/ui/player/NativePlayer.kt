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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.edit
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.ericlee.niconeko.data.comments.CommentNicoruException
import io.ericlee.niconeko.data.comments.CommentNicoruRepository
import io.ericlee.niconeko.data.comments.CommentRepository
import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.CommentPostRepository
import io.ericlee.niconeko.data.comments.MAX_VIDEO_COMMENTS
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.player.PlaybackSource
import io.ericlee.niconeko.data.player.PlaybackService
import io.ericlee.niconeko.data.player.PlaybackSession
import io.ericlee.niconeko.data.player.PlaybackQualityPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import io.ericlee.niconeko.ui.components.NicoIcon
import io.ericlee.niconeko.ui.components.NicoSymbol
import io.ericlee.niconeko.ui.translation.TranslationViewModel

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NativePlayer(videoId: String, onRetry: () -> Unit, modifier: Modifier = Modifier,
    sessionCookie: String? = null,
    onLogin: () -> Unit = {},
    onPlaybackMetadata: (PlaybackSource) -> Unit = {},
    onLiveEnded: () -> Unit = {},
    videoTitle: String = "",
    onBack: () -> Unit = {},
    onShare: (() -> Unit)? = null,
    fullscreen: Boolean, onToggleFullscreen: () -> Unit, onExitFullscreen: () -> Unit,
    onPortraitVideoChanged: (Boolean) -> Unit,
    danmaku: DanmakuSettings, onDanmakuChange: (DanmakuSettings) -> Unit,
    minimized: Boolean = false, onExpand: () -> Unit = {}, onCloseMini: () -> Unit = {},
    reloadToken: Int = 0,
    retainExistingSession: Boolean = false,
    playbackVideo: Video = Video(videoId, videoTitle, "", countsKnown = false),
    commentBridge: PlayerCommentBridge,
    translationModel: TranslationViewModel? = null) {
    val context = LocalContext.current
    var serviceBinder by remember(videoId, reloadToken) { mutableStateOf<PlaybackService.LocalBinder?>(null) }
    var session by remember(videoId, reloadToken) { mutableStateOf<PlaybackSession?>(null) }
    var connectionError by remember(videoId, reloadToken) { mutableStateOf(false) }
    val currentTitle by rememberUpdatedState(videoTitle)
    val currentPlaybackVideo by rememberUpdatedState(playbackVideo)
    DisposableEffect(videoId, reloadToken) {
        val appContext = context.applicationContext
        var disposed = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (!disposed) {
                    val localBinder = binder as? PlaybackService.LocalBinder
                    serviceBinder = localBinder
                    if (localBinder == null) {
                        session = null
                        connectionError = true
                    }
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                if (!disposed) {
                    serviceBinder = null
                    session = null
                    connectionError = true
                }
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
    LaunchedEffect(serviceBinder, videoId, sessionCookie, reloadToken, retainExistingSession) {
        val binder = serviceBinder ?: return@LaunchedEffect
        val nextSession = runCatching {
            binder.open(currentPlaybackVideo, sessionCookie, currentTitle, reloadToken, retainExistingSession)
        }.getOrNull()
        session = nextSession
        connectionError = nextSession == null
    }
    val currentSession = session
    val challengeController = remember(videoId, sessionCookie, reloadToken) { CommentChallengeController() }
    DisposableEffect(challengeController) { onDispose { challengeController.cancel() } }
    val commentPostRepository = remember(sessionCookie, challengeController) {
        CommentPostRepository(sessionCookie = { sessionCookie }, solveChallenge = challengeController::solve)
    }
    val commentNicoruRepository = remember(sessionCookie) {
        CommentNicoruRepository(sessionCookie = { sessionCookie })
    }
    if (currentSession == null) {
        SideEffect {
            commentBridge.actions = null
            commentBridge.state = PlayerCommentsState(loading = !connectionError,
                error = if (connectionError) "播放服务连接失败" else null)
        }
        Surface(modifier, color = if (minimized) Color.Black else MaterialTheme.colorScheme.surfaceContainerHigh) {
            if (minimized) Box(Modifier.fillMaxSize()) {
                IconButton(
                    onClick = onExpand,
                    modifier = Modifier.align(Alignment.TopStart).size(36.dp),
                ) {
                    NicoIcon(NicoSymbol.Arrow, "展开播放器", modifier = Modifier.size(18.dp), tint = Color.White)
                }
                IconButton(
                    onClick = onCloseMini,
                    modifier = Modifier.align(Alignment.TopEnd).size(36.dp),
                ) {
                    NicoIcon(NicoSymbol.Close, "关闭播放器", modifier = Modifier.size(18.dp), tint = Color.White)
                }
                if (connectionError) {
                    IconButton(
                        onClick = onRetry,
                        modifier = Modifier.align(Alignment.Center).size(44.dp),
                    ) {
                        NicoIcon(NicoSymbol.Refresh, "重新连接", modifier = Modifier.size(26.dp), tint = Color.White)
                    }
                } else {
                    CircularProgressIndicator(
                        Modifier.align(Alignment.Center).size(24.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                    )
                }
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
        NativePlayerContent(videoId, onRetry, modifier, videoTitle,
            onBack, onShare, fullscreen, onToggleFullscreen, onExitFullscreen,
            onPortraitVideoChanged, danmaku, onDanmakuChange,
            minimized, onExpand, onCloseMini, currentSession, commentPostRepository, commentNicoruRepository, !sessionCookie.isNullOrBlank(), onLogin, onPlaybackMetadata, onLiveEnded, commentBridge, challengeController, translationModel)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NativePlayerContent(videoId: String, onRetry: () -> Unit, modifier: Modifier = Modifier,
    videoTitle: String = "",
    onBack: () -> Unit = {},
    onShare: (() -> Unit)? = null,
    fullscreen: Boolean, onToggleFullscreen: () -> Unit, onExitFullscreen: () -> Unit,
    onPortraitVideoChanged: (Boolean) -> Unit,
    danmaku: DanmakuSettings, onDanmakuChange: (DanmakuSettings) -> Unit,
    minimized: Boolean = false, onExpand: () -> Unit = {}, onCloseMini: () -> Unit = {},
    session: PlaybackSession,
    commentPostRepository: CommentPostRepository,
    commentNicoruRepository: CommentNicoruRepository,
    authenticated: Boolean,
    onLogin: () -> Unit,
    onPlaybackMetadata: (PlaybackSource) -> Unit,
    onLiveEnded: () -> Unit,
    commentBridge: PlayerCommentBridge,
    challengeController: CommentChallengeController,
    translationModel: TranslationViewModel?) {
    val context = LocalContext.current
    val activity = context.activity()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val inPictureInPicture = rememberPictureInPictureMode()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val repository = session.repository
    val loadState by session.loadState.collectAsState()
    val challengeRequest by challengeController.request.collectAsState()
    val preferences = remember { context.getSharedPreferences("playback", Context.MODE_PRIVATE) }
    val qualityPreferences = remember(preferences) { PlaybackQualityPreferences(preferences) }
    val source = loadState.source
    val error = loadState.error
    var comments by remember(videoId) { mutableStateOf(emptyList<DanmakuComment>()) }
    var acknowledgedPosts by remember(videoId) { mutableStateOf(emptyList<DanmakuComment>()) }
    var commentError by remember(videoId) { mutableStateOf<String?>(null) }
    var commentsLoading by remember(videoId) { mutableStateOf(true) }
    var commentReload by remember(videoId) { mutableIntStateOf(0) }
    var nicoruBusyIds by remember(videoId) { mutableStateOf(emptySet<String>()) }
    val nicoruJobs = remember(videoId) { mutableMapOf<String, Job>() }
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var showCommentDialog by remember { mutableStateOf(false) }
    var composerFocused by remember { mutableStateOf(false) }
    var fit by remember { mutableStateOf(runCatching {
        PlayerVideoFit.valueOf(preferences.getString("video_fit", PlayerVideoFit.Contain.name).orEmpty())
    }.getOrDefault(PlayerVideoFit.Contain)) }
    var speed by remember(session) { mutableFloatStateOf(session.player.playbackParameters.speed) }
    var repeatMode by remember(session) { mutableIntStateOf(session.player.repeatMode) }
    var quality by remember(session) { mutableIntStateOf(
        session.player.trackSelectionParameters.maxVideoHeight.takeUnless { it == Int.MAX_VALUE } ?: 0) }
    val resumePosition = remember(videoId) { if (session.isLive) 0L else preferences.getLong(videoId, 0L).coerceAtLeast(0L) }
    val progress = remember(session, videoId) { PlayerProgressState(resumePosition) }
    var videoGeometry by remember { mutableStateOf(session.player.videoSize) }
    var playing by remember { mutableStateOf(session.player.isPlaying) }
    var playRequested by remember(session) { mutableStateOf(session.player.playWhenReady && session.player.playbackState != Player.STATE_ENDED) }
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
    val canResumeComments by rememberUpdatedState(!player.isReleased && !minimized && !inPictureInPicture &&
        error == null && lifecycleState.isAtLeast(Lifecycle.State.STARTED) &&
        player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED)
    val commentPlayback = remember(player, isLive) {
        if (isLive) null else CommentPlaybackController(
            playWhenReady = { !player.isReleased && player.playWhenReady },
            pause = { if (!player.isReleased) player.pause() },
            play = { if (!player.isReleased) player.play() },
            canResume = { canResumeComments && !player.isReleased &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE },
        )
    }
    DisposableEffect(commentPlayback) { onDispose { commentPlayback?.abandon() } }
    var previousSleepDeadline by remember(player) { mutableLongStateOf(0L) }
    LaunchedEffect(sleepTimer) {
        if (sleepTimer.minutes == 0 && previousSleepDeadline > 0L &&
            android.os.SystemClock.elapsedRealtime() >= previousSleepDeadline) commentPlayback?.abandon()
        previousSleepDeadline = sleepTimer.deadline
    }
    val liveComments by session.liveComments.collectAsState()
    val displayedComments = if (isLive) liveComments.comments else comments
    val displayedCommentError = if (isLive) liveComments.error else commentError
    val danmakuLayoutCache = remember(videoId) { DanmakuLayoutCache() }
    val metadataCallback by rememberUpdatedState(onPlaybackMetadata)
    val endedCallback by rememberUpdatedState(onLiveEnded)
    LaunchedEffect(source) {
        if (source != null) metadataCallback(source)
    }
    LaunchedEffect(isLive, loadState.ended) {
        if (isLive && loadState.ended) endedCallback()
    }

    fun liveMediaPosition(): Long {
        if (player.isReleased) return progress.position
        val offset = player.currentLiveOffset.takeIf { it != C.TIME_UNSET && it >= 0L } ?: 0L
        return liveDanmakuPosition(session.liveCommentPositionMs(), offset)
    }

    // One view stays attached for inline, fullscreen and PiP; detach it before releasing Media3.
    val playerView = remember(player) { PlayerView(context).apply { useController = false; this.player = player } }
    val interactionScope = rememberCoroutineScope()
    val currentPostTarget by rememberUpdatedState(source?.commentPostTarget)
    val sender = remember(session, commentPostRepository, translationModel) {
        CommentSendController(interactionScope, post = { body, timestamp, commands ->
            if (isLive) {
                session.postLiveComment(body, liveMediaPosition(), commands)
                null
            } else {
                val target = currentPostTarget ?: throw java.io.IOException("这个视频没有提供可发送的弹幕线程。")
                commentPostRepository.post(videoId, target, body, timestamp, commands)
            }
        }, onPosted = { comment ->
            acknowledgedPosts = (acknowledgedPosts + comment).distinctBy { it.id }.takeLast(200)
            comments = (listOf(comment) + comments).distinctBy { it.id }.take(MAX_VIDEO_COMMENTS).sortedBy { it.positionMs }
        }, translateToJapanese = translationModel?.let { model -> { text -> model.translateToJapanese(text) } })
    }
    val sendState by sender.state.collectAsState()
    val translationRevisionState = translationModel?.revision?.collectAsState()
    fun cancelFullscreenComment() {
        sender.cancel()
        challengeController.cancel()
        if (!isLive) commentPlayback?.finish()
        composerFocused = false
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    BackHandler(fullscreen && (sendState.open || composerFocused) && !showCommentDialog && challengeRequest == null && !minimized && !inPictureInPicture) {
        cancelFullscreenComment()
    }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var imeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible, fullscreen, composerFocused, sendState.open, sendState.busy, showCommentDialog, challengeRequest) {
        if (!fullscreen || showCommentDialog || challengeRequest != null) {
            imeWasVisible = false
            return@LaunchedEffect
        }
        if (imeVisible) {
            if (composerFocused || sendState.open) imeWasVisible = true
        } else if (imeWasVisible) {
            imeWasVisible = false
            if ((composerFocused || sendState.open) && !sendState.busy) {
                cancelFullscreenComment()
            }
        }
    }
    DisposableEffect(sender) {
        onDispose {
            sender.cancel()
            nicoruJobs.values.forEach { it.cancel() }
            nicoruJobs.clear()
        }
    }
    LaunchedEffect(source) {
        nicoruJobs.values.forEach { it.cancel() }
        nicoruJobs.clear()
        nicoruBusyIds = emptySet()
    }
    LaunchedEffect(source, minimized, inPictureInPicture) {
        commentPlayback?.abandon()
        challengeController.cancel()
        sender.cancel()
        showCommentDialog = false
        composerFocused = false
        focusManager.clearFocus()
    }
    LaunchedEffect(sendState.notice) {
        sendState.notice?.let {
            if (!isLive) commentPlayback?.finish()
            showCommentDialog = false
            composerFocused = false
            focusManager.clearFocus()
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            sender.clearNotice()
        }
    }
    val interaction = remember(player) {
        PlayerInteractionController(interactionScope,
            seek = { if (!player.isReleased) player.seekTo(it) },
            setSpeed = { if (!player.isReleased) player.setPlaybackSpeed(it) }, initialSpeed = speed, isLive = isLive)
    }
    LaunchedEffect(speed) { interaction.updateBaseSpeed(speed) }
    LaunchedEffect(showCommentDialog, composerFocused, sendState.busy, fullscreen) {
        interaction.setCommentEditing(showCommentDialog || composerFocused || (fullscreen && sendState.busy))
    }
    LaunchedEffect(fullscreen) {
        if (!fullscreen) {
            if (sender.state.value.open && !showCommentDialog) {
                sender.cancel()
                challengeController.cancel()
                if (!isLive) commentPlayback?.finish()
            }
            composerFocused = false
            focusManager.clearFocus()
        }
    }

    fun openComposer(dialog: Boolean) {
        if (!authenticated) {
            focusManager.clearFocus()
            onLogin()
            return
        }
        if (player.isReleased || error != null || player.playbackState == Player.STATE_IDLE) {
            focusManager.clearFocus()
            Toast.makeText(context, "播放尚未就绪", Toast.LENGTH_SHORT).show()
            return
        }
        if (!sender.state.value.open || (dialog && !fullscreen)) {
            if (!isLive) commentPlayback?.open()
            sender.open(if (isLive) liveMediaPosition() else player.currentPosition)
        }
        showCommentDialog = dialog
    }
    val currentOpenComposer by rememberUpdatedState<(Boolean) -> Unit>(::openComposer)
    val currentRefresh by rememberUpdatedState<() -> Unit>({
        if (isLive) session.retryLiveComments() else commentReload++
    })
    val currentSeek by rememberUpdatedState<(Long) -> Unit>({ position ->
        if (!player.isReleased && !isLive) {
            commentPlayback?.abandon()
            sender.cancel()
            showCommentDialog = false
            composerFocused = false
            focusManager.clearFocus()
            interaction.cancelScrub()
            val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            player.seekTo(if (duration == null) position.coerceAtLeast(0) else position.coerceIn(0, duration))
        }
    })
    val currentNicoruServer by rememberUpdatedState(
        (source?.comments?.get("server") as? JsonPrimitive)?.contentOrNull,
    )
    val currentNicoru by rememberUpdatedState<(DanmakuComment) -> Unit>({ targetComment ->
        if (!isLive) {
            if (!authenticated) {
                onLogin()
            } else if (targetComment.nicoruId != null) {
                Toast.makeText(context, "已经点过微笑了", Toast.LENGTH_SHORT).show()
            } else if (targetComment.id !in nicoruBusyIds) {
                val server = currentNicoruServer
                if (server.isNullOrBlank()) {
                    Toast.makeText(context, "评论服务尚未就绪", Toast.LENGTH_SHORT).show()
                } else {
                    nicoruBusyIds = nicoruBusyIds + targetComment.id
                    val job = interactionScope.launch {
                        try {
                            val result = commentNicoruRepository.nicoru(videoId, server, targetComment)
                            comments = comments.map { item ->
                                if (item.id == targetComment.id) item.copy(nicoruId = result.nicoruId, nicoruCount = result.nicoruCount)
                                else item
                            }
                            acknowledgedPosts = acknowledgedPosts.map { item ->
                                if (item.id == targetComment.id) item.copy(nicoruId = result.nicoruId, nicoruCount = result.nicoruCount)
                                else item
                            }
                            Toast.makeText(context, "已微笑", Toast.LENGTH_SHORT).show()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: CommentNicoruException) {
                            Toast.makeText(context, error.message ?: "微笑操作失败", Toast.LENGTH_SHORT).show()
                            if (error.requiresLogin) onLogin()
                        } catch (_: Exception) {
                            Toast.makeText(context, "微笑操作失败，请稍后重试", Toast.LENGTH_SHORT).show()
                        } finally {
                            nicoruBusyIds = nicoruBusyIds - targetComment.id
                            nicoruJobs.remove(targetComment.id)
                        }
                    }
                    nicoruJobs[targetComment.id] = job
                }
            }
        }
    })
    DisposableEffect(session, commentBridge) {
        val actions = PlayerCommentActions(
            openComposer = { currentOpenComposer(true) },
            refresh = { currentRefresh() },
            seek = if (isLive) null else { position -> currentSeek(position) },
            nicoru = if (isLive) null else { comment -> currentNicoru(comment) },
        )
        commentBridge.actions = actions
        onDispose { if (commentBridge.actions === actions) commentBridge.actions = null }
    }
    val nextCommentsLoading = if (source == null) error == null else if (isLive) liveComments.loading else commentsLoading
    val nextCommentError = displayedCommentError ?: error?.takeIf { source == null }
    LaunchedEffect(commentBridge, displayedComments, nextCommentsLoading, nextCommentError, nicoruBusyIds) {
        commentBridge.state = PlayerCommentsState(displayedComments, nextCommentsLoading, nextCommentError, nicoruBusyIds)
    }

    fun savePosition() { session.savePosition() }

    LaunchedEffect(source, commentReload) {
        val metadata = source?.takeUnless { isLive } ?: return@LaunchedEffect
        commentError = null
        commentsLoading = true
        try {
            val fetched = metadata.comments?.let { CommentRepository(repository.client).load(it) }.orEmpty()
            comments = (acknowledgedPosts + fetched).distinctBy { it.id }.take(MAX_VIDEO_COMMENTS).sortedBy { it.positionMs }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { commentError = (failure as? java.io.IOException)?.message ?: "评论加载失败" }
        finally { commentsLoading = false }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playRequested = playWhenReady && player.playbackState != Player.STATE_ENDED
                if (!isLive) commentPlayback?.onPlayWhenReadyChanged(playWhenReady)
            }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                playRequested = player.playWhenReady && state != Player.STATE_ENDED
                if (!isLive) {
                    progress.duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
                    progress.position = player.currentPosition.coerceAtLeast(0)
                    progress.bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
                }
                if (state == Player.STATE_ENDED) {
                    commentPlayback?.abandon()
                    interaction.onPlaybackEnded()
                }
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
            override fun onRepeatModeChanged(newRepeatMode: Int) { repeatMode = newRepeatMode }
            override fun onPlayerError(failure: PlaybackException) {
                commentPlayback?.abandon()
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
    val currentInPictureInPicture by rememberUpdatedState(inPictureInPicture)
    DisposableEffect(player, lifecycle, sender, isLive) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                commentPlayback?.abandon()
                challengeController.cancel()
                sender.cancel()
                showCommentDialog = false
                composerFocused = false
                focusManager.clearFocus()
                interaction.setCommentEditing(false)
            }
            if (player.isReleased) return@LifecycleEventObserver
            if (event == Lifecycle.Event.ON_STOP) {
                savePosition()
                interaction.endBoost()
                interaction.cancelScrub()
                if (shouldDisableVideoTrackInBackground(isLive = isLive, inPictureInPicture = currentInPictureInPicture)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                        .build()
                }
            } else if (event == Lifecycle.Event.ON_START) {
                if (player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                        .build()
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val uiActive = shouldRunPlayerUiUpdates(
        isForegroundStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED),
        inPictureInPicture = inPictureInPicture,
    )
    LaunchedEffect(player, progress, isLive, playing, buffering, minimized, inPictureInPicture, uiActive) {
        if (!uiActive) return@LaunchedEffect
        val pollIntervalMs = if (minimized || inPictureInPicture) 350L else 150L
        while (!player.isReleased) {
            if (isLive) progress.position = liveMediaPosition()
            else {
                progress.position = player.currentPosition.coerceAtLeast(0)
                progress.bufferedPosition = player.bufferedPosition.coerceAtLeast(0)
                progress.duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
            }
            if (!playing && !buffering) break
            delay(pollIntervalMs)
        }
    }
    LaunchedEffect(minimized, inPictureInPicture) {
        if (minimized || inPictureInPicture) {
            panel = null
            interaction.endBoost()
            interaction.cancelScrub()
            interaction.setLocked(false)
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
        .setAspectRatio(android.util.Rational(pictureInPictureNumerator(videoGeometry.width, videoGeometry.height, videoGeometry.pixelWidthHeightRatio), 10_000))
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
        commentPlayback?.abandon()
        challengeController.cancel()
        sender.cancel()
        showCommentDialog = false
        composerFocused = false
        focusManager.clearFocus()
        interaction.setCommentEditing(false)
        interaction.endBoost()
        interaction.cancelScrub()
        if (fullscreen) videoBounds = null
        onExitFullscreen()
        requestPictureInPicture = true
    }
    fun changeSpeed(value: Float) {
        speed = value
        interaction.updateBaseSpeed(value)
        preferences.edit { putFloat("speed", value) }
    }
    fun changeQuality(height: Int) {
        qualityPreferences.height = height
        quality = height
        if (!player.isReleased) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(Int.MAX_VALUE, if (height == 0) Int.MAX_VALUE else height).build()
        }
    }

    PlayerSurface(
        player = player, playerView = playerView, interaction = interaction,
        progress = progress, playing = playing, playRequested = playRequested, videoSize = videoGeometry,
        buffering = (buffering || loadState.reconnecting) && error == null,
        error = error, comments = displayedComments,
        danmaku = danmaku, speed = speed, fullscreen = fullscreen, inPictureInPicture = inPictureInPicture,
        title = videoTitle, fit = fit, window = activity?.window, onRetry = onRetry,
        onToggleFullscreen = onToggleFullscreen,
        onOpenSettings = { panel = PlayerPanel.More },
        onOpenDanmakuSettings = { panel = PlayerPanel.Danmaku },
        onOpenSpeed = { panel = PlayerPanel.Speed },
        onToggleDanmaku = { onDanmakuChange(danmaku.copy(enabled = !danmaku.enabled)) },
        onBack = onBack,
        onPictureInPicture = if (supportsPictureInPicture) ({ enterPictureInPicture() }) else null,
        onShare = if (isLive) onShare else null,
        onVideoBounds = { if (!fullscreen) videoBounds = it }, modifier = modifier,
        minimized = minimized, onExpand = onExpand, onCloseMini = onCloseMini,
        isLive = isLive,
        commentState = sendState,
        onCommentBodyChange = { body ->
            if (!sender.state.value.open) openComposer(false)
            sender.edit(body)
        },
        onSendComment = {
            if (!sender.state.value.open) openComposer(false)
            sender.send(translateBeforeSend = danmaku.translateOutgoingToJapanese)
        },
        onOpenCommentCommands = { openComposer(true) },
        onCommentFocusChanged = { focused ->
            if (focused) openComposer(false)
            else if (!showCommentDialog && !sender.state.value.busy) {
                sender.cancel()
                if (!isLive) commentPlayback?.finish()
            }
            composerFocused = focused && sender.state.value.open
        },
        onCancelComment = ::cancelFullscreenComment,
        commentPositionProvider = if (isLive) ({ if (player.isReleased) progress.position else liveMediaPosition() }) else null,
        translateCommentText = translationModel?.let { it::peekCached },
        translationRevisionProvider = { translationRevisionState?.value ?: 0L },
        onRequestCommentTranslationBatch = translationModel?.let { model -> model::updateDanmakuBatch },
        danmakuLayoutCache = danmakuLayoutCache,
        uiActive = uiActive,
    )
    if (showCommentDialog && sendState.open && challengeRequest == null && !minimized && !inPictureInPicture) {
        PlayerCommentDialog(
            body = sendState.body, commands = sendState.commands, sending = sendState.sending,
            error = sendState.error, isLive = isLive, onBodyChange = sender::edit,
            onCommandsChange = sender::editCommands,
            onSend = { sender.send(translateBeforeSend = danmaku.translateOutgoingToJapanese) },
            onDismiss = {
                sender.cancel()
                challengeController.cancel()
                showCommentDialog = false
                if (!isLive) commentPlayback?.finish()
            },
            translating = sendState.translating,
            originalBody = sendState.originalBody,
            alreadyTranslated = sendState.body.isNotBlank() && sendState.body == sendState.translatedSource,
            translateBeforeSend = danmaku.translateOutgoingToJapanese,
            onTranslateToJapanese = translationModel?.let { { sender.translateDraftToJapanese() } },
            onRestoreOriginal = sender::restoreOriginalBody,
        )
    }
    if (!minimized && !inPictureInPicture) CommentChallengeDialog(challengeController)
    PlayerSettingsPanels(
        panel = panel,
        isLive = isLive,
        minimized = minimized,
        inPictureInPicture = inPictureInPicture,
        speed = speed,
        quality = quality,
        availableHeights = source?.heights.orEmpty(),
        fit = fit,
        danmaku = danmaku,
        sleepMinutes = sleepMinutes,
        repeatMode = repeatMode,
        displayedCommentError = displayedCommentError,
        onSelectPanel = { panel = it },
        onChangeSpeed = ::changeSpeed,
        onChangeQuality = ::changeQuality,
        onChangeFit = { value ->
            fit = value
            preferences.edit { putString("video_fit", value.name) }
        },
        onDanmakuChange = onDanmakuChange,
        onRefreshComments = { currentRefresh() },
        onSetSleepTimer = session::setSleepTimer,
        onChangeRepeatMode = { mode ->
            repeatMode = mode
            if (!player.isReleased) player.repeatMode = mode
            preferences.edit { putInt("repeat_mode", mode) }
        },
    )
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
