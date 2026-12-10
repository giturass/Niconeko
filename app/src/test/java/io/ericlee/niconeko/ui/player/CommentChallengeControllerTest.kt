package io.ericlee.niconeko.ui.player

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommentChallengeControllerTest {
    @Test fun `success releases attached resources and resolves only current challenge`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("0x4AAAA-test") }
        runCurrent()
        val request = controller.request.value!!
        var releases = 0
        controller.attachResource(request.id) { releases++ }
        assertTrue(controller.complete(request.id, "valid-token"))
        assertEquals("valid-token", result.await())
        assertNull(controller.request.value)
        assertEquals(1, releases)
        assertFalse(controller.complete(request.id, "late-token"))
    }

    @Test fun `explicit cancellation resolves null and releases resources once`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        var releases = 0
        controller.attachResource(controller.request.value!!.id) { releases++ }
        controller.cancel()
        controller.cancel()
        assertNull(result.await())
        assertNull(controller.request.value)
        assertEquals(1, releases)
    }

    @Test fun `caller cancellation removes pending challenge and rejects late token`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        val id = controller.request.value!!.id
        var releases = 0
        controller.attachResource(id) { releases++ }
        result.cancelAndJoin()
        assertNull(controller.request.value)
        assertEquals(1, releases)
        assertFalse(controller.complete(id, "late-token"))
    }

    @Test fun `45 second timeout remains retryable and old attempt cannot complete replacement`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        val first = controller.request.value!!.id
        var releases = 0
        controller.attachResource(first) { releases++ }
        advanceTimeBy(44_999)
        assertNull(controller.request.value!!.error)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("验证超时，请重试。", controller.request.value!!.error)
        assertEquals(1, releases)
        assertFalse(result.isCompleted)
        controller.retry()
        val replacement = controller.request.value!!.id
        assertNotEquals(first, replacement)
        assertNull(controller.request.value!!.error)
        assertFalse(controller.complete(first, "late-token"))
        assertTrue(controller.complete(replacement, "new-token"))
        assertEquals("new-token", result.await())
    }

    @Test fun `expired challenge releases resources and awaits explicit retry or cancellation`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        val id = controller.request.value!!.id
        var releases = 0
        controller.attachResource(id) { releases++ }
        controller.fail(id, "验证已过期，请重试。")
        assertEquals(1, releases)
        assertFalse(controller.complete(id, "expired-token"))
        assertFalse(result.isCompleted)
        controller.cancel()
        assertNull(result.await())
    }

    @Test fun `new solve cancels displaced waiter and leaves current request intact`() = runTest {
        val controller = CommentChallengeController()
        val firstResult = async { controller.solve("first-key") }
        runCurrent()
        val firstId = controller.request.value!!.id
        var releases = 0
        controller.attachResource(firstId) { releases++ }
        val secondResult = async { controller.solve("second-key") }
        runCurrent()
        assertNull(firstResult.await())
        assertEquals(1, releases)
        val second = controller.request.value!!
        assertEquals("second-key", second.siteKey)
        assertFalse(controller.complete(firstId, "late-token"))
        assertTrue(controller.complete(second.id, "second-token"))
        assertEquals("second-token", secondResult.await())
    }

    @Test fun `invalid token cannot resolve waiter and leaves retryable error`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        val id = controller.request.value!!.id
        assertFalse(controller.complete(id, "contains whitespace"))
        assertEquals("验证结果无效，请重试。", controller.request.value!!.error)
        assertFalse(result.isCompleted)
        controller.cancel()
        assertNull(result.await())
    }

    @Test fun `resources attached after cancellation release immediately`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        val id = controller.request.value!!.id
        controller.cancel()
        var releases = 0
        controller.attachResource(id) { releases++ }
        assertEquals(1, releases)
        assertNull(result.await())
    }

    @Test fun `invalid site key fails before exposing a request`() = runTest {
        val controller = CommentChallengeController()
        try {
            controller.solve("invalid\"key")
            fail("Invalid key was accepted")
        } catch (expected: IOException) { assertEquals("验证参数无效，请重试。", expected.message) }
        assertNull(controller.request.value)
    }

    @Test fun `resource cleanup failure does not prevent cancellation`() = runTest {
        val controller = CommentChallengeController()
        val result = async { controller.solve("site-key") }
        runCurrent()
        controller.attachResource(controller.request.value!!.id) { throw IllegalStateException("cleanup") }
        controller.cancel()
        assertNull(result.await())
        assertNull(controller.request.value)
    }
}
