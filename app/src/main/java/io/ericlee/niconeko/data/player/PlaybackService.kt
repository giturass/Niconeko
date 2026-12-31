package io.ericlee.niconeko.data.player

import android.app.PendingIntent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.DefaultMediaNotificationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.ericlee.niconeko.MainActivity
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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
                onAuthorizationStarted = { authorizing = true }) {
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
