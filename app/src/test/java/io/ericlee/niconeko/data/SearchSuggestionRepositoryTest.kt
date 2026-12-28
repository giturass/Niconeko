package io.ericlee.niconeko.data

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SearchSuggestionRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: SearchSuggestionRepository

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        val jar = object : CookieJar {
            override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("user_session").value("user_session_test").domain(url.host).build())
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }
        repository = SearchSuggestionRepository(OkHttpClient.Builder().cookieJar(jar).build(), server.url("/suggestion/expand/"))
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun `encodes input verbatim and omits all credentials`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"candidates":["初音ミク","初音ミクの消失"]}"""))
        assertEquals(listOf("初音ミク", "初音ミクの消失"), repository.suggest(" 初音 / & ? # % "))
        val request = server.takeRequest()
        assertEquals(listOf("suggestion", "expand", " 初音 / & ? # % "), request.requestUrl!!.pathSegments)
        assertEquals("application/json", request.getHeader("Accept"))
        assertNull(request.getHeader("Cookie"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test fun `blank and excessive input skip requests`() = runBlocking {
        assertTrue(repository.suggest("　 ").isEmpty())
        assertTrue(repository.suggest("x".repeat(513)).isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun `candidates preserve server order and are deduplicated bounded and typed`() {
        assertEquals(listOf("原文", " another "), parseSearchSuggestions("""{"candidates":["原文","原文",null,3,""," ",{}," another "]}"""))
        val items = (1..20).joinToString(",") { "\"candidate$it\"" }
        assertEquals((1..10).map { "candidate$it" }, parseSearchSuggestions("""{"candidates":[$items]}"""))
        assertTrue(parseSearchSuggestions("""{"candidates":[]}""").isEmpty())
    }

    @Test fun `malformed and oversized replies fail instead of supplying fake suggestions`() = runBlocking {
        for (body in listOf("<html>error</html>", "{}", """{"candidates":{}}""", "x".repeat(65537))) {
            server.enqueue(MockResponse().setBody(body))
            try { repository.suggest("初音"); fail("Expected invalid response") }
            catch (_: IOException) { }
        }
    }

    @Test fun `redirect does not follow and http errors are surfaced`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/other")))
        server.enqueue(MockResponse().setResponseCode(503))
        repeat(2) {
            try { repository.suggest("初音"); fail("Expected HTTP error") }
            catch (_: IOException) { }
        }
        assertEquals(2, server.requestCount)
    }
}
