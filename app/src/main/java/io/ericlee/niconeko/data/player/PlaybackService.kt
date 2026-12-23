package io.ericlee.niconeko.data.player

import android.app.PendingIntent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.DefaultMediaNotificationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.ericlee.niconeko.MainActivity
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.comments.LiveCommentsState
import io.ericlee.niconeko.data.comments.LiveCommentException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.IOException
import javax.crypto.BadPaddingException
import javax.net.ssl.SSLException

/** Owns the engine and its temporary HLS cookie jar independently of the activity. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var authorizing = false
    private val playbackSlot = PlaybackSessionSlot<PlaybackSession> { session ->
        mediaSession?.let { removeSession(it); it.release() }
        mediaSession = null
        session.close()
        authorizing = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
        mutableCurrentVideo.value = null
    }
    private val playback get() = playbackSlot.value
    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        internal fun open(video: Video, cookie: String?, title: String, reloadToken: Int, retainExistingSession: Boolean): PlaybackSession =
            openPlayback(video, cookie, title, reloadToken, retainExistingSession)
    }

    override fun onCreate() {
        super.onCreate()
        active = this
    }

    override fun onBind(intent: Intent?): IBinder? {
        val mediaBinder = super.onBind(intent)
        return if (intent?.action == ACTION_LOCAL_BIND) binder else mediaBinder
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession.takeIf { controllerInfo.packageName == packageName || controllerInfo.isTrusted }

    private fun openPlayback(video: Video, cookie: String?, title: String, reloadToken: Int, retainExistingSession: Boolean): PlaybackSession {
        val continuePlaying = playback?.takeIf { it.videoId == video.id }?.player?.playWhenReady ?: true
        return playbackSlot.obtain(PlaybackRequest(video.id, cookie, reloadToken), retainExistingSession) {
            // Start while the UI is bound; MediaSessionService promotes itself when playback begins.
            startService(Intent(this, PlaybackService::class.java))
            val next = PlaybackSession(this, video, cookie, title, reloadToken, continuePlaying,
                onAuthorizationStarted = { authorizing = true },
                onVideoUpdated = { updated ->
                    if (playback?.videoId == updated.id) mutableCurrentVideo.value = updated
                }) {
                authorizing = false
                if (!it) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    getSystemService(NotificationManager::class.java).cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
                }
            }
            try {
                mediaSession = MediaSession.Builder(this, next.player)
                    .setCallback(object : MediaSession.Callback {
                        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                            val result = super.onConnect(session, controller)
                            if (!next.isLive || !result.isAccepted) return result
                            val commands = result.availablePlayerCommands.buildUpon().removeAll(
                                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
                                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
                                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                                Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SET_SPEED_AND_PITCH,
                                Player.COMMAND_SET_REPEAT_MODE,
                            ).build()
                            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                                .setAvailableSessionCommands(result.availableSessionCommands)
                                .setAvailablePlayerCommands(commands).build()
                        }
                    })
                    .setSessionActivity(PendingIntent.getActivity(this, 0,
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                    .build().also(::addSession)
                mutableCurrentVideo.value = video
                startAuthorizationNotification(title, checkNotNull(mediaSession))
                next.prepare()
                next
            } catch (failure: Exception) {
                mediaSession?.let { removeSession(it); it.release() }
                mediaSession = null
                next.close()
                authorizing = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java).cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
                mutableCurrentVideo.value = null
                throw failure
            }
        }.also { it.updateTitle(title) }
    }

    // Establish foreground status while the activity is visible, before slow authorization returns.
    // This also makes audio focus available on Android 15+ when the user locks the screen meanwhile.
    private fun startAuthorizationNotification(title: String, session: MediaSession) {
        authorizing = true
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "视频播放", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText("正在连接播放服务")
            .setContentIntent(session.sessionActivity)
            .setStyle(Notification.MediaStyle().setMediaSession(session.platformToken))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, notification)
    }

    override fun onUpdateNotificationAsync(session: MediaSession, startInForegroundRequired: Boolean): ListenableFuture<Void?> =
        if (authorizing) Futures.immediateVoidFuture()
        else super.onUpdateNotificationAsync(session, startInForegroundRequired)

    private fun closePlayback() { playbackSlot.clear() }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away keeps ongoing audio; paused/finished playback releases everything.
        if ((!authorizing && !isPlaybackOngoing) || playback?.player?.playWhenReady != true ||
            playback?.player?.playbackState == Player.STATE_ENDED || playback?.loadState?.value?.error != null) {
            closePlayback()
            stopSelf()
        }
    }

    override fun onDestroy() {
        closePlayback()
        if (active === this) active = null
        super.onDestroy()
    }

    companion object {
        internal const val ACTION_LOCAL_BIND = "io.ericlee.niconeko.BIND_PLAYBACK"
        private var active: PlaybackService? = null
        private val mutableCurrentVideo = MutableStateFlow<Video?>(null)
        val currentVideo = mutableCurrentVideo.asStateFlow()

        fun currentReloadToken(videoId: String): Int = active?.playback?.takeIf { it.videoId == videoId }?.reloadToken ?: 0

        /** Explicit mini-player close. Must be called from the main thread. */
        fun stopPlayback(context: Context) {
            active?.closePlayback()
            context.applicationContext.stopService(Intent(context.applicationContext, PlaybackService::class.java))
        }
    }
}

