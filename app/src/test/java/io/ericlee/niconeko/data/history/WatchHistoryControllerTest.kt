package io.ericlee.niconeko.data.history

import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchHistoryControllerTest {
    private val first = WatchHistoryItem(Video("sm9", "甲", ""), "2026-12-10T10:00:00+09:00")
    private val second = WatchHistoryItem(Video("sm10", "乙", ""), "2026-12-09T10:00:00+09:00")

    @Test fun `queued page captures its account before the coroutine starts`() = runTest {
        var session = "first_account"
        val requests = mutableListOf<String?>()
        val source = object : FakeSource() {
            override fun captureSession() = session
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                requests += sessionCookie
                return WatchHistoryPage(listOf(first), null)
            }
        }
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(1, true)
        assertEquals(1L, controller.state.value.accountRevision)
        controller.select(true)
        session = "second_account"
        advanceUntilIdle()
        assertEquals(listOf("first_account"), requests)
        controller.accountChanged(2, true)
        assertEquals(2L, controller.state.value.accountRevision)
        advanceUntilIdle()
        assertEquals(listOf("first_account", "second_account"), requests)
    }

    @Test fun `guest history requires login and never substitutes local data`() = runTest {
        val source = FakeSource()
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(0, false)
        controller.select(true)
        controller.refresh()
        controller.loadMore()
        advanceUntilIdle()
        assertTrue(controller.state.value.requiresLogin)
        assertEquals(0L, controller.state.value.accountRevision)
        assertTrue(controller.state.value.items.isEmpty())
        assertTrue(source.cursors.isEmpty())
    }

    @Test fun `history retries the failed cursor retains rows and deduplicates videos`() = runTest {
        var failure = true
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return if (cursor == null) WatchHistoryPage(listOf(first), "next")
                else {
                    if (failure) throw WatchHistoryException("读取失败")
                    WatchHistoryPage(listOf(first, second), null)
                }
            }
        }
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(1, true)
        controller.select(true)
        advanceUntilIdle()
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(first), controller.state.value.items)
        assertTrue(controller.state.value.hasMore)
        assertEquals("读取失败", controller.state.value.error)
        failure = false
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(null, "next", "next"), source.cursors)
        assertEquals(listOf(first, second), controller.state.value.items)
        assertFalse(controller.state.value.hasMore)
        assertNull(controller.state.value.error)
    }

    @Test fun `account switch clears rows and rejects an uncancellable old response`() = runTest {
        val late = CompletableDeferred<WatchHistoryPage>()
        var oldAccount = true
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return if (oldAccount) withContext(NonCancellable) { late.await() }
                    else WatchHistoryPage(listOf(second), null)
            }
        }
        val controller = WatchHistoryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select(true)
        runCurrent()
        oldAccount = false
        controller.accountChanged(2, true)
        assertTrue(controller.state.value.items.isEmpty())
        assertEquals(2L, controller.state.value.accountRevision)
        runCurrent()
        late.complete(WatchHistoryPage(listOf(first), "old"))
        runCurrent()
        assertEquals(listOf(second), controller.state.value.items)
        assertEquals(2L, controller.state.value.accountRevision)
        assertFalse(controller.state.value.hasMore)
        controller.accountChanged(3, false)
        assertTrue(controller.state.value.items.isEmpty())
        assertTrue(controller.state.value.requiresLogin)
        assertEquals(3L, controller.state.value.accountRevision)
    }

    @Test fun `leaving history cancels old response and reentry reloads official records`() = runTest {
        val late = CompletableDeferred<WatchHistoryPage>()
        var firstRequest = true
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return if (firstRequest) {
                    firstRequest = false
                    withContext(NonCancellable) { late.await() }
                } else WatchHistoryPage(listOf(second), null)
            }
        }
        val controller = WatchHistoryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select(true)
        runCurrent()
        controller.select(false)
        late.complete(WatchHistoryPage(listOf(first), null))
        runCurrent()
        assertTrue(controller.state.value.items.isEmpty())
        controller.select(true)
        runCurrent()
        assertEquals(listOf(second), controller.state.value.items)
        assertEquals(listOf(null, null), source.cursors)
    }

    @Test fun `inaccessible pages keep pagination and mark unavailable items`() = runTest {
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return if (cursor == null) WatchHistoryPage(emptyList(), "next", true)
                    else WatchHistoryPage(listOf(second), null)
            }
        }
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(1, true)
        controller.select(true)
        advanceUntilIdle()
        assertTrue(controller.state.value.hasMore)
        assertTrue(controller.state.value.hasUnavailableItems)
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(second), controller.state.value.items)
        assertTrue(controller.state.value.hasUnavailableItems)
    }

    @Test fun `cursor cycles are rejected before advancing history`() = runTest {
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return WatchHistoryPage(listOf(first), when (cursor) { null -> "one"; "one" -> "two"; else -> "one" })
            }
        }
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(1, true)
        controller.select(true)
        advanceUntilIdle()
        repeat(2) { controller.loadMore(); advanceUntilIdle() }
        assertEquals(listOf(null, "one", "two"), source.cursors)
        assertNotNull(controller.state.value.error)
        assertEquals(listOf(first), controller.state.value.items)
        assertFalse(controller.state.value.loadingMore)
    }

    @Test fun `expired session cannot load subsequent pages until explicit refresh`() = runTest {
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return if (cursor == null) WatchHistoryPage(listOf(first), "next")
                    else throw WatchHistoryException("登录已失效", requiresLogin = true)
            }
        }
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(1, true)
        controller.select(true)
        advanceUntilIdle()
        controller.loadMore()
        advanceUntilIdle()
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(null, "next"), source.cursors)
        assertTrue(controller.state.value.requiresLogin)
        assertEquals(listOf(first), controller.state.value.items)
    }

    @Test fun `bounded history scan stops before requesting page one hundred and one`() = runTest {
        val source = object : FakeSource() {
            override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
                cursors += cursor
                return WatchHistoryPage(listOf(first), "cursor_${cursors.size}")
            }
        }
        val controller = WatchHistoryController(this, source)
        controller.accountChanged(1, true)
        controller.select(true)
        advanceUntilIdle()
        repeat(100) { controller.loadMore(); advanceUntilIdle() }
        assertEquals(100, source.cursors.size)
        assertFalse(controller.state.value.hasMore)
        assertNotNull(controller.state.value.error)
        assertEquals(listOf(first), controller.state.value.items)
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.hasMore)
        assertNull(controller.state.value.error)
    }

    private open class FakeSource : WatchHistorySource {
        val cursors = mutableListOf<String?>()
        override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
            cursors += cursor
            return WatchHistoryPage(emptyList(), null)
        }
    }
}
