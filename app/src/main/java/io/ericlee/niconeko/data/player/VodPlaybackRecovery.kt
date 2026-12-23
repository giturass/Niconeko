package io.ericlee.niconeko.data.player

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

internal data class VodRecoveryResumeState(
    val resumePositionMs: Long,
    val shouldPlay: Boolean,
)

/**
 * Resolves the position and playWhenReady to apply after silent VOD re-authorization completes.
 *
 * Never overrides user pause/play commands or sleep-timer pauses issued while re-authorization
 * was in flight, and honors any seek performed during re-authorization.
 */
internal fun resolveVodRecoveryResumeState(
    capturedPositionMs: Long,
    storedPositionMs: Long,
    latestPositionMs: Long,
    seekedPositionMs: Long?,
    latestPlayWhenReady: Boolean,
): VodRecoveryResumeState {
    val safeCaptured = capturedPositionMs.coerceAtLeast(0L)
    val safeStored = storedPositionMs.coerceAtLeast(0L)
    val safeLatest = latestPositionMs.coerceAtLeast(0L)
    val resumePosition = when {
        seekedPositionMs != null -> seekedPositionMs.coerceAtLeast(0L)
        safeLatest != safeCaptured && safeLatest > 0L -> safeLatest
        safeCaptured > 0L -> safeCaptured
        else -> safeStored
    }
    return VodRecoveryResumeState(
        resumePositionMs = resumePosition,
        shouldPlay = latestPlayWhenReady,
    )
}
