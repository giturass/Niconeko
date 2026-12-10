package io.ericlee.niconeko.data.comments

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class CommentPostRepositoryTest {
    private val target = CommentPostTarget("1173108780", "https://public.nvcomment.nicovideo.jp", true)

    @Test fun `default main active thread is used and owner easy or inactive threads are ignored`() {
        val comment = Json.parseToJsonElement("""
          {"nvComment":{"server":"https://public.nvcomment.nicovideo.jp"},"threads":[
            {"id":1,"forkLabel":"owner","isActive":true,"isDefaultPostTarget":true},
            {"id":2,"forkLabel":"main","isActive":false,"isDefaultPostTarget":true},
            {"id":3,"forkLabel":"easy","isActive":true,"isDefaultPostTarget":true},
            {"id":1173108780,"forkLabel":"main","isActive":true,"isDefaultPostTarget":true,"is184Forced":true}
          ]}
        """).jsonObject
        assertEquals(target, parseCommentPostTarget(comment))
        assertNull(parseCommentPostTarget(null))
        assertNull(parseCommentPostTarget(Json.parseToJsonElement("""{"nvComment":{"server":"https://public.nvcomment.nicovideo.jp"},"threads":[]}""").jsonObject))
        assertNull(parseCommentPostTarget(Json.parseToJsonElement("""{"nvComment":{"server":"https://public.nvcomment.nicovideo.jp"},"threads":[{"id":"../1","forkLabel":"main","isActive":true,"isDefaultPostTarget":true}]}""").jsonObject))
    }

    @Test fun `fresh key and one official write preserve timestamp body and forced anonymity`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(key())
            server.enqueue(ack())
            val body = "中文\"弹幕\n🐱"
            val comment = repository(server).post("sm9", target, body, 12345, listOf("ue", "red"))
            assertEquals("1173108780:main:post-123", comment.id)
            assertEquals(body, comment.body)
            assertEquals(12345L, comment.positionMs)
            assertEquals(listOf("ue", "red", "184"), comment.commands)
            val keyRequest = server.takeRequest()
            assertEquals("GET", keyRequest.method)
            assertEquals("/v1/comment/keys/post?threadId=1173108780", keyRequest.path)
            val write = server.takeRequest()
            assertEquals("POST", write.method)
            assertEquals("/v1/threads/1173108780/comments", write.path)
            assertEquals("others", write.getHeader("X-Client-Os-Type"))
            assertEquals("6", write.getHeader("X-Frontend-Id"))
            assertEquals("https://www.nicovideo.jp/watch/sm9", write.getHeader("Referer"))
            val payload = Json.parseToJsonElement(write.body.readUtf8()).jsonObject
            assertEquals("sm9", payload["videoId"]?.jsonPrimitive?.content)
            assertEquals(body, payload["body"]?.jsonPrimitive?.content)
            assertEquals("12345", payload["vposMs"]?.jsonPrimitive?.content)
            assertEquals("test-key", payload["postKey"]?.jsonPrimitive?.content)
            assertEquals(listOf("ue", "red", "184"), payload["commands"]?.jsonArray?.map { it.jsonPrimitive.content })
            // The verified credential is never sent to insecure/non-Niconico hosts.
            assertNull(keyRequest.getHeader("Cookie"))
            assertNull(write.getHeader("Cookie"))
        }
    }

    @Test fun `anonymous invalid metadata empty oversized and invalid position posts never request a key`() = runBlocking {
        MockWebServer().use { server ->
            val guest = CommentPostRepository({ null }, keyEndpoint = server.url("/"), postEndpoint = server.url("/"))
            assertTrue((runCatching { guest.post("sm9", target, "你好", 0) }.exceptionOrNull() as CommentPostException).requiresLogin)
            val source = repository(server)
            val invalid = listOf<suspend () -> Unit>(
                { source.post("../sm9", target, "你好", 0) },
                { source.post("sm9", target.copy(threadId = "../1"), "你好", 0) },
                { source.post("sm9", target.copy(threadId = "0"), "你好", 0) },
                { source.post("sm9", target.copy(server = "https://nvcomment.nicovideo.jp.evil.example"), "你好", 0) },
                { source.post("sm9", target.copy(server = "http://public.nvcomment.nicovideo.jp"), "你好", 0) },
                { source.post("sm9", target.copy(server = "https://user:pass@public.nvcomment.nicovideo.jp"), "你好", 0) },
                { source.post("sm9", target.copy(server = "https://public.nvcomment.nicovideo.jp:8443"), "你好", 0) },
                { source.post("sm9", target, "  \n", 0) },
                { source.post("sm9", target, "a".repeat(76), 0) },
                { source.post("sm9", target, "🐱".repeat(76), 0) },
                { source.post("sm9", target, "nul\u0000", 0) },
                { source.post("sm9", target, "你好", -1) },
                { source.post("sm9", target, "你好", Int.MAX_VALUE.toLong() + 1) },
                { source.post("sm9", target, "你好", 0, listOf("red\r\nCookie")) },
            )
            invalid.forEach { assertTrue(runCatching { it() }.exceptionOrNull() is CommentPostException) }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `unicode limit counts codepoints and does not silently truncate valid input`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(key())
            server.enqueue(ack())
            val body = "🐱".repeat(75)
            assertEquals(75, commentBodyCodePointCount(body))
            assertEquals(body, repository(server).post("sm9", target, body, 0).body)
        }
    }

    @Test fun `expired or unavailable key stops before sending and service restrictions remain visible`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            val responses = listOf(
                """{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}""",
                """{"meta":{"status":403,"errorCode":"PREMIUM_ONLY"}}""",
                """{"meta":{"status":400,"errorCode":"EXPIRED_TOKEN"}}""",
                """{"meta":{"status":200},"data":{"postKey":""}}""",
                """{"meta":{"status":200},"data":{}}""",
            )
            responses.forEachIndexed { i, body ->
                server.enqueue(json(body))
                val error = runCatching { source.post("sm9", target, "你好", 0) }.exceptionOrNull() as CommentPostException
                assertEquals(i == 0, error.requiresLogin)
                assertFalse(error.message.orEmpty().contains("PREMIUM_ONLY"))
                assertNotNull(error.message)
            }
            assertEquals(responses.size, server.requestCount)
            repeat(responses.size) { assertEquals("GET", server.takeRequest().method) }
        }
    }

    @Test fun `acknowledgement needs successful http meta and actual id and number`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (body in listOf("{}", "[]", "not json", """{"meta":{"status":200}}""",
                """{"meta":{"status":200},"data":{"id":"post"}}""",
                """{"meta":{"status":200},"data":{"no":1}}""",
                """{"meta":{"status":200},"data":{"id":"post","no":0}}""",
                """{"meta":{"status":200},"data":{"id":"post","no":"1"}}""",
                """{"meta":{"status":403,"errorCode":"COMMENT_NOT_ALLOWED"},"data":{"id":"post","no":1}}""")) {
                server.enqueue(key())
                server.enqueue(json(body))
                assertTrue(runCatching { source.post("sm9", target, "你好", 0) }.exceptionOrNull() is CommentPostException)
            }
            server.enqueue(key())
            server.enqueue(ack().setResponseCode(403))
            assertTrue(runCatching { source.post("sm9", target, "你好", 0) }.isFailure)
            assertEquals(20, server.requestCount)
        }
    }

    @Test fun `changed identity after key acquisition prevents a write`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(key())
            var reads = 0
            val source = CommentPostRepository({ if (++reads == 1) "user_session_test" else "user_session_other" },
                keyEndpoint = server.url("/v1/comment/keys/post"), postEndpoint = server.url("/"))
            val error = runCatching { source.post("sm9", target, "你好", 0) }.exceptionOrNull() as CommentPostException
            assertTrue(error.requiresLogin)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `redirect 503 retry after zero or rejected post key never replay a post`() = runBlocking {
        for (response in listOf(
            MockResponse().setResponseCode(307).setHeader("Location", "https://public.nvcomment.nicovideo.jp/unexpected"),
            MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
            json("""{"meta":{"status":400,"errorCode":"INVALID_POST_KEY"}}"""),
        )) {
            MockWebServer().use { server ->
                server.enqueue(key())
                server.enqueue(response)
                server.enqueue(ack())
                assertTrue(runCatching { repository(server).post("sm9", target, "你好", 0) }.isFailure)
                assertEquals(2, server.requestCount)
                assertEquals("GET", server.takeRequest().method)
                assertEquals("POST", server.takeRequest().method)
            }
        }
    }

    @Test fun `cancellation stops the physical posting call without another write`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(key())
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val source = repository(server, client)
            val task = launch(Dispatchers.IO) { source.post("sm9", target, "你好", 0) }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            task.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun `raw server messages cannot leak keys or cookies into user errors`() {
        val error = runCatching {
            parseCommentPostResponse(400, """{"meta":{"status":400,"errorCode":"UNKNOWN","errorMessage":"secret postKey and Cookie"}}""")
        }.exceptionOrNull() as CommentPostException
        assertFalse(error.message.orEmpty().contains("secret"))
        assertNull(error.cause)
    }

    @Test fun `verified command input is preserved in the actual write and account restrictions are authoritative`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(key())
            server.enqueue(ack())
            val commands = parseCommentCommands("184 #AaBbCc UE big mincho")
            val posted = repository(server).post("sm9", target, "正文不改写", 5000, commands)
            assertEquals(commands, posted.commands)
            server.takeRequest()
            val payload = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(commands, payload["commands"]?.jsonArray?.map { it.jsonPrimitive.content })
            server.enqueue(key())
            server.enqueue(json("""{"meta":{"status":403,"errorCode":"PREMIUM_ONLY"}}"""))
            val error = runCatching { repository(server).post("sm9", target, "颜色受限", 0, listOf("red2")) }
                .exceptionOrNull() as CommentPostException
            assertTrue(error.message.orEmpty().contains("会员"))
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun `unknown commands stop before credentials are requested`() = runBlocking {
        MockWebServer().use { server ->
            val error = runCatching { repository(server).post("sm9", target, "正文", 0, listOf("invented")) }
                .exceptionOrNull() as CommentPostException
            assertTrue(error.message.orEmpty().contains("不支持"))
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `required official challenge is solved before the one confirmed post`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(challengeKey())
            server.enqueue(ack())
            var solvedSiteKey: String? = null
            val source = CommentPostRepository({ "user_session_test" }, keyEndpoint = server.url("/v1/comment/keys/post"),
                postEndpoint = server.url("/"), solveChallenge = { solvedSiteKey = it; "challenge-token" })
            source.post("sm9", target, "验证后发送", 0)
            assertEquals("0x_test-site-key", solvedSiteKey)
            server.takeRequest()
            val payload = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("challenge-token", payload["challengeToken"]?.jsonPrimitive?.content)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun `missing failed or invalid challenge cannot bypass the required verification`() = runBlocking {
        for (solver in listOf<(suspend (String) -> String?)?>(null, { null }, { "" }, { throw IOException("secret") })) {
            MockWebServer().use { server ->
                server.enqueue(challengeKey())
                val source = CommentPostRepository({ "user_session_test" }, keyEndpoint = server.url("/v1/comment/keys/post"),
                    postEndpoint = server.url("/"), solveChallenge = solver)
                val error = runCatching { source.post("sm9", target, "验证失败", 0) }.exceptionOrNull() as CommentPostException
                assertTrue(error.message.orEmpty().contains("人机验证"))
                assertFalse(error.message.orEmpty().contains("secret"))
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun `unnecessary challenge is not shown and no token is added`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(key())
            server.enqueue(ack())
            val source = CommentPostRepository({ "user_session_test" }, keyEndpoint = server.url("/v1/comment/keys/post"),
                postEndpoint = server.url("/"), solveChallenge = { error("must not be called") })
            source.post("sm9", target, "无需验证", 0)
            server.takeRequest()
            val payload = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertFalse(payload.containsKey("challengeToken"))
        }
    }

    @Test fun `identity change while a challenge is open prevents posting`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(challengeKey())
            var cookie = "user_session_test"
            val source = CommentPostRepository({ cookie }, keyEndpoint = server.url("/v1/comment/keys/post"),
                postEndpoint = server.url("/"), solveChallenge = { cookie = "user_session_other"; "token" })
            val error = runCatching { source.post("sm9", target, "旧账号", 0) }.exceptionOrNull() as CommentPostException
            assertTrue(error.requiresLogin)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `cancellation during a challenge discards the token without a write`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(challengeKey())
            val opened = CompletableDeferred<Unit>()
            val token = CompletableDeferred<String?>()
            val source = CommentPostRepository({ "user_session_test" }, keyEndpoint = server.url("/v1/comment/keys/post"),
                postEndpoint = server.url("/"), solveChallenge = { opened.complete(Unit); token.await() })
            val task = launch { source.post("sm9", target, "取消验证", 0) }
            opened.await()
            task.cancelAndJoin()
            token.complete("late-token")
            assertEquals(1, server.requestCount)
        }
    }

    private fun repository(server: MockWebServer, client: OkHttpClient = OkHttpClient()) = CommentPostRepository(
        { "user_session_test" }, client, server.url("/v1/comment/keys/post"), server.url("/"),
    )
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun key() = json("""{"meta":{"status":200},"data":{"postKey":"test-key"}}""")
    private fun challengeKey() = json("""{"meta":{"status":200},"data":{"postKey":"test-key",
        "challenge":{"isRequired":true,"siteKey":"0x_test-site-key"}}}""")
    private fun ack() = json("""{"meta":{"status":201},"data":{"id":"post-123","no":42}}""").setResponseCode(201)
}
