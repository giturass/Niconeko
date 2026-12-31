package io.ericlee.niconeko.data.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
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
import kotlinx.coroutines.yield

internal data class PlaybackLoadState(val source: PlaybackSource? = null, val error: String? = null,
    val reconnecting: Boolean = false, val ended: Boolean = false)
internal data class PlaybackSleepTimer(val minutes: Int = 0, val deadline: Long = 0)

@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackSession(
    context: Context,
    private val video: Video,
    private val cookie: String?,
    title: String,
    val reloadToken: Int,
    initialPlayWhenReady: Boolean = true,
    private val onAuthorizationStarted: () -> Unit = {},
    private val onAuthorizationFinished: (Boolean) -> Unit = {},
) {
    val videoId = video.id
    val isLive = video.isLive
    private val mutableVideoDetails = MutableStateFlow<VideoDetails?>(null)
    val videoDetails = mutableVideoDetails.asStateFlow()
    private fun publishVideoDetails(details: VideoDetails) { if (!closed) mutableVideoDetails.value = details.withFallback(mutableVideoDetails.value) }
    private var liveRepository = if (isLive) LivePlaybackRepository(sessionCookie = cookie) else null
    var repository: PlaybackRepository = liveRepository?.let(::LivePlaybackAdapter) ?: GuestPlaybackRepository(sessionCookie = cookie, onMetadata = ::publishVideoDetails)
        private set
    private val preferences = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    private val positionStore = PlaybackPositionStore.shared(preferences)
    private val vodRecovery = if (!isLive) VodPlaybackRecovery(SystemClock::elapsedRealtime) else null
    private val vodRecoveryState = VodRecoveryState()
    private var vodRecoverJob: Job? = null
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
        .setMediaSourceFactory(
            HlsMediaSource.Factory(mediaDataSourceFactory(repository.client))
                .setAllowChunklessPreparation(true),
        )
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
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { savePosition() }
                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                    if (!isLive && reason == Player.DISCONTINUITY_REASON_SEEK) vodRecoveryState.onSeek(newPosition.positionMs)
                }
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
                mutableLoadState.value = PlaybackLoadState(source)
                val resumePositionMs = positionStore.get(videoId)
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
                if (player.isPlaying) savePosition()
            }
        }
    }

    /** Silently re-authorizes an expired VOD HLS session and resumes from the last playback position. */
    private fun recoverVodPlayback() {
        if (closed || isLive) return
        vodRecoverJob?.cancel()
        val recoveryRequest = vodRecoveryState.begin(player.currentPosition, positionStore.get(videoId))
        mutableLoadState.value = mutableLoadState.value.copy(error = null, reconnecting = true)
        onAuthorizationStarted()
        vodRecoverJob = scope.launch {
            val previousRepository = repository
            val nextRepository = GuestPlaybackRepository(sessionCookie = cookie, onMetadata = ::publishVideoDetails)
            try {
                val source = nextRepository.resolve(videoId)
                ensureActive()
                if (closed) {
                    nextRepository.close()
                    return@launch
                }
                repository = nextRepository
                previousRepository.close()
                mutableLoadState.value = PlaybackLoadState(source = source, error = null, reconnecting = false)
                val mediaSource = HlsMediaSource.Factory(mediaDataSourceFactory(nextRepository.client))
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem(source))
                val resume = vodRecoveryState.complete(recoveryRequest, player.playWhenReady) ?: throw CancellationException()
                player.setMediaSource(mediaSource, resume.positionMs)
                player.playWhenReady = resume.playWhenReady
                onAuthorizationFinished(true)
                player.prepare()
            } catch (cancelled: CancellationException) {
                nextRepository.close()
                throw cancelled
            } catch (failure: Exception) {
                nextRepository.close()
                onAuthorizationFinished(false)
                mutableLoadState.value = mutableLoadState.value.copy(
                    error = if (failure is PlaybackUnavailable || failure is LivePlaybackException) failure.message
                    else "播放授权已过期且自动刷新失败，请点击重试。",
                    reconnecting = false,
                )
            } finally {
                vodRecoveryState.cancel(recoveryRequest)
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

    private fun mediaItem(source: PlaybackSource): MediaItem {
        val artworkUri = video.thumbnailUrl.trim()
            .takeIf { it.isNotEmpty() && it.toHttpUrlOrNull()?.isHttps == true }
            ?.let(Uri::parse)
        val artist = (source.providerName ?: video.author).trim().takeIf(String::isNotEmpty)
        val metadata = MediaMetadata.Builder()
            .setTitle(source.title ?: currentTitle)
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

    fun savePosition() {
        if (isLive || closed || player.isReleased || player.mediaItemCount == 0) return
        val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition.coerceAtLeast(0L)
        positionStore.put(videoId, position)
    }

    fun close() {
        if (closed) return
        savePosition()
        closed = true
        vodRecoverJob?.cancel()
        liveRecovery?.close()
        scope.cancel()
        player.release()
        repository.close()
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

internal fun LivePlaybackSource.asPlaybackSource() = PlaybackSource(url, heights, comments = null, title = title,
    description = description, providerName = providerName, isLive = true, creator = creator)
