package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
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
class CreatorProfileControllerTest {
    private val creator = Creator("4", "Name")
    private val first = Video("sm9", "First", "", creator = creator)
    private val second = Video("sm10", "Second", "", creator = creator)

    @Test fun `refresh rejects late posts from previous refresh`() = runTest {
        val stale = CompletableDeferred<CreatorVideosPage>()
        var requests = 0
        val source = object : FakeSource() {
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
                requests++
                return if (requests == 1) withContext(NonCancellable) { stale.await() }
                else CreatorVideosPage(listOf(second), 1, null)
            }
        }
        val controller = CreatorProfileController(creator, backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.refresh(); runCurrent()
        stale.complete(CreatorVideosPage(listOf(first), 3, 2)); runCurrent()
        assertEquals(listOf(second), controller.state.value.videos)
        assertFalse(controller.state.value.hasMore)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `pagination retries exact failed page deduplicates and guards double load`() = runTest {
        var fails = true
        val pages = mutableListOf<Int>()
        val source = object : FakeSource() {
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
                pages += page
                if (page == 1) return CreatorVideosPage(listOf(first), 3, 2)
                if (fails) throw IOException()
                return CreatorVideosPage(listOf(first, second), 3, null)
            }
        }
        val controller = CreatorProfileController(creator, this, source)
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

    @Test fun `repeating a previous page stops further loads`() = runTest {
        val pages = mutableListOf<Int>()
        val source = object : FakeSource() {
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
                pages += page
                return CreatorVideosPage(listOf(first), 100, page + 1)
            }
        }
        val controller = CreatorProfileController(creator, this, source)
        controller.refresh(); advanceUntilIdle()
        repeat(4) { controller.loadMore(); advanceUntilIdle() }
        assertEquals(listOf(1, 2), pages)
        assertEquals(listOf(first), controller.state.value.videos)
        assertFalse(controller.state.value.hasMore)
    }

