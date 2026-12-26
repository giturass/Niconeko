package io.ericlee.niconeko.data.actions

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
class RemoteLibraryControllerTest {
    private val firstList = FavoriteList("1", "音乐")
    private val secondList = FavoriteList("2", "动画")
    private val first = Video("sm9", "甲", "")
    private val second = Video("sm10", "乙", "")
    private val third = Video("sm11", "丙", "")

    @Test fun `anonymous library selection has no network request and reports required login`() = runTest {
        val source = FakeSource()
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(0, false)
        controller.select("Favorites")
        controller.refresh()
        controller.loadMore()
        controller.selectList("1")
        controller.select("WatchLater")
        advanceUntilIdle()
        assertTrue(controller.state.value.requiresLogin)
        assertEquals("WatchLater", controller.state.value.kind)
        assertTrue(controller.state.value.videos.isEmpty())
        assertEquals(0, source.listReads)
        assertTrue(source.pages.isEmpty())
    }

    @Test fun `empty account mylists show empty state without requesting video pages`() = runTest {
        val source = object : FakeSource() {
            override suspend fun libraryLists(): List<FavoriteList> { listReads++; return emptyList() }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true)
        controller.select("Favorites")
        advanceUntilIdle()
        assertEquals(1, source.listReads)
        assertTrue(source.pages.isEmpty())
        assertTrue(controller.state.value.lists.isEmpty())
        assertTrue(controller.state.value.videos.isEmpty())
        assertNull(controller.state.value.selectedListId)
        assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.hasMore)
        assertNull(controller.state.value.error)
    }

    @Test fun `switching kind ignores a late old page and loads watch later with null list id`() = runTest {
        val late = CompletableDeferred<RemoteVideoPage>()
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return if (listId != null) withContext(NonCancellable) { late.await() }
                else result(second)
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select("Favorites")
        runCurrent()
        controller.select("WatchLater")
        runCurrent()
        assertEquals(listOf(second), controller.state.value.videos)
        assertEquals("WatchLater", controller.state.value.kind)
        late.complete(result(first))
        runCurrent()
        assertEquals(listOf(second), controller.state.value.videos)
        assertTrue(controller.state.value.lists.isEmpty())
        assertNull(controller.state.value.selectedListId)
        assertEquals(listOf("1" to 1, null to 1), source.pages)
    }

    @Test fun `switching account clears cached data and rejects previous identity page`() = runTest {
        val late = CompletableDeferred<RemoteVideoPage>()
        var oldAccount = true
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return if (oldAccount) withContext(NonCancellable) { late.await() } else result(second)
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select("WatchLater")
        runCurrent()
        oldAccount = false
        controller.accountChanged(2, true)
        assertTrue(controller.state.value.videos.isEmpty())
        assertTrue(controller.state.value.loading)
        runCurrent()
        late.complete(result(first))
        runCurrent()
        assertEquals(listOf(second), controller.state.value.videos)
        assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.requiresLogin)
        controller.accountChanged(3, false)
        assertTrue(controller.state.value.videos.isEmpty())
        assertTrue(controller.state.value.requiresLogin)
        assertTrue(controller.state.value.lists.isEmpty())
    }

    @Test fun `switching mylist clears old rows and old response cannot overwrite the selected list`() = runTest {
        val late = CompletableDeferred<RemoteVideoPage>()
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return if (listId == "1") withContext(NonCancellable) { late.await() } else result(second)
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select("Favorites")
        runCurrent()
        assertEquals("1", controller.state.value.selectedListId)
        controller.selectList("2")
        assertTrue(controller.state.value.videos.isEmpty())
        runCurrent()
        late.complete(result(first))
        runCurrent()
        assertEquals("2", controller.state.value.selectedListId)
        assertEquals(listOf(second), controller.state.value.videos)
        assertEquals(listOf("1" to 1, "2" to 1), source.pages)
        controller.selectList("missing")
        controller.selectList("2")
        runCurrent()
        assertEquals(2, source.pages.size)
    }

    @Test fun `late old mylist catalog does not trigger a video request after kind changes`() = runTest {
        val late = CompletableDeferred<List<FavoriteList>>()
        val source = object : FakeSource() {
            override suspend fun libraryLists(): List<FavoriteList> {
                listReads++
                return withContext(NonCancellable) { late.await() }
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select("Favorites")
        runCurrent()
        controller.select("WatchLater")
        runCurrent()
        late.complete(listOf(firstList))
        runCurrent()
        assertEquals(listOf(null to 1), source.pages)
        assertEquals("WatchLater", controller.state.value.kind)
        assertTrue(controller.state.value.lists.isEmpty())
        assertNull(controller.state.value.selectedListId)
    }

    @Test fun `failed load more keeps existing rows and retry requests exactly the failed page`() = runTest {
        var failSecondPage = true
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return when (page) {
                    1 -> result(first, hasMore = true)
                    2 -> {
                        if (failSecondPage) throw VideoActionException("第二页加载失败", true)
                        result(second, hasMore = true)
                    }
                    else -> result(third)
                }
            }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true)
        controller.select("WatchLater")
        advanceUntilIdle()
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(first), controller.state.value.videos)
        assertEquals("第二页加载失败", controller.state.value.error)
        assertTrue(controller.state.value.requiresLogin)
        assertTrue(controller.state.value.hasMore)
        assertFalse(controller.state.value.loadingMore)
        failSecondPage = false
        controller.loadMore()
        advanceUntilIdle()
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.requiresLogin)
        assertEquals(listOf(first, second), controller.state.value.videos)
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(first, second, third), controller.state.value.videos)
        assertEquals(listOf(null to 1, null to 2, null to 2, null to 3), source.pages)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `filtered empty pages still permit continuation and repeated videos are deduplicated`() = runTest {
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return when (page) {
                    1 -> RemoteVideoPage(emptyList(), 200, true, true)
                    2 -> RemoteVideoPage(listOf(first, first, second), 200, true)
                    else -> RemoteVideoPage(listOf(second, third), 200, false)
                }
            }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true)
        controller.select("WatchLater")
        advanceUntilIdle()
        assertTrue(controller.state.value.videos.isEmpty())
        assertTrue(controller.state.value.hasMore)
        assertTrue(controller.state.value.hasUnavailableItems)
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(first, second), controller.state.value.videos)
        assertTrue(controller.state.value.hasUnavailableItems)
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(first, second, third), controller.state.value.videos)
        assertTrue(controller.state.value.hasUnavailableItems)
        assertFalse(controller.state.value.hasMore)
        controller.loadMore()
        advanceUntilIdle()
        assertEquals(listOf(null to 1, null to 2, null to 3), source.pages)
    }

    @Test fun `canceling a page rejects late errors and retry resumes the same page`() = runTest {
        val late = CompletableDeferred<Unit>()
        var delayed = true
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                if (page == 1) return result(first, hasMore = true)
                if (delayed) {
                    withContext(NonCancellable) { late.await() }
                    throw VideoActionException("旧取消请求失败", true)
                }
                return result(second)
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select("WatchLater")
        runCurrent()
        controller.loadMore()
        runCurrent()
        controller.cancel()
        delayed = false
        controller.loadMore()
        runCurrent()
        late.complete(Unit)
        runCurrent()
        assertEquals(listOf(first, second), controller.state.value.videos)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.requiresLogin)
        assertFalse(controller.state.value.loadingMore)
        assertEquals(listOf(null to 1, null to 2, null to 2), source.pages)
    }

    @Test fun `refresh preserves selected mylist if available and falls back only when removed`() = runTest {
        var catalog = listOf(firstList, secondList)
        val source = object : FakeSource() {
            override suspend fun libraryLists(): List<FavoriteList> { listReads++; return catalog }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true)
        controller.select("Favorites")
        advanceUntilIdle()
        controller.selectList("2")
        advanceUntilIdle()
        controller.refresh()
        advanceUntilIdle()
        assertEquals("2", controller.state.value.selectedListId)
        assertEquals("2" to 1, source.pages.last())
        catalog = listOf(firstList)
        controller.refresh()
        advanceUntilIdle()
        assertEquals("1", controller.state.value.selectedListId)
        assertEquals("1" to 1, source.pages.last())
    }

    @Test fun `closing selection rejects late page and unsupported kind cannot request a library`() = runTest {
        val late = CompletableDeferred<RemoteVideoPage>()
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return withContext(NonCancellable) { late.await() }
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select("WatchLater")
        runCurrent()
        controller.select(null)
        late.complete(result(first))
        runCurrent()
        assertTrue(controller.state.value.videos.isEmpty())
        assertFalse(controller.state.value.loading)
        controller.loadMore()
        controller.refresh()
        controller.select("History")
        runCurrent()
        assertEquals(1, source.pages.size)
    }

    @Test fun `first page failure can be explicitly refreshed without skipping to another page`() = runTest {
        var fail = true
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                if (fail) throw VideoActionException("登录已失效", true)
                return result(first)
            }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true)
        controller.select("WatchLater")
        advanceUntilIdle()
        assertTrue(controller.state.value.requiresLogin)
        assertNotNull(controller.state.value.error)
        assertTrue(controller.state.value.videos.isEmpty())
        fail = false
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf(null to 1, null to 1), source.pages)
        assertEquals(listOf(first), controller.state.value.videos)
        assertFalse(controller.state.value.requiresLogin)
        assertNull(controller.state.value.error)
    }

    @Test fun `selected collection deletion refreshes official catalog then falls back or shows truly empty catalog`() = runTest {
        val accepted = CompletableDeferred<Unit>()
        var catalog = listOf(firstList, secondList)
        val deletions = mutableListOf<String>()
        val source = object : FakeSource() {
            override suspend fun libraryLists(): List<FavoriteList> { listReads++; return catalog }
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return result(if (listId == "2") second else first)
            }
            override suspend fun deleteFavoriteList(listId: String) {
                deletions += listId
                if (listId == "2") accepted.await()
                catalog = catalog.filterNot { it.id == listId }
            }
        }
        var changed = 0
        val controller = RemoteLibraryController(this, source) { changed++ }
        controller.accountChanged(1, true); controller.select("Favorites"); advanceUntilIdle()
        controller.selectList("2"); advanceUntilIdle()
        controller.deleteFavoriteList("2"); controller.deleteFavoriteList("2"); runCurrent()
        controller.selectList("1")
        assertEquals("2", controller.state.value.selectedListId)
        assertEquals(listOf(firstList, secondList), controller.state.value.lists)
        assertTrue(controller.state.value.updating)
        accepted.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("2"), deletions)
        assertEquals("1", controller.state.value.selectedListId)
        assertEquals(listOf(firstList), controller.state.value.lists)
        assertEquals(listOf(first), controller.state.value.videos)
        assertFalse(controller.state.value.updating)
        val pageReads = source.pages.size
        controller.deleteFavoriteList("1"); advanceUntilIdle()
        assertTrue(controller.state.value.lists.isEmpty())
        assertTrue(controller.state.value.videos.isEmpty())
        assertNull(controller.state.value.selectedListId)
        assertEquals(pageReads, source.pages.size)
        assertFalse(controller.state.value.hasMore)
        assertEquals(2, changed)
    }

    @Test fun `uncertain collection deletion cannot replay until directory refresh confirms current selection`() = runTest {
        var catalog = listOf(firstList, secondList)
        val deletions = mutableListOf<String>()
        val source = object : FakeSource() {
            override suspend fun libraryLists(): List<FavoriteList> { listReads++; return catalog }
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage { pages += listId to page; return result(first, true) }
            override suspend fun deleteFavoriteList(listId: String) {
                deletions += listId
                catalog = catalog.filterNot { it.id == listId }
                throw VideoActionException("删除结果未确认")
            }
        }
        var changed = 0
        val controller = RemoteLibraryController(this, source) { changed++ }
        controller.accountChanged(1, true); controller.select("Favorites"); advanceUntilIdle()
        controller.selectList("2"); advanceUntilIdle()
        controller.deleteFavoriteList("2"); advanceUntilIdle()
        assertEquals(listOf(firstList, secondList), controller.state.value.lists)
        assertNotNull(controller.state.value.error)
        assertFalse(controller.state.value.hasMore)
        controller.deleteFavoriteList("2"); controller.loadMore(); controller.selectList("1"); advanceUntilIdle()
        assertEquals(listOf("2"), deletions)
        controller.refresh(); advanceUntilIdle()
        assertEquals(listOf(firstList), controller.state.value.lists)
        assertEquals("1", controller.state.value.selectedListId)
        assertNull(controller.state.value.error)
        assertEquals(2, changed)
    }

    @Test fun `account switch cancels list deletion and late result cannot load new account from old operation`() = runTest {
        val late = CompletableDeferred<Unit>()
        var newAccount = false
        val source = object : FakeSource() {
            override suspend fun libraryLists(): List<FavoriteList> { listReads++; return if (newAccount) listOf(secondList) else listOf(firstList) }
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage { pages += listId to page; return result(if (newAccount) second else first) }
            override suspend fun deleteFavoriteList(listId: String) { withContext(NonCancellable) { late.await() } }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true); controller.select("Favorites"); runCurrent()
        controller.deleteFavoriteList("1"); runCurrent()
        newAccount = true
        controller.accountChanged(2, true); runCurrent()
        late.complete(Unit); runCurrent()
        assertEquals(listOf(secondList), controller.state.value.lists)
        assertEquals(listOf(second), controller.state.value.videos)
        assertEquals("2", controller.state.value.selectedListId)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.updating)
        assertEquals(2, source.listReads)
    }

    @Test fun `canceling deletion requires a catalog recheck rather than another delete or old page`() = runTest {
        val pending = CompletableDeferred<Unit>()
        val deletions = mutableListOf<String>()
        val source = object : FakeSource() {
            override suspend fun deleteFavoriteList(listId: String) { deletions += listId; pending.await() }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true); controller.select("Favorites"); runCurrent()
        controller.deleteFavoriteList("1"); runCurrent()
        controller.cancel()
        assertNotNull(controller.state.value.error)
        assertFalse(controller.state.value.updating)
        controller.deleteFavoriteList("1"); controller.loadMore(); runCurrent()
        assertEquals(listOf("1"), deletions)
        controller.refresh(); runCurrent()
        assertNull(controller.state.value.error)
        assertEquals("1", controller.state.value.selectedListId)
        assertEquals(2, source.listReads)
    }

    @Test fun `only known selected account mylist can be deleted and watch later cannot be treated as a collection`() = runTest {
        val deletions = mutableListOf<String>()
        val source = object : FakeSource() {
            override suspend fun deleteFavoriteList(listId: String) { deletions += listId }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(0, false); controller.select("Favorites"); controller.deleteFavoriteList("1"); advanceUntilIdle()
        controller.accountChanged(1, true); controller.select("WatchLater"); advanceUntilIdle()
        controller.deleteFavoriteList("1")
        controller.select("Favorites"); advanceUntilIdle()
        controller.deleteFavoriteList("missing"); controller.deleteFavoriteList("2"); advanceUntilIdle()
        assertTrue(deletions.isEmpty())
    }

    @Test fun `leaving and returning to a loaded library preserves its pages and cursor`() = runTest {
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return RemoteVideoPage(listOf(when (page) { 1 -> first; 2 -> second; else -> third }), 3, page < 3)
            }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true); controller.select("WatchLater"); advanceUntilIdle()
        controller.loadMore(); advanceUntilIdle()
        controller.select(null)
        assertEquals(listOf(first, second), controller.state.value.videos)
        controller.select("WatchLater"); advanceUntilIdle()
        assertEquals(listOf(1, 2), source.pages.map { it.second })
        controller.loadMore(); advanceUntilIdle()
        assertEquals(listOf(first, second, third), controller.state.value.videos)
        assertEquals(listOf(1, 2, 3), source.pages.map { it.second })
    }

    @Test fun `library writes while inactive cause a fresh read when returning`() = runTest {
        var items = listOf(first)
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                return RemoteVideoPage(items, items.size, false)
            }
        }
        val controller = RemoteLibraryController(this, source)
        controller.accountChanged(1, true); controller.select("WatchLater"); advanceUntilIdle()
        controller.select(null); items = listOf(second); controller.changed()
        controller.select("WatchLater"); advanceUntilIdle()
        assertEquals(listOf(second), controller.state.value.videos)
        assertEquals(2, source.pages.size)
    }

    @Test fun `resuming a background library request retries only the interrupted page`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var secondReads = 0
        val source = object : FakeSource() {
            override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
                pages += listId to page
                if (page == 1) return RemoteVideoPage(listOf(first), 2, true)
                if (++secondReads == 1) gate.await()
                return RemoteVideoPage(listOf(second), 2, false)
            }
        }
        val controller = RemoteLibraryController(backgroundScope, source)
        controller.accountChanged(1, true); controller.select("WatchLater"); runCurrent()
        controller.loadMore(); runCurrent(); controller.cancel(); controller.resume(); runCurrent()
        assertEquals(listOf(first, second), controller.state.value.videos)
        assertEquals(listOf(1, 2, 2), source.pages.map { it.second })
        controller.cancel()
    }

    private open inner class FakeSource : VideoLibrarySource {
        var listReads = 0
        val pages = mutableListOf<Pair<String?, Int>>()
        override suspend fun libraryLists(): List<FavoriteList> { listReads++; return listOf(firstList, secondList) }
        override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage { pages += listId to page; return result(first) }
    }

    private fun result(video: Video, hasMore: Boolean = false) = RemoteVideoPage(listOf(video), 3, hasMore)
}
