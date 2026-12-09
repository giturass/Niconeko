package io.ericlee.niconeko.data.live

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveFeedControllerTest {
    @Test fun `missing signed in credential does not issue a guest request`() = runTest {
        var calls = 0
        val controller = LiveFeedController(this, object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage {
                calls += 1
                return LivePage(emptyList(), null, 0)
            }
        })
        controller.accountChanged(1, true)
        controller.activate(); runCurrent()
        assertEquals(0, calls)
        assertNotNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `account change cancels old result reloads active feed and freezes each request identity`() = runTest {
        val stale = CompletableDeferred<LivePage>()
        val sessions = mutableListOf<String?>()
        var session: String? = "user_session_first"
        val controller = LiveFeedController(this, object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage {
                sessions += sessionCookie
                return if (sessionCookie == "user_session_first") withContext(NonCancellable) { stale.await() }
                else LivePage(listOf(program("lv2")), null, 1)
            }
        }, { session })
        controller.accountChanged(1, true)
        assertEquals(1L, controller.state.value.accountRevision)
        controller.activate()
        session = "user_session_changed_before_execution"
        runCurrent()
        assertEquals(listOf("user_session_first"), sessions)
        session = "user_session_second"
        controller.accountChanged(2, true)
        assertEquals(2L, controller.state.value.accountRevision)
        assertTrue(controller.state.value.programs.isEmpty())
        runCurrent()
        assertEquals("lv2", controller.state.value.programs.single().id)
        assertEquals(2L, controller.state.value.accountRevision)
        stale.complete(LivePage(listOf(program("lv1")), null, 1)); runCurrent()
        assertEquals("lv2", controller.state.value.programs.single().id)
        controller.accountChanged(2, true); runCurrent()
        assertEquals(listOf("user_session_first", "user_session_second"), sessions)
    }

    @Test fun `logout clears inactive account cards and reentry sends no credential`() = runTest {
        val sessions = mutableListOf<String?>()
        var session: String? = "user_session_first"
        val controller = LiveFeedController(this, object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage {
                sessions += sessionCookie
                return LivePage(listOf(program(if (sessionCookie == null) "lv2" else "lv1")), null, 1)
            }
        }, { session })
        controller.accountChanged(1, true)
        controller.submit("原词")
        assertEquals(1L, controller.state.value.accountRevision)
        runCurrent()
        controller.cancel()
        session = null
        controller.accountChanged(2, false); runCurrent()
        assertEquals(2L, controller.state.value.accountRevision)
        assertTrue(controller.state.value.programs.isEmpty())
        assertEquals("原词", controller.state.value.query)
        assertEquals(1, sessions.size)
        controller.activate(); runCurrent()
        assertEquals(listOf("user_session_first", null), sessions)
        assertEquals("lv2", controller.state.value.programs.single().id)
        assertEquals(2L, controller.state.value.accountRevision)
    }

    @Test fun `activation loads once and page failure retries the same page without losing first page`() = runTest {
        val calls = mutableListOf<Pair<String, Int>>()
        var failSecond = true
        val source = object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage {
                calls += query to page
                if (page == 2 && failSecond) { failSecond = false; throw LiveDiscoveryException("暂时失败") }
                return if (page == 1) LivePage(listOf(program("lv1")), 2, 51) else LivePage(listOf(program("lv2")), null, 51)
            }
        }
        val controller = LiveFeedController(this, source)
        controller.activate(); runCurrent()
        controller.activate(); runCurrent()
        assertEquals(1, calls.size)
        controller.loadMore(); controller.loadMore(); runCurrent()
        assertEquals(listOf("lv1"), controller.state.value.programs.map { it.id })
        assertEquals("暂时失败", controller.state.value.error)
        assertTrue(controller.state.value.hasMore)
        controller.loadMore(); runCurrent()
        assertEquals(listOf("lv1", "lv2"), controller.state.value.programs.map { it.id })
        assertEquals(listOf(1, 2, 2), calls.map { it.second })
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `new search cancels old request and late result cannot overwrite the new feed`() = runTest {
        val stale = CompletableDeferred<LivePage>()
        val source = object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage =
                if (query == "旧词") withContext(NonCancellable) { stale.await() }
                else LivePage(listOf(program("lv2")), null, 1)
        }
        val controller = LiveFeedController(this, source)
        controller.submit("旧词"); runCurrent()
        controller.submit("新词"); runCurrent()
        assertEquals("新词", controller.state.value.query)
        assertEquals("lv2", controller.state.value.programs.single().id)
        stale.complete(LivePage(listOf(program("lv1")), null, 1)); runCurrent()
        assertEquals("lv2", controller.state.value.programs.single().id)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `leaving during first request prevents late result and reloads on return`() = runTest {
        val stale = CompletableDeferred<LivePage>()
        var calls = 0
        val source = object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage {
                calls += 1
                return if (calls == 1) withContext(NonCancellable) { stale.await() }
                else LivePage(listOf(program("lv2")), null, 1)
            }
        }
        val controller = LiveFeedController(this, source)
        controller.activate(); runCurrent(); controller.cancel()
        assertFalse(controller.state.value.loading)
        controller.activate(); runCurrent()
        stale.complete(LivePage(listOf(program("lv1")), null, 1)); runCurrent()
        assertEquals(2, calls)
        assertEquals("lv2", controller.state.value.programs.single().id)
    }

    @Test fun `repeated page and non sequential next page fail without discarding confirmed cards`() = runTest {
        var badNext = false
        val source = object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?) = LivePage(listOf(program("lv1")),
                if (badNext) 9 else page + 1, 200)
        }
        val controller = LiveFeedController(this, source)
        controller.activate(); runCurrent()
        controller.loadMore(); runCurrent()
        assertNotNull(controller.state.value.error)
        assertEquals(listOf("lv1"), controller.state.value.programs.map { it.id })
        badNext = true
        controller.refresh(); runCurrent()
        assertTrue(controller.state.value.programs.isEmpty())
        assertFalse(controller.state.value.hasMore)
        assertNotNull(controller.state.value.error)
    }

    @Test fun `confirmed empty recommendation is an explicit empty state with no extra page`() = runTest {
        val controller = LiveFeedController(this, object : LiveSource {
            override suspend fun feed(query: String, page: Int, sessionCookie: String?) = LivePage(emptyList(), null, 0)
        })
        controller.activate(); runCurrent()
        assertTrue(controller.state.value.programs.isEmpty())
        assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.hasMore)
        assertNull(controller.state.value.error)
    }

    private fun program(id: String) = LiveProgram(id, "真实直播 $id")
}
