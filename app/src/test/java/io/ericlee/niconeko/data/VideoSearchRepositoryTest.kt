package io.ericlee.niconeko.data

import java.io.IOException
import java.util.concurrent.TimeUnit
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

class VideoSearchRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: VideoSearchRepository

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        repository = VideoSearchRepository(OkHttpClient(), server.url("/"))
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun `uses official keyword page and web filter parameters`() = runBlocking {
        server.enqueue(MockResponse().setBody(response(page = 2)))
        repository.search(FeedQuery(" 初音ミク OR GUMI / & ? # % ", SearchScope.Keyword, "music_sound", VideoSort.Newest), page = 2)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        val url = request.requestUrl!!
        assertEquals(listOf("search", "初音ミク OR GUMI / & ? # %"), url.pathSegments)
        assertEquals("json", url.queryParameter("responseType"))
        assertEquals("music_sound", url.queryParameter("genre"))
        assertEquals("registeredAt", url.queryParameter("sort"))
        assertEquals("desc", url.queryParameter("order"))
        assertEquals("2", url.queryParameter("page"))
        assertNull(url.queryParameter("pageSize"))
        assertNull(url.queryParameter("searchByUser"))
        assertNull(url.queryParameter("sensitiveContent"))
        assertEquals("*/*", request.getHeader("Accept"))
        assertEquals("6", request.getHeader("X-Frontend-Id"))
        assertEquals("0", request.getHeader("X-Frontend-Version"))
        assertNull(request.getHeader("Cookie"))
        assertTrue(request.getHeader("User-Agent")!!.startsWith("Niconeko/"))
    }

    @Test fun `tag route and default popular sort match web behavior`() {
        val url = repository.buildUrl(FeedQuery("初音ミク", SearchScope.Tag), page = 1)
        assertEquals(listOf("tag", "初音ミク"), url.pathSegments)
        assertEquals("hotLikeAndMylist", url.queryParameter("sort"))
        assertNull(url.queryParameter("order"))
        assertNull(url.queryParameter("genre"))
    }

    @Test fun `only selected frozen session is sent and response cookies cannot replace it`() = runBlocking {
        var selected: String? = "user_session_accountA"
        val jar = object : CookieJar {
            override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("ambient").value("other").domain(url.host).build())
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }
        repository = VideoSearchRepository(OkHttpClient.Builder().cookieJar(jar).build(), server.url("/"), { selected })
        val frozen = repository.captureSession()
        selected = "user_session_accountB"
        server.enqueue(MockResponse().setBody(response()).addHeader("Set-Cookie", "user_session=user_session_unverified; Path=/"))
        server.enqueue(MockResponse().setBody(response()))
        server.enqueue(MockResponse().setBody(response()))
        repository.search(FeedQuery("term"), sessionCookie = frozen)
        repository.search(FeedQuery("term"))
        selected = null
        repository.search(FeedQuery("term"))
        assertEquals("user_session=user_session_accountA", server.takeRequest().getHeader("Cookie"))
        assertEquals("user_session=user_session_accountB", server.takeRequest().getHeader("Cookie"))
        assertNull(server.takeRequest().getHeader("Cookie"))
    }

    @Test fun `stale login receiving guest page is not accepted as account search`() {
        assertInvalid(response(loginStatus = "not_login"), loggedIn = true, expected = "登录已失效")
    }

    @Test fun `invalid session is rejected before network request`() = runBlocking {
        try {
            repository.search(FeedQuery("term"), sessionCookie = "invalid; injected=value")
            fail("Expected invalid session")
        } catch (_: VideoServiceException) { assertEquals(0, server.requestCount) }
    }

    @Test fun `parses owner metadata and server pagination while honoring masks`() {
        val page = repository.parseVideoSearchResponse(response(items = """
            {"id":"sm9","title":"初音视频","shortDescription":"简介","duration":125,"registeredAt":"2026-12-09T10:00:00+09:00",
             "thumbnail":{"listingUrl":"http://cdn.example/list.jpg"},"count":{"view":100,"comment":20,"like":5},
             "owner":{"ownerType":"user","id":"8","name":"作者A","iconUrl":"http://cdn.example/a.jpg"}},
            {"id":"so10","title":"频道视频","owner":{"ownerType":"channel","id":"ch42","name":"官方频道"}},
            {"id":"sm11","title":"Muted","isMuted":true},
            {"id":"sm12","title":"Masked","requireSensitiveMasking":true},
            {"id":"sm9","title":"Duplicate"}
        """.trimIndent(), total = 42, hasNext = true, maxPage = 2), 1)
        assertEquals(42, page.totalCount)
        assertEquals(2, page.nextPage)
        assertEquals(listOf("sm9", "so10"), page.videos.map { it.id })
        assertEquals("https://cdn.example/list.jpg", page.videos[0].thumbnailUrl)
        assertEquals(Creator("8", "作者A", "https://cdn.example/a.jpg", CreatorType.User), page.videos[0].creator)
        assertTrue(page.videos[0].countsKnown)
        assertEquals(Creator("42", "官方频道", "", CreatorType.Channel), page.videos[1].creator)
    }

    @Test fun `ends at server max page or empty items and retains paging through masked items`() {
        assertNull(repository.parseVideoSearchResponse(response(items = """{"id":"sm9","title":"test"}""", page = 2, maxPage = 2, hasNext = true), 2).nextPage)
        assertNull(repository.parseVideoSearchResponse(response(hasNext = true), 1).nextPage)
        val masked = repository.parseVideoSearchResponse(response(items = """{"id":"sm9","requireSensitiveMasking":true}""", hasNext = true, maxPage = 2), 1)
        assertTrue(masked.videos.isEmpty())
        assertEquals(2, masked.nextPage)
    }

    @Test fun `direct nvapi payload wrong page and missing result are rejected`() {
        assertInvalid("""{"meta":{"status":200},"data":{"totalCount":0,"hasNext":false,"items":[]}}""")
        assertInvalid(response(page = 2))
        assertInvalid(response().replace("getSearchVideoV2", "unknown"))
        assertInvalid("<html>unavailable</html>")
    }

    @Test fun `nested official service error is surfaced`() {
        assertInvalid(response().replace("\"data\":{\"totalCount\":0,\"hasNext\":false,\"items\":[]}",
            "\"error\":{\"heading\":\"服务限制\",\"message\":\"当前条件不可用\"}"), expected = "当前条件不可用")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blank query is rejected`() { repository.buildUrl(FeedQuery("   "), 1) }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid genre key is rejected`() { repository.buildUrl(FeedQuery("test", category = "音楽・サウンド"), 1) }

    @Test(expected = IllegalArgumentException::class)
    fun `page beyond web limit is rejected`() { repository.buildUrl(FeedQuery("test"), VideoSearchRepository.MAX_PAGE + 1) }

    @Test fun `maintenance establishes cooldown`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        repeat(2) {
            try { repository.search(FeedQuery("test")); fail("Expected service exception") }
            catch (_: VideoServiceException) { }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun `redirect is not followed with account credentials`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/redirect")))
        try { repository.search(FeedQuery("test"), sessionCookie = "user_session_accountA"); fail("Expected redirect failure") }
        catch (_: VideoServiceException) { assertEquals(1, server.requestCount) }
    }

    private fun assertInvalid(body: String, loggedIn: Boolean = false, expected: String? = null) {
        try { repository.parseVideoSearchResponse(body, 1, loggedIn); fail("Expected service error") }
        catch (error: IOException) { if (expected != null) assertTrue(error.message.orEmpty().contains(expected)) }
    }

    private fun response(items: String = "", total: Int = 0, page: Int = 1, maxPage: Int = 1, hasNext: Boolean = false,
        loginStatus: String = "login") = """{"meta":{"status":200},"data":{"googleTagManager":{"user":{"login_status":"$loginStatus"}},"response":{
        "${'$'}getSearchVideoV2":{"data":{"totalCount":$total,"hasNext":$hasNext,"items":[$items]}},
        "page":{"common":{"pagination":{"page":$page,"pageSize":32,"totalCount":$total,"maxPage":$maxPage}}}}}}"""

    @Test fun `direct video id and official share links are parsed while keywords and hostile urls are rejected`() {
        val accepted = listOf(
            "sm9" to "sm9",
            " SM9 " to "sm9",
            "　sm43891948\n" to "sm43891948",
            "nm12345" to "nm12345",
            "So43891948" to "so43891948",
            "https://www.nicovideo.jp/watch/sm9" to "sm9",
            "https://www.nicovideo.jp/watch/sm9?ref=pc_watch_description#top" to "sm9",
            "https://nicovideo.jp/watch/SO43891948/" to "so43891948",
            "https://sp.nicovideo.jp/watch/sm43891948?cp_in=wt_srch" to "sm43891948",
            "http://m.nicovideo.jp/watch/nm12345" to "nm12345",
            "https://embed.nicovideo.jp/watch/sm9" to "sm9",
            "https://www.nicovideo.jp/watch/1517892989" to "1517892989",
            "https://nico.ms/sm9" to "sm9",
            "https://nico.ms/sm9?ref=androidapp_other" to "sm9",
            "https://www.nico.ms/nm12345/" to "nm12345",
            "https://nico.ms/1517892989" to "1517892989",
            "nico.ms/sm9" to "sm9",
            "www.nicovideo.jp/watch/sm9?ref=share" to "sm9",
            "新・豪血寺一族 -煩悩解放 - レッツゴー！陰陽師\nhttps://www.nicovideo.jp/watch/sm9" to "sm9",
            "【初音ミク】メルト https://nico.ms/sm1715919?ref=androidapp_other #sm1715919 #ニコニコ動画" to "sm1715919",
            "看看这个视频https://sp.nicovideo.jp/watch/sm9！" to "sm9",
            "「動画」(https://www.nicovideo.jp/watch/sm9)" to "sm9",
            "推荐 nico.ms/sm9 很好看" to "sm9",
            "参考 https://example.com 和 https://nico.ms/sm9." to "sm9",
        )
        for ((input, expected) in accepted) {
            assertEquals(input, expected, parseDirectVideoId(input))
        }

        val rejected = listOf(
            "",
            "   ",
            "初音ミク",
            "2026",
            "1517892989",
            "sm9 音MAD",
            "sm0",
            "sm01",
            "sm9223372036854775808",
            "lv351975792",
            "ch2640001",
            "https://nico.ms/lv351975792",
            "https://live.nicovideo.jp/watch/lv351975792",
            "https://nico.ms/ch2640001",
            "https://www.nicovideo.jp/user/12345",
            "https://www.nicovideo.jp/search?q=sm9",
            "https://evil.example/watch/sm9",
            "https://evil.example/nico.ms/sm9",
            "https://evil.example/redirect?url=https://nico.ms/sm9",
            "https://www.nicovideo.jp.evil.example/watch/sm9",
            "https://evil@www.nicovideo.jp/watch/sm9",
            "https://www.nicovideo.jp:8443/watch/sm9",
            "https://www.nicovideo.jp/watch/sm9/extra",
            "https://www.nicovideo.jp/watch/%73m9",
            "https://www.nicovideo.jp/watch/sm0",
            "https://www.nicovideo.jp/watch/sm9223372036854775808",
            "evil.example/nico.ms/sm9",
            "sm9\u0000",
        )
        for (input in rejected) {
            assertNull(input, parseDirectVideoId(input))
        }
    }
}
