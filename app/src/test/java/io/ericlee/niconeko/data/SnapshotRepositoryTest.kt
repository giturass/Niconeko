package io.ericlee.niconeko.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SnapshotRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: SnapshotRepository

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        repository = SnapshotRepository(OkHttpClient(), server.url("/search"))
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun `encodes Japanese queries and category filters without altering query operators`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200,"totalCount":0},"data":[]}"""))
        repository.search(FeedQuery("初音ミク OR GUMI", "音楽・サウンド", VideoSort.Newest), offset = 24, limit = 24)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        val url = request.requestUrl!!
        assertEquals("初音ミク OR GUMI", url.queryParameter("q"))
        assertEquals("音楽・サウンド", url.queryParameter("filters[genre.keyword][0]"))
        assertNull(url.queryParameter("filters[tagsExact][0]"))
        assertEquals("-startTime", url.queryParameter("_sort"))
        assertEquals("24", url.queryParameter("_offset"))
        assertEquals("Niconeko", url.queryParameter("_context"))
        assertTrue(request.getHeader("User-Agent")!!.startsWith("Niconeko/"))
        assertNull(url.queryParameter("filters[startTime][gte]"))
    }

    @Test fun `null metadata does not discard playable videos or break paging`() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"meta":{"status":200,"totalCount":10},"data":[
              {"contentId":"sm9","title":null,"tags":null,"viewCounter":null,
               "thumbnailUrl":"http://example.org/thumb.jpg","userId":null},
              {"contentId":null,"title":"Unavailable"},
              {"contentId":"sm9","title":"Duplicate"}
            ]}
        """.trimIndent()))
        val page = repository.search(FeedQuery("test"), 0, 3)
        assertEquals(1, page.videos.size)
        assertEquals("sm9", page.videos.single().id)
        assertEquals("https://example.org/thumb.jpg", page.videos.single().thumbnailUrl)
        assertEquals(0L, page.videos.single().viewCount)
        assertFalse(page.videos.single().countsKnown)
        assertEquals(emptyList<String>(), page.videos.single().tags)
        assertEquals(3, page.nextOffset) // Count consumed rows, not unique playable rows.
    }

    @Test fun `empty response ends paging even if snapshot total is stale`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200,"totalCount":500},"data":[]}"""))
        assertNull(repository.search(FeedQuery("test"), 24, 24).nextOffset)
    }

    @Test fun `snapshot keeps stable creator identity without fabricating display names`() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"meta":{"status":200,"totalCount":4},"data":[
              {"contentId":"sm9","userId":4},
              {"contentId":"so10","channelId":4,"userId":0},
              {"contentId":"sm11","userId":-1},
              {"contentId":"sm12","userId":null,"channelId":null}
            ]}
        """.trimIndent()))
        val videos = repository.search(FeedQuery("test"), 0, 4).videos
        assertEquals(Creator("4", ""), videos[0].creator)
        assertEquals(Creator("4", "", type = CreatorType.Channel), videos[1].creator)
        assertNull(videos[2].creator)
        assertNull(videos[3].creator)
        assertTrue(videos.all { it.author.isEmpty() })
    }

    @Test fun `recent browsing has explicit empty query and bounded publication window`() {
        val since = "2026-12-01T00:00:00Z"
        val url = repository.buildUrl(FeedQuery(recentSince = since), 0, 24)
        assertEquals("", url.queryParameter("q"))
        assertEquals(since, url.queryParameter("filters[startTime][gte]"))
        assertNull(url.queryParameter("filters[genre.keyword][0]"))
    }

    @Test fun `official genre filter remains identical across pages and preserves raw label`() {
        val query = FeedQuery(category = "技術・工作", recentSince = "2026-12-01T00:00:00Z")
        val first = repository.buildUrl(query, 0, 24)
        val next = repository.buildUrl(query, 24, 24)
        assertEquals("技術・工作", first.queryParameter("filters[genre.keyword][0]"))
        assertEquals(first.queryParameter("filters[genre.keyword][0]"), next.queryParameter("filters[genre.keyword][0]"))
        assertEquals("", first.queryParameter("q"))
        assertNull(first.queryParameter("filters[tagsExact][0]"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unbounded empty search is rejected before sending`() {
        repository.buildUrl(FeedQuery(), 0, 24)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `offset beyond official API limit is rejected`() {
        repository.buildUrl(FeedQuery("test"), 100_001, 24)
    }

    @Test fun `maintenance establishes cooldown rather than hammering service`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        repeat(2) {
            try {
                repository.search(FeedQuery("test"))
                fail("Expected service exception")
            } catch (error: VideoServiceException) {
                assertNotNull(error.message)
            }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun `non JSON errors fail with a readable service error`() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>unavailable</html>"))
        try {
            repository.search(FeedQuery("test"))
            fail("Expected an invalid response error")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("无法读取"))
        }
    }
}
