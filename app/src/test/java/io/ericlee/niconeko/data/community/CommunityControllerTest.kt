package io.ericlee.niconeko.data.community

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
class CommunityControllerTest {
    private val first = Video("sm9", "First", "")
    private val second = Video("sm10", "Second", "")
    private val activity = FollowActivity("a1", first, "Author", "", "")

    @Test fun `changing ranking term discards late old response`() = runTest {
        val stale = CompletableDeferred<RankingPage>()
        val source = object : FakeSource() {
            override suspend fun ranking(term: RankingTerm, page: Int, featuredKey: String): RankingPage =
                if (term == RankingTerm.Daily) withContext(NonCancellable) { stale.await() }
                else RankingPage(listOf(second), null, emptyList(), "")
        }
        val controller = RankingController(backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.selectTerm(RankingTerm.Weekly); runCurrent()
        stale.complete(RankingPage(listOf(first), 2, emptyList(), "")); runCurrent()
        assertEquals(RankingTerm.Weekly, controller.state.value.term)
        assertEquals(listOf(second), controller.state.value.videos)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `ranking pagination retries failed page deduplicates and guards duplicate taps`() = runTest {
        var fails = true
        val pages = mutableListOf<Int>()
        val source = object : FakeSource() {
            override suspend fun ranking(term: RankingTerm, page: Int, featuredKey: String): RankingPage {
                pages += page
                if (page == 1) return RankingPage(listOf(first), 2, emptyList(), "")
                if (fails) throw IOException()
                return RankingPage(listOf(first, second), null, emptyList(), "")
            }
        }
        val controller = RankingController(this, source)
        controller.refresh(); advanceUntilIdle()
        controller.loadMore(); advanceUntilIdle()
        assertEquals(listOf(first), controller.state.value.videos)
        assertTrue(controller.state.value.hasMore)
        fails = false
        controller.loadMore(); controller.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2, 2), pages)
        assertEquals(listOf(first, second), controller.state.value.videos)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `official genres come from response and selection resets pages retaining selected key`() = runTest {
        val genres = listOf(RankingGenre("e9uj2uks", "総合"), RankingGenre("4eet3ca4", "ゲーム"))
        val requests = mutableListOf<Pair<String, Int>>()
        val source = object : FakeSource() {
            override suspend fun ranking(term: RankingTerm, page: Int, featuredKey: String): RankingPage {
                requests += featuredKey to page
                return RankingPage(listOf(first), page + 1, genres, genres.first { it.featuredKey == featuredKey }.label)
            }
        }
        val controller = RankingController(this, source)
        controller.refresh(); advanceUntilIdle()
        assertEquals(genres, controller.state.value.genres)
        controller.loadMore(); advanceUntilIdle()
        controller.selectGenre("made-up-category"); advanceUntilIdle()
        assertEquals(2, requests.size)
        controller.selectGenre("4eet3ca4"); advanceUntilIdle()
        assertEquals("4eet3ca4", controller.state.value.featuredKey)
        assertEquals("ゲーム", controller.state.value.label)
        controller.refresh(); advanceUntilIdle()
        controller.selectTerm(RankingTerm.Weekly); advanceUntilIdle()
        assertEquals(listOf("e9uj2uks" to 1, "e9uj2uks" to 2, "4eet3ca4" to 1,
            "4eet3ca4" to 1, "4eet3ca4" to 1), requests)
    }

    @Test fun `logout clears activity and prevents old private data returning`() = runTest {
        val stale = CompletableDeferred<ActivityPage>()
        val source = object : FakeSource() {
            override suspend fun activities(cursor: String?, limit: Int) = withContext(NonCancellable) { stale.await() }
        }
        val controller = ActivityController(backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.reset()
        stale.complete(ActivityPage(listOf(activity), "next")); runCurrent()
        assertEquals(ActivityState(), controller.state.value)
    }

    @Test fun `activity pagination deduplicates and stops a multi page cursor cycle`() = runTest {
        val cursors = mutableListOf<String?>()
        val source = object : FakeSource() {
            override suspend fun activities(cursor: String?, limit: Int): ActivityPage {
                cursors += cursor
                return ActivityPage(listOf(activity), if (cursor == "b") "a" else if (cursor == "a") "b" else "a")
            }
        }
        val controller = ActivityController(this, source)
        controller.refresh(); advanceUntilIdle()
        repeat(4) { controller.loadMore(); advanceUntilIdle() }
        assertEquals(listOf(null, "a", "b"), cursors)
        assertEquals(listOf(activity), controller.state.value.activities)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `expired session clears private activity but transient failure retains it`() = runTest {
        var failure: Exception = IOException()
        val source = object : FakeSource() {
            override suspend fun activities(cursor: String?, limit: Int): ActivityPage {
                if (cursor == null) return ActivityPage(listOf(activity), "next")
                throw failure
            }
        }
        val controller = ActivityController(this, source)
        controller.refresh(); advanceUntilIdle()
        controller.loadMore(); advanceUntilIdle()
        assertEquals(listOf(activity), controller.state.value.activities)
        assertFalse(controller.state.value.requiresLogin)
        failure = CommunityException("请重新登录", requiresLogin = true)
        controller.loadMore(); advanceUntilIdle()
        assertTrue(controller.state.value.activities.isEmpty())
        assertTrue(controller.state.value.requiresLogin)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `leaving screen cancels loading and rejects late results`() = runTest {
        val stale = CompletableDeferred<RankingPage>()
        val source = object : FakeSource() {
            override suspend fun ranking(term: RankingTerm, page: Int, featuredKey: String) =
                withContext(NonCancellable) { stale.await() }
        }
        val controller = RankingController(backgroundScope, source)
        controller.refresh(); runCurrent(); controller.cancel()
        assertFalse(controller.state.value.loading)
        stale.complete(RankingPage(listOf(first), 2, emptyList(), "")); runCurrent()
        assertTrue(controller.state.value.videos.isEmpty())
    }

    private open class FakeSource : CommunitySource {
        override suspend fun ranking(term: RankingTerm, page: Int, featuredKey: String) =
            RankingPage(emptyList(), null, emptyList(), "")
        override suspend fun activities(cursor: String?, limit: Int) = ActivityPage(emptyList(), null)
    }
}
