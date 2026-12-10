package io.ericlee.niconeko.data.comments

import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LiveCommentSessionTest {
    @Test fun `program position advances from server timestamp instead of local clock or video position`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = emptyView()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            var now = 1796860820000L
            val session = LiveCommentSession(OkHttpClient(), scope, false, send = { true }, nowMs = { now },
                resolveResource = { server.url("/view") })
            try {
                session.onWatchMessage(descriptor())
                session.onWatchMessage("""{"type":"serverTime","data":{"currentMs":"2026-12-10T00:00:30Z"}}""")
                assertEquals(30000L, session.positionMs())
                now += 1000
                assertEquals(31000L, session.positionMs())
                session.onWatchMessage("""{"type":"serverTime","data":{"currentMs":"invalid"}}""")
                assertEquals(31000L, session.positionMs())
            } finally { session.close(); scope.cancel() }
        }
    }

    @Test fun `protobuf view and segment receive real chats once and comment retry keeps same watching sender`() = runBlocking {
        MockWebServer().use { server ->
            val chat = proto(s(1, "真实评论"), n(3, 42), s(6, "hashed-user"))
            val chunk = proto(b(1, proto(s(1, "real-server-id"))), b(2, proto(b(1, chat))))
            val entry = proto(b(1, proto(s(3, "https://mpn.live.nicovideo.jp/segment"))), b(4, proto(n(1, 123456))))
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/view" -> MockResponse().setBody(Buffer().write(varint(entry.size.toLong())).write(entry))
                    "/segment" -> MockResponse().setBody(Buffer().write(varint(chunk.size.toLong())).write(chunk)
                        .write(varint(chunk.size.toLong())).write(chunk))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            var sent = 0
            val session = LiveCommentSession(OkHttpClient(), scope, false, send = { sent++; true },
                resolveResource = { server.url(it.encodedPath + (it.encodedQuery?.let { q -> "?$q" } ?: "")) })
            try {
                assertTrue(session.onWatchMessage(descriptor()))
                withTimeout(5000) { while (session.state.value.comments.isEmpty()) delay(10) }
                assertEquals(1, session.state.value.comments.size)
                assertEquals("real-server-id", session.state.value.comments.single().id)
                assertEquals(420L, session.state.value.comments.single().positionMs)
                session.retry()
                delay(200)
                assertEquals(1, session.state.value.comments.size)
                assertEquals(0, sent)
                assertEquals("https://live.nicovideo.jp", server.takeRequest(1, TimeUnit.SECONDS)?.getHeader("Origin"))
            } finally { session.close(); scope.cancel() }
            assertTrue(session.state.value.closed)
        }
    }

    @Test fun `guest posting never sends and server program clock uses currentMs offset`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var sent = 0
        val session = LiveCommentSession(OkHttpClient(), scope, false, send = { sent++; true }, nowMs = { 100000 })
        try {
            session.onWatchMessage("""{"type":"serverTime","data":{"currentMs":120000}}""")
            // Invalid resources cannot start the protocol or affect the clock.
            assertTrue(session.onWatchMessage("""{"type":"messageServer","data":{"viewUri":"https://evil.example/view","vposBaseTime":100000}}"""))
            assertNotNull(session.state.value.error)
            assertFalse(session.state.value.connected)
            val error = runCatching { session.post("text", 0, listOf("184")) }.exceptionOrNull() as LiveCommentException
            assertTrue(error.requiresLogin)
            assertEquals(0, sent)
            assertFalse(session.onWatchMessage("""{"type":"stream","data":{}}"""))
        } finally { session.close(); scope.cancel() }
    }

    @Test fun `posting requires actual matching unrestricted server result and does not synthesize a comment`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = emptyView()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            lateinit var session: LiveCommentSession
            var sentMessage: JsonObject? = null
            session = LiveCommentSession(OkHttpClient(), scope, true, send = { text ->
                sentMessage = Json.parseToJsonElement(text).jsonObject
                session.onWatchMessage("""{"type":"postCommentResult","data":{"chat":{"content":"真实原文","restricted":false,"mail":"184 ue"}}}""")
                true
            }, resolveResource = { server.url("/view") })
            try {
                session.onWatchMessage(descriptor())
                session.post("真实原文", 1234, listOf("184", "ue"))
                assertEquals("postComment", sentMessage!!["type"]!!.jsonPrimitive.content)
                assertEquals(123L, sentMessage!!["data"]!!.jsonObject["vpos"]!!.jsonPrimitive.longOrNull)
                assertTrue(session.state.value.comments.isEmpty())
            } finally { session.close(); scope.cancel() }
        }
    }

    @Test fun `restricted mismatched and missing acknowledgements never confirm a post`() = runBlocking {
        for (chat in listOf("""{"content":"text","restricted":true}""", """{"content":"other","restricted":false}""", "{}")) {
            MockWebServer().use { server ->
                server.dispatcher = emptyView()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                lateinit var session: LiveCommentSession
                session = LiveCommentSession(OkHttpClient(), scope, true, send = {
                    session.onWatchMessage("""{"type":"postCommentResult","data":{"chat":$chat}}""")
                    true
                }, resolveResource = { server.url("/view") })
                try {
                    session.onWatchMessage(descriptor())
                    assertTrue(runCatching { session.post("text", 0, emptyList()) }.exceptionOrNull() is LiveCommentException)
                    assertTrue(session.state.value.comments.isEmpty())
                } finally { session.close(); scope.cancel() }
            }
        }
    }

    @Test fun `canceled posting keeps pending slot until late result and never confirms a newer post`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = emptyView()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val sending = CompletableDeferred<Unit>()
            var sent = 0
            val session = LiveCommentSession(OkHttpClient(), scope, true, send = { sent++; sending.complete(Unit); true },
                resolveResource = { server.url("/view") })
            try {
                session.onWatchMessage(descriptor())
                val pending = launch { session.post("first", 0, emptyList()) }
                sending.await()
                pending.cancelAndJoin()
                assertTrue(runCatching { session.post("second", 0, emptyList()) }.exceptionOrNull() is LiveCommentException)
                assertEquals(1, sent)
                session.onWatchMessage("""{"type":"postCommentResult","data":{"chat":{"content":"first","restricted":false}}}""")
                assertTrue(session.state.value.comments.isEmpty())
            } finally { session.close(); scope.cancel() }
        }
    }

    @Test fun `invalid acknowledgement blocks resend until real acknowledgement and cannot confirm next request`() = runBlocking {
        for (invalidChat in listOf("""{"content":"different","restricted":false}""", "{}")) {
            MockWebServer().use { server ->
                server.dispatcher = emptyView()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val nextSent = CompletableDeferred<Unit>()
                var sent = 0
                lateinit var session: LiveCommentSession
                session = LiveCommentSession(OkHttpClient(), scope, true, send = {
                    if (++sent == 1) session.onWatchMessage(
                        """{"type":"postCommentResult","data":{"chat":$invalidChat}}""")
                    else nextSent.complete(Unit)
                    true
                }, resolveResource = { server.url("/view") })
                try {
                    session.onWatchMessage(descriptor())
                    assertTrue(runCatching { session.post("first", 0, emptyList()) }.exceptionOrNull() is LiveCommentException)
                    assertTrue(runCatching { session.post("first", 0, emptyList()) }.exceptionOrNull() is LiveCommentException)
                    assertEquals(1, sent)
                    // This late matching result consumes only the failed first request's slot.
                    session.onWatchMessage("""{"type":"postCommentResult","data":{"chat":{"content":"first","restricted":false}}}""")
                    val next = async { session.post("next", 0, emptyList()) }
                    withTimeout(5000) { nextSent.await() }
                    assertEquals(2, sent)
                    assertFalse(next.isCompleted)
                    session.onWatchMessage("""{"type":"postCommentResult","data":{"chat":{"content":"next","restricted":false}}}""")
                    withTimeout(5000) { next.await() }
                    assertTrue(session.state.value.comments.isEmpty())
                } finally { session.close(); scope.cancel() }
            }
        }
    }

    @Test fun `view success preserves segment login failure until later segment succeeds`() = runBlocking {
        MockWebServer().use { server ->
            val recover = AtomicBoolean(false)
            val viewRequests = AtomicInteger()
            val recoveryRequests = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/view" -> {
                        viewRequests.incrementAndGet()
                        viewResponse(if (recover.get()) "/recovered" else "/restricted")
                    }
                    "/restricted" -> MockResponse().setResponseCode(401)
                    "/recovered" -> {
                        recoveryRequests.incrementAndGet()
                        // A Flushed-only segment is a successful real read, even without chat.
                        val flushed = n(5, 0)
                        MockResponse().setBody(Buffer().write(varint(flushed.size.toLong())).write(flushed))
                            .setBodyDelay(500, TimeUnit.MILLISECONDS)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = LiveCommentSession(OkHttpClient(), scope, false, send = { true },
                resolveResource = { server.url(it.encodedPath) })
            try {
                session.onWatchMessage(descriptor())
                withTimeout(5000) { while (!session.state.value.requiresLogin) delay(10) }
                withTimeout(5000) { while (viewRequests.get() < 3) delay(10) }
                assertNotNull(session.state.value.error)
                assertTrue(session.state.value.requiresLogin)
                assertFalse(session.state.value.connected)
                assertTrue(session.state.value.comments.isEmpty())
                recover.set(true)
                withTimeout(5000) { while (recoveryRequests.get() == 0) delay(10) }
                assertTrue(session.state.value.requiresLogin)
                assertFalse(session.state.value.connected)
                withTimeout(5000) { while (session.state.value.error != null) delay(10) }
                assertTrue(session.state.value.connected)
                assertFalse(session.state.value.requiresLogin)
                assertTrue(session.state.value.comments.isEmpty())
            } finally { session.close(); scope.cancel() }
        }
    }

    @Test fun `older in flight chat cannot clear a newer segment failure`() = runBlocking {
        MockWebServer().use { server ->
            val slowStarted = CountDownLatch(1)
            val chat = proto(s(1, "实际旧分段评论"), n(3, 10))
            val chunk = proto(b(1, proto(s(1, "real-id"))), b(2, proto(b(1, chat))))
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/view" -> viewResponse("/slow", "/restricted")
                    "/slow" -> {
                        slowStarted.countDown()
                        MockResponse().setBody(Buffer().write(varint(chunk.size.toLong())).write(chunk))
                            .setBodyDelay(700, TimeUnit.MILLISECONDS)
                    }
                    "/restricted" -> {
                        slowStarted.await(2, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(401)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = LiveCommentSession(OkHttpClient(), scope, false, send = { true },
                resolveResource = { server.url(it.encodedPath) })
            try {
                session.onWatchMessage(descriptor())
                withTimeout(5000) { while (!session.state.value.requiresLogin) delay(10) }
                withTimeout(5000) { while (session.state.value.comments.isEmpty()) delay(10) }
                assertEquals("real-id", session.state.value.comments.single().id)
                assertNotNull(session.state.value.error)
                assertTrue(session.state.value.requiresLogin)
                assertFalse(session.state.value.connected)
            } finally { session.close(); scope.cancel() }
        }
    }

    @Test fun `comment permission failure closes pending submission without consuming playback errors`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = emptyView()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            lateinit var session: LiveCommentSession
            session = LiveCommentSession(OkHttpClient(), scope, true, send = {
                session.onWatchMessage("""{"type":"error","data":{"code":"COMMENT_LOCKED","message":"secret url cookie"}}""")
                true
            }, resolveResource = { server.url("/view") })
            try {
                session.onWatchMessage(descriptor())
                val error = runCatching { session.post("text", 0, emptyList()) }.exceptionOrNull() as LiveCommentException
                assertFalse(error.message.orEmpty().contains("secret"))
                assertFalse(session.onWatchMessage("""{"type":"error","data":{"code":"NO_PERMISSION"}}"""))
                assertFalse(session.onWatchMessage("""{"type":"disconnect","data":{"reason":"END_PROGRAM"}}"""))
            } finally { session.close(); scope.cancel() }
        }
    }

    @Test fun `batched segment frames deduplicate and preserve chronological order`() = runBlocking {
        MockWebServer().use { server ->
            val frames = Buffer()
            listOf(
                Triple("id-3", "third", 300L),
                Triple("id-1", "first", 100L),
                Triple("id-2", "second", 200L),
                Triple("id-1", "first-dup", 100L),
            ).forEach { (id, body, vpos) ->
                val chat = proto(s(1, body), n(3, vpos))
                val chunk = proto(b(1, proto(s(1, id))), b(2, proto(b(1, chat))))
                frames.write(varint(chunk.size.toLong())).write(chunk)
            }
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/view" -> viewResponse("/batch")
                    "/batch" -> MockResponse().setBody(frames.clone())
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = LiveCommentSession(OkHttpClient(), scope, false, send = { true },
                resolveResource = { server.url(it.encodedPath) })
            try {
                session.onWatchMessage(descriptor())
                withTimeout(5000) { while (session.state.value.comments.size < 3) delay(10) }
                assertEquals(listOf("id-1", "id-2", "id-3"), session.state.value.comments.map { it.id })
                assertEquals(listOf(1000L, 2000L, 3000L), session.state.value.comments.map { it.positionMs })
            } finally { session.close(); scope.cancel() }
        }
    }

    private fun descriptor() = """{"type":"messageServer","data":{"viewUri":"https://mpn.live.nicovideo.jp/view","vposBaseTime":"2026-12-10T00:00:00Z"}}"""
    private fun viewResponse(vararg paths: String): MockResponse {
        val buffer = Buffer()
        paths.forEach { path ->
            val entry = proto(b(1, proto(s(3, "https://mpn.live.nicovideo.jp$path"))))
            buffer.write(varint(entry.size.toLong())).write(entry)
        }
        val next = proto(b(4, proto(n(1, 123456))))
        return MockResponse().setBody(buffer.write(varint(next.size.toLong())).write(next))
    }
    private fun emptyView(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val entry = proto(b(4, proto(n(1, 123456))))
            return MockResponse().setBody(Buffer().write(varint(entry.size.toLong())).write(entry))
        }
    }
}
