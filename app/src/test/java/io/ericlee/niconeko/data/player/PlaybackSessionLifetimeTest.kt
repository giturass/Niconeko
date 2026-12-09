package io.ericlee.niconeko.data.player

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackSessionLifetimeTest {
    @Test fun closeInvalidatesImmediatelyAndClosesSocketsOffTheCallingThread() = runBlocking {
        val callerThread = Thread.currentThread()
        val networkEntered = CountDownLatch(1)
        val allowNetworkClose = CountDownLatch(1)
        var localClosed = false
        var networkThread: Thread? = null
        val lifetime = PlaybackSessionLifetime(
            closeLocal = { assertSame(callerThread, Thread.currentThread()); localClosed = true },
            closeNetwork = {
                networkThread = Thread.currentThread()
                networkEntered.countDown()
                check(allowNetworkClose.await(5, TimeUnit.SECONDS))
            },
        )
        try {
            // The method must return even while socket shutdown is blocked.
            lifetime.close()
            assertTrue(localClosed)
            assertTrue(networkEntered.await(5, TimeUnit.SECONDS))
            assertNotSame(callerThread, networkThread)
            assertTrue(runCatching { lifetime.whileOpen { fail("Closed session admitted a request") } }
                .exceptionOrNull() is CancellationException)
        } finally {
            allowNetworkClose.countDown()
            lifetime.awaitClosed()
        }
    }

    @Test fun repeatedCloseReleasesEachResourceOnlyOnce() = runBlocking {
        val localCalls = AtomicInteger()
        val networkCalls = AtomicInteger()
        val lifetime = PlaybackSessionLifetime(
            closeLocal = { localCalls.incrementAndGet() },
            closeNetwork = { networkCalls.incrementAndGet() },
        )
        lifetime.close()
        lifetime.close()
        lifetime.awaitClosed()
        lifetime.close()
        lifetime.awaitClosed()
        assertEquals(1, localCalls.get())
        assertEquals(1, networkCalls.get())
    }

    @Test fun callerCancellationDoesNotCancelPendingNetworkCleanup() = runBlocking {
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val allowNetworkClose = CountDownLatch(1)
        val networkCalls = AtomicInteger()
        val lifetime = PlaybackSessionLifetime(closeLocal = {}, closeNetwork = {
            check(allowNetworkClose.await(5, TimeUnit.SECONDS))
            networkCalls.incrementAndGet()
        })
        callerScope.launch { lifetime.close() }.join()
        callerScope.cancel()
        allowNetworkClose.countDown()
        lifetime.awaitClosed()
        assertEquals(1, networkCalls.get())
    }

    @Test fun cleanupFailureIsObservableInsteadOfBeingSilentlyDiscarded() = runBlocking {
        val failure = IllegalStateException("test shutdown failure")
        val lifetime = PlaybackSessionLifetime(closeLocal = {}, closeNetwork = { throw failure })
        lifetime.close()
        val reported = runCatching { lifetime.awaitClosed() }.exceptionOrNull()
        // Coroutine stack-trace recovery may copy the exception across the await boundary.
        assertEquals(failure.javaClass, reported?.javaClass)
        assertEquals(failure.message, reported?.message)
        assertTrue(runCatching { lifetime.whileOpen { Unit } }.exceptionOrNull() is CancellationException)
    }
}