internal data class PlaybackLoadState(val source: PlaybackSource? = null, val error: String? = null,
    val reconnecting: Boolean = false, val ended: Boolean = false)
internal data class PlaybackSleepTimer(val minutes: Int = 0, val deadline: Long = 0)

@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackSession(
    context: Context,
    video: Video,
    private val cookie: String?,
    title: String,
    val reloadToken: Int,
    initialPlayWhenReady: Boolean = true,
    private val onAuthorizationStarted: () -> Unit = {},
    private val onVideoUpdated: (Video) -> Unit = {},
    private val onAuthorizationFinished: (Boolean) -> Unit = {},
) {
    private var currentVideo = video
    val videoId = video.id
    val isLive = video.isLive
    private var liveRepository = if (isLive) LivePlaybackRepository(sessionCookie = cookie) else null
    var repository: PlaybackRepository = liveRepository?.let(::LivePlaybackAdapter) ?: GuestPlaybackRepository(sessionCookie = cookie)
        private set
    private val preferences = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val positionStore = PlaybackPositionStore(preferences)
    private var lastQueuedPositionMs: Long = Long.MIN_VALUE
    private var lastSaveElapsedMs: Long = 0L
    private val vodRecovery = if (!isLive) VodPlaybackRecovery(SystemClock::elapsedRealtime) else null
    private var vodRecoverJob: Job? = null
    private var vodRecoverySeekPositionMs: Long? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableLoadState = MutableStateFlow(PlaybackLoadState())
    val loadState = mutableLoadState.asStateFlow()
    private val mutableTimer = MutableStateFlow(PlaybackSleepTimer())
    val timer = mutableTimer.asStateFlow()
    private var timerJob: Job? = null
    private var currentTitle = title
    private var closed = false
    private var prepared = false
    private var attemptedLiveSeat = false
    private var liveStateJob: Job? = null
    private var liveCommentsJob: Job? = null
    private val mutableLiveComments = MutableStateFlow(LiveCommentsState(loading = isLive))
    val liveComments = mutableLiveComments.asStateFlow()
    private var installedLiveUrl: String? = null
    private val liveResyncGuard = LiveEdgeResyncGuard(SystemClock::elapsedRealtime)
    private val liveDecoderRecoverGuard = LiveEdgeResyncGuard(SystemClock::elapsedRealtime)
    private val liveRecovery = if (isLive) LivePlaybackRecovery(scope, SystemClock::elapsedRealtime,
        connect = ::connectLive,
        onConnecting = { connecting ->
            if (!closed) {
                if (connecting) {
                    onAuthorizationStarted()
                    if (attemptedLiveSeat) retireLiveSeat()
                    mutableLoadState.value = mutableLoadState.value.copy(error = null, reconnecting = true, ended = false)
                } else {
                    mutableLoadState.value = mutableLoadState.value.copy(reconnecting = false, ended = false)
                    onAuthorizationFinished(true)
                }
            }
        },
        onFailure = { failure, exhausted ->
            if (!closed) {
                retireLiveSeat()
                player.pause()
                mutableLoadState.value = mutableLoadState.value.copy(
                    error = if (exhausted) "自动恢复未成功。${failure.message}" else failure.message,
                    reconnecting = false,
                    ended = failure.ended)
                onAuthorizationFinished(false)
            }
        }) else null
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            if (isLive) LivePlaybackConfig.MIN_BUFFER_MS else 15_000,
            if (isLive) LivePlaybackConfig.MAX_BUFFER_MS else 50_000,
            if (isLive) LivePlaybackConfig.BUFFER_FOR_PLAYBACK_MS else 1_000,
            if (isLive) LivePlaybackConfig.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS else 2_000,
        )
        .setBackBuffer(if (isLive) 0 else 15_000, !isLive)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()
    private val trackSelector = if (isLive) {
        DefaultTrackSelector(
            context.applicationContext,
            AdaptiveTrackSelection.Factory(
                LivePlaybackConfig.ABR_MIN_DURATION_FOR_QUALITY_INCREASE_MS,
                LivePlaybackConfig.ABR_MAX_DURATION_FOR_QUALITY_DECREASE_MS,
                LivePlaybackConfig.ABR_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS,
                LivePlaybackConfig.ABR_BANDWIDTH_FRACTION,
            ),
        )
    } else {
        DefaultTrackSelector(context.applicationContext)
    }
    private val renderersFactory = DefaultRenderersFactory(context.applicationContext)
        .setEnableDecoderFallback(true)
    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext, renderersFactory)
        .setLoadControl(loadControl)
        .setTrackSelector(trackSelector)
        .apply { if (isLive) setLivePlaybackSpeedControl(LivePlaybackConfig.livePlaybackSpeedControl()) }
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setPlaybackSpeed(if (isLive) 1f else preferences.getFloat("speed", 1f).coerceIn(0.25f, 2f))
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setMaxVideoSize(Int.MAX_VALUE, PlaybackQualityPreferences(preferences).maxVideoHeight).build()
            repeatMode = if (!isLive && preferences.getInt("repeat_mode", Player.REPEAT_MODE_OFF) == Player.REPEAT_MODE_ONE)
                Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            playWhenReady = initialPlayWhenReady
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    liveRecovery?.onPlayingChanged(isPlaying)
                    vodRecovery?.onPlayingChanged(isPlaying)
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (closed) return
                    if (isLive && error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                        !mutableLoadState.value.reconnecting && liveResyncGuard.tryConsume()) {
                        seekToDefaultPosition()
                        prepare()
                        return
                    }
                    if (isLive && isTransientLiveDecoderError(error.errorCode) &&
                        !mutableLoadState.value.reconnecting && liveDecoderRecoverGuard.tryConsume()) {
                        seekToDefaultPosition()
                        prepare()
                        return
                    }
                    val failure = liveMediaFailure(error)
                    if (isLive) {
                        if (!mutableLoadState.value.reconnecting) liveRecovery?.recover(failure)
                    } else if (!mutableLoadState.value.reconnecting && vodRecovery?.shouldRecover(failure) == true &&
                        vodRecovery.tryConsumeAttempt()) {
                        recoverVodPlayback()
                    } else {
                        mutableLoadState.value = mutableLoadState.value.copy(error = failure.message, reconnecting = false)
                    }
                }
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (!isLive && vodRecoverJob?.isActive == true && reason == Player.DISCONTINUITY_REASON_SEEK) {
                        vodRecoverySeekPositionMs = newPosition.positionMs.coerceAtLeast(0L)
                    }
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { savePosition() }
                override fun onPlaybackStateChanged(playbackState: Int) { savePosition() }
            })
        }

    fun prepare() {
        if (closed || prepared) return
        prepared = true
        if (isLive) liveRecovery?.start() else scope.launch {
            try {
                val source = repository.resolve(videoId)
                ensureActive()
                applyResolvedMetadata(source)
                mutableLoadState.value = PlaybackLoadState(source)
                val resumePositionMs = withContext(Dispatchers.IO) { positionStore.get(videoId) }
                val mediaSource = HlsMediaSource.Factory(mediaDataSourceFactory(repository.client))
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem(source))
                player.setMediaSource(mediaSource, resumePositionMs)
                // Preserve pause commands issued while authorization was still loading.
                onAuthorizationFinished(true)
                player.prepare()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onAuthorizationFinished(false)
                mutableLoadState.value = PlaybackLoadState(error = if (failure is PlaybackUnavailable || failure is LivePlaybackException) failure.message
                    else "无法连接播放服务，请检查网络后重试")
            }
        }
        if (!isLive) scope.launch {
            while (true) {
                delay(5_000)
                if (player.isPlaying) savePosition(force = false)
            }
        }
    }

    /** Silently re-authorizes an expired VOD HLS session and resumes from the last playback position. */
    private fun recoverVodPlayback() {
        if (closed || isLive) return
        val capturedPos = player.currentPosition.coerceAtLeast(0L)
        vodRecoverySeekPositionMs = null
        vodRecoverJob?.cancel()
        mutableLoadState.value = mutableLoadState.value.copy(error = null, reconnecting = true)
        onAuthorizationStarted()
        vodRecoverJob = scope.launch {
            val storedPos = if (capturedPos > 0L) 0L else withContext(Dispatchers.IO) { positionStore.get(videoId) }
            val previousRepository = repository
            val nextRepository = GuestPlaybackRepository(sessionCookie = cookie)
            try {
                val source = nextRepository.resolve(videoId)
                ensureActive()
                if (closed) {
                    nextRepository.close()
                    return@launch
                }
                repository = nextRepository
                previousRepository.close()
                applyResolvedMetadata(source)
                mutableLoadState.value = PlaybackLoadState(source = source, error = null, reconnecting = false)
                val resumeState = resolveVodRecoveryResumeState(
                    capturedPositionMs = capturedPos,
                    storedPositionMs = storedPos,
                    latestPositionMs = player.currentPosition.coerceAtLeast(0L),
                    seekedPositionMs = vodRecoverySeekPositionMs,
                    latestPlayWhenReady = player.playWhenReady,
                )
                vodRecoverySeekPositionMs = null
                val mediaSource = HlsMediaSource.Factory(mediaDataSourceFactory(nextRepository.client))
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem(source))
                player.setMediaSource(mediaSource, resumeState.resumePositionMs)
                player.playWhenReady = resumeState.shouldPlay
                onAuthorizationFinished(true)
                player.prepare()
            } catch (cancelled: CancellationException) {
                vodRecoverySeekPositionMs = null
                nextRepository.close()
                throw cancelled
            } catch (failure: Exception) {
                vodRecoverySeekPositionMs = null
                nextRepository.close()
                onAuthorizationFinished(false)
                mutableLoadState.value = mutableLoadState.value.copy(
                    error = if (failure is PlaybackUnavailable || failure is LivePlaybackException) failure.message
                    else "播放授权已过期且自动刷新失败，请点击重试。",
                    reconnecting = false,
                )
            }
        }
    }

    private suspend fun connectLive(generation: Long) {
        val recovery = liveRecovery ?: throw CancellationException()
        if (closed || !recovery.isCurrent(generation)) throw CancellationException()
        if (attemptedLiveSeat) retireLiveSeat()
        attemptedLiveSeat = true
        val live = liveRepository ?: LivePlaybackRepository(sessionCookie = cookie).also { liveRepository = it }
        repository = LivePlaybackAdapter(live)
        liveCommentsJob?.cancel()
        liveCommentsJob = scope.launch {
            live.comments.collect { next ->
                if (!closed && liveRepository === live && recovery.isCurrent(generation)) mutableLiveComments.value = next
            }
        }
        try {
            val resolved = live.resolve(videoId)
            scope.ensureActive()
            if (closed || !recovery.isCurrent(generation) || liveRepository !== live) throw CancellationException()
            val state = live.state.value
            state.failure?.let { throw it }
            if (state.ended || state.closed || state.error != null) {
                throw LivePlaybackException(state.error ?: "直播已结束或连接已关闭。", ended = state.ended)
            }
            installLiveSource(live, state.source ?: resolved)
            liveStateJob = scope.launch {
                // Let the connection task finish before a terminal state requests another attempt.
                yield()
                live.state.collect { next ->
                    if (closed || liveRepository !== live || !recovery.isCurrent(generation)) return@collect
                    if (next.failure != null || next.ended || next.error != null || next.closed) {
                        recovery.recover(next.failure ?: LivePlaybackException(
                            next.error ?: if (next.ended) "直播已结束。" else "直播连接已关闭。", ended = next.ended))
                    } else next.source?.let { updated ->
                        try { installLiveSource(live, updated) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { recovery.recover(LivePlaybackException("直播更新后的播放源暂时无法读取，请重新连接。")) }
                    }
                }
            }
        } catch (failure: Exception) {
            live.close()
            if (failure is CancellationException || failure is LivePlaybackException) throw failure
            throw LivePlaybackException("直播播放源暂时无法读取，请重新连接。")
        }
    }

    private fun applyResolvedMetadata(source: PlaybackSource) {
        val updated = source.mergeInto(currentVideo)
        if (updated != currentVideo) {
            currentVideo = updated
            onVideoUpdated(updated)
        }
    }

    private fun mediaItem(source: PlaybackSource): MediaItem {
        val resolvedVideo = source.mergeInto(currentVideo)
        val artworkUri = resolvedVideo.thumbnailUrl.trim()
            .takeIf { it.isNotEmpty() && it.toHttpUrlOrNull()?.isHttps == true }
            ?.let(Uri::parse)
        val artist = (source.providerName ?: resolvedVideo.author).trim().takeIf(String::isNotEmpty)
        val mediaTitle = currentTitle.takeIf { it.isNotBlank() && it != videoId }
            ?: source.title?.takeIf(String::isNotBlank)
            ?: currentTitle
        val metadata = MediaMetadata.Builder()
            .setTitle(mediaTitle)
            .apply {
                if (artist != null) setArtist(artist)
                if (artworkUri != null) setArtworkUri(artworkUri)
            }
            .build()
        return MediaItem.Builder().setMediaId(videoId).setUri(source.url)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setMediaMetadata(metadata)
            .apply {
                if (isLive) setLiveConfiguration(LivePlaybackConfig.mediaLiveConfiguration())
            }.build()
    }

    private fun installLiveSource(live: LivePlaybackRepository, source: LivePlaybackSource) {
        val playbackSource = source.asPlaybackSource()
        applyResolvedMetadata(playbackSource)
        mutableLoadState.value = mutableLoadState.value.copy(source = playbackSource, error = null)
        if (source.url == installedLiveUrl) return
        installedLiveUrl = source.url
        liveResyncGuard.reset()
        liveDecoderRecoverGuard.reset()
        // A fresh source factory owns the current seat's client and its shared HLS cookie jar.
        val mediaSource = HlsMediaSource.Factory(mediaDataSourceFactory(live.client))
            .setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(LiveLoadErrorHandlingPolicy())
            .setPlaylistParserFactory(LiveHlsPlaylistParserFactory())
            .createMediaSource(mediaItem(playbackSource))
        player.setMediaSource(mediaSource)
        // setMediaSource/prepare retain pause commands issued during authorization or backoff.
        player.prepare()
    }

    /** Shares the session's temporary HLS CookieJar/pool while letting large segments finish past 30s. */
    private fun mediaDataSourceFactory(client: OkHttpClient): OkHttpDataSource.Factory {
        val hlsClient = client.newBuilder()
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .apply {
                if (isLive) {
                    connectTimeout(LivePlaybackConfig.CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    readTimeout(LivePlaybackConfig.READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                }
            }
            .build()
        val requestHeaders = if (isLive) {
            mapOf("Origin" to "https://live.nicovideo.jp", "Referer" to "https://live.nicovideo.jp/")
        } else {
            mapOf("Referer" to "https://www.nicovideo.jp/")
        }
        return OkHttpDataSource.Factory(hlsClient)
            .setUserAgent(GuestPlaybackRepository.USER_AGENT)
            .setDefaultRequestProperties(requestHeaders)
    }

    private fun retireLiveSeat() {
        liveStateJob?.cancel()
        liveStateJob = null
        liveCommentsJob?.cancel()
        liveCommentsJob = null
        mutableLiveComments.value = mutableLiveComments.value.copy(loading = true, connected = false)
        installedLiveUrl = null
        liveResyncGuard.reset()
        liveDecoderRecoverGuard.reset()
        player.stop()
        liveRepository?.close()
        liveRepository = null
    }

    fun updateTitle(title: String) {
        currentTitle = title
        if (closed) return
        player.currentMediaItem?.let { item ->
            // HlsMediaSource.canUpdateMediaItem accepts metadata changes with the same URI,
            // stream keys, DRM and live configuration, retaining the current seat's factory.
            if (item.mediaMetadata.title?.toString() != title) player.replaceMediaItem(0,
                item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(title).build()).build())
        }
    }

    /** Uses the server's program clock; UI subtracts Media3's actual live offset for rendering. */
    fun liveCommentPositionMs(): Long = liveRepository?.commentPositionMs() ?: 0L

    suspend fun postLiveComment(body: String, positionMs: Long, commands: List<String>) {
        if (closed || !isLive) throw LiveCommentException("直播评论连接已关闭。")
        val live = liveRepository ?: throw LiveCommentException("直播正在重新连接，请稍后发送弹幕。")
        live.postComment(body, positionMs, commands)
        scope.ensureActive()
        if (closed || liveRepository !== live) throw CancellationException()
    }

    fun retryLiveComments() { if (!closed && isLive) liveRepository?.retryComments() }

    fun setSleepTimer(minutes: Int) {
        timerJob?.cancel()
        mutableTimer.value = PlaybackSleepTimer(minutes, if (minutes == 0) 0 else SystemClock.elapsedRealtime() + minutes * 60_000L)
        if (minutes > 0) timerJob = scope.launch {
            delay(minutes * 60_000L)
            player.pause()
            mutableTimer.value = PlaybackSleepTimer()
        }
    }

    fun savePosition(force: Boolean = true) {
        if (isLive || closed || player.isReleased || player.mediaItemCount == 0) return
        val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition.coerceAtLeast(0L)
        if (position == lastQueuedPositionMs) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && lastSaveElapsedMs != 0L && nowElapsed - lastSaveElapsedMs < 4_000L) return
        lastQueuedPositionMs = position
        lastSaveElapsedMs = nowElapsed
        positionSaveScope.launch {
            positionStore.put(videoId, position)
        }
    }

    fun close() {
        if (closed) return
        savePosition(force = true)
        closed = true
        vodRecoverJob?.cancel()
        liveRecovery?.close()
        scope.cancel()
        player.release()
        repository.close()
    }

    companion object {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        private val positionSaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }
}

