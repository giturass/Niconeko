package io.ericlee.niconeko.data.comments

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

class CommentRepositoryProtocolTest {
    private val metadata = Json.parseToJsonElement("""{
      "server":"https://public.nvcomment.nicovideo.jp","threadKey":"test-key",
      "params":{"targets":[{"id":"123","fork":"main"}],"language":"ja-jp"}
    }""").jsonObject

    @Test fun `same real thread payload serves video comment list and danmaku`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"meta":{"status":200},"data":{"threads":[
              {"id":"123","fork":"main","comments":[{"id":"1","vposMs":2000,"body":" 原文 ","commands":["small","red2"]}]}
            ]}}"""))
            val comments = CommentRepository(OkHttpClient(), server.url("/")).load(metadata)
            assertEquals(" 原文 ", comments.single().body)
            assertEquals("123:main:1", comments.single().id)
            assertEquals(listOf("small", "red2"), comments.single().commands)
            val request = server.takeRequest()
            assertEquals("/v1/threads?pc=1", request.path)
            assertEquals("POST", request.method)
            assertEquals("6", request.getHeader("X-Frontend-Id"))
            val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(metadata["params"], payload["params"])
            assertEquals("test-key", payload["threadKey"]?.jsonPrimitive?.content)
            assertEquals("{}", payload["additionals"].toString())
        }
    }

    @Test fun `only known secure comment servers and valid targets are requested`() = runBlocking {
        MockWebServer().use { server ->
            val repository = CommentRepository(OkHttpClient(), server.url("/"))
            for (url in listOf("http://public.nvcomment.nicovideo.jp", "https://public.nvcomment.nicovideo.jp:8443",
                "https://user:secret@public.nvcomment.nicovideo.jp", "https://nvcomment.nicovideo.jp.evil.example")) {
                val invalid = Json.parseToJsonElement(metadata.toString().replace("https://public.nvcomment.nicovideo.jp", url)).jsonObject
                assertTrue(runCatching { repository.load(invalid) }.exceptionOrNull() is CommentLoadException)
            }
            val invalidTarget = Json.parseToJsonElement(metadata.toString().replace("\"main\"", "\"../owner\"")).jsonObject
            assertTrue(runCatching { repository.load(invalidTarget) }.exceptionOrNull() is CommentLoadException)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `an actual empty target set is empty without a pointless request`() = runBlocking {
        MockWebServer().use { server ->
            val empty = Json.parseToJsonElement("""{
              "server":"https://public.nvcomment.nicovideo.jp","threadKey":"key","params":{"targets":[],"language":"ja-jp"}
            }""").jsonObject
            assertTrue(CommentRepository(OkHttpClient(), server.url("/")).load(empty).isEmpty())
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `http meta and thread structures must all confirm a successful read`() {
        listOf("{}", "[]", "not json", """{"meta":{"status":"200"},"data":{"threads":[]}}""",
            """{"meta":{"status":200},"data":{}}""",
            """{"meta":{"status":200},"data":{"threads":[{"id":"123","fork":"main"}]}}""")
            .forEach { assertTrue(runCatching { parseComments(it) }.exceptionOrNull() is CommentLoadException) }
        assertTrue(runCatching { parseComments("""{"meta":{"status":200},"data":{"threads":[]}}""", 403) }.isFailure)
        val login = runCatching { parseComments("""{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}""") }
            .exceptionOrNull() as CommentLoadException
        assertTrue(login.requiresLogin)
        val premium = runCatching { parseComments("""{"meta":{"status":403,"errorCode":"PREMIUM_ONLY","errorMessage":"secret token"}}""") }
            .exceptionOrNull() as CommentLoadException
        assertTrue(premium.message.orEmpty().contains("会员"))
        assertFalse(premium.message.orEmpty().contains("secret"))
        assertNull(premium.cause)
    }

    @Test fun `thread forks normalize server indices and malformed comments are skipped`() {
        val comments = parseComments("""{"meta":{"status":200},"data":{"threads":[
          {"id":"123","fork":0,"comments":[
            {"id":"1","vposMs":1,"body":"正常"},
            {"id":"","vposMs":1,"body":"无标识"},
            {"id":"2","vposMs":-1,"body":"无效时间"},
            {"id":"3","vposMs":1,"body":""}
          ]},
          {"id":"123","fork":1,"comments":[{"id":"1","vposMs":2,"body":"作者"}]},
          {"id":"123","fork":"main","comments":[{"id":"1","vposMs":1,"body":"重复"}]}
        ]}}""")
        assertEquals(listOf("正常", "作者"), comments.map { it.body })
        assertEquals(listOf("123:main:1", "123:owner:1"), comments.map { it.id })
    }

    @Test fun `response storage and comment count are bounded`() = runBlocking {
        val items = (0..MAX_VIDEO_COMMENTS).joinToString(",") { """{"id":"$it","vposMs":$it,"body":"评论"}""" }
        val comments = parseComments("""{"meta":{"status":200},"data":{"threads":[{"id":"123","fork":"main","comments":[$items]}]}}""")
        assertEquals(MAX_VIDEO_COMMENTS, comments.size)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("a".repeat(8 * 1024 * 1024 + 1)))
            assertTrue(runCatching { CommentRepository(OkHttpClient(), server.url("/")).load(metadata) }
                .exceptionOrNull() is CommentLoadException)
        }
    }

    @Test fun `reading does not follow a redirect to another comment service`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", server.url("/unexpected")))
            server.enqueue(json("""{"meta":{"status":200},"data":{"threads":[]}}"""))
            assertTrue(runCatching { CommentRepository(OkHttpClient(), server.url("/")).load(metadata) }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `cancelling comment loading cancels the actual network call`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val cancelled = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { cancelled.countDown() }
            }).build()
            val task = launch(Dispatchers.IO) { CommentRepository(client, server.url("/")).load(metadata) }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            task.cancelAndJoin()
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
