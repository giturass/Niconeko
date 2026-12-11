package io.ericlee.niconeko.data

import java.io.IOException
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
            override suspend fun search(query: FeedQuery, page: Int, pageSize: Int): VideoPage =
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

    @Test fun `paging error keeps existing videos and retries same page`() = runTest {
        val pages = mutableListOf<Int>()
        var failPage = true
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, page: Int, pageSize: Int): VideoPage {
                pages += page
                if (page == 1) return VideoPage(listOf(first), 3, 2)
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
        assertEquals(listOf(1, 2, 2), pages)
        assertEquals(listOf(first, second), controller.state.value.videos)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `clearing search resets to discovery state without calling source`() = runTest {
        var calls = 0
        val queries = mutableListOf<FeedQuery>()
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, page: Int, pageSize: Int): VideoPage {
                calls++
                queries += query
                return VideoPage(listOf(first), 1, null)
            }
        }
        val controller = FeedController(source, this)
        controller.selectScope(SearchScope.Tag)
        controller.selectCategory("music_sound")
        controller.selectSort(VideoSort.Newest)
        advanceUntilIdle()
        assertEquals(0, calls)

        controller.search(" 初音ミク ")
        advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(FeedQuery("初音ミク", SearchScope.Tag, "music_sound", VideoSort.Newest), queries.single())

        controller.search("")
        advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals("", controller.state.value.query)
        assertTrue(controller.state.value.videos.isEmpty())
        assertFalse(controller.state.value.loading)
    }

    @Test fun `leaving page cancels loading and ignores delayed old page`() = runTest {
        val result = CompletableDeferred<VideoPage>()
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, page: Int, pageSize: Int): VideoPage =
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
