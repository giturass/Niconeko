package io.ericlee.niconeko.data.account

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AccountSocialServiceTest {
    @Test fun `counts use official fields and preserve a real zero`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(profile("1571", "0")))
            val result = AccountSocialService(base = server.url("/")).counts("1")
            assertEquals(AccountSocialCounts(1571L, 0L), result)
            val request = server.takeRequest()
            assertEquals("/v1/users/1", request.path)
            assertEquals("GET", request.method)
            assertEquals("6", request.getHeader("X-Frontend-Id"))
            assertNull(request.getHeader("Cookie"))
        }
    }

    @Test fun `missing negative noninteger and mislabeled counts remain unknown`() {
        for (follower in listOf("null", "-1", "\"12\"", "1.5", "9223372036854775808")) {
            assertNull(parseAccountSocialCounts("1", 200, profile(follower, "0")).followerCount)
        }
        assertEquals(AccountSocialCounts(null, null), parseAccountSocialCounts("1", 200,
            """{"meta":{"status":200},"data":{"user":{"id":1,"followingCount":123}}}"""))
        assertNull(parseAccountSocialCounts("1", 200, profile("0", "-1")).followingCount)
    }

    @Test fun `wrong account malformed data and service failures never expose response body`() {
        val secret = "test-private-response-body"
        val cases = listOf(
            200 to """{"meta":{"status":200},"data":{"user":{"id":2,"followerCount":12,"description":"$secret"}}}""",
            200 to """{"meta":{"status":200},"data":{"user":null}}""",
            200 to """{"meta":{"status":401},"data":{"user":{"id":1}}}""",
            200 to "<html>$secret</html>",
            403 to secret,
        )
        for ((status, body) in cases) {
            val error = runCatching { parseAccountSocialCounts("1", status, body) }.exceptionOrNull()
            assertNotNull(error)
            assertFalse(error is SessionRejected)
            assertFalse(error?.message.orEmpty().contains(secret))
        }
    }

    @Test fun `public count requests discard unrelated account client cookies`() = runBlocking {
        MockWebServer().use { server ->
            val jar = object : CookieJar {
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("user_session")
                    .value("test-session").hostOnlyDomain(url.host).path("/").build())
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = fail("cookies must not be retained")
            }
            server.enqueue(MockResponse().setBody(profile("1", "2")).addHeader("Set-Cookie", "private=ignore"))
            val service = AccountSocialService(OkHttpClient.Builder().cookieJar(jar).build(), server.url("/"))
            assertEquals(AccountSocialCounts(1L, 2L), service.counts("1"))
            assertNull(server.takeRequest().getHeader("Cookie"))
        }
    }

    @Test fun `redirects are refused and invalid user ids never reach network`() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { target ->
                val service = AccountSocialService(base = server.url("/"))
                for (id in listOf("", "0", "-1", "1/other", "1?secret", "+1", "9223372036854775808")) {
                    assertTrue(runCatching { service.counts(id) }.isFailure)
                }
                assertEquals(0, server.requestCount)
                target.enqueue(MockResponse().setBody(profile("1", "2")))
                server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", target.url("/capture")))
                assertTrue(runCatching { service.counts("1") }.isFailure)
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun `cancelling delayed social request does not deliver counts`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(profile("1", "2")).setBodyDelay(2, TimeUnit.SECONDS))
            var delivered = false
            val request = launch { AccountSocialService(base = server.url("/")).counts("1"); delivered = true }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            request.cancel()
            request.join()
            assertTrue(request.isCancelled)
            assertFalse(delivered)
        }
    }

    private fun profile(followers: String, followees: String) =
        """{"meta":{"status":200},"data":{"user":{"id":1,"followerCount":$followers,"followeeCount":$followees}}}"""
}
