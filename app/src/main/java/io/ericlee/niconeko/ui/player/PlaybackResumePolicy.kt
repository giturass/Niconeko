package io.ericlee.niconeko.ui.player

/**
 * One foreground transition may restore the intent captured before lifecycle pause.
 *
 * Call [onStop] before pausing the engine. [canResume] must be false while focus is
 * suppressed or playback is otherwise invalid. Explicit pauses (for example the
 * sleep timer), release, and fatal playback errors cancel the pending intent.
 * This state belongs to one player instance; it must not be persisted across restarts.
 */
internal class PlaybackResumePolicy {
    private var pending = false

    fun onStop(playWhenReady: Boolean, canResume: Boolean) {
        pending = playWhenReady && canResume
    }

    fun consumeResume(): Boolean {
        val resume = pending
        pending = false
        return resume
    }

    fun cancel() {
        pending = false
    }
}

/**
 * Disabling the video track in background saves decoding on static VOD playlists,
 * but on live LL-HLS it stops the primary video variant from refreshing the sliding
 * window, causing background audio dropouts and a forced re-buffer on foreground return.
 */
internal fun shouldDisableVideoTrackInBackground(isLive: Boolean, inPictureInPicture: Boolean): Boolean =
    !isLive && !inPictureInPicture
