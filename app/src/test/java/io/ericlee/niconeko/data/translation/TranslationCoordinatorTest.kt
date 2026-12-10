package io.ericlee.niconeko.data.translation

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TranslationCoordinatorTest {

    @Test fun `scoped flows only emit for their own key`() = runTest {
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { "译:$it" },
        )
        val aEmissions = mutableListOf<TranslationState?>()
        val bEmissions = mutableListOf<TranslationState?>()
        val jobA = launch { coordinator.stateFor("A").collect { aEmissions.add(it) } }
        val jobB = launch { coordinator.stateFor("B").collect { bEmissions.add(it) } }
        advanceUntilIdle()
        assertEquals(listOf<TranslationState?>(null), aEmissions)
        assertEquals(listOf<TranslationState?>(null), bEmissions)

        coordinator.translate("B")
        advanceUntilIdle()
        // Translating B must never trigger an emission on A's scoped flow.
        assertEquals(listOf<TranslationState?>(null), aEmissions)
        assertEquals("译:B", bEmissions.last()?.translated)
        jobA.cancel()
        jobB.cancel()
    }

    @Test fun `memory cache fast path resolves immediately without worker invocation`() = runTest {
        var calls = 0
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { calls++; "net:$it" },
            peekMemory = { if (it == "cached") "命中缓存" else null },
        )
        val flow = coordinator.stateFor("cached")
        assertEquals("命中缓存", flow.value?.translated)
        coordinator.translate("cached")
        advanceUntilIdle()
        assertEquals(0, calls)
    }

    @Test fun `enforces single concurrency and prioritizes priority items`() = runTest {
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val firstGate = CompletableDeferred<Unit>()
        val executionOrder = mutableListOf<String>()

        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { text ->
                val current = inFlight.incrementAndGet()
                maxInFlight.updateAndGet { maxOf(it, current) }
                executionOrder.add(text)
                if (text == "first") firstGate.await()
                inFlight.decrementAndGet()
                "zh:$text"
            },
        )
        coordinator.translate("first")
        testScheduler.runCurrent()
        coordinator.translate("normal")
        coordinator.translate("urgent", priority = true)
        testScheduler.runCurrent()

        assertEquals(listOf("first"), executionOrder)
        assertEquals(1, maxInFlight.get())

        firstGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, maxInFlight.get())
        assertEquals(listOf("first", "urgent", "normal"), executionOrder)
        assertEquals("zh:urgent", coordinator.stateFor("urgent").value?.translated)
        assertEquals("zh:normal", coordinator.stateFor("normal").value?.translated)
    }

    @Test fun `cancelPending drops queued work while keeping completed translations`() = runTest {
        val secondGate = CompletableDeferred<Unit>()
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { text ->
                if (text == "two") secondGate.await()
                "zh:$text"
            },
        )
        coordinator.translate("one")
        advanceUntilIdle()
        assertEquals("zh:one", coordinator.stateFor("one").value?.translated)

        coordinator.translate("two")
        coordinator.translate("three")
        testScheduler.runCurrent()
        assertTrue(coordinator.stateFor("two").value?.loading == true)
        assertTrue(coordinator.stateFor("three").value?.loading == true)

        coordinator.cancelPending()
        advanceUntilIdle()

        assertEquals("zh:one", coordinator.stateFor("one").value?.translated)
        assertNull(coordinator.stateFor("two").value)
        assertNull(coordinator.stateFor("three").value)
    }

    @Test fun `clearCache resets states and runs backing clear before new translations`() = runTest {
        val clearGate = CompletableDeferred<Unit>()
        var cleared = false
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { "zh:$it" },
            clearBackingCache = {
                clearGate.await()
                cleared = true
            },
        )
        coordinator.translate("hello")
        advanceUntilIdle()
        assertEquals("zh:hello", coordinator.stateFor("hello").value?.translated)

        coordinator.clearCache()
        assertTrue(coordinator.clearingCache.value)
        assertNull(coordinator.stateFor("hello").value)

        // New requests queued during clear wait until clear finishes.
        coordinator.translate("after")
        testScheduler.runCurrent()
        assertTrue(coordinator.stateFor("after").value?.loading == true)

        clearGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(cleared)
        assertFalse(coordinator.clearingCache.value)
        assertEquals("zh:after", coordinator.stateFor("after").value?.translated)
    }

    @Test fun `retry recovers after failure and state stays bounded`() = runTest {
        var shouldFail = true
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { text ->
                if (shouldFail && text == "flaky") throw TranslationException("服务繁忙")
                "zh:$text"
            },
            maxEntries = 2,
            maxPending = 2,
        )
        coordinator.translate("flaky")
        advanceUntilIdle()
        assertEquals("服务繁忙", coordinator.stateFor("flaky").value?.error)

        shouldFail = false
        coordinator.retry("flaky")
        advanceUntilIdle()
        assertEquals("zh:flaky", coordinator.stateFor("flaky").value?.translated)

        // Evict oldest entry when exceeding maxEntries = 2.
        coordinator.translate("k2")
        coordinator.translate("k3")
        advanceUntilIdle()
        assertEquals("zh:k2", coordinator.stateFor("k2").value?.translated)
        assertEquals("zh:k3", coordinator.stateFor("k3").value?.translated)
        // "flaky" was evicted from the 2-entry state map and unsubscribed flow map.
        assertNull(coordinator.stateFor("flaky").value)
    }

    @Test fun `onConfigChanged cancels pending and clears errors while keeping succeeded translations`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var failTarget = true
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { text ->
                when (text) {
                    "ok" -> "成功"
                    "err" -> if (failTarget) throw TranslationException("失败") else "恢复"
                    else -> {
                        gate.await()
                        "等待中"
                    }
                }
            },
        )
        coordinator.translate("ok")
        coordinator.translate("err")
        advanceUntilIdle()
        assertEquals("成功", coordinator.stateFor("ok").value?.translated)
        assertEquals("失败", coordinator.stateFor("err").value?.error)

        coordinator.translate("inflight")
        testScheduler.runCurrent()
        assertTrue(coordinator.stateFor("inflight").value?.loading == true)

        coordinator.onConfigChanged()
        advanceUntilIdle()
        assertEquals("成功", coordinator.stateFor("ok").value?.translated)
        assertNull(coordinator.stateFor("err").value)
        assertNull(coordinator.stateFor("inflight").value)

        failTarget = false
        coordinator.translate("err")
        advanceUntilIdle()
        assertEquals("恢复", coordinator.stateFor("err").value?.translated)
    }

    @Test fun `revision increments on completed translations and cache clear`() = runTest {
        val coordinator = TranslationCoordinator(
            scope = this,
            translateText = { "zh:$it" },
        )
        val initial = coordinator.revision.value
        coordinator.translate("one")
        advanceUntilIdle()
        assertEquals(initial + 1, coordinator.revision.value)
        coordinator.clearCache()
        advanceUntilIdle()
        assertEquals(initial + 2, coordinator.revision.value)
    }
}
