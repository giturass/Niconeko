package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

class LivePlaybackRepositoryTest {
    @Test fun `embedded metadata decodes attributes and keeps actual title provider and socket frontend`() {
        val metadata = parseLiveWatchPage(page(), "lv123", false)
        val url = metadata.webSocketUrl.replaceFirst("wss://", "https://").toHttpUrl()
        assertEquals("a.live2.nicovideo.jp", url.host)
        assertEquals("9", url.queryParameter("frontend_id"))
        assertEquals("测试 & 直播", metadata.title)
        assertEquals("真实简介", metadata.description)
        assertEquals("真实主播", metadata.providerName)
        assertEquals("https://secure-dcdn.cdn.nimg.jp/test.jpg", metadata.thumbnailUrl)
        assertEquals(metadata.title, parseLiveWatchPage(page().replace("&quot;", "&#34;"), "lv123", false).title)
        assertEquals(metadata.title, parseLiveWatchPage(page().replace("&quot;", "&#x22;"), "lv123", false).title)
    }

    @Test fun `ended reserved restricted and mismatched programs never produce a socket`() {
        for ((raw, expected) in listOf(
            page(status = "ENDED") to "已结束",
            page(status = "RELEASED") to "尚未开始",
            page(status = "UNKNOWN") to "状态",
            page(canWatch = false, countryRestricted = true) to "地区",
            page(canWatch = false, needsLogin = true) to "登录",
            page(canWatch = false) to "权限",
            page(id = "lv999") to "其他节目",
            "<html>no program</html>" to "访问限制",
        )) {
            val error = runCatching { parseLiveWatchPage(raw, "lv123", false) }.exceptionOrNull() as LivePlaybackException
            assertTrue(error.message.orEmpty().contains(expected))
        }
        val ended = runCatching { parseLiveWatchPage(page(status = "ENDED"), "lv123", false) }.exceptionOrNull() as LivePlaybackException
        assertTrue(ended.ended)
    }

    @Test fun `live watch exposes user supplier instead of community or current viewer identity`() {
        val metadata = parseLiveWatchPage(page(supplier = supplier("35908401"), providerType = "community",
            socialGroup = group("co999", "community")), "lv123", false)
        assertEquals(Creator("35908401", "真实主播", "https://cdn.example/avatar.jpg"), metadata.creator)
        assertEquals("真实主播", metadata.providerName)
    }

    @Test fun `channel watch uses channel social group instead of company supplier or community`() {
        val company = buildJsonObject { put("supplierType", "channel"); put("name", "运营公司"); put("programProviderId", "999") }
        val metadata = parseLiveWatchPage(page(supplier = company, providerType = "channel",
            socialGroup = group("ch2525", "channel")), "lv123", false)
        assertEquals(Creator("2525", "真实频道", "https://cdn.example/channel.jpg", CreatorType.Channel), metadata.creator)
        assertEquals("真实频道", metadata.providerName)
        assertNull(parseLiveWatchPage(page(supplier = company, providerType = "channel",
            socialGroup = group("co999", "community")), "lv123", false).creator)
    }

    @Test fun `unknown malformed and missing live supplier ids never fabricate creator and do not block metadata`() {
        assertNull(parseLiveWatchPage(page(socialGroup = group("co999", "community")), "lv123", false).creator)
        for (id in listOf("0", "01", "-1", "co9", "ch9", "9223372036854775808")) {
            val metadata = parseLiveWatchPage(page(supplier = supplier(id), providerType = "community"), "lv123", false)
            assertNull(id, metadata.creator)
            assertEquals("测试 & 直播", metadata.title)
        }
        for (id in listOf("co9", "2525", "ch0", "ch01", "ch9223372036854775808")) {
            assertNull(id, parseLiveWatchPage(page(providerType = "channel", socialGroup = group(id, "channel")), "lv123", false).creator)
        }
        val unsafeIcon = supplier("9").toString().replace("http://cdn.example/avatar.jpg", "javascript:alert(1)")
        assertEquals(Creator("9", "真实主播"), parseLiveWatchPage(page(supplier = Json.parseToJsonElement(unsafeIcon).jsonObject), "lv123", false).creator)
    }

