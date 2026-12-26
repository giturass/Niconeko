package io.ericlee.niconeko.data.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class VodRecoveryStateTest {
    @Test fun `delayed authorization preserves the latest seek and pause`() = runTest {
        val recovery = VodRecoveryState()
        val authorization = CompletableDeferred<Unit>()
        val request = recovery.begin(5000, 8000)
        var playWhenReady = true
        var result: VodResumeState? = null
        val job = launch { authorization.await(); result = recovery.complete(request, playWhenReady) }
        testScheduler.runCurrent()
        recovery.onSeek(30000)
        playWhenReady = false
        authorization.complete(Unit)
        job.join()
        assertEquals(VodResumeState(30000, false), result)
    }

    @Test fun `an explicit seek to zero overrides the saved fallback`() {
        val recovery = VodRecoveryState()
        val request = recovery.begin(0, 8000)
        recovery.onSeek(0)
        assertEquals(VodResumeState(0, true), recovery.complete(request, true))
    }

    @Test fun `old completion and cancellation cannot erase a newer recovery`() {
        val recovery = VodRecoveryState()
        val old = recovery.begin(5000, 0)
        val current = recovery.begin(8000, 0)
        recovery.cancel(old)
        assertNull(recovery.complete(old, true))
        recovery.onSeek(9000)
        assertEquals(VodResumeState(9000, false), recovery.complete(current, false))
    }
}
