package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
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
class FollowControllerTest {
    private val first = Creator("4", "甲")
    private val second = Creator("8", "乙")

    @Test fun `guest cannot submit account requests and channel follow is supported`() = runTest {
        val source = FakeSource()
        val controller = FollowController(this, source)
        controller.select(first, 0, false)
        controller.toggle(); controller.refresh(); advanceUntilIdle()
        assertTrue(controller.state.value.requiresLogin)
        assertNull(controller.state.value.following)
        assertEquals(0, source.reads)
        assertTrue(source.writes.isEmpty())

        val channel = Creator("2606432", "频道", type = CreatorType.Channel)
        controller.select(channel, 1, true); advanceUntilIdle()
        assertTrue(controller.state.value.supported)
        assertEquals(false, controller.state.value.following)
        assertEquals(1, source.reads)

        controller.toggle(); advanceUntilIdle()
        assertEquals(true, controller.state.value.following)
        assertEquals(listOf(true), source.writes)
    }

    @Test fun `duplicate taps are ignored and success only appears after server confirms`() = runTest {
        val response = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean {
                writes += following
                return response.await()
            }
        }
        var changes = 0
        val controller = FollowController(this, source) { changes++ }
        controller.select(first, 1, true); advanceUntilIdle()
        controller.toggle(); controller.toggle(); runCurrent()
        assertEquals(false, controller.state.value.following)
        assertTrue(controller.state.value.updating)
        assertEquals(listOf(true), source.writes)
        assertEquals(0, changes)
        response.complete(true); advanceUntilIdle()
        assertEquals(true, controller.state.value.following)
        assertFalse(controller.state.value.updating)
        assertEquals(1, changes)
    }

    @Test fun `failed status stays unknown and cannot be toggled before retry`() = runTest {
        var fail = true
        val source = object : FakeSource() {
            override suspend fun status(creator: Creator): Boolean {
                reads++
                if (fail) throw IOException()
                return true
            }
        }
        val controller = FollowController(this, source)
        controller.select(first, 1, true); advanceUntilIdle()
        controller.toggle(); advanceUntilIdle()
        assertNull(controller.state.value.following)
        assertNotNull(controller.state.value.error)
        assertTrue(source.writes.isEmpty())
        fail = false
        controller.refresh(); advanceUntilIdle()
        controller.toggle(); advanceUntilIdle()
        assertEquals(listOf(false), source.writes)
        assertEquals(false, controller.state.value.following)
    }

    @Test fun `ambiguous write failure forces a status refresh before further mutation`() = runTest {
        val source = object : FakeSource() {
            override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean {
                writes += following
                throw IOException()
            }
        }
        var invalidations = 0
        val controller = FollowController(this, source) { invalidations++ }
        controller.select(first, 1, true); advanceUntilIdle()
        controller.toggle(); advanceUntilIdle()
        controller.toggle(); advanceUntilIdle()
        assertNull(controller.state.value.following)
        assertFalse(controller.state.value.updating)
        assertEquals(1, source.writes.size)
        assertEquals(1, invalidations)
    }

    @Test fun `switching creator discards a late previous response`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun status(creator: Creator) = if (creator == first)
                withContext(NonCancellable) { late.await() } else false
        }
        val controller = FollowController(backgroundScope, source)
        controller.select(first, 1, true); runCurrent()
        controller.select(second, 1, true); runCurrent()
        late.complete(true); runCurrent()
        assertEquals(second, controller.state.value.creator)
        assertEquals(false, controller.state.value.following)
    }

    @Test fun `switching account rejects an old write response for the same creator`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun setFollowing(creator: Creator, following: Boolean) =
                withContext(NonCancellable) { late.await() }
        }
        var invalidations = 0
        val controller = FollowController(backgroundScope, source) { invalidations++ }
        controller.select(first, 1, true); runCurrent()
        controller.toggle(); runCurrent()
        controller.select(first, 2, true); runCurrent()
        late.complete(true); runCurrent()
        assertEquals(false, controller.state.value.following)
        assertFalse(controller.state.value.updating)
        assertEquals(1, invalidations)
    }

    @Test fun `logout immediately clears relation and rejects old status`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun status(creator: Creator) = withContext(NonCancellable) { late.await() }
        }
        val controller = FollowController(backgroundScope, source)
        controller.select(first, 1, true); runCurrent()
        controller.select(first, 2, false)
        late.complete(true); runCurrent()
        assertNull(controller.state.value.following)
        assertTrue(controller.state.value.requiresLogin)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `expired session does not pretend the creator is unfollowed`() = runTest {
        val source = object : FakeSource() {
            override suspend fun status(creator: Creator): Boolean = throw FollowException("登录已失效", true)
        }
        val controller = FollowController(this, source)
        controller.select(first, 1, true); advanceUntilIdle()
        controller.toggle(); advanceUntilIdle()
        assertTrue(controller.state.value.requiresLogin)
        assertNull(controller.state.value.following)
        assertTrue(source.writes.isEmpty())
    }

    @Test fun `reset during update invalidates activity and blocks late success`() = runTest {
        val late = CompletableDeferred<Boolean>()
        val source = object : FakeSource() {
            override suspend fun setFollowing(creator: Creator, following: Boolean) =
                withContext(NonCancellable) { late.await() }
        }
        var invalidations = 0
        val controller = FollowController(backgroundScope, source) { invalidations++ }
        controller.select(first, 1, true); runCurrent()
        controller.toggle(); runCurrent()
        controller.reset()
        late.complete(true); runCurrent()
        assertEquals(FollowState(), controller.state.value)
        assertEquals(1, invalidations)
    }

    private open class FakeSource : FollowSource {
        var reads = 0
        val writes = mutableListOf<Boolean>()
        override suspend fun status(creator: Creator): Boolean { reads++; return false }
        override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean {
            writes += following
            return following
        }
    }
}
