package io.ericlee.niconeko.data.recommendations

import io.ericlee.niconeko.data.Video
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
class RecommendationsControllerTest {
    @Test fun `queued request uses the account captured before coroutine dispatch`() = runTest {
        var selectedSession = "user_session_first_account"
        val sessions = mutableListOf<String?>()
        val source = object : RecommendationsSource {
            override fun captureSession(): String = selectedSession
            override suspend fun load(sessionCookie: String?): List<Video> {
                sessions += sessionCookie
                return listOf(video(if (sessionCookie == "user_session_first_account") 1 else 2))
            }
        }
        val controller = RecommendationsController(this, source)
        controller.accountChanged(1, true)
        assertEquals(1L, controller.state.value.accountRevision)
        controller.activate()
        assertEquals(1L, controller.state.value.accountRevision)
        selectedSession = "user_session_replacement_account"
        advanceUntilIdle()
        assertEquals(listOf("user_session_first_account"), sessions)
        assertEquals(1L, controller.state.value.accountRevision)
        val previousAccountPayload = controller.state.value
        controller.accountChanged(2, true)
        assertEquals(2L, controller.state.value.accountRevision)
        assertTrue(controller.state.value.feed.videos.isEmpty())
        // A downstream collector can still hold this earlier value; its account tag remains attached to its rows.
        assertEquals(1L, previousAccountPayload.accountRevision)
        assertEquals(listOf(video(1)), previousAccountPayload.feed.videos)
        controller.activate()
        advanceUntilIdle()
        assertEquals(listOf("user_session_first_account", "user_session_replacement_account"), sessions)
        assertEquals(2L, controller.state.value.accountRevision)
        assertEquals(listOf(video(2)), controller.state.value.feed.videos)
    }

    @Test fun `official more action reveals cached cards without inventing a request page`() = runTest {
        var calls = 0
        val all = (1..60).map { video(it) }
        val source = object : RecommendationsSource {
            override suspend fun load(sessionCookie: String?): List<Video> { calls++; return all + all.take(5) }
        }
        val controller = RecommendationsController(this, source)
        controller.accountChanged(1, true)
        controller.activate()
        advanceUntilIdle()
        assertEquals(all.take(25), controller.state.value.feed.videos)
        assertEquals(60, controller.state.value.feed.totalCount)
        assertTrue(controller.state.value.feed.hasMore)
        controller.loadMore()
        assertEquals(all.take(50), controller.state.value.feed.videos)
        controller.loadMore()
        controller.loadMore()
        assertEquals(all, controller.state.value.feed.videos)
        assertFalse(controller.state.value.feed.hasMore)
        controller.cancel()
        controller.activate()
        advanceUntilIdle()
        assertEquals(1, calls)
    }

    @Test fun `logout clears account cache switches to guest recommendations and ignores late account result`() = runTest {
        val old = CompletableDeferred<List<Video>>()
        val sessions = mutableListOf<String?>()
        var calls = 0
        val source = object : RecommendationsSource {
            override fun captureSession(): String = "user_session_active"
            override suspend fun load(sessionCookie: String?): List<Video> {
                sessions += sessionCookie
                return when (++calls) {
                    1 -> withContext(NonCancellable) { old.await() }
                    2 -> listOf(video(99)) // guest batch
                    else -> listOf(video(2)) // replacement account batch
                }
            }
        }
        val controller = RecommendationsController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.activate()
        runCurrent()
        controller.accountChanged(2, false)
        assertEquals(2L, controller.state.value.accountRevision)
        assertTrue(controller.state.value.feed.videos.isEmpty())
        assertFalse(controller.state.value.feed.loading)
        controller.activate()
        runCurrent()
        assertEquals(listOf(video(99)), controller.state.value.feed.videos)
        assertEquals(listOf("user_session_active", null), sessions)
        controller.accountChanged(3, true)
        assertEquals(3L, controller.state.value.accountRevision)
        controller.activate()
        runCurrent()
        old.complete(listOf(video(1)))
        runCurrent()
        assertEquals(listOf(video(2)), controller.state.value.feed.videos)
        assertEquals(3L, controller.state.value.accountRevision)
    }

    @Test fun `leaving during loading ignores its late result and activation restarts empty request`() = runTest {
        val old = CompletableDeferred<List<Video>>()
        var calls = 0
        val source = object : RecommendationsSource {
            override suspend fun load(sessionCookie: String?): List<Video> = if (++calls == 1) withContext(NonCancellable) { old.await() }
                else listOf(video(2))
        }
        val controller = RecommendationsController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.activate()
        runCurrent()
        controller.cancel()
        old.complete(listOf(video(1)))
        runCurrent()
        assertTrue(controller.state.value.feed.videos.isEmpty())
        assertFalse(controller.state.value.feed.loading)
        controller.activate()
        runCurrent()
        assertEquals(2, calls)
        assertEquals(listOf(video(2)), controller.state.value.feed.videos)
    }

    @Test fun `failure is retryable while a successful empty account batch remains empty`() = runTest {
        var calls = 0
        val source = object : RecommendationsSource {
            override suspend fun load(sessionCookie: String?): List<Video> {
                if (++calls == 1) throw IOException("do not show network internals")
                return emptyList()
            }
        }
        val controller = RecommendationsController(this, source)
        controller.accountChanged(1, true)
        controller.activate()
        advanceUntilIdle()
        assertNotNull(controller.state.value.feed.error)
        assertFalse(controller.state.value.feed.loading)
        controller.activate()
        advanceUntilIdle()
        assertNull(controller.state.value.feed.error)
        assertTrue(controller.state.value.feed.videos.isEmpty())
        controller.cancel()
        controller.activate()
        advanceUntilIdle()
        assertEquals(2, calls)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(3, calls)
    }

    private fun video(number: Int) = Video("sm$number", "视频 $number", "")
}
