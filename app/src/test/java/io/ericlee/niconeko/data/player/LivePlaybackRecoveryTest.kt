package io.ericlee.niconeko.data.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LivePlaybackRecoveryTest {
    private fun transientFailure() = LivePlaybackException("测试网络中断", retryable = true)

    @Test fun duplicateErrorsShareOneRetryAndInvalidateThePreviousSeatDuringBackoff() = runTest {
        val generations = mutableListOf<Long>()
        val connections = mutableListOf<Boolean>()
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { generations += it }, onConnecting = { connections += it },
            onFailure = { _, _ -> fail("Unexpected terminal failure") })
        recovery.start()
        runCurrent()
        val oldSeat = generations.single()
        assertTrue(recovery.isCurrent(oldSeat))
        recovery.recover(transientFailure())
        recovery.recover(transientFailure())
        assertFalse(recovery.isCurrent(oldSeat))
        advanceTimeBy(999)
        runCurrent()
        assertEquals(1, generations.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, generations.size)
        assertEquals(listOf(true, false, true, false), connections)
        assertTrue(recovery.isCurrent(generations.last()))
        recovery.close()
    }

    @Test fun repeatedAuthorizationFailuresUseOnlyThreeBackedOffRetries() = runTest {
        val attemptsAt = mutableListOf<Long>()
        var finalFailure: LivePlaybackException? = null
        var exhausted = false
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { attemptsAt += testScheduler.currentTime; throw transientFailure() },
            onConnecting = {}, onFailure = { failure, budgetExhausted ->
                finalFailure = failure
                exhausted = budgetExhausted
            })
        recovery.start()
        advanceUntilIdle()
        assertEquals(listOf(0L, 1_000L, 3_000L, 7_000L), attemptsAt)
        assertTrue(exhausted)
        assertNotNull(finalFailure)
        recovery.recover(transientFailure())
        advanceUntilIdle()
        assertEquals(4, attemptsAt.size)
    }

    @Test fun successfulHandshakesDoNotResetTheBudgetForRepeatedPlaybackFailures() = runTest {
        var connects = 0
        var exhausted = false
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { connects++ }, onConnecting = {}, onFailure = { _, reached -> exhausted = reached })
        recovery.start()
        runCurrent()
        repeat(3) { recovery.recover(transientFailure()); advanceUntilIdle() }
        assertEquals(4, connects)
        assertFalse(exhausted)
        recovery.recover(transientFailure())
        advanceUntilIdle()
        assertTrue(exhausted)
        assertEquals(4, connects)
    }

    @Test fun onlyContinuousStablePlaybackRestoresTheRetryBudget() = runTest {
        var connects = 0
        var exhausted = false
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { connects++ }, onConnecting = {}, onFailure = { _, reached -> exhausted = reached })
        recovery.start()
        runCurrent()
        repeat(3) { recovery.recover(transientFailure()); advanceUntilIdle() }
        recovery.onPlayingChanged(true)
        advanceTimeBy(179_999)
        recovery.onPlayingChanged(false)
        recovery.onPlayingChanged(true)
        advanceTimeBy(180_000)
        // The player normally sends isPlaying=false before delivering onPlayerError.
        recovery.onPlayingChanged(false)
        recovery.recover(transientFailure())
        advanceUntilIdle()
        assertFalse(exhausted)
        assertEquals(5, connects)
        recovery.close()
    }

    @Test fun pausedTimeDoesNotRestoreAnExhaustedBudget() = runTest {
        var connects = 0
        var exhausted = false
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { connects++ }, onConnecting = {}, onFailure = { _, reached -> exhausted = reached })
        recovery.start()
        runCurrent()
        repeat(3) { recovery.recover(transientFailure()); advanceUntilIdle() }
        recovery.onPlayingChanged(true)
        advanceTimeBy(100_000)
        recovery.onPlayingChanged(false)
        advanceTimeBy(500_000)
        recovery.recover(transientFailure())
        advanceUntilIdle()
        assertTrue(exhausted)
        assertEquals(4, connects)
    }

    @Test fun terminalPermissionFailureCancelsAnAlreadyPendingRetry() = runTest {
        var connects = 0
        var terminal: LivePlaybackException? = null
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { connects++ }, onConnecting = {}, onFailure = { error, exhausted ->
                assertFalse(exhausted)
                terminal = error
            })
        recovery.start()
        runCurrent()
        recovery.recover(transientFailure())
        val restriction = LivePlaybackException("直播需要登录", requiresLogin = true, retryable = true)
        recovery.recover(restriction)
        advanceUntilIdle()
        assertSame(restriction, terminal)
        assertEquals(1, connects)
    }

    @Test fun closeDuringAuthorizationCancelsWorkAndRejectsTheOldGeneration() = runTest {
        val permission = CompletableDeferred<Unit>()
        var generation = -1L
        var installed = false
        val connections = mutableListOf<Boolean>()
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { generation = it; permission.await(); installed = true },
            onConnecting = { connections += it }, onFailure = { _, _ -> fail("Closed controller failed") })
        recovery.start()
        runCurrent()
        assertTrue(recovery.isCurrent(generation))
        recovery.close()
        permission.complete(Unit)
        advanceUntilIdle()
        assertFalse(installed)
        assertFalse(recovery.isCurrent(generation))
        assertEquals(listOf(true), connections)
        recovery.recover(transientFailure())
        recovery.start()
        runCurrent()
        assertFalse(installed)
    }

    @Test fun pauseIssuedDuringBackoffIsNotReplacedByTheOriginalPlaybackIntent() = runTest {
        var playWhenReady = true
        var connectedPaused = false
        var connects = 0
        val recovery = LivePlaybackRecovery(this, { testScheduler.currentTime },
            connect = { connects++; if (connects > 1) connectedPaused = !playWhenReady },
            onConnecting = {}, onFailure = { _, _ -> fail("Unexpected failure") })
        recovery.start()
        runCurrent()
        recovery.recover(transientFailure())
        playWhenReady = false // Represents a timer or notification pause while awaiting authorization.
        advanceUntilIdle()
        assertTrue(connectedPaused)
        assertFalse(playWhenReady)
        recovery.close()
    }
}