/** Keeps the live seat/session separate from video authorization while sharing its HLS jar. */
private class LivePlaybackAdapter(private val repository: LivePlaybackRepository) : PlaybackRepository {
    override val client get() = repository.client
    override suspend fun resolve(id: String): PlaybackSource {
        val source = repository.resolve(id)
        return source.asPlaybackSource()
    }
    override fun close() = repository.close()
}

internal fun LivePlaybackSource.asPlaybackSource() = PlaybackSource(
    url = url,
    heights = heights,
    comments = null,
    title = title,
    description = description,
    providerName = providerName,
    isLive = true,
    creator = creator,
    thumbnailUrl = thumbnailUrl.takeIf(String::isNotBlank),
)

internal fun isTransientLiveDecoderError(errorCode: Int): Boolean =
    errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED

/** Classify only safe types and status codes; exception messages may contain signed HLS URLs. */
internal fun liveMediaFailure(error: PlaybackException): LivePlaybackException {
    return liveMediaFailure(error.errorCode, error)
}

internal fun liveMediaFailure(errorCode: Int, error: Throwable?): LivePlaybackException {
    val causes = generateSequence(error) { it.cause }.take(16).toList()
    if (causes.any { it is SSLException || it is java.security.cert.CertificateException }) {
        return LivePlaybackException("播放安全连接验证失败，请检查系统时间或网络后重试。")
    }
    causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.let { failure ->
        return LivePlaybackException("播放数据请求失败（HTTP ${failure.responseCode}），请重新连接。",
            httpStatus = failure.responseCode,
            retryable = failure.responseCode in setOf(401, 403, 404, 408, 410) || failure.responseCode in 500..599)
    }
    if (causes.any { it is BadPaddingException }) {
        return LivePlaybackException("直播分片解密失败，请重新连接。", retryable = true)
    }
    if (errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
        return LivePlaybackException("直播进度已超出当前可用范围，请重新连接。", retryable = true)
    }
    if (errorCode in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_TIMEOUT) ||
        errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED && causes.any { it is IOException }) {
        return LivePlaybackException("播放网络连接中断，请检查网络。", retryable = true)
    }
    return LivePlaybackException(when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "设备暂时无法解码这个播放源，请尝试其他画质。"
        else -> "播放源暂时无法读取，请重新连接。"
    })
}
