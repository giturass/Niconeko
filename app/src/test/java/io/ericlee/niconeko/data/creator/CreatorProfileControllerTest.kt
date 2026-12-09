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

    @Test fun `channel displays known identity without requesting user posts`() = runTest {
        val source = object : FakeSource() {
            override suspend fun profile(creator: Creator): CreatorProfile = error("User endpoint should not run")
            override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage = error("User endpoint should not run")
        }
        val channel = creator.copy(type = CreatorType.Channel)
        val controller = CreatorProfileController(channel, this, source)
        controller.refresh(); advanceUntilIdle()
        assertEquals(channel, controller.state.value.profile!!.creator)
        assertTrue(controller.state.value.unsupported)
        assertFalse(controller.state.value.loading)
    }

    private open class FakeSource : CreatorProfileSource {
        override suspend fun profile(creator: Creator) = CreatorProfile(creator)
        override suspend fun videos(creator: Creator, page: Int, pageSize: Int) = CreatorVideosPage(emptyList(), 0, null)
    }
}