    @Test fun `watch authorization rejects insecure credentials foreign hosts and nonstandard ports`() {
        for (url in listOf("ws://a.live2.nicovideo.jp/watch", "wss://a.live2.nicovideo.jp.evil.example/watch",
            "wss://user:pass@a.live2.nicovideo.jp/watch", "wss://a.live2.nicovideo.jp:8443/watch", "wss://a.dmc.nico/watch")) {
            assertTrue(runCatching { parseLiveWatchPage(page(socket = url), "lv123", false) }.exceptionOrNull() is LivePlaybackException)
        }
    }

    @Test fun `startWatching requests native abr hls with single cookie and authentic commentability`() {
        val message = Json.parseToJsonElement(liveStartWatchingMessage()).jsonObject
        assertEquals("startWatching", message["type"]!!.jsonPrimitive.content)
        val data = message["data"]!!.jsonObject
        assertEquals("false", data["reconnect"]!!.jsonPrimitive.content)
        val stream = data["stream"]!!.jsonObject
        assertEquals("hls", stream["protocol"]!!.jsonPrimitive.content)
        assertEquals("abr", stream["quality"]!!.jsonPrimitive.content)
        assertEquals("high", stream["latency"]!!.jsonPrimitive.content)
        assertEquals("single_cookie", stream["accessRightMethod"]!!.jsonPrimitive.content)
        assertEquals("false", stream["chasePlay"]!!.jsonPrimitive.content)
        assertEquals("false", data["room"]!!.jsonObject["commentable"]!!.jsonPrimitive.content)
        assertEquals("true", Json.parseToJsonElement(liveStartWatchingMessage(true)).jsonObject["data"]!!
            .jsonObject["room"]!!.jsonObject["commentable"]!!.jsonPrimitive.content)
    }

    @Test fun `seat keepalive intervals are bounded and ping is recognized without a body`() {
        assertSame(LivePingMessage, parseLiveWatchMessage("""{"type":"ping"}"""))
        val seat = parseLiveWatchMessage("""{"type":"seat","data":{"keepIntervalSec":30}}""") as LiveSeatMessage
        assertEquals(30, seat.intervalSeconds)
        for (value in listOf("0", "-1", "3601", "\"30\"", "null")) {
            assertTrue(runCatching { parseLiveWatchMessage("""{"type":"seat","data":{"keepIntervalSec":$value}}""") }.isFailure)
        }
        assertSame(LiveIgnoredMessage, parseLiveWatchMessage("""{"type":"statistics","data":{"viewers":0}}"""))
    }

    @Test fun `stream protocol installs scoped cookies and preserves service qualities`() {
        val stream = parseLiveWatchMessage(stream()) as LiveStreamMessage
        assertEquals("livedelivery.dlive.nicovideo.jp", stream.url.toHttpUrl().host)
        assertEquals(listOf(480, 288), liveQualityHeights(stream.qualities))
        val cookie = stream.cookies.single()
        assertEquals("dlive_bid", cookie.name)
        assertEquals("nicovideo.jp", cookie.domain)
        assertEquals("/", cookie.path)
        assertTrue(cookie.secure)
        assertTrue(cookie.matches(stream.url.toHttpUrl()))
        assertFalse(cookie.matches("https://evil.example/master.m3u8".toHttpUrl()))
        assertFalse(cookie.matches("http://livedelivery.dlive.nicovideo.jp/master.m3u8".toHttpUrl()))
    }

