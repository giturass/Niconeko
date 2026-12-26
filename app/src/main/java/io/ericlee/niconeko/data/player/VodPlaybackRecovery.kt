package io.ericlee.niconeko.data.player

internal data class VodResumeState(val positionMs: Long, val playWhenReady: Boolean)

internal class VodRecoveryState {
    private var generation = 0L
    private var positionMs: Long? = null

    fun begin(currentPositionMs: Long, savedPositionMs: Long): Long {
        positionMs = currentPositionMs.takeIf { it > 0 } ?: savedPositionMs.coerceAtLeast(0)
        return ++generation
    }

    fun onSeek(positionMs: Long) {
        if (this.positionMs != null) this.positionMs = positionMs.coerceAtLeast(0)
    }

    fun complete(request: Long, playWhenReady: Boolean): VodResumeState? {
        if (request != generation) return null
        val position = positionMs ?: return null
        positionMs = null
        return VodResumeState(position, playWhenReady)
    }

    fun cancel(request: Long) {
        if (request == generation) positionMs = null
    }
}

/**
 * Bounded automatic re-authorization policy for VOD HLS sessions.
 *
 * Niconico VOD HLS signed URLs and temporary cookies expire after long pauses. When Media3
 * surfaces HTTP 401/403/410 during playback, this policy permits a small number of silent
 * re-authorizations while resetting the budget once playback stays healthy.
 */
internal class VodPlaybackRecovery(
    private val nowMs: () -> Long,
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val healthyWindowMs: Long = HEALTHY_WINDOW_MS,
) {
    private var attempts = 0
    private var playingSinceMs = 0L

    fun shouldRecover(failure: LivePlaybackException): Boolean {
        val status = failure.httpStatus ?: return false
        return status in EXPIRATION_HTTP_STATUSES
    }

    fun tryConsumeAttempt(): Boolean {
        if (attempts >= maxAttempts) return false
        attempts += 1
        playingSinceMs = 0L
        return true
    }

    fun onPlayingChanged(isPlaying: Boolean) {
        val now = nowMs()
        if (isPlaying) {
            if (playingSinceMs == 0L) playingSinceMs = now
            else if (now - playingSinceMs >= healthyWindowMs) attempts = 0
        } else {
            if (playingSinceMs != 0L && now - playingSinceMs >= healthyWindowMs) attempts = 0
            playingSinceMs = 0L
        }
    }

    fun reset() {
        attempts = 0
        playingSinceMs = 0L
    }

    companion object {
        internal const val MAX_ATTEMPTS = 2
        internal const val HEALTHY_WINDOW_MS = 30_000L
        private val EXPIRATION_HTTP_STATUSES = setOf(401, 403, 410)
    }
}
