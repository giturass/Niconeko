package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CreatorProfileRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: CreatorProfileRepository
    private val creator = Creator("4", "Known name")

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        repository = CreatorProfileRepository(OkHttpClient(), server.url("/"), channelBase = server.url("/"))
    }
    @After fun tearDown() = server.shutdown()

    @Test fun `profile resolves actual identity description and optional public counts`() = runBlocking {
        server.enqueue(MockResponse().setBody(profile()))
        val result = repository.profile(creator)
        assertEquals("Current name", result.creator.name)
        assertEquals("https://example.org/icon.jpg", result.creator.iconUrl)
        assertEquals("Description<br>Next line", result.description)
        assertEquals(12L, result.followerCount)
        val request = server.takeRequest()
        assertEquals("/v1/users/4", request.path)
        assertNull(request.getHeader("Cookie"))
        assertEquals("6", request.getHeader("X-Frontend-Id"))
    }

    @Test fun `uploader endpoint parses essential wrapper and exact identity`() = runBlocking {
        server.enqueue(MockResponse().setBody(page(3, video("sm9"))))
        val result = repository.videos(creator, page = 1, pageSize = 2)
        assertEquals(2, result.nextPage)
        assertEquals(3, result.totalCount)
        val video = result.videos.single()
        assertEquals("sm9", video.id)
        val uploader = requireNotNull(video.creator)
        assertEquals("Current name", uploader.name)
        assertEquals(creator.key, uploader.key)
        assertEquals(4L, video.viewCount)
        assertTrue(video.countsKnown)
        val request = server.takeRequest()
        assertEquals("/v3/users/4/videos", request.requestUrl!!.encodedPath)
        assertEquals("registeredAt", request.requestUrl!!.queryParameter("sortKey"))
        assertEquals("desc", request.requestUrl!!.queryParameter("sortOrder"))
        assertEquals("1", request.requestUrl!!.queryParameter("page"))
        assertEquals("2", request.requestUrl!!.queryParameter("pageSize"))
        assertNull(request.requestUrl!!.queryParameter("q"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test fun `different owners channels malformed videos and duplicates never become user posts`() = runBlocking {
        server.enqueue(MockResponse().setBody(page(10,
            video("sm9"), video("sm9"), video("sm10", owner = "5"),
            video("sm11", type = "channel"), video("invalid"), "{\"essential\":{\"id\":\"sm12\",\"title\":\"No owner\"}}")))
        val result = repository.videos(creator)
        assertEquals(listOf("sm9"), result.videos.map { it.id })
    }

    @Test fun `raw consumed pages determine next page even if entries are unavailable`() = runBlocking {
        server.enqueue(MockResponse().setBody(page(3, "{\"essential\":null}")))
        val first = repository.videos(creator, page = 1, pageSize = 2)
        assertTrue(first.videos.isEmpty())
        assertEquals(2, first.nextPage)
        server.enqueue(MockResponse().setBody(page(3, video("sm9"))))
        assertNull(repository.videos(creator, page = 2, pageSize = 2).nextPage)
        server.enqueue(MockResponse().setBody(page(100)))
        assertNull(repository.videos(creator).nextPage)
    }

    @Test fun `unknown negative counters remain unknown and insecure icons are dropped`() = runBlocking {
        server.enqueue(MockResponse().setBody(page(1, video("sm9").replace("\"view\":4", "\"view\":-1")
            .replace("http://example.org/icon.jpg", "file:///local/icon.jpg"))))
        val video = repository.videos(creator).videos.single()
        assertFalse(video.countsKnown)
        assertEquals(0L, video.viewCount)
        assertEquals("", video.creator!!.iconUrl)
    }

    @Test fun `last supported page never produces an unrequestable next page`() = runBlocking {
        server.enqueue(MockResponse().setBody(page(Int.MAX_VALUE, video("sm9"))))
        val result = repository.videos(creator, page = Int.MAX_VALUE - 1, pageSize = 1)
        assertEquals(listOf("sm9"), result.videos.map { it.id })
        assertNull(result.nextPage)
    }

    @Test fun `malformed envelopes mismatched profile and HTTP restrictions remain errors`() = runBlocking {
        server.enqueue(MockResponse().setBody(profile(id = "5")))
        expectError { repository.profile(creator) }
        server.enqueue(MockResponse().setBody("{\"meta\":{\"status\":200},\"data\":{\"items\":[]}}"))
        expectError { repository.videos(creator) }
        server.enqueue(MockResponse().setBody("<html>error</html>"))
        expectError { repository.videos(creator) }
        server.enqueue(MockResponse().setResponseCode(403))
        assertTrue(expectError { repository.videos(creator) }.message!!.contains("限制访问"))
    }

    @Test fun `invalid identities and page numbers never issue requests`() = runBlocking {
        try { repository.profile(creator.copy(id = "../4")); fail("Invalid identity") }
        catch (_: IllegalArgumentException) { }
        try { repository.videos(creator, page = 0); fail("Invalid page") }
        catch (_: IllegalArgumentException) { }
        assertEquals(0, server.requestCount)
    }

    @Test fun `channel profile reads official heading metadata and no account cookie`() = runBlocking {
        server.enqueue(MockResponse().setBody("""<html><h1 class="channel_name"><a>频道 &amp; 名称</a></h1>
            <meta property="og:description" content="真实简介 &amp; 内容">
            <meta property="og:image" content="http://example.org/channel.jpg"></html>"""))
        val profile = repository.profile(creator.copy(type = CreatorType.Channel))
        assertEquals("频道 & 名称", profile.creator.name)
        assertEquals("真实简介 & 内容", profile.description)
        assertEquals("https://example.org/channel.jpg", profile.creator.iconUrl)
        val request = server.takeRequest()
        assertEquals("/ch4", request.path)
        assertFalse(request.getHeader("User-Agent")!!.contains("Android"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test fun `channel rss maps real videos and uses its fixed raw page window`() = runBlocking {
        val channel = creator.copy(type = CreatorType.Channel)
        server.enqueue(MockResponse().setBody(channelFeed((1..20).joinToString("") { channelItem("so$it") })))
        val first = repository.videos(channel)
        assertEquals(20, first.videos.size)
        assertEquals(2, first.nextPage)
        assertNull(first.totalCount)
        val video = first.videos.first()
        assertEquals("タイトル & 歌", video.title)
        assertEquals("猫 & 犬\n次", video.description)
        assertEquals(124, video.durationSeconds)
        assertEquals(CreatorType.Channel, video.creator!!.type)
        assertFalse(video.countsKnown)
        val request = server.takeRequest()
        assertEquals("/ch4/video", request.requestUrl!!.encodedPath)
        assertFalse(request.getHeader("User-Agent")!!.contains("Android"))
        assertEquals("2.0", request.requestUrl!!.queryParameter("rss"))
        assertEquals("1", request.requestUrl!!.queryParameter("page"))
        assertNull(request.getHeader("Cookie"))
        server.enqueue(MockResponse().setBody(channelFeed(channelItem("so30"))))
        assertNull(repository.videos(channel, page = 2).nextPage)
    }

    @Test fun `channel rss rejects a different identity external links and doctype`() = runBlocking {
        val channel = creator.copy(type = CreatorType.Channel)
        server.enqueue(MockResponse().setBody(channelFeed(channelItem("so9")).replace("/ch4/video", "/ch5/video")))
        expectError { repository.videos(channel) }
        server.enqueue(MockResponse().setBody(channelFeed(channelItem("so9")).replace("www.nicovideo.jp/watch", "example.org/watch")))
        assertTrue(repository.videos(channel).videos.isEmpty())
        server.enqueue(MockResponse().setBody("<!DOCTYPE rss SYSTEM 'https://example.org/external'>" + channelFeed("")))
        expectError { repository.videos(channel) }
        Unit
    }

    @Test fun `custom channel layout can use its actual open graph title`() = runBlocking {
        server.enqueue(MockResponse().setBody("""<html><meta property="og:title" content="频道名称 - ニコニコチャンネル">
            <meta property="og:description" content="真实简介"></html>"""))
        assertEquals("频道名称", repository.profile(creator.copy(type = CreatorType.Channel)).creator.name)
    }

    @Test fun `channel rss accepts the official canonical slug without losing posts`() = runBlocking {
        server.enqueue(MockResponse().setBody(channelFeed(channelItem("so9")).replace("/ch4/video", "/official-channel/video")))
        assertEquals(listOf("so9"), repository.videos(creator.copy(type = CreatorType.Channel)).videos.map { it.id })
    }

    private fun channelFeed(items: String) = """<rss version="2.0"><channel>
        <title>频道</title><link>https://ch.nicovideo.jp/ch4/video</link>$items</channel></rss>"""
    private fun channelItem(id: String) = """<item><title>タイトル &amp; 歌</title>
        <link>https://www.nicovideo.jp/watch/$id</link><pubDate>Wed, 21 May 2025 00:44:33 +0900</pubDate>
        <description><![CDATA[<img src="http://example.org/video.jpg">
        <p class="nico-description">猫 &amp; 犬<br>次</p><strong class="nico-info-length">2:04</strong>]]></description></item>"""

    @Test fun `leaving profile cancels request and permits a new request`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val pending = launch { repository.videos(creator) }
        yield()
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        pending.cancelAndJoin()
        server.enqueue(MockResponse().setBody(page(1, video("sm9"))))
        assertEquals("sm9", repository.videos(creator).videos.single().id)
    }

    private fun profile(id: String = "4") = """
        {"meta":{"status":200},"data":{"user":{"id":$id,"nickname":"Current name",
        "icons":{"large":"http://example.org/icon.jpg"},"description":"Description<br>Next line","followerCount":12}}}
    """.trimIndent()
    private fun page(total: Int, vararg videos: String) =
        """{"meta":{"status":200},"data":{"totalCount":$total,"items":[${videos.joinToString(",")}]}}"""
    private fun video(id: String, owner: String = "4", type: String = "user") = """
        {"essential":{"id":"$id","title":"Title","thumbnail":{"url":"http://example.org/video.jpg"},
        "registeredAt":"2026-12-08T12:00:00+09:00","count":{"view":4,"comment":3,"like":2},"duration":100,
        "owner":{"id":"$owner","ownerType":"$type","name":"Current name","iconUrl":"http://example.org/icon.jpg"}}}
    """.trimIndent()
    private suspend fun expectError(block: suspend () -> Any?): CreatorException {
        try { block(); fail("Expected creator error") }
        catch (error: CreatorException) { return error }
        throw AssertionError("Missing error")
    }
}