    @Test fun `stream cannot replace verified identity or accept unrelated cookie domains`() {
        val reserved = parseLiveWatchMessage(stream(cookieName = "user_session")) as LiveStreamMessage
        assertTrue(reserved.cookies.isEmpty())
        for (raw in listOf(
            stream(domain = "evil.example"), stream(domain = "jp"), stream(path = "relative"),
            stream(expires = "invalid"), stream(expires = "Mon, 08 Dec 2008 19:02:16 GMT"),
            stream(url = "http://livedelivery.dlive.nicovideo.jp/master.m3u8"),
            stream(url = "https://user:secret@livedelivery.dlive.nicovideo.jp/master.m3u8"),
            stream(url = "https://livedelivery.dlive.nicovideo.jp.evil.example/master.m3u8"),
            stream().replace("\"protocol\":\"hls\"", "\"protocol\":\"webRTC\""),
        )) assertTrue(runCatching { parseLiveWatchMessage(raw) }.exceptionOrNull() is LivePlaybackException)
    }

    @Test fun `disconnect and service codes expose actual restrictions without raw signed payloads`() {
        val end = parseLiveWatchMessage("""{"type":"disconnect","data":{"reason":"END_PROGRAM"}}""") as LiveTerminalMessage
        assertTrue(end.error.ended)
        for ((code, expected) in listOf("NOTLOGIN" to "登录", "COUNTRY_RESTRICTED" to "地区",
            "PREMIUM_ONLY" to "会员", "notSocialGroupMember" to "会员", "notHaveTimeshiftTicket" to "购买",
            "NOT_ON_AIR" to "尚未开始", "CROWDED" to "席位", "TOO_MANY_CONNECTIONS" to "连接过多",
            "PING_TIMEOUT" to "超时", "MAINTENANCE_IN" to "维护")) {
            assertTrue(liveRestriction(code, false).message.orEmpty().contains(expected))
        }
        assertTrue(liveRestriction("notLogin", true).message.orEmpty().contains("已失效"))
        val unknown = parseLiveWatchMessage("""{"type":"error","data":{"code":"secret signed URL Cookie","message":"credential"}}""") as LiveTerminalMessage
        assertFalse(unknown.error.message.orEmpty().contains("secret"))
        assertNull(unknown.error.cause)
        assertTrue(parseLiveWatchMessage("""{"type":"reconnect","data":{"audienceToken":"example"}}""") is LiveTerminalMessage)
        assertSame(LiveIgnoredMessage, parseLiveWatchMessage("""{"type":"error","data":{"code":"NO_THREAD_AVAILABLE"}}"""))
    }

