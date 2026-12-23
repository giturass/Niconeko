package io.ericlee.niconeko.data.notifications

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsControllerTest {
    @Test fun `read acknowledgement rejection exposes login and preserves unread state`() = runTest {
        val source = FakeSource().apply {
            markResult = { _, _ -> throw NotificationsException("登录已失效，请重新登录。", requiresLogin = true) }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        controller.markRead("first"); runCurrent()
        assertTrue(controller.state.value.requiresLogin)
        assertFalse(controller.state.value.items.single().read)
        assertNotNull(controller.state.value.error)
        controller.markRead("first"); runCurrent()
        assertEquals(1, source.writes.size)
    }

    @Test fun `guest cannot read or mark messages and has no invented unread state`() = runTest {
        val source = FakeSource()
        val controller = NotificationsController(backgroundScope, source)
        controller.accountChanged(null, 0)
        controller.foregroundActive(true)
        controller.select(true)
        controller.refreshUnread(); controller.refresh(); controller.loadMore(); controller.markRead("first")
        runCurrent()
        assertTrue(controller.state.value.requiresLogin)
        assertNull(controller.state.value.hasUnread)
        assertNull(controller.state.value.unreadCount)
        assertTrue(source.pages.isEmpty())
        assertTrue(source.bells.isEmpty())
        assertTrue(source.writes.isEmpty())
    }

    @Test fun `bell boolean and important count never become a total unread count`() = runTest {
        val source = FakeSource().apply {
            bellResult = { true }
            pageResult = { _, _ -> NotificationPage(listOf(item("first")), null, importantUnreadCount = 99) }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        assertEquals(true, controller.state.value.hasUnread)
        assertNull(controller.state.value.unreadCount)
        source.bellResult = { false }
        controller.refreshUnread(); runCurrent()
        assertEquals(false, controller.state.value.hasUnread)
        assertNull(controller.state.value.unreadCount)
        assertFalse(controller.state.value.items.single().read)
    }

    @Test fun `switching account rejects previous late page and bell success and deliveries`() = runTest {
        val oldPage = CompletableDeferred<NotificationPage>()
        val oldBell = CompletableDeferred<Boolean>()
        val received = mutableListOf<Pair<String, List<NotificationItem>>>()
        val source = FakeSource().apply {
            pageResult = { _, session -> if (session == "session-A") withContext(NonCancellable) { oldPage.await() }
                else NotificationPage(listOf(item("second")), null) }
            bellResult = { session -> if (session == "session-A") withContext(NonCancellable) { oldBell.await() } else false }
        }
        val controller = NotificationsController(backgroundScope, source) { id, items -> received += id to items }
        activate(controller); runCurrent()
        source.session = "session-B"
        controller.accountChanged("2", 2); runCurrent()
        assertEquals(listOf("second"), controller.state.value.items.map { it.id })
        oldPage.complete(NotificationPage(listOf(item("first")), 20))
        oldBell.complete(true); runCurrent()
        assertEquals(2L, controller.state.value.accountRevision)
        assertEquals(listOf("second"), controller.state.value.items.map { it.id })
        assertEquals(false, controller.state.value.hasUnread)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
        assertEquals(listOf("2"), received.map { it.first })
        assertEquals(listOf(0 to "session-A", 0 to "session-B"), source.pages)
    }

    @Test fun `switching account rejects previous late page and bell failure`() = runTest {
        val oldPage = CompletableDeferred<Unit>()
        val oldBell = CompletableDeferred<Unit>()
        val source = FakeSource().apply {
            pageResult = { _, session -> if (session == "session-A") withContext(NonCancellable) {
                oldPage.await(); throw NotificationsException("旧账号失效", requiresLogin = true)
            } else NotificationPage(listOf(item("second")), null) }
            bellResult = { session -> if (session == "session-A") withContext(NonCancellable) {
                oldBell.await(); throw NotificationsException("旧账号失效", requiresLogin = true)
            } else true }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        source.session = "session-B"
        controller.accountChanged("2", 2); runCurrent()
        oldPage.complete(Unit); oldBell.complete(Unit); runCurrent()
        assertEquals(listOf("second"), controller.state.value.items.map { it.id })
        assertEquals(true, controller.state.value.hasUnread)
        assertFalse(controller.state.value.requiresLogin)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `replaced session revision for same user rejects old page and bell`() = runTest {
        val oldPage = CompletableDeferred<NotificationPage>()
        val oldBell = CompletableDeferred<Boolean>()
        val source = FakeSource().apply {
            pageResult = { _, session -> if (session == "session-A") withContext(NonCancellable) { oldPage.await() }
                else NotificationPage(listOf(item("new-session")), null) }
            bellResult = { session -> if (session == "session-A") withContext(NonCancellable) { oldBell.await() } else false }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        source.session = "session-B"
        controller.accountChanged("1", 2); runCurrent()
        oldPage.complete(NotificationPage(listOf(item("old-session")), null))
        oldBell.complete(true); runCurrent()
        assertEquals(2L, controller.state.value.accountRevision)
        assertEquals(listOf("new-session"), controller.state.value.items.map { it.id })
        assertEquals(false, controller.state.value.hasUnread)
    }

    @Test fun `pagination deduplicates ids and never repeats a terminal page`() = runTest {
        val source = FakeSource().apply {
            pageResult = { offset, _ -> when (offset) {
                0 -> NotificationPage(listOf(item("first")), 20)
                else -> NotificationPage(listOf(item("first"), item("second")), null)
            } }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        controller.loadMore(); controller.loadMore(); runCurrent()
        assertEquals(listOf("first", "second"), controller.state.value.items.map { it.id })
        assertEquals(listOf(0, 20), source.pages.map { it.first })
        assertFalse(controller.state.value.hasMore)
        controller.loadMore(); runCurrent()
        assertEquals(2, source.pages.size)
        assertFalse(controller.state.value.loadingMore)
    }

    @Test fun `failed next page keeps its offset and can retry without losing loaded messages`() = runTest {
        var failed = true
        val source = FakeSource().apply {
            pageResult = { offset, _ -> if (offset == 0) NotificationPage(listOf(item("first")), 20)
                else if (failed) throw IOException() else NotificationPage(listOf(item("second")), null) }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        controller.loadMore(); runCurrent()
        assertEquals(listOf("first"), controller.state.value.items.map { it.id })
        assertNotNull(controller.state.value.error)
        assertTrue(controller.state.value.hasMore)
        assertFalse(controller.state.value.loadingMore)
        failed = false
        controller.loadMore(); runCurrent()
        assertEquals(listOf(0, 20, 20), source.pages.map { it.first })
        assertEquals(listOf("first", "second"), controller.state.value.items.map { it.id })
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `regressing or empty next page cannot replace loaded messages or advance cursor`() = runTest {
        for (invalid in listOf(NotificationPage(listOf(item("bad")), 20), NotificationPage(emptyList(), 40))) {
            var failed = true
            val source = FakeSource().apply {
                pageResult = { offset, _ -> if (offset == 0) NotificationPage(listOf(item("first")), 20)
                    else if (failed) invalid else NotificationPage(listOf(item("second")), null) }
            }
            val controller = NotificationsController(backgroundScope, source)
            activate(controller); runCurrent()
            controller.loadMore(); runCurrent()
            assertEquals(listOf("first"), controller.state.value.items.map { it.id })
            assertNotNull(controller.state.value.error)
            assertTrue(controller.state.value.hasMore)
            failed = false
            controller.loadMore(); runCurrent()
            assertEquals(listOf(0, 20, 20), source.pages.map { it.first })
            assertEquals(listOf("first", "second"), controller.state.value.items.map { it.id })
        }
    }

    @Test fun `leaving inbox cancels pending page and selecting it again can resume`() = runTest {
        val late = CompletableDeferred<NotificationPage>()
        var requests = 0
        val received = mutableListOf<String>()
        val source = FakeSource().apply {
            pageResult = { _, _ -> if (++requests == 1) withContext(NonCancellable) { late.await() }
                else NotificationPage(listOf(item("resumed")), null) }
        }
        val controller = NotificationsController(backgroundScope, source) { _, items -> received += items.map { it.id } }
        activate(controller); runCurrent()
        controller.select(false)
        assertFalse(controller.state.value.loading)
        late.complete(NotificationPage(listOf(item("cancelled")), null)); runCurrent()
        assertTrue(controller.state.value.items.isEmpty())
        assertTrue(received.isEmpty())
        controller.select(true); runCurrent()
        assertEquals(listOf("resumed"), controller.state.value.items.map { it.id })
        assertEquals(listOf("resumed"), received)
        assertEquals(2, requests)
    }

    @Test fun `read state changes only after official write confirms and duplicate clicks share one write`() = runTest {
        val confirmed = CompletableDeferred<Unit>()
        val received = mutableListOf<NotificationItem>()
        val source = FakeSource().apply { markResult = { _, _ -> confirmed.await() } }
        val controller = NotificationsController(backgroundScope, source) { _, items -> received += items }
        activate(controller); runCurrent()
        received.clear()
        controller.markRead("first"); controller.markRead("first"); runCurrent()
        assertFalse(controller.state.value.items.single().read)
        assertEquals(setOf("first"), controller.state.value.markingRead)
        assertEquals(listOf("first" to "session-A"), source.writes)
        assertTrue(received.isEmpty())
        confirmed.complete(Unit); runCurrent()
        assertTrue(controller.state.value.items.single().read)
        assertTrue(controller.state.value.markingRead.isEmpty())
        assertEquals(listOf(true), received.map { it.read })
        controller.markRead("first"); controller.markRead("missing"); runCurrent()
        assertEquals(1, source.writes.size)
        assertNull(controller.state.value.unreadCount)
    }

    @Test fun `failed read leaves unread item and permits a new user requested retry`() = runTest {
        var failed = true
        val source = FakeSource().apply {
            markResult = { _, _ -> if (failed) throw NotificationsException("已读写入失败") }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        controller.markRead("first"); runCurrent()
        assertFalse(controller.state.value.items.single().read)
        assertTrue(controller.state.value.markingRead.isEmpty())
        assertEquals("已读写入失败", controller.state.value.error)
        failed = false
        controller.markRead("first"); runCurrent()
        assertTrue(controller.state.value.items.single().read)
        assertNull(controller.state.value.error)
        assertEquals(2, source.writes.size)
    }

    @Test fun `background cancellation rejects late write and foreground resume can retry`() = runTest {
        val late = CompletableDeferred<Unit>()
        var requests = 0
        val received = mutableListOf<NotificationItem>()
        val source = FakeSource().apply {
            markResult = { _, _ -> if (++requests == 1) withContext(NonCancellable) { late.await() } }
        }
        val controller = NotificationsController(backgroundScope, source) { _, items -> received += items }
        activate(controller); runCurrent()
        received.clear()
        controller.markRead("first"); runCurrent()
        controller.foregroundActive(false)
        assertTrue(controller.state.value.markingRead.isEmpty())
        late.complete(Unit); runCurrent()
        assertFalse(controller.state.value.items.single().read)
        assertTrue(received.isEmpty())
        controller.markRead("first"); runCurrent()
        assertEquals(1, source.writes.size)
        controller.foregroundActive(true); runCurrent()
        controller.markRead("first"); runCurrent()
        assertTrue(controller.state.value.items.single().read)
        assertEquals(2, source.writes.size)
    }

    @Test fun `switching account rejects old write completion for same notification id`() = runTest {
        val late = CompletableDeferred<Unit>()
        val received = mutableListOf<Pair<String, List<NotificationItem>>>()
        val source = FakeSource().apply { markResult = { _, _ -> withContext(NonCancellable) { late.await() } } }
        val controller = NotificationsController(backgroundScope, source) { id, items -> received += id to items }
        activate(controller); runCurrent()
        controller.markRead("first"); runCurrent()
        source.session = "session-B"
        controller.accountChanged("2", 2); runCurrent()
        received.clear()
        late.complete(Unit); runCurrent()
        assertEquals(2L, controller.state.value.accountRevision)
        assertFalse(controller.state.value.items.single().read)
        assertTrue(controller.state.value.markingRead.isEmpty())
        assertTrue(received.isEmpty())
        assertEquals(listOf("first" to "session-A"), source.writes)
    }

    @Test fun `pagination stops at one hundred successful pages and refresh resets the bound`() = runTest {
        val source = FakeSource().apply { pageResult = { offset, _ -> NotificationPage(listOf(item("item-$offset")), offset + 1) } }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        repeat(99) { controller.loadMore(); runCurrent() }
        assertEquals(100, source.pages.size)
        assertEquals(100, controller.state.value.items.size)
        controller.loadMore(); runCurrent()
        assertEquals(100, source.pages.size)
        assertFalse(controller.state.value.hasMore)
        assertNotNull(controller.state.value.error)
        controller.refresh(); runCurrent()
        assertEquals(101, source.pages.size)
        assertEquals(listOf("item-0"), controller.state.value.items.map { it.id })
        assertTrue(controller.state.value.hasMore)
        assertNull(controller.state.value.error)
    }

    @Test fun `poll head sync merges new items preserves loaded tail pages and shifts next offset`() = runTest {
        var headStage = 0
        val source = FakeSource().apply {
            pageResult = { offset, _ ->
                when (offset) {
                    0 -> when (headStage) {
                        0 -> NotificationPage(listOf(item("n3"), item("n2")), nextOffset = 20)
                        1 -> NotificationPage(listOf(item("n4"), item("n3"), item("n2")), nextOffset = 20)
                        else -> throw IOException("transient head sync failure")
                    }
                    20 -> NotificationPage(listOf(item("n1")), nextOffset = 40)
                    41 -> NotificationPage(listOf(item("n0")), nextOffset = null)
                    else -> NotificationPage(emptyList(), nextOffset = null)
                }
            }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()
        controller.loadMore(); runCurrent()
        assertEquals(listOf("n3", "n2", "n1"), controller.state.value.items.map { it.id })

        // 60s background poll syncs head incrementally without dropping page 2 ("n1").
        headStage = 1
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(listOf("n4", "n3", "n2", "n1"), controller.state.value.items.map { it.id })
        assertFalse(controller.state.value.loading)
        assertNull(controller.state.value.error)

        // Transient head-sync network error must not erase items or show error banner.
        headStage = 2
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(listOf("n4", "n3", "n2", "n1"), controller.state.value.items.map { it.id })
        assertNull(controller.state.value.error)

        // Next loadMore uses shifted offset (40 + 1 newly inserted item = 41).
        controller.loadMore(); runCurrent()
        assertEquals(41, source.pages.last().first)
        assertEquals(listOf("n4", "n3", "n2", "n1", "n0"), controller.state.value.items.map { it.id })
    }

    @Test fun `failed refresh preserves next offset and distinguishes refresh loadMore and markRead errors`() = runTest {
        var failRefresh = false
        val source = FakeSource().apply {
            pageResult = { offset, _ ->
                if (offset == 0) {
                    if (failRefresh) throw IOException("refresh failed")
                    NotificationPage(listOf(item("first")), nextOffset = 20)
                } else {
                    NotificationPage(listOf(item("second")), nextOffset = null)
                }
            }
            markResult = { _, _ -> throw NotificationsException("mark failed") }
        }
        val controller = NotificationsController(backgroundScope, source)
        activate(controller); runCurrent()

        failRefresh = true
        controller.refresh(); runCurrent()
        assertEquals(NotificationErrorKind.Refresh, controller.state.value.errorKind)
        assertTrue(controller.state.value.hasMore)
        assertEquals(listOf("first"), controller.state.value.items.map { it.id })

        // Preserved nextOffset=20 still allows loading page 2 after a failed refresh.
        controller.loadMore(); runCurrent()
        assertEquals(20, source.pages.last().first)
        assertEquals(listOf("first", "second"), controller.state.value.items.map { it.id })
        assertNull(controller.state.value.errorKind)

        // MarkRead failure records MarkRead errorKind without corrupting pagination state.
        controller.markRead("first"); runCurrent()
        assertEquals(NotificationErrorKind.MarkRead, controller.state.value.errorKind)
    }

    @Test fun `confirmed read state survives stale refresh and head sync until account switch`() = runTest {
        val received = mutableListOf<List<NotificationItem>>()
        val source = FakeSource().apply {
            pageResult = { _, _ -> NotificationPage(listOf(item("first")), nextOffset = null) }
        }
        val controller = NotificationsController(backgroundScope, source) { _, items -> received += items }
        activate(controller); runCurrent()
        controller.markRead("first"); runCurrent()
        assertTrue(controller.state.value.items.single().read)

        // Server returns stale read=false on refresh; locally confirmed read stays true.
        received.clear()
        controller.refresh(); runCurrent()
        assertTrue(controller.state.value.items.single().read)
        assertTrue(received.last().single().read)

        // Switching account clears confirmedReadIds.
        source.session = "session-B"
        controller.accountChanged("2", 2); runCurrent()
        assertFalse(controller.state.value.items.single().read)
    }

    private fun activate(controller: NotificationsController) {
        controller.accountChanged("1", 1)
        controller.foregroundActive(true)
        controller.select(true)
    }

    private class FakeSource : NotificationSource {
        var session: String? = "session-A"
        val pages = mutableListOf<Pair<Int, String?>>()
        val bells = mutableListOf<String?>()
        val writes = mutableListOf<Pair<String, String?>>()
        var pageResult: suspend (Int, String?) -> NotificationPage = { _, _ -> NotificationPage(listOf(item("first")), null) }
        var bellResult: suspend (String?) -> Boolean = { false }
        var markResult: suspend (String, String?) -> Unit = { _, _ -> }
        override fun captureSession() = session
        override suspend fun page(offset: Int, sessionCookie: String?): NotificationPage {
            pages += offset to sessionCookie
            return pageResult(offset, sessionCookie)
        }
        override suspend fun bell(sessionCookie: String?): Boolean {
            bells += sessionCookie
            return bellResult(sessionCookie)
        }
        override suspend fun markRead(id: String, sessionCookie: String?) {
            writes += id to sessionCookie
            markResult(id, sessionCookie)
        }
    }

    companion object {
        private fun item(id: String) = NotificationItem(id, "消息 $id", "消息正文", null,
            "2026-12-10T08:00:00+09:00", read = false, targetUrl = null)
    }
}
