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
            override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage =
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
            override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage {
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
            override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage {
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
            override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage =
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

    @Test fun `account change discards pages and late results then refreshes with frozen new identity`() = runTest {
        var selected: String? = "user_session_A"
        val oldResult = CompletableDeferred<VideoPage>()
        val sessions = mutableListOf<String?>()
        val source = object : VideoSource {
            override fun captureSession() = selected
            override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage {
                sessions += sessionCookie
                return if (sessionCookie == "user_session_A") withContext(NonCancellable) { oldResult.await() }
                else VideoPage(listOf(second), 2, if (page == 1) 2 else null)
            }
        }
        val controller = FeedController(source, backgroundScope)
        controller.accountChanged(1)
        controller.search("初音ミク", scope = SearchScope.Tag)
        runCurrent()
        selected = "user_session_B"
        controller.accountChanged(2)
        assertFalse(controller.state.value.loading)
        assertTrue(controller.state.value.videos.isEmpty())
        assertFalse(controller.state.value.hasMore)
        assertEquals(SearchScope.Tag, controller.state.value.scope)
        controller.refresh()
        selected = "user_session_C" // A queued request keeps B; accountChanged cancels it when C is published.
        runCurrent()
        oldResult.complete(VideoPage(listOf(first), 3, 2))
        runCurrent()
        controller.loadMore()
        runCurrent()
        assertEquals(listOf("user_session_A", "user_session_B", "user_session_B"), sessions)
        assertEquals(listOf(second), controller.state.value.videos)
        assertEquals(2, controller.state.value.accountRevision)
        controller.accountChanged(3)
        selected = null
        controller.refresh()
        runCurrent()
        assertNull(sessions.last())
        assertEquals(3, controller.state.value.accountRevision)
    }

    @Test fun `tag submission is explicit resets genre and typed searches retain selected scope`() = runTest {
        val queries = mutableListOf<FeedQuery>()
        val source = object : VideoSource {
            override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage {
                queries += query
                return VideoPage(emptyList(), 0, null)
            }
        }
        val controller = FeedController(source, this)
        controller.selectCategory("music_sound")
        controller.selectSort(VideoSort.Newest)
        controller.search("sm9", resetFilters = true, scope = SearchScope.Tag)
        advanceUntilIdle()
        controller.search("another tag")
        advanceUntilIdle()
        assertEquals(listOf(FeedQuery("sm9", SearchScope.Tag), FeedQuery("another tag", SearchScope.Tag)), queries)
        controller.selectCategory("music_sound")
        advanceUntilIdle()
        controller.selectSort(VideoSort.Newest)
        advanceUntilIdle()
        controller.selectScope(SearchScope.Keyword)
        advanceUntilIdle()
        assertEquals(FeedQuery("another tag", SearchScope.Keyword), queries.last())
    }
}
