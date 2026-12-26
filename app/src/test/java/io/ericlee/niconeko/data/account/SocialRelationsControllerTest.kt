package io.ericlee.niconeko.data.account

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.creator.FollowException
import io.ericlee.niconeko.data.creator.FollowSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SocialRelationsControllerTest {
    private val user1 = SocialRelationItem(Creator(id = "101", name = "Alice", type = CreatorType.User), isFollowing = true)
    private val user2 = SocialRelationItem(Creator(id = "102", name = "Bob", type = CreatorType.User), isFollowing = true)
    private val user3 = SocialRelationItem(Creator(id = "103", name = "Carol", type = CreatorType.User), isFollowing = false)
    private val channel1 = SocialRelationItem(Creator(id = "2606432", name = "Ch1", type = CreatorType.Channel), isFollowing = true)

    @Test fun `loads active tab, paginates, and unfollows user and channel`() = runTest {
        var changedCount = 0
        val source = object : SocialRelationsSource {
            override suspend fun load(tab: SocialTab, cursor: String?, pageSize: Int): SocialRelationPage = when (tab) {
                SocialTab.Following -> if (cursor == null) {
                    SocialRelationPage(listOf(user1), hasMore = true, nextCursor = "c2", totalCount = 2)
                } else {
                    SocialRelationPage(listOf(user2.copy(isFollowing = true)), hasMore = false, totalCount = 2)
                }
                SocialTab.Followers -> SocialRelationPage(listOf(user1, user3), hasMore = false, totalCount = 2)
                SocialTab.Channels -> SocialRelationPage(listOf(channel1), hasMore = false, totalCount = 1)
            }
        }
        val followSource = object : FollowSource {
            override suspend fun status(creator: Creator): Boolean = true
            override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean = following
        }
        val controller = SocialRelationsController(this, source, followSource, onChanged = { changedCount += 1 })
        controller.accountChanged(revision = 1L, authenticated = true)
        controller.activate(active = true, initialTab = SocialTab.Following)
        advanceUntilIdle()

        assertEquals(listOf(user1), controller.state.value.tabState(SocialTab.Following).items)
        assertTrue(controller.state.value.tabState(SocialTab.Following).hasMore)

        controller.loadMore(SocialTab.Following)
        advanceUntilIdle()
        assertEquals(2, controller.state.value.tabState(SocialTab.Following).items.size)
        assertFalse(controller.state.value.tabState(SocialTab.Following).hasMore)

        // Load followers too so cross-tab sync is verified
        controller.selectTab(SocialTab.Followers)
        advanceUntilIdle()
        assertTrue(controller.state.value.tabState(SocialTab.Followers).items.first().isFollowing)

        // Unfollow user1 -> removed from Following, marked isFollowing=false in Followers
        controller.unfollow(user1)
        advanceUntilIdle()
        assertEquals(1, controller.state.value.tabState(SocialTab.Following).items.size)
        assertEquals(1L, controller.state.value.tabState(SocialTab.Following).totalCount)
        assertFalse(controller.state.value.tabState(SocialTab.Followers).items.first().isFollowing)
        assertEquals(1, changedCount)

        // Follow back user3 from Followers tab
        controller.toggleFollow(user3)
        advanceUntilIdle()
        assertTrue(controller.state.value.tabState(SocialTab.Followers).items[1].isFollowing)
        assertFalse(controller.state.value.tabState(SocialTab.Following).loaded)
        assertEquals(2, changedCount)

        // Load channels & unfollow channel1
        controller.selectTab(SocialTab.Channels)
        advanceUntilIdle()
        assertEquals(1, controller.state.value.tabState(SocialTab.Channels).items.size)
        controller.unfollow(channel1)
        advanceUntilIdle()
        assertTrue(controller.state.value.tabState(SocialTab.Channels).items.isEmpty())
        assertEquals(0L, controller.state.value.tabState(SocialTab.Channels).totalCount)
        assertEquals(3, changedCount)
    }

    @Test fun `account change resets state and surfaces unfollow error without removing item`() = runTest {
        val source = object : SocialRelationsSource {
            override suspend fun load(tab: SocialTab, cursor: String?, pageSize: Int): SocialRelationPage =
                SocialRelationPage(listOf(user1), hasMore = false, totalCount = 1)
        }
        val failingFollow = object : FollowSource {
            override suspend fun status(creator: Creator): Boolean = true
            override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean =
                throw FollowException("请求失败")
        }
        val controller = SocialRelationsController(this, source, failingFollow)
        controller.accountChanged(revision = 1L, authenticated = true)
        controller.activate(active = true, initialTab = SocialTab.Following)
        advanceUntilIdle()

        controller.unfollow(user1)
        advanceUntilIdle()
        assertEquals(1, controller.state.value.tabState(SocialTab.Following).items.size)
        assertEquals("请求失败", controller.state.value.actionError)

        controller.accountChanged(revision = 2L, authenticated = false)
        assertTrue(controller.state.value.requiresLogin)
        assertTrue(controller.state.value.tabState(SocialTab.Following).items.isEmpty())
    }
    @Test fun `unfollow invalidates a late refresh before it can restore the removed user`() = runTest {
        val late = CompletableDeferred<SocialRelationPage>()
        var reads = 0
        val source = object : SocialRelationsSource {
            override suspend fun load(tab: SocialTab, cursor: String?, pageSize: Int): SocialRelationPage {
                reads++
                return if (reads == 1) SocialRelationPage(listOf(user1, user2), false, totalCount = 2)
                else withContext(NonCancellable) { late.await() }
            }
        }
        val controller = SocialRelationsController(backgroundScope, source, acceptingFollow())
        controller.accountChanged(1, true); controller.activate(true, SocialTab.Following); runCurrent()
        controller.refresh(); runCurrent()
        controller.unfollow(user1); runCurrent()
        late.complete(SocialRelationPage(listOf(user1, user2), false, totalCount = 2)); runCurrent()
        assertEquals(listOf(user2), controller.state.value.tabState(SocialTab.Following).items)
        assertEquals(1L, controller.state.value.tabState(SocialTab.Following).totalCount)
        assertFalse(controller.state.value.tabState(SocialTab.Following).loading)
        controller.cancelFetches()
    }

    @Test fun `channel deletion moves the next offset so the first remaining item is not skipped`() = runTest {
        val initial = (1..61).map { SocialRelationItem(Creator("${1000 + it}", "频道 $it", type = CreatorType.Channel), true) }
        val live = initial.toMutableList()
        val cursors = mutableListOf<String?>()
        val source = object : SocialRelationsSource {
            override suspend fun load(tab: SocialTab, cursor: String?, pageSize: Int): SocialRelationPage {
                cursors += cursor
                val offset = cursor?.toInt() ?: 0
                val items = live.drop(offset).take(pageSize)
                val next = offset + items.size
                return SocialRelationPage(items, next < live.size, next.toString().takeIf { next < live.size }, live.size.toLong())
            }
        }
        val follow = object : FollowSource {
            override suspend fun status(creator: Creator) = true
            override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean {
                live.removeAll { it.creator.key == creator.key }
                return following
            }
        }
        val controller = SocialRelationsController(this, source, follow)
        controller.accountChanged(1, true); controller.activate(true, SocialTab.Channels); advanceUntilIdle()
        controller.unfollow(initial[4]); advanceUntilIdle()
        controller.loadMore(); advanceUntilIdle()
        val tab = controller.state.value.tabState(SocialTab.Channels)
        assertEquals(listOf(null, "49"), cursors)
        assertEquals(live, tab.items)
        assertTrue(initial[50] in tab.items)
        assertFalse(tab.hasMore)
    }

    @Test fun `profile follow change is visible when returning to an already loaded list`() = runTest {
        var reads = 0
        val source = object : SocialRelationsSource {
            override suspend fun load(tab: SocialTab, cursor: String?, pageSize: Int): SocialRelationPage {
                reads++
                return SocialRelationPage(listOf(user1, user2), false, totalCount = 2)
            }
        }
        val controller = SocialRelationsController(this, source, acceptingFollow())
        controller.accountChanged(1, true); controller.activate(true, SocialTab.Following); advanceUntilIdle()
        controller.activate(false)
        controller.onFollowChanged(user1.creator, false)
        controller.activate(true, SocialTab.Following); advanceUntilIdle()
        assertEquals(listOf(user2), controller.state.value.tabState(SocialTab.Following).items)
        assertEquals(1, reads)
    }

    private fun acceptingFollow() = object : FollowSource {
        override suspend fun status(creator: Creator) = true
        override suspend fun setFollowing(creator: Creator, following: Boolean) = following
    }

}
