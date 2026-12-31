package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.player.VideoDetails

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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import io.ericlee.niconeko.ui.translation.TranslationViewModel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NativePlayer(videoId: String, onRetry: () -> Unit, modifier: Modifier = Modifier,
    sessionCookie: String? = null,
    onLogin: () -> Unit = {},
    onVideoMetadata: (VideoDetails) -> Unit = {},
    onLiveMetadata: (String, String, String, Creator?) -> Unit = { _, _, _, _ -> },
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
                if (!disposed) {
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
            minimized, onExpand, onCloseMini, currentSession, commentPostRepository, commentNicoruRepository, !sessionCookie.isNullOrBlank(), onLogin, onVideoMetadata, onLiveMetadata, onLiveEnded, commentBridge, challengeController, translationModel)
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
    onVideoMetadata: (VideoDetails) -> Unit,
    onLiveMetadata: (String, String, String, Creator?) -> Unit,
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
    val videoDetails by session.videoDetails.collectAsState()
    val videoMetadataCallback by rememberUpdatedState(onVideoMetadata)
    LaunchedEffect(videoDetails) { videoDetails?.let { videoMetadataCallback(it) } }
    val metadataCallback by rememberUpdatedState(onLiveMetadata)
    val endedCallback by rememberUpdatedState(onLiveEnded)
    LaunchedEffect(source) {
        if (isLive && source != null) metadataCallback(source.title.orEmpty(), source.description.orEmpty(),
            source.providerName.orEmpty(), source.creator)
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
    val commentInput = remember(sender) { TextFieldState() }
    LaunchedEffect(sender) {
        // Observe the sender directly so a delayed recomposition cannot overwrite newer keystrokes.
        var synced = commentInput.text.toString()
        launch {
            snapshotFlow { commentInput.text.toString() }.collect { text ->
                if (text != synced) {
                    synced = text
                    sender.edit(text)
                }
            }
        }
        sender.state.collect { state ->
            if (state.body != synced) {
                synced = state.body
                if (commentInput.text.toString() != synced) commentInput.setTextAndPlaceCursorAtEnd(synced)
            }
        }
    }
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
    LaunchedEffect(player, progress, isLive, playing, buffering, minimized, inPictureInPicture) {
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
        commentInput = commentInput,
        onSendComment = {
            if (!sender.state.value.open) openComposer(false)
            sender.edit(commentInput.text.toString())
            sender.send(translateBeforeSend = danmaku.translateOutgoingToJapanese)
        },
        onOpenCommentCommands = {
            sender.edit(commentInput.text.toString())
            openComposer(true)
        },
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
    if (!isLive && !minimized && !inPictureInPicture && panel == PlayerPanel.Speed) AlertDialog(onDismissRequest = { panel = null },
        title = { Text("播放速度") }, text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..8).map { it * 0.25f }.forEach { value ->
                    FilterChip(speed == value, { changeSpeed(value); panel = null },
                        label = { Text("${String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')}×") })
                }
            }
        }, confirmButton = { TextButton(onClick = { changeSpeed(1f); panel = null }) { Text("默认速度") } },
        dismissButton = { TextButton(onClick = { panel = null }) { Text("取消") } })
    else panel?.takeUnless { minimized || inPictureInPicture }?.let { currentPanel ->
        ModalBottomSheet(onDismissRequest = { panel = null },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(currentPanel.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { panel = null }) { Text("完成") }
                }
                when (currentPanel) {
                    PlayerPanel.More -> {
                        val total = if (!isLive) 5 else 4
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            PlayerSettingRow(0, total, "选择画质", if (quality == 0) "自动" else "最高 ${quality}p", NicoSymbol.Tv) { panel = PlayerPanel.Quality }
                            PlayerSettingRow(1, total, "画面比例", fit.label, NicoSymbol.Tune) { panel = PlayerPanel.Fit }
                            PlayerSettingRow(2, total, "弹幕设置", if (danmaku.enabled) "已开启" else "已关闭", NicoSymbol.Comment) { panel = PlayerPanel.Danmaku }
                            PlayerSettingRow(3, total, "定时暂停", if (sleepMinutes == 0) "关闭" else "$sleepMinutes 分钟", NicoSymbol.WatchLater) { panel = PlayerPanel.Timer }
                            if (!isLive) PlayerSettingRow(4, total, "播放顺序", if (repeatMode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停", NicoSymbol.Refresh) { panel = PlayerPanel.Repeat }
                        }
                    }
                    PlayerPanel.Quality -> {
                        val heights = (source?.heights.orEmpty() + quality)
                            .filter { it > 0 && it < Int.MAX_VALUE }.distinct().sortedDescending()
                        val options = listOf(0) + heights
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            options.forEachIndexed { index, height ->
                                PlayerOptionRow(
                                    index = index,
                                    count = options.size,
                                    label = if (height == 0) "自动画质" else "最高 ${height}p",
                                    selected = quality == height,
                                    onClick = { changeQuality(height); panel = null },
                                )
                            }
                        }
                    }
                    PlayerPanel.Fit -> {
                        val entries = PlayerVideoFit.entries
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            entries.forEachIndexed { index, value ->
                                PlayerOptionRow(
                                    index = index,
                                    count = entries.size,
                                    label = value.label,
                                    selected = fit == value,
                                    onClick = {
                                        fit = value
                                        preferences.edit { putString("video_fit", value.name) }
                                        panel = null
                                    },
                                )
                            }
                        }
                    }
                    PlayerPanel.Danmaku -> {
                        displayedCommentError?.let { message ->
                            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { currentRefresh() }) { Text("重试") }
                        }
                        DanmakuSettingsPanel(danmaku, onDanmakuChange)
                    }
                    PlayerPanel.Timer -> {
                        val timers = listOf(0, 15, 30, 60)
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            timers.forEachIndexed { index, minutes ->
                                PlayerOptionRow(
                                    index = index,
                                    count = timers.size,
                                    label = if (minutes == 0) "关闭" else "$minutes 分钟后暂停",
                                    selected = sleepMinutes == minutes,
                                    onClick = {
                                        session.setSleepTimer(minutes)
                                        panel = null
                                    },
                                )
                            }
                        }
                    }
                    PlayerPanel.Repeat -> {
                        val modes = listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE)
                        io.ericlee.niconeko.ui.components.SegmentedCardGroup {
                            modes.forEachIndexed { index, mode ->
                                PlayerOptionRow(
                                    index = index,
                                    count = modes.size,
                                    label = if (mode == Player.REPEAT_MODE_ONE) "单曲循环" else "播完暂停",
                                    selected = repeatMode == mode,
                                    onClick = {
                                        repeatMode = mode
                                        if (!player.isReleased) player.repeatMode = mode
                                        preferences.edit { putInt("repeat_mode", mode) }
                                        panel = null
                                    },
                                )
                            }
                        }
                    }
                    PlayerPanel.Speed -> Unit
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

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
    More("播放设置"), Speed("播放速度"), Quality("选择画质"), Fit("画面比例"), Danmaku("弹幕设置"), Timer("定时暂停"), Repeat("播放顺序"),
}

@Composable
private fun PlayerSettingRow(index: Int, count: Int, title: String, value: String, icon: NicoSymbol, onClick: () -> Unit) {
    io.ericlee.niconeko.ui.components.SegmentedCardItem(
        index = index,
        count = count,
        onClick = onClick,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    NicoIcon(icon, modifier = Modifier.size(18.dp))
                }
            }
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlayerOptionRow(index: Int, count: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    io.ericlee.niconeko.ui.components.SegmentedCardItem(
        index = index,
        count = count,
        onClick = onClick,
        containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            RadioButton(selected = selected, onClick = null)
        }
    }
}
