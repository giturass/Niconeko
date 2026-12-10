package io.ericlee.niconeko.data.notifications

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class NotificationsRepositoryTest {
    private val session = "user_session_test_current"
    private val base = "https://api.oshirasebox.nicovideo.jp/".toHttpUrl()

    @Test fun `box uses official query and a fixed captured session`() = runBlocking {
        MockWebServer().use { server ->
            var current = session
            val repository = NotificationsRepository({ current }, base = server.url("/"))
            val captured = repository.captureSession()
            current = "user_session_test_next"
            server.enqueue(MockResponse().setBody(response(box(item()))).addHeader("Set-Cookie", "user_session=ignored"))
            val page = repository.page(sessionCookie = captured)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/v1/box?offset=0&importantOnly=false", request.path)
            assertEquals("user_session=$session", request.getHeader("Cookie"))
            assertEquals("6", request.getHeader("X-Frontend-Id"))
            assertEquals("https://www.nicovideo.jp/", request.getHeader("X-Request-With"))
            assertEquals("新着動画", page.items.single().title)
            assertEquals("本当の投稿タイトル", page.items.single().body)
            assertFalse(page.items.single().read)
            assertEquals(2, page.importantUnreadCount)
            assertNull(page.nextOffset)
            assertEquals(current, repository.captureSession())
        }
    }

    @Test fun `bell reads a boolean badge without inventing a total count`() = runBlocking {
        MockWebServer().use { server ->
            val repository = NotificationsRepository({ session }, base = server.url("/"))
            server.enqueue(MockResponse().setBody(response("""{"badge":true}""")))
            server.enqueue(MockResponse().setBody(response("""{"badge":false}""")))
            server.enqueue(MockResponse().setBody(response("""{"importantUnreadCount":9}""")))
            assertTrue(repository.bell())
            assertEquals("/v1/bell", server.takeRequest().path)
            assertFalse(repository.bell())
            assertTrue(runCatching { repository.bell() }.exceptionOrNull() is NotificationsException)
        }
    }

    @Test fun `read acknowledgement uses the verified official PUT endpoint`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"meta":{"status":200}}"""))
            NotificationsRepository({ session }, base = server.url("/")).markRead("notice_1")
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/v1/notifications/notice_1/read?header=pc", request.path)
            assertEquals("user_session=$session", request.getHeader("Cookie"))
            assertEquals(0, request.body.size)
        }
    }

    @Test fun `read failures never become successful acknowledgements`() = runBlocking {
        MockWebServer().use { server ->
            val repository = NotificationsRepository({ session }, base = server.url("/"))
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}"""))
            val expired = runCatching { repository.markRead("notice_1") }.exceptionOrNull() as NotificationsException
            assertTrue(expired.requiresLogin)
            server.enqueue(MockResponse().setResponseCode(403).setBody("<html>network edge denial</html>"))
            val denied = runCatching { repository.markRead("notice_1") }.exceptionOrNull() as NotificationsException
            assertFalse(denied.requiresLogin)
            assertFalse(denied.message.orEmpty().contains("network edge denial"))
        }
    }

    @Test fun `guest invalid sessions and invalid pagination or ids do not make requests`() = runBlocking {
        MockWebServer().use { server ->
            val guest = NotificationsRepository({ null }, base = server.url("/"))
            assertTrue((runCatching { guest.bell() }.exceptionOrNull() as NotificationsException).requiresLogin)
            assertTrue((runCatching { guest.page() }.exceptionOrNull() as NotificationsException).requiresLogin)
            assertTrue((runCatching { guest.markRead("notice_1") }.exceptionOrNull() as NotificationsException).requiresLogin)
            val repository = NotificationsRepository({ "bad private session" }, base = server.url("/"))
            assertTrue((runCatching { repository.page() }.exceptionOrNull() as NotificationsException).requiresLogin)
            for (offset in listOf(-1, NotificationsRepository.MAX_OFFSET + 1)) {
                assertTrue(runCatching { repository.page(offset) }.isFailure)
            }
            for (id in listOf("", "../capture", "x?secret", "a".repeat(257))) {
                assertTrue(runCatching { repository.markRead(id) }.isFailure)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `next offset comes only from the official returned nextUrl`() {
        assertEquals(25, parse(box(item(), next = "/v1/box?offset=25&importantOnly=false")).nextOffset)
        assertEquals(50, parse(box(item(), next = "https://api.oshirasebox.nicovideo.jp/v1/box?offset=50&importantOnly=false"), 25).nextOffset)
        assertNull(parse(box(item())).nextOffset)
        assertNull(parse(box("", next = "/v1/box?offset=25&importantOnly=false")).nextOffset)
    }

    @Test fun `pagination rejects foreign origins invalid offsets loops and credential URLs`() {
        for (next in listOf(
            "https://example.com/v1/box?offset=25",
            "https://api.oshirasebox.nicovideo.jp.evil.test/v1/box?offset=25",
            "http://api.oshirasebox.nicovideo.jp/v1/box?offset=25",
            "https://private:secret@api.oshirasebox.nicovideo.jp/v1/box?offset=25",
            "/v1/other?offset=25", "/v1/box?offset=25#capture",
            "/v1/box?offset=25&offset=50", "/v1/box?offset=-1", "/v1/box?offset=0",
            "/v1/box?offset=100001", "/v1/box?offset=9223372036854775808", "/v1/box",
        )) {
            assertTrue(next, runCatching { parse(box(item(), next)) }.exceptionOrNull() is NotificationsException)
        }
        assertTrue(runCatching { parse(box(item(), "/v1/box?offset=25"), 25) }.isFailure)
    }

    @Test fun `unknown read state never creates a fake unread message and duplicate ids are removed`() {
        val missingRead = item(id = "unknown").replace(",\"read\":false", "")
        val page = parse(box(listOf(item(), missingRead, item()).joinToString(",")))
        assertEquals(1, page.items.size)
        assertEquals("notice_1", page.items.single().id)
        assertTrue(runCatching { parse(box(missingRead)) }.exceptionOrNull() is NotificationsException)
    }

    @Test fun `unsafe image and target URLs are not passed to UI`() {
        val content = item().replace("https://secure-dcdn.cdn.nimg.jp/image.jpg", "https://private:secret@example.com/image.jpg")
            .replace("https://www.nicovideo.jp/watch/sm9", "https://www.nicovideo.jp.evil.test/watch/sm9")
        val value = parse(box(content)).items.single()
        assertNull(value.iconUrl)
        assertNull(value.targetUrl)
        assertEquals("https://www.nicovideo.jp/watch/sm9", parse(box(item())).items.single().targetUrl)
    }

    @Test fun `malformed responses service status and excessive pages are explicit errors`() {
        for ((status, body) in listOf(
            200 to "<html>private response content</html>",
            200 to """{"data":{"notifications":[]}}""",
            200 to """{"meta":{"status":503}}""",
            429 to "private response content",
        )) {
            val error = runCatching { parseNotificationResponse(status, body) }.exceptionOrNull()
            assertTrue(error is NotificationsException)
            assertFalse(error?.message.orEmpty().contains("private response content"))
        }
        assertTrue(runCatching { parse(box((1..101).joinToString(",") { item("notice_$it") })) }.isFailure)
        assertTrue(runCatching { parse("""{"notifications":null}""") }.isFailure)
    }

    @Test fun `account client cookies are ignored and redirects cannot forward credentials`() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { target ->
                val jar = object : CookieJar {
                    override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("private").value("wrong")
                        .hostOnlyDomain(url.host).path("/").build())
                    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = fail("response cookies must not be persisted")
                }
                val repository = NotificationsRepository({ session }, OkHttpClient.Builder().cookieJar(jar).build(), server.url("/"))
                server.enqueue(MockResponse().setBody(response(box(item()))).addHeader("Set-Cookie", "private=capture"))
                repository.page()
                assertEquals("user_session=$session", server.takeRequest().getHeader("Cookie"))
                server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", target.url("/capture")))
                assertTrue(runCatching { repository.bell() }.isFailure)
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun `cancelling a delayed page cancels the call and delivers no items`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(response(box(item()))).setBodyDelay(2, TimeUnit.SECONDS))
            var delivered = false
            val request = launch { NotificationsRepository({ session }, base = server.url("/")).page(); delivered = true }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            request.cancel(); request.join()
            assertTrue(request.isCancelled)
            assertFalse(delivered)
        }
    }

    private fun parse(data: String, offset: Int = 0) = parseNotificationPage(Json.parseToJsonElement(data) as JsonObject, offset, base)
    private fun response(data: String) = """{"meta":{"status":200},"data":$data}"""
    private fun box(items: String, next: String? = null) = """{"notifications":[$items],"nextUrl":${next?.let { "\"$it\"" } ?: "null"},"importantUnreadCount":2}"""
    private fun item(id: String = "notice_1") = """{"id":"$id","title":"新着動画","read":false,"createdAt":"2026-12-10T01:00:00+09:00","content":{"title":"本当の投稿タイトル","icon":"https://secure-dcdn.cdn.nimg.jp/image.jpg"},"onClick":{"pc":"https://www.nicovideo.jp/watch/sm9","internalLink":true}}"""
}