    @Test fun `master resolutions define actual heights and media playlists allow service quality fallback`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=512x288,CODECS="avc1"
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=854x480
            high.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=854x480
            duplicate.m3u8
        """.trimIndent()
        assertEquals(listOf(480, 288), parseLiveHlsHeights(master))
        assertTrue(parseLiveHlsHeights("#EXTM3U\n#EXTINF:5\nsegment.ts").isEmpty())
        assertTrue(runCatching { parseLiveHlsHeights("<html>not an HLS playlist</html>") }.isFailure)
    }

    @Test fun `resolved live keeps socket until close and terminal cannot be revived by late stream`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(page(supplier = supplier("35908401"), providerType = "community")))
            server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=854x480\nchild.m3u8"))
            lateinit var listener: WebSocketListener
            lateinit var socket: FakeSocket
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(if (request.url.host == "livedelivery.dlive.nicovideo.jp") request.newBuilder().url(server.url("/master")).build() else request)
            }.build()
            val repository = LivePlaybackRepository("user_session_example", server.url("/"), client, socketFactory = { _, request, supplied ->
                listener = supplied
                socket = FakeSocket(request)
                listener.onOpen(socket, handshake(request))
                listener.onMessage(socket, """{"type":"seat","data":{"keepIntervalSec":30}}""")
                listener.onMessage(socket, stream())
                socket
            })
            val resolved = repository.resolve("lv123")
            assertEquals("测试 & 直播", resolved.title)
            assertEquals(listOf(480), resolved.heights)
            assertEquals(Creator("35908401", "真实主播", "https://cdn.example/avatar.jpg"), resolved.creator)
            assertFalse(socket.cancelled)
            assertFalse(repository.state.value.closed)
            val jarCookies = repository.client.cookieJar.loadForRequest(resolved.url.toHttpUrl())
            assertEquals(setOf("user_session", "dlive_bid"), jarCookies.map { it.name }.toSet())
            listener.onMessage(socket, """{"type":"ping"}""")
            assertTrue(socket.messages.contains("{\"type\":\"pong\"}"))
            val renewedUrl = "https://livedelivery.dlive.nicovideo.jp/renewed.m3u8"
            listener.onMessage(socket, stream(url = renewedUrl))
            assertEquals(renewedUrl, repository.state.value.source?.url)
            assertEquals(resolved.title, repository.state.value.source?.title)
            assertEquals(resolved.creator, repository.state.value.source?.creator)
            assertEquals(listOf(480, 288), repository.state.value.source?.heights)
            listener.onMessage(socket, """{"type":"disconnect","data":{"reason":"END_PROGRAM"}}""")
            listener.onMessage(socket, stream())
            assertTrue(repository.state.value.ended)
            assertTrue(repository.state.value.closed)
            assertEquals("直播已结束。", repository.state.value.error)
            assertEquals(renewedUrl, repository.state.value.source?.url)
            assertTrue(repository.state.value.failure?.ended == true)
            assertFalse(repository.state.value.failure?.retryable ?: true)
            assertTrue(socket.cancelled)
            assertTrue(repository.client.cookieJar.loadForRequest(resolved.url.toHttpUrl()).isEmpty())
            repository.close()
            repository.awaitClosed()
        }
    }

    @Test fun `automatic retries require transient server evidence and never permissions or TLS errors`() {
        for (code in listOf("END_PROGRAM", "NOT_LOGIN", "COUNTRY_RESTRICTED", "NEED_PREMIUM", "NEED_TICKET",
            "NO_PERMISSION", "TAKEOVER", "TOO_MANY_CONNECTIONS", "UNKNOWN_CODE")) {
            assertFalse(code, liveRestriction(code, false).retryable)
        }
        assertTrue(liveRestriction("PING_TIMEOUT", false).retryable)
        assertTrue((parseLiveWatchMessage("""{"type":"reconnect"}""") as LiveTerminalMessage).error.retryable)
        for (status in listOf(401, 403, 404, 429)) {
            assertFalse(liveConnectionError(java.io.IOException(), status, LivePlaybackStage.WatchPage, false).retryable)
        }
        assertTrue(liveConnectionError(java.io.IOException(), 502, LivePlaybackStage.WatchingHandshake, false).retryable)
        assertTrue(liveConnectionError(java.net.SocketTimeoutException(), null, LivePlaybackStage.WatchingSession, false).retryable)
        assertFalse(liveConnectionError(javax.net.ssl.SSLHandshakeException("secret"), null, LivePlaybackStage.WatchingHandshake, false).retryable)
    }

    @Test fun `terminal received before stream fails resolution without fetching hls`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(page()))
            lateinit var socket: FakeSocket
            val repository = LivePlaybackRepository(watchBase = server.url("/"), socketFactory = { _, request, listener ->
                socket = FakeSocket(request)
                listener.onOpen(socket, handshake(request))
                listener.onMessage(socket, """{"type":"disconnect","data":{"reason":"END_PROGRAM"}}""")
                listener.onMessage(socket, stream())
                socket
            })
            val error = runCatching { repository.resolve("lv123") }.exceptionOrNull() as LivePlaybackException
            assertTrue(error.ended)
            assertTrue(repository.state.value.ended)
            assertNull(repository.state.value.source)
            assertTrue(socket.cancelled)
            assertEquals(1, server.requestCount)
            repository.awaitClosed()
        }
    }

    @Test fun `canceling authorization closes socket and blocks all subsequent responses`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(page()))
            val ready = CompletableDeferred<Unit>()
            lateinit var listener: WebSocketListener
            lateinit var socket: FakeSocket
            val repository = LivePlaybackRepository(watchBase = server.url("/"), socketFactory = { _, request, supplied ->
                listener = supplied
                socket = FakeSocket(request)
                listener.onOpen(socket, handshake(request))
                ready.complete(Unit)
                socket
            })
            val pending = async(Dispatchers.IO) { repository.resolve("lv123") }
            ready.await()
            pending.cancelAndJoin()
            listener.onMessage(socket, stream())
            assertTrue(socket.cancelled)
            assertTrue(repository.state.value.closed)
            assertNull(repository.state.value.source)
            assertNull(repository.state.value.error)
            assertEquals(1, server.requestCount)
            repository.awaitClosed()
        }
    }

    private fun page(id: String = "lv123", status: String = "ON_AIR", canWatch: Boolean = true,
        countryRestricted: Boolean = false, needsLogin: Boolean = false,
        socket: String = "wss://a.live2.nicovideo.jp/watch?frontend_id=13&audience_token=example",
        supplier: JsonObject? = null, providerType: String? = null, socialGroup: JsonObject? = null): String {
        val data = buildJsonObject {
            put("site", buildJsonObject { put("frontendId", 9); put("relive", buildJsonObject { put("webSocketUrl", socket) }) })
            put("program", buildJsonObject {
                put("nicoliveProgramId", id); put("status", status); put("title", "测试 & 直播"); put("description", "真实简介")
                put("supplier", supplier ?: buildJsonObject { put("name", "真实主播") })
                providerType?.let { put("providerType", it) }
                put("thumbnail", buildJsonObject { put("small", "https://secure-dcdn.cdn.nimg.jp/test.jpg") })
            })
            put("userProgramWatch", buildJsonObject { put("canWatch", canWatch); put("isCountryRestrictionTarget", countryRestricted) })
            put("programWatch", buildJsonObject { put("condition", buildJsonObject { put("needLogin", needsLogin) }) })
            socialGroup?.let { put("socialGroup", it) }
            put("user", buildJsonObject { put("id", "888"); put("nickname", "当前观看用户") })
        }.toString().replace("&", "&amp;").replace("\"", "&quot;")
        return "<html><script data-props=\"$data\" id=\"embedded-data\"></script></html>"
    }

    private fun supplier(id: String) = buildJsonObject {
        put("supplierType", "user"); put("name", "真实主播"); put("programProviderId", id)
        put("icons", buildJsonObject { put("uri150x150", "http://cdn.example/avatar.jpg") })
    }

    private fun group(id: String, type: String) = buildJsonObject {
        put("type", type); put("id", id); put("name", if (type == "channel") "真实频道" else "真实社区")
        put("thumbnailImageUrl", "https://cdn.example/channel.jpg")
    }

    private fun stream(url: String = "https://livedelivery.dlive.nicovideo.jp/master.m3u8",
        cookieName: String = "dlive_bid", domain: String = "nicovideo.jp", path: String = "/",
        expires: String = "Mon, 08 Dec 2036 19:02:16 GMT"): String = buildJsonObject {
        put("type", "stream")
        put("data", buildJsonObject {
            put("uri", url); put("protocol", "hls")
            put("availableQualities", Json.parseToJsonElement("""["abr","1.5Mbps480p30fps","480kbps288p30fps","audio_only"]"""))
            put("cookies", Json.parseToJsonElement("[${buildJsonObject {
                put("name", cookieName); put("value", "example"); put("domain", domain); put("path", path); put("expires", expires); put("secure", true)
            }}]"))
        })
    }.toString()

    private fun handshake(request: Request) = Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
        .code(101).message("Switching Protocols").build()

    private class FakeSocket(private val request: Request) : WebSocket {
        val messages = CopyOnWriteArrayList<String>()
        @Volatile var cancelled = false
        override fun request() = request
        override fun queueSize() = 0L
        override fun send(text: String): Boolean { messages += text; return !cancelled }
        override fun send(bytes: ByteString) = !cancelled
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { cancelled = true }
    }
}
