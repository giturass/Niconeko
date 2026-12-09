package io.ericlee.niconeko.data.history

import java.io.IOException
import java.net.InetAddress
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
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class WatchHistoryRepositoryTest {
    @Test fun `history uses current v2 long video protocol and opaque cursor`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(page(video(), next = "opaque+/= cursor")))
            server.enqueue(json(page(video("sm10"))))
            val source = repository(server)
            val first = source.page()
            assertEquals("sm9", first.items.single().video.id)
            assertEquals("2026-12-10T12:30:00+09:00", first.items.single().viewedAt)
            assertEquals("opaque+/= cursor", first.nextCursor)
            source.page(first.nextCursor)
            for (cursor in listOf(null, first.nextCursor)) {
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/v2/users/me/watch/history", request.requestUrl?.encodedPath)
                assertEquals("long", request.requestUrl?.queryParameter("selectContentType"))
                assertEquals("10", request.requestUrl?.queryParameter("limit"))
                assertEquals(cursor, request.requestUrl?.queryParameter("cursor"))
                assertNull(request.requestUrl?.queryParameter("page"))
                assertEquals("6", request.getHeader("X-Frontend-Id"))
                assertNull(request.getHeader("Cookie"))
            }
        }
    }

    @Test fun `captures account cookie before request and discards response cookies`() = runBlocking {
        MockWebServer().use { server ->
            val host = "nvapi.nicovideo.jp"
            val certificate = HeldCertificate.Builder().addSubjectAlternativeName(host).build()
            val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
            val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.enqueue(json(page(video()))
                .setHeader("Set-Cookie", "user_session=untrusted; Domain=.nicovideo.jp; Path=/; Secure"))
            server.enqueue(json(page(video())))
            var session = "account_one"
            val client = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
                .dns(object : okhttp3.Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) })
                .addNetworkInterceptor { chain ->
                    session = "account_two"
                    chain.proceed(chain.request())
                }.build()
            val source = WatchHistoryRepository({ session }, client,
                server.url("/v2/users/me/watch/history").newBuilder().host(host).build())
            source.page()
            source.page()
            assertEquals("user_session=account_one", server.takeRequest().getHeader("Cookie"))
            assertEquals("user_session=account_two", server.takeRequest().getHeader("Cookie"))
        }
    }

    @Test fun `unavailable rows retain the raw cursor and unknown counts stay unknown`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(page("""{"video":{"id":"sm9","title":"已删除","isDeleted":true}}""", next = "next")))
            server.enqueue(json(page(video("sm10", counts = ""))))
            val source = repository(server)
            val first = source.page()
            assertTrue(first.items.isEmpty())
            assertTrue(first.hasUnavailableItems)
            assertEquals("next", first.nextCursor)
            val second = source.page(first.nextCursor)
            assertFalse(second.items.single().video.countsKnown)
        }
    }

    @Test fun `invalid envelopes cursors and mismatched page sizes never become empty success`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (body in listOf("not json", "[]", "{}", """{"meta":{"status":200},"data":{"items":[]}}""",
                """{"meta":{"status":200},"data":{"items":[],"nextCursor":"next"}}""",
                page(video(), next = "same"), page(video(), next = ""),
                """{"meta":{"status":200},"data":{"items":[],"nextCursor":12}}""")) {
                server.enqueue(json(body))
                assertTrue(runCatching { source.page("same") }.exceptionOrNull() is WatchHistoryException)
            }
            server.enqueue(json(page(video(), video("sm10"))))
            assertTrue(runCatching { source.page(limit = 1) }.exceptionOrNull() is WatchHistoryException)
        }
    }

    @Test fun `empty server history and repeated videos are handled without fake rows`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(page()))
            server.enqueue(json(page(video(), video())))
            val source = repository(server)
            assertTrue(source.page().items.isEmpty())
            val repeated = source.page()
            assertEquals(1, repeated.items.size)
            assertNull(repeated.nextCursor)
        }
    }

    @Test fun `missing login and invalid pagination never issue requests`() = runBlocking {
        MockWebServer().use { server ->
            val error = runCatching { WatchHistoryRepository({ null }, endpoint = server.url("/")).page() }
                .exceptionOrNull() as WatchHistoryException
            assertTrue(error.requiresLogin)
            val source = repository(server)
            for (cursor in listOf("", " ", "x".repeat(4097))) assertTrue(runCatching { source.page(cursor) }.isFailure)
            for (limit in listOf(0, 101)) assertTrue(runCatching { source.page(limit = limit) }.isFailure)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `permission errors remain errors and redirects are not followed`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (status in listOf(401, 403, 429, 500)) {
                server.enqueue(MockResponse().setResponseCode(status).setBody("{}"))
                val error = runCatching { source.page() }.exceptionOrNull() as WatchHistoryException
                assertEquals(status == 401, error.requiresLogin)
            }
            server.enqueue(json("""{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}"""))
            assertTrue((runCatching { source.page() }.exceptionOrNull() as WatchHistoryException).requiresLogin)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/unexpected")))
            assertTrue(runCatching { source.page() }.isFailure)
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun `page cancellation releases the physical network call`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val source = WatchHistoryRepository({ "test_session" }, client, server.url("/"))
            val task = launch(Dispatchers.IO) { source.page() }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            task.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    private fun repository(server: MockWebServer) = WatchHistoryRepository(
        { "test_session" }, OkHttpClient(), server.url("/v2/users/me/watch/history"),
    )
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun page(vararg items: String, next: String? = null): String =
        """{"meta":{"status":200},"data":{"items":[${items.joinToString(",")}],"nextCursor":${next?.let { "\"$it\"" } ?: "null"}}}"""
    private fun video(id: String = "sm9", counts: String = """, "count":{"view":2,"comment":1,"like":0}""") =
        """{"itemId":"1","viewedAt":"2026-12-10T12:30:00+09:00","video":{"id":"$id","title":"真实标题","duration":120,"registeredAt":"2007-03-06T00:33:00+09:00","thumbnail":{"url":"https://example.test/image.jpg"},"owner":{"id":"4","ownerType":"user","name":"投稿者","iconUrl":"https://example.test/icon.jpg"}$counts}}"""
}
