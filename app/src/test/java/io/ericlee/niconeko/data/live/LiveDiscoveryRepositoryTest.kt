package io.ericlee.niconeko.data.live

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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class LiveDiscoveryRepositoryTest {
    @Test fun `signed in recommendations use official account recipe and only the selected cookie`() = runBlocking {
        MockWebServer().use { server ->
            val client = OkHttpClient.Builder().cookieJar(object : CookieJar {
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("user_session")
                    .value("user_session_wrong_account").hostOnlyDomain(url.host).build())
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            }).build()
            server.enqueue(json(recommend()))
            val result = repository(server, client).feed(sessionCookie = "user_session_selected_account")
            assertEquals(1, result.programs.size)
            val request = server.takeRequest()
            assertEquals("live_top", request.requestUrl?.queryParameter("recipe"))
            assertEquals("1", request.requestUrl?.queryParameter("v"))
            assertEquals("nicolive", request.requestUrl?.queryParameter("site"))
            assertEquals("true", request.requestUrl?.queryParameter("content_meta"))
            assertEquals("9", request.requestUrl?.queryParameter("frontend_id"))
            assertEquals("user_session=user_session_selected_account", request.getHeader("Cookie"))
        }
    }

    @Test fun `signed in search retains original query and selected cookie`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(search()))
            repository(server).feed("音乐", sessionCookie = "user_session_selected_account")
            val request = server.takeRequest()
            assertEquals("音乐", request.requestUrl?.queryParameter("keyword"))
            assertEquals("user_session=user_session_selected_account", request.getHeader("Cookie"))
        }
    }

    @Test fun `account recommendation denial is surfaced without falling back to guest recommendations`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(runCatching { repository(server).feed(sessionCookie = "user_session_selected_account") }
                .exceptionOrNull() is LiveDiscoveryException)
            assertEquals(1, server.requestCount)
            assertEquals("live_top", server.takeRequest().requestUrl?.queryParameter("recipe"))
        }
    }

    @Test fun `malformed session never becomes a network cookie or guest fallback`() = runBlocking {
        MockWebServer().use { server ->
            for (session in listOf("user_session_test\nsecret", "garbage", "user_session=a; user_session=b")) {
                val error = runCatching { repository(server).feed(sessionCookie = session) }.exceptionOrNull()
                assertTrue(error is LiveDiscoveryException)
                assertTrue((error as LiveDiscoveryException).requiresLogin)
                assertFalse(error.toString().contains(session))
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `account cookie is never forwarded to a redirect target`() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { target ->
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/unexpected")))
                assertTrue(runCatching { repository(server).feed(sessionCookie = "user_session_selected_account") }.isFailure)
                assertEquals(1, server.requestCount)
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun `empty query fetches true guest recommendations without any account cookie`() = runBlocking {
        MockWebServer().use { server ->
            val client = OkHttpClient.Builder().cookieJar(object : CookieJar {
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("user_session")
                    .value("secret-session-marker").hostOnlyDomain(url.host).build())
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            }).build()
            server.enqueue(json(recommend()))
            val source = repository(server, client)
            val result = source.feed()
            assertNull(result.nextPage)
            assertEquals("lv351975792", result.programs.single().id)
            assertEquals(1, result.totalCount)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/front/api/v2/recommend-contents", request.requestUrl?.encodedPath)
            assertEquals("live_top_guest", request.requestUrl?.queryParameter("recipe"))
            assertEquals("2", request.requestUrl?.queryParameter("v"))
            assertEquals("nicolive", request.requestUrl?.queryParameter("site"))
            assertEquals("true", request.requestUrl?.queryParameter("content_meta"))
            assertEquals("9", request.requestUrl?.queryParameter("frontend_id"))
            assertNull(request.getHeader("Cookie"))
            assertEquals("9", request.getHeader("X-Frontend-Id"))
            assertTrue(runCatching { source.feed("", 2) }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `free text reaches real onair search unchanged with fixed ordering and one based page`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(search(total = 101)))
            val result = repository(server).feed("初音未来 / 音乐", 2)
            assertEquals(3, result.nextPage)
            assertEquals(101, result.totalCount)
            val request = server.takeRequest()
            assertEquals("/api/v1/search/program/list", request.requestUrl?.encodedPath)
            assertEquals("初音未来 / 音乐", request.requestUrl?.queryParameter("keyword"))
            assertEquals("onAir", request.requestUrl?.queryParameter("status"))
            assertEquals("recentDesc", request.requestUrl?.queryParameter("sort"))
            assertEquals("2", request.requestUrl?.queryParameter("page"))
        }
    }

    @Test fun `recommended metadata contains real description nullable counters and explicit restrictions`() {
        val program = parseRecommendedLive(parse(recommend())).programs.single()
        assertEquals("真实直播", program.title)
        assertEquals("真实说明", program.description)
        assertEquals("主播", program.providerName)
        assertEquals("ON_AIR", program.status)
        assertTrue(program.isOnAir)
        assertEquals(12L, program.viewerCount)
        assertEquals(3L, program.commentCount)
        assertEquals("https://cdn.example/live.jpg", program.thumbnailUrl)
        assertEquals("https://cdn.example/avatar.jpg", program.providerIconUrl)
        assertTrue(program.isMemberOnly)
        assertTrue(program.isPaid)
        val missing = recommend().replace("\"view_counter\":12,\"comment_counter\":3,", "")
        val unknown = parseRecommendedLive(parse(missing)).programs.single()
        assertNull(unknown.viewerCount)
        assertNull(unknown.commentCount)
    }

    @Test fun `search supports current listing and provider icons without inventing a description`() {
        val program = parseLiveSearch(parse(search()), 1).programs.single()
        assertEquals("lv351975792", program.id)
        assertEquals("搜索直播", program.title)
        assertEquals("搜索主播", program.providerName)
        assertEquals("https://cdn.example/search.jpg", program.thumbnailUrl)
        assertEquals("https://cdn.example/avatar.jpg", program.providerIconUrl)
        assertEquals("", program.description)
        assertEquals(7L, program.viewerCount)
        assertEquals(8L, program.commentCount)
        assertTrue(program.isOnAir)
        assertTrue(program.isMemberOnly)
        assertFalse(program.isPaid)
        val channel = search().replace("\"programProvider\":{\"name\":\"搜索主播\",\"icons\":{\"uri150x150\":\"https://cdn.example/avatar.jpg\"}},",
            "\"socialGroup\":{\"name\":\"官方频道\",\"thumbnailSmall\":\"https://cdn.example/channel.jpg\"},")
        val official = parseLiveSearch(parse(channel), 1).programs.single()
        assertEquals("官方频道", official.providerName)
        assertEquals("https://cdn.example/channel.jpg", official.providerIconUrl)
    }

    @Test fun `search pagination uses fifty raw rows and service total rather than filtered cards`() {
        assertEquals(2, parseLiveSearch(parse(search(total = 51)), 1).nextPage)
        assertNull(parseLiveSearch(parse(search(total = 51)), 2).nextPage)
        val empty = """{"meta":{"status":200,"errorCode":"OK","totalCount":0},"data":[]}"""
        assertEquals(LivePage(emptyList(), null, 0), parseLiveSearch(parse(empty), 1))
        assertTrue(runCatching { parseLiveSearch(parse(empty.replace("\"totalCount\":0", "\"totalCount\":2")), 1) }.isFailure)
        assertTrue(runCatching { parseLiveSearch(parse(search(total = 5001)), 100) }.isFailure)
    }

    @Test fun `recommendations use explicit broadcaster user id or channel id and retain identity for playback`() {
        val user = recommend().replace("\"user_nickname\":", "\"provider_type\":\"community\",\"user_id\":35908401,\"community_id\":999,\"user_nickname\":")
        val program = parseRecommendedLive(parse(user)).programs.single()
        assertEquals(Creator("35908401", "主播", "https://cdn.example/avatar.jpg"), program.creator)
        assertEquals(program.creator, program.toPlaybackItem().creator)
        assertTrue(program.toPlaybackItem().isLive)
        assertFalse(program.toPlaybackItem().countsKnown)
        val channel = recommend().replace("\"user_nickname\":\"主播\",", "\"provider_type\":\"channel\",\"channel_id\":2525,\"user_id\":999,\"community_text\":\"官方频道\",\"community_icon\":\"http://cdn.example/channel.jpg\",")
        assertEquals(Creator("2525", "官方频道", "https://cdn.example/channel.jpg", CreatorType.Channel),
            parseRecommendedLive(parse(channel)).programs.single().creator)
    }

    @Test fun `recommendation missing or malformed broadcaster ids never become community identities`() {
        for (id in listOf("null", "0", "-1", "\"01\"", "\"co9\"", "\"ch9\"", "9223372036854775808", "true")) {
            val raw = recommend().replace("\"user_nickname\":", "\"provider_type\":\"community\",\"user_id\":$id,\"community_id\":9,\"user_nickname\":")
            assertNull(id, parseRecommendedLive(parse(raw)).programs.single().creator)
        }
        assertNull(parseRecommendedLive(parse(recommend())).programs.single().creator)
        val missingChannel = recommend().replace("\"user_nickname\":", "\"provider_type\":\"channel\",\"user_id\":9,\"user_nickname\":")
        assertNull(parseRecommendedLive(parse(missingChannel)).programs.single().creator)
    }

    @Test fun `search distinguishes numeric program provider from prefixed channel group`() {
        val user = search().replace("\"programProvider\":{", "\"socialGroup\":{\"socialGroupId\":\"co999\",\"name\":\"社区\"},\"programProvider\":{\"programProviderId\":\"35908401\",")
        assertEquals(Creator("35908401", "搜索主播", "https://cdn.example/avatar.jpg"),
            parseLiveSearch(parse(user), 1).programs.single().creator)
        val channel = search().replace("\"programProvider\":{", "\"socialGroup\":{\"socialGroupId\":\"ch2525\",\"name\":\"官方频道\",\"thumbnailSmall\":\"https://cdn.example/channel.jpg\"},\"programProvider\":{")
        assertEquals(Creator("2525", "官方频道", "https://cdn.example/channel.jpg", CreatorType.Channel),
            parseLiveSearch(parse(channel), 1).programs.single().creator)
    }

    @Test fun `search never treats a community group missing provider or malformed user as a broadcaster`() {
        assertNull(parseLiveSearch(parse(search()), 1).programs.single().creator)
        for (id in listOf("0", "01", "co9", "ch9", "9223372036854775808")) {
            val raw = search().replace("\"programProvider\":{", "\"socialGroup\":{\"socialGroupId\":\"co9\",\"name\":\"社区\"},\"programProvider\":{\"programProviderId\":\"$id\",")
            assertNull(id, parseLiveSearch(parse(raw), 1).programs.single().creator)
        }
        val insecure = search().replace("\"programProvider\":{", "\"programProvider\":{\"programProviderId\":9,").replace("https://cdn.example/avatar.jpg", "javascript:alert(1)")
        assertEquals(Creator("9", "搜索主播"), parseLiveSearch(parse(insecure), 1).programs.single().creator)
    }

    @Test fun `unsupported recommendations and duplicate live ids never fabricate new programs`() {
        val root = recommend().replace("\"values\":[", "\"values\":[{\"content_type\":\"video\",\"content_meta\":{\"content_id\":\"sm9\",\"title\":\"视频\"}},")
        assertEquals(1, parseRecommendedLive(parse(root)).programs.size)
        val parsed = parse(recommend())
        val data = parsed["data"]!!.jsonObject
        val value = data["values"]!!.jsonArray.single()
        val duplicated = JsonObject(parsed + ("data" to JsonObject(data + ("values" to JsonArray(listOf(value, value))))))
        assertEquals(1, parseRecommendedLive(duplicated).programs.size)
        val body = search().replace("\"programId\":\"lv351975792\"", "\"programId\":\"sm9\"")
        assertTrue(runCatching { parseLiveSearch(parse(body), 1) }.exceptionOrNull() is LiveDiscoveryException)
    }

    @Test fun `http business malformed and oversized responses are safe errors while OK is success`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (status in listOf(401, 403, 404, 429, 503)) {
                server.enqueue(MockResponse().setResponseCode(status).setBody("secret-url-marker"))
                val error = runCatching { source.feed() }.exceptionOrNull() as LiveDiscoveryException
                assertEquals(status == 401, error.requiresLogin)
                assertFalse(error.toString().contains("secret-url-marker"))
            }
            for (body in listOf("[]", "{}", "not json", """{"meta":{"status":"200"}}""",
                """{"meta":{"status":200,"errorCode":"FAILED"}}""", "x".repeat(2 * 1024 * 1024 + 2))) {
                server.enqueue(json(body))
                assertTrue(runCatching { source.feed() }.exceptionOrNull() is LiveDiscoveryException)
            }
            server.enqueue(json(search()))
            assertEquals(1, source.feed("音乐").programs.size)
        }
    }

    @Test fun `invalid queries and pages never issue requests`() = runBlocking {
        MockWebServer().use { server ->
            val source = repository(server)
            for (query in listOf("字".repeat(513), "a\nb")) assertTrue(runCatching { source.feed(query) }.isFailure)
            for (page in listOf(0, -1, 101)) assertTrue(runCatching { source.feed("音乐", page) }.isFailure)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `redirects do not fetch another source`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/unexpected")))
            assertTrue(runCatching { repository(server).feed() }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `canceling live feed request cancels its network call`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val job = launch(Dispatchers.IO) { repository(server, client).feed() }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
        }
    }

    @Test fun `live id and official links are accepted while hostile or ambiguous links are rejected`() {
        for (input in listOf("lv351975792", " lv351975792 ", "https://live.nicovideo.jp/watch/lv351975792?ref=top",
            "https://live2.nicovideo.jp/watch/lv351975792", "https://nico.ms/lv351975792",
            "https://sp.live.nicovideo.jp/watch/lv351975792/", "http://live.nicovideo.jp/watch/lv351975792")) {
            assertEquals("lv351975792", parseLiveProgramId(input))
        }
        for (input in listOf("sm9", "lv0", "lv01", "lv9223372036854775808", "LV351975792", "https://evil.example/watch/lv351975792",
            "https://live.nicovideo.jp.evil.example/watch/lv351975792", "https://evil@live.nicovideo.jp/watch/lv351975792",
            "https://live.nicovideo.jp:8443/watch/lv351975792", "https://live.nicovideo.jp/watch/lv351975792/extra",
            "https://live.nicovideo.jp/search?lv=lv351975792", "https://live.nicovideo.jp/watch/%6cv351975792", "lv351975792\n")) {
            assertNull(input, parseLiveProgramId(input))
        }
    }

    private fun repository(server: MockWebServer, client: OkHttpClient = OkHttpClient()) =
        LiveDiscoveryRepository(client, server.url("/front/api/v2/recommend-contents"), server.url("/api/v1/search/program/list"))
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun parse(body: String) = Json.parseToJsonElement(body).jsonObject
    private fun recommend() = """{"meta":{"status":200},"data":{"values":[{"content_type":"live","content_meta":{"content_id":"lv351975792","title":"真实直播","description":"真实说明","live_status":"onair","thumbnail_listing_large":"http://cdn.example/live.jpg","user_nickname":"主播","user_icon_150x150":"https://cdn.example/avatar.jpg","view_counter":12,"comment_counter":3,"start_time":"2026-12-09T03:00:00+09:00","member_only":true,"is_product_stream":true}}]}}"""
    private fun search(total: Int = 1) = """{"meta":{"status":200,"errorCode":"OK","totalCount":$total},"data":[{"programId":"lv351975792","program":{"title":"搜索直播","schedule":{"status":"ON_AIR","beginTime":"2026-12-09T03:00:00+09:00"}},"statistics":{"viewers":7,"comments":8},"thumbnail":{"listing":{"large":"https://cdn.example/search.jpg"}},"programProvider":{"name":"搜索主播","icons":{"uri150x150":"https://cdn.example/avatar.jpg"}},"features":{"enabled":["MEMBER_ONLY"]}}]}"""
}