    @Test fun `profile failure retains posts and retry does not reset pagination`() = runTest {
        var fails = true
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator): CreatorProfile {
                if (fails) throw IOException()
                return CreatorProfile(creator.copy(name = "Updated name"))
            }
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int) =
                CreatorVideosPage(listOf(first), 2, 2)
        }
        val controller = CreatorProfileController(creator, this, source)
        controller.refresh(); advanceUntilIdle()
        assertNotNull(controller.state.value.profileError)
        assertEquals(listOf(first), controller.state.value.videos)
        assertTrue(controller.state.value.hasMore)
        fails = false
        controller.retryProfile(); advanceUntilIdle()
        assertEquals("Updated name", controller.state.value.profile!!.creator.name)
        assertNull(controller.state.value.profileError)
        assertTrue(controller.state.value.hasMore)
    }

    @Test fun `cancel clears busy state and rejects both late profile and posts`() = runTest {
        val profile = CompletableDeferred<CreatorProfile>()
        val videos = CompletableDeferred<CreatorVideosPage>()
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator) = withContext(NonCancellable) { profile.await() }
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int) = withContext(NonCancellable) { videos.await() }
        }
        val controller = CreatorProfileController(creator, backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.cancel()
        assertFalse(controller.state.value.profileLoading)
        assertFalse(controller.state.value.loading)
        profile.complete(CreatorProfile(creator))
        videos.complete(CreatorVideosPage(listOf(first), 2, 2)); runCurrent()
        assertNull(controller.state.value.profile)
        assertTrue(controller.state.value.videos.isEmpty())
    }

    @Test fun `retry profile rejects a late previous profile without restarting posts`() = runTest {
        val stale = CompletableDeferred<CreatorProfile>()
        var requests = 0
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator): CreatorProfile {
                requests++
                return if (requests == 1) withContext(NonCancellable) { stale.await() }
                else CreatorProfile(creator.copy(name = "New name"))
            }
        }
        val controller = CreatorProfileController(creator, backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.retryProfile(); runCurrent()
        stale.complete(CreatorProfile(creator.copy(name = "Old name"))); runCurrent()
        assertEquals("New name", controller.state.value.profile!!.creator.name)
    }

    @Test fun `channel loads profile and retries the failed next page without losing posts`() = runTest {
        val channel = creator.copy(type = CreatorType.Channel)
        val firstPost = first.copy(creator = channel)
        val secondPost = second.copy(creator = channel)
        var fails = true
        val pages = mutableListOf<Int>()
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator): CreatorProfile {
                assertEquals(channel, creator)
                return CreatorProfile(channel.copy(name = "Channel name"))
            }
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
                assertEquals(channel, creator)
                pages += page
                if (page == 1) return CreatorVideosPage(listOf(firstPost), 2, 2)
                if (fails) throw IOException()
                return CreatorVideosPage(listOf(firstPost, secondPost), 2, null)
            }
        }
        val controller = CreatorProfileController(channel, this, source)
        controller.refresh(); advanceUntilIdle()
        assertEquals("Channel name", controller.state.value.profile!!.creator.name)
        assertEquals(listOf(firstPost), controller.state.value.videos)
        assertTrue(controller.state.value.hasMore)
        controller.loadMore(); advanceUntilIdle()
        assertEquals("频道主页连接失败，请检查网络后重试。", controller.state.value.error)
        assertEquals(listOf(firstPost), controller.state.value.videos)
        assertTrue(controller.state.value.hasMore)
        fails = false
        controller.loadMore(); controller.loadMore(); advanceUntilIdle()
        assertEquals(listOf(1, 2, 2), pages)
        assertEquals(listOf(firstPost, secondPost), controller.state.value.videos)
        assertFalse(controller.state.value.hasMore)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
        assertFalse(controller.state.value.loadingMore)
    }

    @Test fun `channel profile retry leaves posts and next page intact`() = runTest {
        val channel = creator.copy(type = CreatorType.Channel)
        val post = first.copy(creator = channel)
        var fails = true
        var videoRequests = 0
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator): CreatorProfile {
                if (fails) throw CreatorException("频道暂时无法访问。")
                return CreatorProfile(channel.copy(name = "Updated channel"))
            }
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
                videoRequests++
                return CreatorVideosPage(listOf(post), 2, 2)
            }
        }
        val controller = CreatorProfileController(channel, this, source)
        controller.refresh(); advanceUntilIdle()
        assertEquals("频道暂时无法访问。", controller.state.value.profileError)
        assertEquals(listOf(post), controller.state.value.videos)
        fails = false
        controller.retryProfile(); advanceUntilIdle()
        assertEquals("Updated channel", controller.state.value.profile!!.creator.name)
        assertNull(controller.state.value.profileError)
        assertEquals(1, videoRequests)
        assertTrue(controller.state.value.hasMore)
    }

    @Test fun `channel refresh rejects late profile and posts from the previous request`() = runTest {
        val channel = creator.copy(type = CreatorType.Channel)
        val staleProfile = CompletableDeferred<CreatorProfile>()
        val staleVideos = CompletableDeferred<CreatorVideosPage>()
        var profileRequests = 0
        var videoRequests = 0
        val post = second.copy(creator = channel)
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator): CreatorProfile =
                if (++profileRequests == 1) withContext(NonCancellable) { staleProfile.await() }
                else CreatorProfile(channel.copy(name = "New channel"))
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage =
                if (++videoRequests == 1) withContext(NonCancellable) { staleVideos.await() }
                else CreatorVideosPage(listOf(post), 1, null)
        }
        val controller = CreatorProfileController(channel, backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.refresh(); runCurrent()
        staleProfile.complete(CreatorProfile(channel.copy(name = "Old channel")))
        staleVideos.complete(CreatorVideosPage(listOf(first.copy(creator = channel)), 3, 2)); runCurrent()
        assertEquals("New channel", controller.state.value.profile!!.creator.name)
        assertEquals(listOf(post), controller.state.value.videos)
        assertFalse(controller.state.value.hasMore)
        assertFalse(controller.state.value.profileLoading)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `failed channel refresh retains visible posts until a successful retry replaces them`() = runTest {
        val channel = creator.copy(type = CreatorType.Channel)
        val oldPost = first.copy(creator = channel)
        val newPost = second.copy(creator = channel)
        var requests = 0
        val source = object : FakeSource() {
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage =
                when (++requests) {
                    1 -> CreatorVideosPage(listOf(oldPost), 2, 2)
                    2 -> throw IOException()
                    else -> CreatorVideosPage(listOf(newPost), 1, null)
                }
        }
        val controller = CreatorProfileController(channel, this, source)
        controller.refresh(); advanceUntilIdle()
        controller.refresh()
        assertEquals(listOf(oldPost), controller.state.value.videos)
        assertTrue(controller.state.value.loading)
        assertFalse(controller.state.value.hasMore)
        advanceUntilIdle()
        assertEquals(listOf(oldPost), controller.state.value.videos)
        assertNotNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
        controller.loadMore(); advanceUntilIdle()
        assertEquals(2, requests)
        controller.refresh(); advanceUntilIdle()
        assertEquals(listOf(newPost), controller.state.value.videos)
        assertNull(controller.state.value.error)
        assertEquals(1, controller.state.value.totalCount)
    }

    @Test fun `cancel channel next page immediately clears loading and rejects the late page`() = runTest {
        val channel = creator.copy(type = CreatorType.Channel)
        val post = first.copy(creator = channel)
        val next = CompletableDeferred<CreatorVideosPage>()
        val source = object : FakeSource() {
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage =
                if (page == 1) CreatorVideosPage(listOf(post), 2, 2)
                else withContext(NonCancellable) { next.await() }
        }
        val controller = CreatorProfileController(channel, backgroundScope, source)
        controller.refresh(); runCurrent()
        controller.loadMore(); runCurrent()
        assertTrue(controller.state.value.loadingMore)
        controller.cancel()
        assertFalse(controller.state.value.loadingMore)
        assertFalse(controller.state.value.profileLoading)
        assertEquals(listOf(post), controller.state.value.videos)
        next.complete(CreatorVideosPage(listOf(second.copy(creator = channel)), 2, null)); runCurrent()
        assertEquals(listOf(post), controller.state.value.videos)
        assertTrue(controller.state.value.hasMore)
    }

    private open class FakeSource : CreatorProfileSource {
        override suspend fun profile(creator: Creator) = CreatorProfile(creator)
        override suspend fun videos(creator: Creator, page: Int, pageSize: Int) = CreatorVideosPage(emptyList(), 0, null)
    }
}
