package io.ericlee.niconeko.ui.player

/** A video composer owns one temporary pause and may restore the captured playback intent once. */
internal class CommentPlaybackController(
    private val playWhenReady: () -> Boolean,
    private val pause: () -> Unit,
    private val play: () -> Unit,
    private val canResume: () -> Boolean,
) {
    private var open = false
    private var resumeIntent = false
    private var awaitingOwnPause = false

    fun open() {
        if (open) return
        open = true
        resumeIntent = playWhenReady()
        awaitingOwnPause = resumeIntent
        pause()
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (!open) return
        if (!playWhenReady && awaitingOwnPause) {
            awaitingOwnPause = false
            return
        }
        awaitingOwnPause = false
        resumeIntent = false
    }

    fun finish() {
        if (!open) return
        val restore = resumeIntent
        abandon()
        if (restore && canResume()) play()
    }

    fun abandon() {
        open = false
        resumeIntent = false
        awaitingOwnPause = false
    }
}
