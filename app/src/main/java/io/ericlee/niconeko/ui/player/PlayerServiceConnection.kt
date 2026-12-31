package io.ericlee.niconeko.ui.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.player.PlaybackService
import io.ericlee.niconeko.data.player.PlaybackSession

internal data class PlayerServiceConnectionState(val session: PlaybackSession?, val failed: Boolean)

/** UI detach only unbinds; the media service owns session replacement and release. */
@Composable
internal fun rememberPlayerServiceConnection(
    video: Video, sessionCookie: String?, videoTitle: String, reloadToken: Int, retainExistingSession: Boolean,
): PlayerServiceConnectionState {
    val context = LocalContext.current
    var session by remember(video.id, sessionCookie, reloadToken, retainExistingSession) { mutableStateOf<PlaybackSession?>(null) }
    var connectionError by remember(video.id, sessionCookie, reloadToken, retainExistingSession) { mutableStateOf(false) }
    val currentTitle by rememberUpdatedState(videoTitle)
    DisposableEffect(video.id, sessionCookie, reloadToken, retainExistingSession) {
        val appContext = context.applicationContext
        var disposed = false
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (!disposed) {
                    session = runCatching { (binder as? PlaybackService.LocalBinder)?.open(video, sessionCookie, currentTitle, reloadToken, retainExistingSession) }.getOrNull()
                    connectionError = session == null
                }
            }
            override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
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
    return PlayerServiceConnectionState(session, connectionError)
}
