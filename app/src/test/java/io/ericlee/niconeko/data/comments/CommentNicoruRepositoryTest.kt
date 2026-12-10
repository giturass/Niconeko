package io.ericlee.niconeko.data.comments

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentNicoruRepositoryTest {
    private val serverUrl = "https://public.nvcomment.nicovideo.jp"
    private val sampleComment = DanmakuComment(
        id = "1173108780:main:882123066398695732",
        body = "混ぜるな危険ｗｗｗ",
        positionMs = 361140L,
        threadId = "1173108780",
        fork = "main",
        commentNo = 4118020L,
        nicoruCount = 163,
        nicoruId = null,
    )

    @Test fun `fetches nicoru key and posts official nicoru payload`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"meta":{"status":200},"data":{"nicoruKey":"test-nicoru-key"}}"""))
            server.enqueue(json("""{"meta":{"status":201},"data":{"nicoruId":"nicoru-abc-123","nicoruCount":164}}"""))

            val result = repository(server).nicoru("sm9", serverUrl, sampleComment)
            assertEquals("nicoru-abc-123", result.nicoruId)
            assertEquals(164, result.nicoruCount)

            val keyRequest = server.takeRequest()
            assertEquals("GET", keyRequest.method)
            assertEquals("/v1/comment/keys/nicoru?threadId=1173108780&fork=main", keyRequest.path)
            assertEquals("6", keyRequest.getHeader("X-Frontend-Id"))
            assertEquals("https://www.nicovideo.jp/watch/sm9", keyRequest.getHeader("Referer"))
            assertNull(keyRequest.getHeader("Cookie"))

            val postRequest = server.takeRequest()
            assertEquals("POST", postRequest.method)
            assertEquals("/v1/threads/1173108780/nicorus?pc=1", postRequest.path)
            assertEquals("others", postRequest.getHeader("X-Client-Os-Type"))
            assertEquals("6", postRequest.getHeader("X-Frontend-Id"))
            assertEquals("https://www.nicovideo.jp/watch/sm9", postRequest.getHeader("Referer"))
            assertNull(postRequest.getHeader("Cookie"))

            val payload = Json.parseToJsonElement(postRequest.body.readUtf8()).jsonObject
            assertEquals("sm9", payload["videoId"]?.jsonPrimitive?.content)
            assertEquals("main", payload["fork"]?.jsonPrimitive?.content)
            assertEquals(4118020L, payload["no"]?.jsonPrimitive?.long)
            assertEquals("混ぜるな危険ｗｗｗ", payload["content"]?.jsonPrimitive?.content)
            assertEquals("test-nicoru-key", payload["nicoruKey"]?.jsonPrimitive?.content)
        }
    }

    @Test fun `unauthenticated or invalid metadata never hits network`() = runBlocking {
        MockWebServer().use { server ->
            val guest = CommentNicoruRepository(
                sessionCookie = { null },
                keyEndpoint = server.url("/v1/comment/keys/nicoru"),
                nicoruEndpoint = server.url("/"),
            )
            val guestError = runCatching { guest.nicoru("sm9", serverUrl, sampleComment) }
                .exceptionOrNull() as CommentNicoruException
            assertTrue(guestError.requiresLogin)

            val repo = repository(server)
            val invalidCalls = listOf<suspend () -> Unit>(
                { repo.nicoru("../sm9", serverUrl, sampleComment) },
                { repo.nicoru("sm9", "https://evil.example", sampleComment) },
                { repo.nicoru("sm9", "http://public.nvcomment.nicovideo.jp", sampleComment) },
                { repo.nicoru("sm9", serverUrl, sampleComment.copy(threadId = "")) },
                { repo.nicoru("sm9", serverUrl, sampleComment.copy(fork = "unknown")) },
                { repo.nicoru("sm9", serverUrl, sampleComment.copy(commentNo = 0L)) },
            )
            invalidCalls.forEach { call ->
                assertTrue(runCatching { call() }.exceptionOrNull() is CommentNicoruException)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `maps auth premium conflict and rate limit errors clearly`() = runBlocking {
        MockWebServer().use { server ->
            val repo = repository(server)

            server.enqueue(json("""{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}""", 401))
            val authErr = runCatching { repo.nicoru("sm9", serverUrl, sampleComment) }
                .exceptionOrNull() as CommentNicoruException
            assertTrue(authErr.requiresLogin)

            server.enqueue(json("""{"meta":{"status":200},"data":{"nicoruKey":"k1"}}"""))
            server.enqueue(json("""{"meta":{"status":403,"errorCode":"PREMIUM_ONLY"}}""", 403))
            val premiumErr = runCatching { repo.nicoru("sm9", serverUrl, sampleComment) }
                .exceptionOrNull() as CommentNicoruException
            assertFalse(premiumErr.requiresLogin)
            assertTrue(premiumErr.message.orEmpty().contains("会员"))

            server.enqueue(json("""{"meta":{"status":200},"data":{"nicoruKey":"k2"}}"""))
            server.enqueue(json("""{"meta":{"status":409,"errorCode":"CONFLICT"}}""", 409))
            val conflictErr = runCatching { repo.nicoru("sm9", serverUrl, sampleComment) }
                .exceptionOrNull() as CommentNicoruException
            assertTrue(conflictErr.message.orEmpty().contains("已经"))

            server.enqueue(json("""{"meta":{"status":200},"data":{"nicoruKey":"k3"}}"""))
            server.enqueue(json("""{"meta":{"status":429,"errorCode":"TOO_MANY_REQUESTS"}}""", 429))
            val rateErr = runCatching { repo.nicoru("sm9", serverUrl, sampleComment) }
                .exceptionOrNull() as CommentNicoruException
            assertTrue(rateErr.message.orEmpty().contains("频繁"))
        }
    }

    @Test fun `parseComments preserves nicoru metadata and comment number`() {
        val raw = """
            {
              "meta": {"status": 200},
              "data": {
                "threads": [
                  {
                    "id": "1173108780",
                    "fork": "main",
                    "comments": [
                      {
                        "id": "882123066398695732",
                        "no": 4118020,
                        "vposMs": 361140,
                        "body": "混ぜるな危険ｗｗｗ",
                        "commands": ["184"],
                        "userId": "u1",
                        "score": -2200,
                        "postedAt": "2013-02-17T21:16:30+09:00",
                        "nicoruCount": 163,
                        "nicoruId": "nicoru-xyz",
                        "isMyPost": true
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val parsed = parseComments(raw)
        assertEquals(1, parsed.size)
        val item = parsed.first()
        assertEquals("1173108780", item.threadId)
        assertEquals("main", item.fork)
        assertEquals(4118020L, item.commentNo)
        assertEquals(163, item.nicoruCount)
        assertEquals("nicoru-xyz", item.nicoruId)
        assertTrue(item.isMyPost)
    }

    private fun repository(server: MockWebServer) = CommentNicoruRepository(
        sessionCookie = { "user_session_test" },
        keyEndpoint = server.url("/v1/comment/keys/nicoru"),
        nicoruEndpoint = server.url("/"),
    )

    private fun json(body: String, code: Int = 200) = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
