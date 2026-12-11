package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class FollowRepositoryTest {
    private val creator = Creator("4", "投稿者")

    @Test fun `status follow and unfollow use official methods path and confirmed results`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"meta":{"status":200},"data":{"following":false}}"""))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(json("""{"meta":{"status":200},"data":{"following":false}}"""))
            val source = repository(server)
            assertFalse(source.status(creator))
            assertTrue(source.setFollowing(creator, true))
            assertFalse(source.setFollowing(creator, false))
            for (method in listOf("GET", "POST", "DELETE")) {
                val request = server.takeRequest()
                assertEquals(method, request.method)
                assertEquals("/v1/user/followees/niconico-users/4.json", request.path)
                assertEquals("6", request.getHeader("X-Frontend-Id"))
                assertEquals("https://www.nicovideo.jp", request.getHeader("X-Request-With"))
                // The authenticated jar must not send the verified cookie to an insecure test host.
                assertNull(request.getHeader("Cookie"))
            }
        }
    }

    @Test fun `unknown or non boolean status is never interpreted as unfollowed`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (body in listOf("""{"meta":{"status":200}}""",
                """{"meta":{"status":200},"data":{"following":null}}""",
                """{"meta":{"status":200},"data":{"following":"false"}}""", "[]", "not json")) {
                server.enqueue(json(body))
                assertTrue(runCatching { source.status(creator) }.exceptionOrNull() is FollowException)
            }
        }
    }

    @Test fun `writes require positive acknowledgment and preserve returned relation`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            server.enqueue(json("""{"meta":{"status":200},"data":{"following":false}}"""))
            assertFalse(source.setFollowing(creator, true))
            for (body in listOf("{}", """{"meta":{"status":500}}""",
                """{"meta":{"status":200},"data":{"following":"true"}}""")) {
                server.enqueue(json(body))
                assertTrue(runCatching { source.setFollowing(creator, true) }.isFailure)
            }
        }
    }

    @Test fun `channel status follow and unfollow use official endpoints payload and headers`() = runBlocking {
        MockWebServer().use { server ->
            val channel = Creator("2606432", "测试频道", type = CreatorType.Channel)
            server.enqueue(json("""{"meta":{"status":200},"data":{"following":false}}"""))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(json("""{"meta":{"status":200},"data":{"following":false}}"""))
            val source = repository(server)
            assertFalse(source.status(channel))
            assertTrue(source.setFollowing(channel, true))
            assertFalse(source.setFollowing(channel, false))

            val statusReq = server.takeRequest()
            assertEquals("GET", statusReq.method)
            assertEquals("/v1/user/followees/channel/2606432", statusReq.path)
            assertEquals("6", statusReq.getHeader("X-Frontend-Id"))
            assertNull(statusReq.getHeader("Cookie"))

            val addReq = server.takeRequest()
            assertEquals("POST", addReq.method)
            assertEquals("/v1/user/follow", addReq.path)
            assertEquals("https://www.nicovideo.jp", addReq.getHeader("X-Requested-With"))
            assertEquals("""{"channelId":2606432,"mode":"add"}""", addReq.body.readUtf8())

            val deleteReq = server.takeRequest()
            assertEquals("POST", deleteReq.method)
            assertEquals("/v1/user/follow", deleteReq.path)
            assertEquals("https://www.nicovideo.jp", deleteReq.getHeader("X-Requested-With"))
            assertEquals("""{"channelId":2606432,"mode":"delete"}""", deleteReq.body.readUtf8())
        }
    }

    @Test fun `anonymous and malformed identity never issue a request`() = runBlocking {
        MockWebServer().use { server ->
            val guest = FollowRepository({ null }, endpoint = server.url("/"), channelEndpoint = server.url("/"))
            val error = runCatching { guest.status(creator) }.exceptionOrNull() as FollowException
            assertTrue(error.requiresLogin)
            val channelGuestError = runCatching { guest.status(creator.copy(type = CreatorType.Channel)) }.exceptionOrNull() as FollowException
            assertTrue(channelGuestError.requiresLogin)
            val source = repository(server)
            for (invalid in listOf(creator.copy(id = "../4"),
                creator.copy(id = "0"), creator.copy(id = ""),
                creator.copy(id = "ch2606432", type = CreatorType.Channel))) {
                assertTrue(runCatching { source.setFollowing(invalid, true) }.isFailure)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `expired session and service limits remain errors without retrying writes`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (status in listOf(401, 403, 429, 503)) {
                server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
                val error = runCatching { source.setFollowing(creator, true) }.exceptionOrNull() as FollowException
                assertEquals(status == 401, error.requiresLogin)
                assertNotNull(error.message)
            }
            server.enqueue(json("""{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}"""))
            assertTrue((runCatching { source.status(creator) }.exceptionOrNull() as FollowException).requiresLogin)
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun `redirects are not followed and do not replay an account write`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", server.url("/unexpected")))
            assertTrue(runCatching { repository(server).setFollowing(creator, true) }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `503 retry after zero never replays either account mutation`() = runBlocking {
        for (following in listOf(true, false)) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
                server.enqueue(json("""{"meta":{"status":200}}"""))
                assertTrue(runCatching { repository(server).setFollowing(creator, following) }.isFailure)
                assertEquals(1, server.requestCount)
                assertEquals(if (following) "POST" else "DELETE", server.takeRequest().method)
            }
        }
    }

    @Test fun `canceling the coroutine cancels the physical network call`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val source = FollowRepository({ "user_session_test" }, client, server.url("/"))
            val task = launch(Dispatchers.IO) { source.status(creator) }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            task.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    private fun repository(server: MockWebServer) = FollowRepository(
        { "user_session_test" },
        OkHttpClient(),
        server.url("/v1/user/followees/niconico-users/"),
        server.url("/v1/user/"),
    )
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
