package io.ericlee.niconeko.data

import java.io.IOException
import java.time.Instant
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
class FeedControllerTest {
    private val first = Video("sm9", "First", "")
    private val second = Video("sm10", "Second", "")

    @Test fun `new search wins even if cancelled source returns late`() = runTest {
        val oldResult = CompletableDeferred<VideoPage>()
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, offset: Int, limit: Int): VideoPage =
                if (query.query == "old") withContext(NonCancellable) { oldResult.await() }
                else VideoPage(listOf(second), 1, null)
        }
        val controller = FeedController(source, backgroundScope)
        controller.search("old")
        runCurrent()
        controller.search("new")
        runCurrent()
        oldResult.complete(VideoPage(listOf(first), 1, null))
        runCurrent()
        assertEquals("new", controller.state.value.query)
        assertEquals(listOf(second), controller.state.value.videos)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `paging error keeps existing videos and retries same offset`() = runTest {
        val offsets = mutableListOf<Int>()
        var failPage = true
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, offset: Int, limit: Int): VideoPage {
                offsets += offset
                if (offset == 0) return VideoPage(listOf(first), 3, 1)
                if (failPage) throw IOException("network failure")
                return VideoPage(listOf(first, second), 3, null)
            }
        }
        val controller = FeedController(source, this)
        controller.search("test")
        advanceUntilIdle()
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(first), controller.state.value.videos)
        assertNotNull(controller.state.value.error)
        assertTrue(controller.state.value.hasMore)
        failPage = false
        controller.loadMore()
        controller.loadMore() // Repeated taps cannot launch duplicate pages.
        advanceUntilIdle()
        assertEquals(listOf(0, 1, 1), offsets)
        assertEquals(listOf(first, second), controller.state.value.videos)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `pagination reuses window while keyword search removes it`() = runTest {
        val queries = mutableListOf<FeedQuery>()
        var now = Instant.parse("2026-12-08T12:00:00Z")
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, offset: Int, limit: Int): VideoPage {
                queries += query
                return VideoPage(listOf(first), 2, if (offset == 0) 1 else null)
            }
        }
        val controller = FeedController(source, this) { now }
        controller.refresh()
        advanceUntilIdle()
        now = Instant.parse("2026-12-09T12:00:00Z")
        controller.loadMore()
        advanceUntilIdle()
        assertEquals("2026-12-01T12:00:00Z", queries[0].recentSince)
        assertEquals(queries[0].recentSince, queries[1].recentSince)
        controller.search(" 初音ミク ")
        advanceUntilIdle()
        assertNull(queries.last().recentSince)
        assertEquals("初音ミク", queries.last().query)
    }
    @Test fun `leaving page cancels loading and ignores delayed old page`() = runTest {
        val result = CompletableDeferred<VideoPage>()
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, offset: Int, limit: Int): VideoPage =
                withContext(NonCancellable) { result.await() }
        }
        val controller = FeedController(source, backgroundScope)
        controller.search("test")
        runCurrent()
        controller.cancel()
        assertFalse(controller.state.value.loading)
        result.complete(VideoPage(listOf(first), 1, null))
        runCurrent()
        assertTrue(controller.state.value.videos.isEmpty())
        assertEquals("test", controller.state.value.query)
    }

}
