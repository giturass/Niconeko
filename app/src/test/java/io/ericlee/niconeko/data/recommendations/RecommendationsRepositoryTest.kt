package io.ericlee.niconeko.data.recommendations

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class RecommendationsRepositoryTest {
    @Test fun `page cancellation stops the physical recommendation request`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val source = RecommendationsRepository({ "user_session_selected_account" }, client, server.url("/recommendations"))
            val task = launch(Dispatchers.IO) { source.load() }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            task.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `frozen request cannot reread a different account cookie`() = runBlocking {
        MockWebServer().use { server ->
            var selectedSession = "user_session_first_account"
            val source = RecommendationsRepository({ selectedSession }, endpoint = server.url("/recommendations"))
            val captured = source.captureSession()
            selectedSession = "user_session_replacement_account"
            server.enqueue(json(response()))
            source.load(captured)
            assertEquals("user_session=user_session_first_account", server.takeRequest().getHeader("Cookie"))
        }
    }

    @Test fun `official BFF request uses wildcard accept and the selected account cookie`() = runBlocking {
        MockWebServer().use { server ->
            val client = OkHttpClient.Builder().cookieJar(object : CookieJar {
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("user_session")
                    .value("user_session_other_account").hostOnlyDomain(url.host).build())
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            }).build()
            server.enqueue(json(response()))
            val source = RecommendationsRepository({ "user_session_selected_account" }, client, server.url("/recommendations"))
            assertEquals("sm9", source.load().single().id)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/recommendations", request.requestUrl?.encodedPath)
            assertEquals("json", request.requestUrl?.queryParameter("responseType"))
            assertEquals(1, request.requestUrl?.querySize)
            assertEquals("*/*", request.getHeader("Accept"))
            assertEquals("user_session=user_session_selected_account", request.getHeader("Cookie"))
            assertEquals("6", request.getHeader("X-Frontend-Id"))
        }
    }

    @Test fun `guest request omits cookie and loads official guest recommendations`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(response(loginStatus = "not_login")))
            val source = RecommendationsRepository({ null }, endpoint = server.url("/recommendations"))
            val videos = source.load()
            assertEquals(listOf("sm9"), videos.map { it.id })
            val request = server.takeRequest()
            assertNull(request.getHeader("Cookie"))
            assertEquals("json", request.requestUrl?.queryParameter("responseType"))
            assertEquals("6", request.getHeader("X-Frontend-Id"))
        }
    }

    @Test fun `malformed session cannot send invalid requests`() = runBlocking {
        MockWebServer().use { server ->
            for (session in listOf("garbage", "user_session_test\r\nsecret", "user_session=a; user_session=b")) {
                val source = RecommendationsRepository({ session }, endpoint = server.url("/recommendations"))
                val error = runCatching { source.load() }.exceptionOrNull()
                assertTrue(error is RecommendationsException && error.requiresLogin)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `redirects cannot forward the imported cookie`() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { target ->
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/login")))
                val source = RecommendationsRepository({ "user_session_selected_account" }, endpoint = server.url("/recommendations"))
                val error = runCatching { source.load() }.exceptionOrNull()
                assertTrue(error is RecommendationsException && error.requiresLogin)
                assertEquals(1, server.requestCount)
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun `HTTP 200 guest page and explicit logged out state are not account recommendations`() {
        assertLoginError(response(loginStatus = "not_login"))
        assertLoginError(response().replace("\"response\":{", "\"response\":{\"isLoggedIn\":false,"))
        assertEquals(1, parseRecommendations(parse(response(loginStatus = "not_login")), requireLogin = false).size)
    }

    @Test fun `real video metadata uses standard essential content and validates owner identity`() {
        val video = parseRecommendations(parse(response())).single()
        assertEquals("真实视频", video.title)
        assertEquals("真实简介", video.description)
        assertEquals("https://cdn.example/listing.jpg", video.thumbnailUrl)
        assertEquals(123L, video.viewCount)
        assertEquals(4L, video.commentCount)
        assertEquals(5L, video.likeCount)
        assertTrue(video.countsKnown)
        assertEquals(120, video.durationSeconds)
        assertEquals("2026-12-09T20:00:00+09:00", video.publishedAt)
        assertEquals("投稿者", video.author)
        assertEquals(Creator("8", "投稿者", "https://cdn.example/owner.jpg", CreatorType.User), video.creator)
        assertTrue(video.tags.isEmpty()) // A recommendation reason is not a video tag list.
        val unknown = parseRecommendations(parse(response().replace("\"count\":{\"view\":123,\"comment\":4,\"like\":5},", ""))).single()
        assertFalse(unknown.countsKnown)
    }

    @Test fun `only actual video items survive with no duplicate masked or muted cards`() {
        val item = videoItem()
        val nonVideo = """{"id":"lv1","contentType":"live","content":{}}"""
        val masked = videoItem("sm10").replace("\"requireSensitiveMasking\":false", "\"requireSensitiveMasking\":true")
        val muted = videoItem("sm11").replace("\"isMuted\":false", "\"isMuted\":true")
        val videos = parseRecommendations(parse(response(items = "$item,$item,$nonVideo,$masked,$muted")))
        assertEquals(listOf("sm9"), videos.map { it.id })
        assertTrue(parseRecommendations(parse(response(items = ""))).isEmpty())
    }

    @Test fun `missing envelope malformed videos and excessive batches are explicit failures`() {
        for (body in listOf("{}", """{"meta":{"status":200},"data":{"response":{}}}""",
            response().replace("\"items\":[", "\"other\":["),
            response(items = videoItem().replace("\"title\":\"真实视频\"", "\"title\":\"\"")),
            response(items = videoItem().replace("\"content\":{\"id\":\"sm9\"", "\"content\":{\"id\":\"sm10\"")),
            response(items = List(RecommendationsRepository.MAX_ITEMS + 1) { videoItem("sm${it + 1}") }.joinToString(",")),
        )) assertTrue(runCatching { parseRecommendations(parse(body)) }.exceptionOrNull() is RecommendationsException)
    }

    @Test fun `HTTP service rejection and HTML response do not fabricate recommendations`() = runBlocking {
        MockWebServer().use { server ->
            val source = RecommendationsRepository({ "user_session_selected_account" }, endpoint = server.url("/recommendations"))
            for (response in listOf(MockResponse().setResponseCode(401), MockResponse().setResponseCode(403),
                MockResponse().setResponseCode(429), MockResponse().setBody("<html>Login</html>"))) {
                server.enqueue(response)
                assertTrue(runCatching { source.load() }.exceptionOrNull() is RecommendationsException)
            }
            assertEquals(4, server.requestCount)
        }
    }

    private fun assertLoginError(body: String) {
        val error = runCatching { parseRecommendations(parse(body)) }.exceptionOrNull()
        assertTrue(error is RecommendationsException && error.requiresLogin)
    }
    private fun parse(body: String) = Json.parseToJsonElement(body).jsonObject
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun response(loginStatus: String = "login", items: String = videoItem()) =
        """{"meta":{"status":200,"code":"HTTP_200"},"data":{"googleTagManager":{"user":{"login_status":"$loginStatus"}},"response":{"${'$'}getRecommend":{"data":{"recipe":{"id":"video_recommendation_recommend","meta":null},"recommendId":"123","items":[$items]}},"page":{"playlist":"opaque"}}}}"""
    private fun videoItem(id: String = "sm9") =
        """{"id":"$id","contentType":"video","recommendType":"recommend","content":{"id":"$id","type":"essential","contentType":"long","title":"真实视频","shortDescription":"真实简介","count":{"view":123,"comment":4,"like":5},"thumbnail":{"listingUrl":"http://cdn.example/listing.jpg","largeUrl":"https://cdn.example/large.jpg"},"duration":120,"registeredAt":"2026-12-09T20:00:00+09:00","owner":{"ownerType":"user","id":"8","name":"投稿者","iconUrl":"https://cdn.example/owner.jpg"},"requireSensitiveMasking":false,"isMuted":false},"reason":{"tag":"推荐原因"}}"""
}
