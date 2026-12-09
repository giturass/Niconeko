package io.ericlee.niconeko.data.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Main-thread controller. A stable seat, rather than each successful handshake, resets its budget. */
internal class LivePlaybackRecovery(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    private val connect: suspend (generation: Long) -> Unit,
    private val onConnecting: (Boolean) -> Unit,
    private val onFailure: (LivePlaybackException, exhausted: Boolean) -> Unit,
    private val retryDelaysMs: List<Long> = listOf(1_000, 2_000, 4_000),
    private val stablePlaybackMs: Long = 180_000,
) {
    private var job: Job? = null
    private var generation = 0L
    private var attempts = 0
    private var stableSince: Long? = null
    private var started = false
    private var closed = false
    private var failed = false

    fun isCurrent(candidate: Long): Boolean = !closed && !failed && candidate == generation

    fun start() {
        if (closed || started) return
        started = true
        launchConnection(initial = true, previousFailure = null)
    }

    fun recover(failure: LivePlaybackException) {
        if (closed || failed) return
        if (!failure.retryable || failure.requiresLogin || failure.ended) {
            finishFailure(failure, exhausted = false)
            return
        }
        if (job?.isActive == true) return
        resetBudgetIfStable()
        stableSince = null
        launchConnection(initial = false, previousFailure = failure)
    }

    fun onPlayingChanged(playing: Boolean) {
        if (closed || failed) return
        resetBudgetIfStable()
        if (playing) {
            if (stableSince == null) stableSince = nowMs()
        } else stableSince = null
    }

    private fun resetBudgetIfStable() {
        stableSince?.let { since ->
            if (nowMs() - since >= stablePlaybackMs) attempts = 0
        }
    }

    private fun launchConnection(initial: Boolean, previousFailure: LivePlaybackException?) {
        generation++ // Reject old seat callbacks immediately, including during the backoff.
        onConnecting(true)
        job = scope.launch(start = CoroutineStart.LAZY) {
            var firstAttempt = initial
            var failure = previousFailure
            while (true) {
                if (!firstAttempt) {
                    if (attempts >= retryDelaysMs.size) {
                        finishFailure(checkNotNull(failure), exhausted = true)
                        return@launch
                    }
                    delay(retryDelaysMs[attempts++])
                }
                firstAttempt = false
                val attemptGeneration = ++generation
                try {
                    connect(attemptGeneration)
                    ensureActive()
                    if (!isCurrent(attemptGeneration)) return@launch
                    onConnecting(false)
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: LivePlaybackException) {
                    failure = error
                    if (!error.retryable || error.requiresLogin || error.ended) {
                        finishFailure(error, exhausted = false)
                        return@launch
                    }
                }
            }
        }.also { it.start() }
    }

    private fun finishFailure(failure: LivePlaybackException, exhausted: Boolean) {
        if (closed || failed) return
        failed = true
        generation++
        job?.cancel()
        stableSince = null
        onFailure(failure, exhausted)
    }

    fun close() {
        if (closed) return
        closed = true
        generation++
        job?.cancel()
        stableSince = null
    }
}
