package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.ClientIdentity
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
    private val channel = creator.copy(type = CreatorType.Channel)

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        repository = CreatorProfileRepository(OkHttpClient(), server.url("/"), server.url("/"))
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
        assertEquals(ClientIdentity.USER_AGENT, request.getHeader("User-Agent"))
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

    @Test fun `invalid identities and page sizes never call the API`() = runBlocking {
        try { repository.profile(creator.copy(id = "../4")); fail("Invalid identity") }
        catch (_: IllegalArgumentException) { }
        try { repository.videos(creator, page = 0); fail("Invalid page") }
        catch (_: IllegalArgumentException) { }
        try { repository.videos(channel, pageSize = 101); fail("Invalid page size") }
        catch (_: IllegalArgumentException) { }
        assertEquals(0, server.requestCount)
    }

    @Test fun `channel profile uses official channel metadata without calling user API`() = runBlocking {
        server.enqueue(MockResponse().setBody(channelPage(1, channelVideo("so9"))))
        val result = repository.profile(channel)
        assertEquals(channel.key, result.creator.key)
        assertEquals("Official & Channel", result.creator.name)
        assertEquals("https://example.org/channel.jpg", result.creator.iconUrl)
        assertEquals("Channel description", result.description)
        assertNull(result.followerCount)
        val request = server.takeRequest()
        assertEquals("/ch4", request.path)
        assertEquals("text/html", request.getHeader("Accept"))
        assertEquals(ClientIdentity.USER_AGENT.removeSuffix(" (Android)"), request.getHeader("User-Agent"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test fun `channel profile ignores empty search identity and accepts official site name`() = runBlocking {
        val body = channelPage(0)
            .replace("content.channel_id = 'ch4';", "window['CurrentChannel'] = { ChannelId: 4, };")
            .replace("<h1 class=\"channel_name\"><a>Official &amp; Channel</a></h1>",
                "<input name=\"channel_id\" disabled value=\"\"><meta property=\"og:site_name\" content=\"Actual channel\">")
        server.enqueue(MockResponse().setBody(body))
        assertEquals("Actual channel", repository.profile(channel).creator.name)
        server.enqueue(MockResponse().setBody(body.replace("disabled value=\"\"", "value=\"ch5\"")))
        assertTrue(expectError { repository.profile(channel) }.message!!.contains("频道主页"))
    }

    @Test fun `channel posts accept canonical and numeric watch IDs with real metadata`() = runBlocking {
        server.enqueue(MockResponse().setBody(channelPage(3,
            channelVideo("so45005125"), channelVideo("1747756024"), channelVideo("sm9"))))
        val result = repository.videos(channel)
        assertEquals(listOf("so45005125", "1747756024", "sm9"), result.videos.map { it.id })
        assertNull(result.nextPage)
        val first = result.videos.first()
        assertEquals("Title & detail", first.title)
        assertEquals("https://example.org/video.jpg", first.thumbnailUrl)
        assertEquals(1534L, first.viewCount)
        assertEquals(15L, first.commentCount)
        assertEquals(8196, first.durationSeconds)
        assertEquals("2025-05-21T00:44+09:00", first.publishedAt)
        assertEquals(channel.key, first.creator!!.key)
        assertFalse(first.countsKnown)
        val request = server.takeRequest()
        assertEquals("/ch4/video", request.requestUrl!!.encodedPath)
        assertEquals("f", request.requestUrl!!.queryParameter("sort"))
        assertEquals("d", request.requestUrl!!.queryParameter("order"))
        assertEquals("1", request.requestUrl!!.queryParameter("page"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test fun `channel paging preserves raw slots and translates 24 item pages across server pages`() = runBlocking {
        val first = (1..20).map { n -> when (n) {
            2 -> channelVideo("invalid")
            3 -> channelVideo("so1")
            else -> channelVideo("so$n")
        } }
        val second = (21..40).map { channelVideo("so$it") }
        val third = (41..45).map { channelVideo("so$it") }
        server.enqueue(MockResponse().setBody(channelPage(45, *first.toTypedArray())))
        server.enqueue(MockResponse().setBody(channelPage(45, *second.toTypedArray())))
        val result = repository.videos(channel)
        assertEquals(listOf("so1") + (4..24).map { "so$it" }, result.videos.map { it.id })
        assertEquals(45, result.totalCount)
        assertEquals(2, result.nextPage)
        server.enqueue(MockResponse().setBody(channelPage(45, *second.toTypedArray())))
        server.enqueue(MockResponse().setBody(channelPage(45, *third.toTypedArray())))
        val last = repository.videos(channel, page = 2)
        assertEquals((25..45).map { "so$it" }, last.videos.map { it.id })
        assertNull(last.nextPage)
        assertEquals(listOf("1", "2", "2", "3"), (1..4).map {
            server.takeRequest().requestUrl!!.queryParameter("page")
        })
    }

    @Test fun `unavailable rows consume page and empty totals differ from missing channel rows`() = runBlocking {
        server.enqueue(MockResponse().setBody(channelPage(40, *Array(20) { "<li>Unavailable</li>" })))
        val unavailable = repository.videos(channel, pageSize = 20)
        assertTrue(unavailable.videos.isEmpty())
        assertEquals(2, unavailable.nextPage)
        server.enqueue(MockResponse().setBody(channelPage(40)))
        assertTrue(expectError { repository.videos(channel, pageSize = 20) }.message!!.contains("频道主页"))
        server.enqueue(MockResponse().setBody(channelPage(0).replace("<ul data-selector=\"videoList\"></ul>", "")))
        val empty = repository.videos(channel)
        assertTrue(empty.videos.isEmpty())
        assertEquals(0, empty.totalCount)
        assertNull(empty.nextPage)
    }

    @Test fun `channel page beyond total is empty without inventing another page`() = runBlocking {
        server.enqueue(MockResponse().setBody(channelPage(1)))
        val result = repository.videos(channel, page = 2, pageSize = 20)
        assertTrue(result.videos.isEmpty())
        assertEquals(1, result.totalCount)
        assertNull(result.nextPage)
    }

    @Test fun `channel rows reject other hosts malformed IDs and missing titles`() = runBlocking {
        server.enqueue(MockResponse().setBody(channelPage(4, channelVideo("so9"),
            channelVideo("so10").replace("www.nicovideo.jp", "example.org"),
            channelVideo("bad"), channelVideo("so11").replace("Title &amp; detail", ""))))
        assertEquals(listOf("so9"), repository.videos(channel).videos.map { it.id })
    }

    @Test fun `mismatched channel and malformed official list are errors rather than empty posts`() = runBlocking {
        listOf(
            channelPage(1, channelVideo("so9")).replace("ch4'", "ch5'"),
            channelPage(1, channelVideo("so9")).replace("<var>1</var>", ""),
            channelPage(1).replace("<ul data-selector=\"videoList\"></ul>", ""),
            "<html><h1>Service unavailable</h1></html>",
        ).forEach { body ->
            server.enqueue(MockResponse().setBody(body))
            expectError { repository.videos(channel) }
        }
        server.enqueue(MockResponse().setResponseCode(403))
        assertTrue(expectError { repository.videos(channel) }.message!!.contains("限制访问"))
    }

    @Test fun `leaving channel cancels request and permits next channel request`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val pending = launch { repository.videos(channel) }
        yield()
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        pending.cancelAndJoin()
        server.enqueue(MockResponse().setBody(channelPage(1, channelVideo("so9"))))
        assertEquals("so9", repository.videos(channel).videos.single().id)
    }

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
    private fun channelPage(total: Int, vararg rows: String) = """
        <html><head><script>content.channel_id = 'ch4';</script>
        <meta property="og:image" content="http://example.org/channel.jpg">
        <meta property="og:description" content="Channel description"></head>
        <body><h1 class="channel_name"><a>Official &amp; Channel</a></h1>
        <article data-page-id="ch_video"><div class="videoListHeader"><span class="count"><var>$total</var>件</span></div>
        <ul data-selector="videoList">${rows.joinToString("")}</ul></article></body></html>
    """.trimIndent()
    private fun channelVideo(id: String) = """
        <li><a class="watchLink" href="https://www.nicovideo.jp/watch/$id">
        <div class="thumbnail"><img src="http://example.org/video.jpg">
        <strong data-style="videoLength">136:36</strong></div>
        <div class="metadata"><h3>Title &amp; detail</h3><p>Real description</p>
        <dl><div><dt>Views</dt><dd>1,534</dd></div><div><dt>Comments</dt><dd>15</dd></div>
        <div><dt>Mylists</dt><dd>8</dd></div></dl><p>2025/05/21(水) 00:44</p></div></a></li>
    """.trimIndent()
    private suspend fun expectError(block: suspend () -> Any?): CreatorException {
        try { block(); fail("Expected creator error") }
        catch (error: CreatorException) { return error }
        throw AssertionError("Missing error")
    }
}
