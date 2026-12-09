package io.ericlee.niconeko.data.player

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** Exercises OkHttp's real HTTP Upgrade and frame transport; no synthetic WebSocket callbacks. */
class LiveWebSocketIntegrationTest {
    @Test fun `real websocket upgrade starts HLS and handles seat ping while keeping connection after resolve`() = runBlocking {
        MockWebServer().use { server ->
            val opened = CountDownLatch(1)
            val pong = CountDownLatch(1)
            val seat = CountDownLatch(1)
            val stopped = CountDownLatch(1)
            val start = AtomicReference<JsonObject?>()
            val receivedTypes = CopyOnWriteArrayList<String>()
            val socketListener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { opened.countDown() }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val message = Json.parseToJsonElement(text).jsonObject
                    val type = message["type"]?.jsonPrimitive?.content.orEmpty()
                    receivedTypes += type
                    when (type) {
                        "startWatching" -> {
                            start.set(message)
                            webSocket.send("""{"type":"seat","data":{"keepIntervalSec":60}}""")
                            webSocket.send(stream())
                            webSocket.send("""{"type":"ping"}""")
                        }
                        "pong" -> pong.countDown()
                        "keepSeat" -> seat.countDown()
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { stopped.countDown() }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    response?.body?.close()
                    stopped.countDown()
                }
            }
            server.enqueue(MockResponse().setBody(watchPage()))
            server.enqueue(MockResponse().withWebSocketUpgrade(socketListener))
            server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=854x480\nchild.m3u8"))
            val repository = repository(server)
            try {
                val source = withTimeout(10_000) { repository.resolve("lv123") }
                assertTrue(opened.await(3, TimeUnit.SECONDS))
                assertTrue(pong.await(3, TimeUnit.SECONDS))
                assertTrue(seat.await(3, TimeUnit.SECONDS))
                assertEquals("真实握手直播", source.title)
                assertEquals(listOf(480), source.heights)
                assertFalse(repository.state.value.closed)
                assertNull(repository.state.value.error)
                assertEquals(1, receivedTypes.count { it == "startWatching" })
                val sent = checkNotNull(start.get())["data"]!!.jsonObject
                assertEquals("hls", sent["stream"]!!.jsonObject["protocol"]!!.jsonPrimitive.content)
                assertEquals("single_cookie", sent["stream"]!!.jsonObject["accessRightMethod"]!!.jsonPrimitive.content)
                assertEquals("false", sent["reconnect"]!!.jsonPrimitive.content)
                val watch = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                val upgrade = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                val master = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                assertEquals("/watch/lv123", watch.requestUrl?.encodedPath)
                assertEquals("/seat", upgrade.requestUrl?.encodedPath)
                assertEquals("websocket", upgrade.getHeader("Upgrade"))
                assertEquals("Upgrade", upgrade.getHeader("Connection"))
                assertEquals("13", upgrade.getHeader("Sec-WebSocket-Version"))
                assertNotNull(upgrade.getHeader("Sec-WebSocket-Key"))
                assertEquals("msg.nicovideo.jp#json", upgrade.getHeader("Sec-WebSocket-Protocol"))
                assertEquals("https://live.nicovideo.jp", upgrade.getHeader("Origin"))
                assertEquals("/master.m3u8", master.requestUrl?.encodedPath)
                assertEquals("https://live.nicovideo.jp/", master.getHeader("Referer"))
                assertEquals("dlive_bid", repository.client.cookieJar.loadForRequest(source.url.toHttpUrl()).single().name)
                repository.close()
                repository.awaitClosed()
                assertTrue(stopped.await(3, TimeUnit.SECONDS))
                assertTrue(repository.state.value.closed)
                assertNull(repository.state.value.error)
                assertTrue(repository.client.cookieJar.loadForRequest(source.url.toHttpUrl()).isEmpty())
            } finally {
                repository.close()
                repository.awaitClosed()
            }
        }
    }

    @Test fun `real HTTP 502 upgrade fails before HLS and keeps a safe Chinese connection error`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(watchPage()))
            server.enqueue(MockResponse().setResponseCode(502).setBody("secret-audience-token-and-cookie-marker"))
            val repository = repository(server)
            try {
                val error = runCatching { withTimeout(10_000) { repository.resolve("lv123") } }
                    .exceptionOrNull() as LivePlaybackException
                assertTrue(error.message.orEmpty().contains("直播"))
                assertTrue(error.message.orEmpty().contains("连接"))
                assertTrue(error.message.orEmpty().contains("HTTP 502"))
                assertEquals(LivePlaybackStage.WatchingHandshake, error.stage)
                assertEquals(502, error.httpStatus)
                assertEquals(LiveConnectionFailure.Http, error.failure)
                assertFalse(error.message.orEmpty().contains("超时"))
                assertFalse(error.toString().contains("secret-audience-token-and-cookie-marker"))
                assertNull(error.cause)
                assertEquals(error.message, repository.state.value.error)
                assertTrue(repository.state.value.closed)
                assertNull(repository.state.value.source)
                assertEquals(2, server.requestCount)
                val watch = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                val upgrade = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                assertEquals("/watch/lv123", watch.requestUrl?.encodedPath)
                assertEquals("/seat", upgrade.requestUrl?.encodedPath)
                assertEquals("websocket", upgrade.getHeader("Upgrade"))
                assertNotNull(upgrade.getHeader("Sec-WebSocket-Key"))
            } finally {
                repository.close()
                repository.awaitClosed()
            }
        }
    }

    private fun repository(server: MockWebServer): LivePlaybackRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val mapped = if (request.url.host in setOf("live.nicovideo.jp", "livedelivery.dlive.nicovideo.jp")) {
                request.newBuilder().url(server.url(request.url.encodedPath).newBuilder()
                    .encodedQuery(request.url.encodedQuery).build()).build()
            } else request
            chain.proceed(mapped)
        }.build()
        return LivePlaybackRepository(baseClient = client, socketFactory = { actualClient, request, listener ->
            // Redirect only the transport destination. OkHttp still builds and validates the Upgrade,
            // negotiates extensions, and runs the actual frame reader/writer used in production.
            actualClient.newWebSocket(request.newBuilder().url(server.url("/seat")).build(), listener)
        })
    }

    private fun watchPage(): String {
        val props = buildJsonObject {
            put("site", buildJsonObject {
                put("frontendId", 9)
                put("relive", buildJsonObject { put("webSocketUrl", "wss://a.live2.nicovideo.jp/api/ws/v2/watch/lv123?audience_token=example") })
            })
            put("program", buildJsonObject {
                put("nicoliveProgramId", "lv123"); put("status", "ON_AIR"); put("title", "真实握手直播")
                put("supplier", buildJsonObject { put("name", "真实主播") })
            })
            put("userProgramWatch", buildJsonObject { put("canWatch", true) })
        }.toString().replace("&", "&amp;").replace("\"", "&quot;")
        return "<html><script id=\"embedded-data\" data-props=\"$props\"></script></html>"
    }

    private fun stream(): String = """{"type":"stream","data":{"uri":"https://livedelivery.dlive.nicovideo.jp/master.m3u8","protocol":"hls","availableQualities":["1.5Mbps480p30fps"],"cookies":[{"name":"dlive_bid","value":"example","domain":"nicovideo.jp","path":"/","expires":"Mon, 08 Dec 2036 19:02:16 GMT","secure":true}]}}"""
}
