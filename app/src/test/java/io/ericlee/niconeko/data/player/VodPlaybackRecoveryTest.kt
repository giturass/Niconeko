package io.ericlee.niconeko.data.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VodPlaybackRecoveryTest {
    @Test
    fun onlyRecoversForExpirationHttpStatusesAndEnforcesBudget() {
        var now = 1_000L
        val policy = VodPlaybackRecovery(nowMs = { now }, maxAttempts = 2, healthyWindowMs = 30_000L)

        assertTrue(policy.shouldRecover(LivePlaybackException("expired", httpStatus = 403, retryable = true)))
        assertTrue(policy.shouldRecover(LivePlaybackException("unauthorized", httpStatus = 401, retryable = true)))
        assertTrue(policy.shouldRecover(LivePlaybackException("gone", httpStatus = 410, retryable = true)))
        assertFalse(policy.shouldRecover(LivePlaybackException("not found", httpStatus = 404, retryable = true)))
        assertFalse(policy.shouldRecover(LivePlaybackException("network", httpStatus = null, retryable = true)))

        assertTrue(policy.tryConsumeAttempt())
        assertTrue(policy.tryConsumeAttempt())
        assertFalse(policy.tryConsumeAttempt())

        // Sustained healthy playback resets the recovery budget.
        policy.onPlayingChanged(true)
        now += 31_000L
        policy.onPlayingChanged(false)
        assertTrue(policy.tryConsumeAttempt())
    }
}
