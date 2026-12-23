package io.ericlee.niconeko.data.actions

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
class VideoActionControllerTest {
    private val first = Video("sm9", "甲", "")
    private val second = Video("sm10", "乙", "")
    private val lists = listOf(FavoriteList("1", "音乐"), FavoriteList("2", "动画"))

    @Test fun `anonymous actions cannot query or write and expose the login requirement`() = runTest {
        val source = FakeSource()
        val controller = VideoActionController(this, source)
        controller.accountChanged(0, false)
        controller.select(first)
        controller.toggleLike(first)
        controller.toggleWatchLater(first)
        controller.openFavorites(first)
        controller.toggleFavoriteList("1")
        controller.createFavoriteList("新收藏夹")
        advanceUntilIdle()
        assertTrue(controller.state.value[first.id]!!.requiresLogin)
        assertTrue(controller.feedback.value!!.requiresLogin)
        assertNull(controller.favoriteDialog.value)
        assertTrue(source.calls.isEmpty())
    }

    @Test fun `menu action queries unknown relation syncs existing true without deleting and removes on next tap`() = runTest {
        val read = CompletableDeferred<Boolean>()
        val write = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun statusWatchLater(videoId: String): Boolean {
                calls += "later:$videoId"
                return read.await()
            }
            override suspend fun setWatchLater(videoId: String, desired: Boolean): Boolean {
                calls += "setLater:$videoId:$desired"
                return write.await()
            }
        }
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.toggleWatchLater(first)
        controller.toggleWatchLater(first)
        runCurrent()
        assertEquals(listOf("later:sm9"), source.calls)
        assertNull(controller.state.value[first.id]!!.watchLater)
        assertTrue(controller.state.value[first.id]!!.updating)
        assertEquals(0, changed)
        // First tap when local state is unknown discovers remote=true: sync safely without destructive delete.
        read.complete(true)
        advanceUntilIdle()
        assertEquals(listOf("later:sm9"), source.calls)
        assertEquals(true, controller.state.value[first.id]!!.watchLater)
        assertNull(controller.state.value[first.id]!!.liked)
        assertNull(controller.state.value[first.id]!!.favorite)
        assertFalse(controller.state.value[first.id]!!.updating)
        assertEquals(0, changed)
        assertEquals("该视频已在账号稍后再看中，已同步状态", controller.feedback.value!!.message)
        // Second explicit tap now knows state is true and removes it.
        controller.toggleWatchLater(first)
        runCurrent()
        assertEquals(listOf("later:sm9", "setLater:sm9:false"), source.calls)
        write.complete(false)
        advanceUntilIdle()
        assertEquals(false, controller.state.value[first.id]!!.watchLater)
        assertFalse(controller.state.value[first.id]!!.updating)
        assertEquals(1, changed)
        assertEquals("已移出账号稍后再看", controller.feedback.value!!.message)
    }

    @Test fun `independent status failure does not erase successful like and watch later reads`() = runTest {
        val source = object : FakeSource() {
            override suspend fun statusFavorite(videoId: String): Boolean {
                calls += "favorite:$videoId"
                throw VideoActionException("收藏列表暂时无法完整读取。")
            }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.select(first)
        advanceUntilIdle()
        val state = controller.state.value[first.id]!!
        assertEquals(false, state.liked)
        assertEquals(false, state.watchLater)
        assertNull(state.favorite)
        assertTrue(state.error!!.contains("收藏"))
        assertFalse(state.loading)
        controller.toggleLike(first)
        advanceUntilIdle()
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertEquals(1, source.calls.count { it == "like:sm9" })
        assertTrue(source.calls.contains("setLike:sm9:true"))
        assertFalse(source.calls.any { it.startsWith("loadState:") })
    }

    @Test fun `failed unknown relation prevents any write until a successful status read`() = runTest {
        var fail = true
        val source = object : FakeSource() {
            override suspend fun statusLike(videoId: String): Boolean {
                calls += "like:$videoId"
                if (fail) throw VideoActionException("登录已失效", true)
                return true
            }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.toggleLike(first)
        advanceUntilIdle()
        assertNull(controller.state.value[first.id]!!.liked)
        assertTrue(controller.state.value[first.id]!!.requiresLogin)
        assertTrue(controller.feedback.value!!.requiresLogin)
        assertFalse(source.calls.any { it.startsWith("setLike:") })
        fail = false
        controller.toggleLike(first)
        advanceUntilIdle()
        // First successful read discovers remote=true while local was unknown -> syncs without deleting.
        assertEquals(listOf("like:sm9", "like:sm9"), source.calls)
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertFalse(controller.state.value[first.id]!!.requiresLogin)
        controller.toggleLike(first)
        advanceUntilIdle()
        assertEquals(listOf("like:sm9", "like:sm9", "setLike:sm9:false"), source.calls)
        assertEquals(false, controller.state.value[first.id]!!.liked)
    }

    @Test fun `ambiguous write failure clears relation and next action must requery before writing`() = runTest {
        var serverLiked = false
        var failRead = false
        var failWrite = true
        val source = object : FakeSource() {
            override suspend fun statusLike(videoId: String): Boolean {
                calls += "like:$videoId"
                if (failRead) throw IOException("状态暂时不可读")
                return serverLiked
            }
            override suspend fun setLike(videoId: String, desired: Boolean): Boolean {
                calls += "setLike:$videoId:$desired"
                serverLiked = desired
                if (failWrite) throw IOException("操作结果无法确认")
                return desired
            }
        }
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.toggleLike(first)
        advanceUntilIdle()
        assertNull(controller.state.value[first.id]!!.liked)
        assertNotNull(controller.state.value[first.id]!!.error)
        assertEquals("操作结果无法确认", controller.feedback.value!!.message)
        assertFalse(controller.state.value[first.id]!!.updating)
        // An unconfirmed write may already have changed the account library; invalidate it once.
        assertEquals(1, changed)
        failRead = true
        controller.toggleLike(first)
        advanceUntilIdle()
        assertEquals(1, source.calls.count { it.startsWith("setLike:") })
        assertEquals(1, changed)
        assertNull(controller.state.value[first.id]!!.liked)
        failRead = false
        failWrite = false
        controller.toggleLike(first)
        advanceUntilIdle()
        // The first write reached the service, so refreshed true syncs locally without silently unliking.
        assertEquals(listOf("like:sm9", "setLike:sm9:true", "like:sm9", "like:sm9"), source.calls)
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertEquals(1, changed)
        // Next explicit tap removes the confirmed like.
        controller.toggleLike(first)
        advanceUntilIdle()
        assertEquals(listOf("like:sm9", "setLike:sm9:true", "like:sm9", "like:sm9", "setLike:sm9:false"), source.calls)
        assertEquals(false, controller.state.value[first.id]!!.liked)
        assertEquals(2, changed)
    }

    @Test fun `explicit setWatchLater removes directly and seedLiked avoids redundant status read`() = runTest {
        val source = FakeSource()
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.seedLiked(first, true)
        assertEquals(true, controller.state.value[first.id]!!.liked)
        controller.toggleLike(first)
        advanceUntilIdle()
        assertEquals(listOf("setLike:sm9:false"), source.calls)
        assertEquals(false, controller.state.value[first.id]!!.liked)

        controller.setWatchLater(second, desired = false)
        advanceUntilIdle()
        assertEquals(listOf("setLike:sm9:false", "setLater:sm10:false"), source.calls)
        assertEquals(false, controller.state.value[second.id]!!.watchLater)
        assertEquals(2, changed)
    }

    @Test fun `account switch clears all cached state and rejects a late old identity response`() = runTest {
        val late = CompletableDeferred<Boolean>()
        var oldIdentity = true
        val source = object : FakeSource() {
            override suspend fun statusLike(videoId: String): Boolean {
                calls += "like:$videoId"
                return if (oldIdentity) withContext(NonCancellable) { late.await() } else false
            }
        }
        val controller = VideoActionController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.toggleWatchLater(second)
        runCurrent()
        assertEquals(true, controller.state.value[second.id]!!.watchLater)
        controller.select(first)
        runCurrent()
        oldIdentity = false
        controller.accountChanged(2, true)
        runCurrent()
        assertFalse(controller.state.value.containsKey(second.id))
        assertEquals(false, controller.state.value[first.id]!!.liked)
        late.complete(true)
        runCurrent()
        assertEquals(false, controller.state.value[first.id]!!.liked)
        assertFalse(controller.state.value[first.id]!!.loading)
    }

    @Test fun `changing video discards canceled status success and failure from the old video`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun statusLike(videoId: String): Boolean = if (videoId == first.id)
                withContext(NonCancellable) { late.await() } else true
            override suspend fun statusFavorite(videoId: String): Boolean {
                if (videoId == first.id) {
                    withContext(NonCancellable) { late.await() }
                    throw IOException("旧视频失败")
                }
                return false
            }
        }
        val controller = VideoActionController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select(first)
        runCurrent()
        controller.select(second)
        runCurrent()
        late.complete(true)
        runCurrent()
        assertNull(controller.state.value[first.id]!!.liked)
        assertNull(controller.state.value[first.id]!!.error)
        assertEquals(true, controller.state.value[second.id]!!.liked)
        assertNull(controller.state.value[second.id]!!.error)
    }

    @Test fun `canceling an already sent write invalidates unknown result and late confirmation cannot restore it`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun setLike(videoId: String, desired: Boolean): Boolean {
                calls += "setLike:$videoId:$desired"
                return withContext(NonCancellable) { late.await() }
            }
        }
        var changed = 0
        val controller = VideoActionController(backgroundScope, source) { changed++ }
        controller.accountChanged(1, true)
        controller.toggleLike(first)
        runCurrent()
        assertTrue(source.calls.contains("setLike:sm9:true"))
        controller.cancel()
        assertEquals(1, changed)
        assertNull(controller.state.value[first.id]!!.liked)
        assertFalse(controller.state.value[first.id]!!.updating)
        late.complete(true)
        runCurrent()
        assertNull(controller.state.value[first.id]!!.liked)
        assertNull(controller.feedback.value)
        assertEquals(1, changed)
    }

    @Test fun `favorite membership updates only from confirmed snapshot and preserves other selected lists`() = runTest {
        val refreshed = CompletableDeferred<FavoriteSnapshot>()
        var reads = 0
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
                calls += "lists:$videoId"
                return if (++reads == 1) FavoriteSnapshot(lists, setOf("1")) else refreshed.await()
            }
        }
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        advanceUntilIdle()
        assertEquals(setOf("1"), controller.favoriteDialog.value!!.memberships)
        controller.toggleFavoriteList("unknown")
        controller.toggleFavoriteList("2")
        controller.toggleFavoriteList("2")
        runCurrent()
        assertEquals(setOf("1"), controller.favoriteDialog.value!!.memberships)
        assertTrue(controller.favoriteDialog.value!!.updating)
        assertEquals(0, changed)
        assertEquals(1, source.calls.count { it.startsWith("setFavorite:") })
        refreshed.complete(FavoriteSnapshot(lists, setOf("1", "2")))
        advanceUntilIdle()
        assertEquals(setOf("1", "2"), controller.favoriteDialog.value!!.memberships)
        assertEquals(true, controller.state.value[first.id]!!.favorite)
        assertFalse(controller.favoriteDialog.value!!.updating)
        assertEquals(1, changed)
    }

    @Test fun `removing one favorite list keeps overall favorite while another membership remains`() = runTest {
        var memberships = setOf("1", "2")
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String) = FavoriteSnapshot(lists, memberships)
            override suspend fun setFavorite(videoId: String, listId: String, desired: Boolean): Boolean {
                calls += "setFavorite:$videoId:$listId:$desired"
                memberships = if (desired) memberships + listId else memberships - listId
                return desired
            }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        advanceUntilIdle()
        controller.toggleFavoriteList("1")
        advanceUntilIdle()
        assertEquals(setOf("2"), controller.favoriteDialog.value!!.memberships)
        assertEquals(true, controller.state.value[first.id]!!.favorite)
        controller.toggleFavoriteList("2")
        advanceUntilIdle()
        assertTrue(controller.favoriteDialog.value!!.memberships.isEmpty())
        assertEquals(false, controller.state.value[first.id]!!.favorite)
        assertEquals(listOf("setFavorite:sm9:1:false", "setFavorite:sm9:2:false"), source.calls)
    }

    @Test fun `favorite readback failure remains unknown and blocks another write until dialog reload`() = runTest {
        var reads = 0
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
                if (++reads == 2) throw IOException("列表读取失败")
                return FavoriteSnapshot(lists, emptySet())
            }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        advanceUntilIdle()
        controller.toggleFavoriteList("1")
        advanceUntilIdle()
        assertNull(controller.state.value[first.id]!!.favorite)
        assertNotNull(controller.favoriteDialog.value!!.error)
        controller.toggleFavoriteList("1")
        advanceUntilIdle()
        assertEquals(1, source.calls.count { it.startsWith("setFavorite:") })
        controller.dismissFavoriteDialog()
        controller.openFavorites(first)
        advanceUntilIdle()
        assertNull(controller.favoriteDialog.value!!.error)
        assertEquals(false, controller.state.value[first.id]!!.favorite)
    }

    @Test fun `dismissing a pending favorite mutation rejects late snapshot and refreshes dependent library`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String) = FavoriteSnapshot(lists, emptySet())
            override suspend fun setFavorite(videoId: String, listId: String, desired: Boolean): Boolean {
                calls += "setFavorite:$videoId:$listId:$desired"
                return withContext(NonCancellable) { late.await() }
            }
        }
        var changed = 0
        val controller = VideoActionController(backgroundScope, source) { changed++ }
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        runCurrent()
        controller.toggleFavoriteList("1")
        runCurrent()
        controller.dismissFavoriteDialog()
        assertNull(controller.favoriteDialog.value)
        assertNull(controller.state.value[first.id]!!.favorite)
        assertEquals(1, changed)
        late.complete(true)
        runCurrent()
        assertNull(controller.favoriteDialog.value)
        assertNull(controller.state.value[first.id]!!.favorite)
        assertEquals(1, changed)
    }

    @Test fun `new favorite list automatically refreshes after one creation despite duplicate taps`() = runTest {
        val accepted = CompletableDeferred<FavoriteList>()
        val refreshed = CompletableDeferred<FavoriteSnapshot>()
        var reads = 0
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
                calls += "lists:$videoId"
                return if (++reads == 1) FavoriteSnapshot(emptyList(), emptySet()) else refreshed.await()
            }
            override suspend fun createFavoriteList(name: String): FavoriteList {
                calls += "create:$name"
                return accepted.await()
            }
        }
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        advanceUntilIdle()
        controller.createFavoriteList("新的私人收藏夹")
        controller.createFavoriteList("新的私人收藏夹")
        runCurrent()
        controller.createFavoriteList("新的私人收藏夹")
        runCurrent()
        assertEquals(1, source.calls.count { it.startsWith("create:") })
        assertEquals(1, reads)
        assertTrue(controller.favoriteDialog.value!!.lists.isEmpty())
        assertTrue(controller.favoriteDialog.value!!.updating)
        assertEquals(0, changed)
        val created = FavoriteList("3", "新的私人收藏夹")
        accepted.complete(created)
        runCurrent()
        assertEquals(2, reads)
        assertTrue(controller.favoriteDialog.value!!.lists.isEmpty())
        assertTrue(controller.favoriteDialog.value!!.updating)
        refreshed.complete(FavoriteSnapshot(listOf(created), emptySet()))
        advanceUntilIdle()
        assertEquals(listOf(created), controller.favoriteDialog.value!!.lists)
        assertNull(controller.favoriteDialog.value!!.error)
        assertFalse(controller.favoriteDialog.value!!.loading)
        assertFalse(controller.favoriteDialog.value!!.updating)
        assertEquals(1, source.calls.count { it.startsWith("create:") })
        assertEquals(2, reads)
        assertEquals(1, changed)
    }

    @Test fun `confirmed creation absent from refreshed catalog preserves old lists and blocks another write`() = runTest {
        var reads = 0
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
                calls += "lists:$videoId"
                return if (++reads == 1) FavoriteSnapshot(lists, setOf("1"))
                    else FavoriteSnapshot(listOf(FavoriteList("4", "其他收藏夹")), setOf("4"))
            }
        }
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        advanceUntilIdle()
        controller.createFavoriteList("新的私人收藏夹")
        advanceUntilIdle()
        val dialog = controller.favoriteDialog.value!!
        assertEquals(lists, dialog.lists)
        assertEquals(setOf("1"), dialog.memberships)
        assertTrue(dialog.error!!.contains("收藏夹已创建"))
        assertTrue(dialog.error.contains("重新读取收藏夹"))
        assertFalse(dialog.updating)
        assertEquals(1, changed)
        controller.createFavoriteList("新的私人收藏夹")
        controller.toggleFavoriteList("1")
        advanceUntilIdle()
        assertEquals(listOf("lists:sm9", "create:新的私人收藏夹", "lists:sm9"), source.calls)
        assertEquals(1, changed)
    }

    @Test fun `confirmed creation followed by failed readback reports created and preserves old lists`() = runTest {
        var reads = 0
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
                calls += "lists:$videoId"
                if (++reads == 2) throw IOException("目录暂时无法读取")
                return FavoriteSnapshot(lists, setOf("1"))
            }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        advanceUntilIdle()
        controller.createFavoriteList("新的私人收藏夹")
        advanceUntilIdle()
        val dialog = controller.favoriteDialog.value!!
        assertEquals(lists, dialog.lists)
        assertEquals(setOf("1"), dialog.memberships)
        assertTrue(dialog.error!!.contains("收藏夹已创建"))
        assertTrue(dialog.error.contains("重新读取收藏夹"))
        assertFalse(dialog.updating)
        controller.createFavoriteList("新的私人收藏夹")
        controller.toggleFavoriteList("1")
        advanceUntilIdle()
        assertEquals(listOf("lists:sm9", "create:新的私人收藏夹", "lists:sm9"), source.calls)
    }

    @Test fun `dismissed pending creation cannot read catalog or restore dialog after late confirmation`() = runTest {
        val late = CompletableDeferred<FavoriteList>()
        val source = object : FakeSource() {
            override suspend fun createFavoriteList(name: String): FavoriteList {
                calls += "create:$name"
                return withContext(NonCancellable) { late.await() }
            }
        }
        var changed = 0
        val controller = VideoActionController(backgroundScope, source) { changed++ }
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        runCurrent()
        controller.createFavoriteList("新的私人收藏夹")
        runCurrent()
        assertTrue(controller.favoriteDialog.value!!.updating)
        controller.dismissFavoriteDialog()
        assertNull(controller.favoriteDialog.value)
        assertEquals(1, changed)
        late.complete(FavoriteList("3", "新的私人收藏夹"))
        runCurrent()
        assertEquals(listOf("lists:sm9", "create:新的私人收藏夹"), source.calls)
        assertNull(controller.favoriteDialog.value)
        assertNull(controller.feedback.value)
        assertEquals(1, changed)
    }

    @Test fun `account switch during creation prevents late confirmation from reading catalog or restoring dialog`() = runTest {
        val late = CompletableDeferred<FavoriteList>()
        val source = object : FakeSource() {
            override suspend fun createFavoriteList(name: String): FavoriteList {
                calls += "create:$name"
                return withContext(NonCancellable) { late.await() }
            }
        }
        val controller = VideoActionController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first)
        runCurrent()
        controller.createFavoriteList("新的私人收藏夹")
        runCurrent()
        assertTrue(controller.favoriteDialog.value!!.updating)
        controller.accountChanged(2, true)
        assertNull(controller.favoriteDialog.value)
        assertTrue(controller.state.value.isEmpty())
        late.complete(FavoriteList("3", "新的私人收藏夹"))
        runCurrent()
        assertEquals(listOf("lists:sm9", "create:新的私人收藏夹"), source.calls)
        assertNull(controller.favoriteDialog.value)
        assertNull(controller.feedback.value)
        assertTrue(controller.state.value.isEmpty())
    }

    @Test fun `picker deletes only after acknowledgment and refreshed membership rather than removing locally`() = runTest {
        val accepted = CompletableDeferred<Unit>()
        var catalog = lists
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
                calls += "lists:$videoId"
                return FavoriteSnapshot(catalog, if (catalog.any { it.id == "1" }) setOf("1") else emptySet())
            }
            override suspend fun deleteFavoriteList(listId: String) {
                calls += "delete:$listId"
                accepted.await()
                catalog = catalog.filterNot { it.id == listId }
            }
        }
        var changed = 0
        val controller = VideoActionController(this, source) { changed++ }
        controller.accountChanged(1, true)
        controller.openFavorites(first); advanceUntilIdle()
        controller.deleteFavoriteList("missing")
        controller.deleteFavoriteList("1"); controller.deleteFavoriteList("1"); runCurrent()
        assertEquals(lists, controller.favoriteDialog.value!!.lists)
        assertTrue(controller.favoriteDialog.value!!.updating)
        assertEquals(1, source.calls.count { it == "delete:1" })
        accepted.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(lists[1]), controller.favoriteDialog.value!!.lists)
        assertTrue(controller.favoriteDialog.value!!.memberships.isEmpty())
        assertEquals(false, controller.state.value[first.id]!!.favorite)
        assertEquals("已删除收藏夹“音乐”", controller.feedback.value!!.message)
        assertEquals(1, changed)
    }

    @Test fun `uncertain picker deletion keeps unknown membership and cannot replay until official reload`() = runTest {
        var catalog = lists
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String) = FavoriteSnapshot(catalog, setOf("1").intersect(catalog.map { it.id }.toSet()))
            override suspend fun deleteFavoriteList(listId: String) {
                calls += "delete:$listId"
                throw VideoActionException("删除结果未确认")
            }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first); advanceUntilIdle()
        controller.deleteFavoriteList("1"); advanceUntilIdle()
        assertNull(controller.state.value[first.id]!!.favorite)
        assertEquals(lists, controller.favoriteDialog.value!!.lists)
        assertNotNull(controller.favoriteDialog.value!!.error)
        controller.deleteFavoriteList("1"); advanceUntilIdle()
        assertEquals(listOf("delete:1"), source.calls)
        catalog = listOf(lists[1])
        controller.openFavorites(first); advanceUntilIdle()
        assertEquals(catalog, controller.favoriteDialog.value!!.lists)
        assertNull(controller.favoriteDialog.value!!.error)
        assertEquals(false, controller.state.value[first.id]!!.favorite)
    }

    @Test fun `account switch during picker delete ignores late acknowledgment and cannot query as the new account`() = runTest {
        val late = CompletableDeferred<Unit>()
        var reads = 0
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String): FavoriteSnapshot { reads++; return FavoriteSnapshot(lists, setOf("1")) }
            override suspend fun deleteFavoriteList(listId: String) { calls += "delete:$listId"; withContext(NonCancellable) { late.await() } }
        }
        val controller = VideoActionController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first); runCurrent()
        controller.deleteFavoriteList("1"); runCurrent()
        controller.accountChanged(2, true)
        late.complete(Unit); runCurrent()
        assertNull(controller.favoriteDialog.value)
        assertTrue(controller.state.value.isEmpty())
        assertNull(controller.feedback.value)
        assertEquals(1, reads)
    }

    @Test fun `picker cannot claim deletion when refreshed official catalog still contains the collection`() = runTest {
        val source = object : FakeSource() {
            override suspend fun favoriteLists(videoId: String) = FavoriteSnapshot(lists, setOf("1"))
            override suspend fun deleteFavoriteList(listId: String) { calls += "delete:$listId" }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.openFavorites(first); advanceUntilIdle()
        controller.deleteFavoriteList("1"); advanceUntilIdle()
        assertNull(controller.state.value[first.id]!!.favorite)
        assertNotNull(controller.favoriteDialog.value!!.error)
        assertEquals(lists, controller.favoriteDialog.value!!.lists)
        assertFalse(controller.feedback.value!!.message.startsWith("已删除"))
    }

    @Test fun `picker deletion invalidates every cached video badge and restores only newly confirmed membership`() = runTest {
        val accepted = CompletableDeferred<Unit>()
        var catalog = lists
        val source = object : FakeSource() {
            override suspend fun statusFavorite(videoId: String) = true
            override suspend fun favoriteLists(videoId: String) = FavoriteSnapshot(catalog,
                if (catalog.any { it.id == "1" }) setOf("1") else emptySet())
            override suspend fun deleteFavoriteList(listId: String) { accepted.await(); catalog = catalog.filterNot { it.id == listId } }
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.select(first); advanceUntilIdle()
        controller.select(second); advanceUntilIdle()
        controller.openFavorites(second); advanceUntilIdle()
        assertEquals(true, controller.state.value[first.id]!!.favorite)
        controller.deleteFavoriteList("1"); runCurrent()
        assertNull(controller.state.value[first.id]!!.favorite)
        assertNull(controller.state.value[second.id]!!.favorite)
        accepted.complete(Unit); advanceUntilIdle()
        assertNull(controller.state.value[first.id]!!.favorite)
        assertEquals(false, controller.state.value[second.id]!!.favorite)
    }

    @Test fun `canceling picker deletion keeps like and later while invalidating only collection membership`() = runTest {
        val pending = CompletableDeferred<Unit>()
        val source = object : FakeSource() {
            override suspend fun statusLike(videoId: String) = true
            override suspend fun statusWatchLater(videoId: String) = true
            override suspend fun favoriteLists(videoId: String) = FavoriteSnapshot(lists, setOf("1"))
            override suspend fun deleteFavoriteList(listId: String) { pending.await() }
        }
        val controller = VideoActionController(backgroundScope, source)
        controller.accountChanged(1, true)
        controller.select(first); runCurrent()
        controller.openFavorites(first); runCurrent()
        controller.deleteFavoriteList("1"); runCurrent()
        controller.dismissFavoriteDialog(); runCurrent()
        assertNull(controller.favoriteDialog.value)
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertEquals(true, controller.state.value[first.id]!!.watchLater)
        assertNull(controller.state.value[first.id]!!.favorite)
        assertFalse(controller.state.value[first.id]!!.updating)
    }

    @Test fun `favorite invalidation preserves like and later and rejects an older membership response`() = runTest {
        val late = CompletableDeferred<Boolean>()
        var favoriteReads = 0
        val source = object : FakeSource() {
            override suspend fun statusLike(videoId: String) = true
            override suspend fun statusWatchLater(videoId: String) = true
            override suspend fun statusFavorite(videoId: String): Boolean = if (++favoriteReads == 1) late.await() else false
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.select(first); runCurrent()
        controller.invalidateFavorites()
        late.complete(true); advanceUntilIdle()
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertEquals(true, controller.state.value[first.id]!!.watchLater)
        assertNull(controller.state.value[first.id]!!.favorite)
        controller.invalidateFavorites(); advanceUntilIdle()
        assertEquals(false, controller.state.value[first.id]!!.favorite)
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertEquals(true, controller.state.value[first.id]!!.watchLater)
    }

    @Test fun `like completion cannot restore favorite badge invalidated by external list deletion`() = runTest {
        val accepted = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun statusFavorite(videoId: String) = true
            override suspend fun setLike(videoId: String, desired: Boolean) = accepted.await()
        }
        val controller = VideoActionController(this, source)
        controller.accountChanged(1, true)
        controller.select(first); advanceUntilIdle()
        assertEquals(true, controller.state.value[first.id]!!.favorite)
        controller.toggleLike(first); runCurrent()
        controller.invalidateFavorites()
        accepted.complete(true); advanceUntilIdle()
        assertEquals(true, controller.state.value[first.id]!!.liked)
        assertNull(controller.state.value[first.id]!!.favorite)
    }

    private open class FakeSource : VideoActionSource {
        val calls = mutableListOf<String>()
        override suspend fun loadState(videoId: String): VideoRemoteState {
            calls += "loadState:$videoId"
            return VideoRemoteState(false, false, false)
        }
        override suspend fun statusLike(videoId: String): Boolean { calls += "like:$videoId"; return false }
        override suspend fun statusWatchLater(videoId: String): Boolean { calls += "later:$videoId"; return false }
        override suspend fun statusFavorite(videoId: String): Boolean { calls += "favorite:$videoId"; return false }
        override suspend fun favoriteLists(videoId: String): FavoriteSnapshot { calls += "lists:$videoId"; return FavoriteSnapshot(emptyList(), emptySet()) }
        override suspend fun setLike(videoId: String, desired: Boolean): Boolean { calls += "setLike:$videoId:$desired"; return desired }
        override suspend fun setWatchLater(videoId: String, desired: Boolean): Boolean { calls += "setLater:$videoId:$desired"; return desired }
        override suspend fun setFavorite(videoId: String, listId: String, desired: Boolean): Boolean {
            calls += "setFavorite:$videoId:$listId:$desired"
            return desired
        }
        override suspend fun createFavoriteList(name: String): FavoriteList { calls += "create:$name"; return FavoriteList("3", name) }
    }
}
