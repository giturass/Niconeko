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

class VideoSearchRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: VideoSearchRepository

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        repository = VideoSearchRepository(OkHttpClient(), server.url("/v2/search/video"))
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun `encodes keyword search with genre key sort and required nvapi headers`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"totalCount":0,"hasNext":false,"items":[]}}"""))
        repository.search(FeedQuery("初音ミク OR GUMI", SearchScope.Keyword, "music_sound", VideoSort.Newest), page = 2, pageSize = 25)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        val url = request.requestUrl!!
        assertEquals("初音ミク OR GUMI", url.queryParameter("keyword"))
        assertNull(url.queryParameter("tag"))
        assertEquals("music_sound", url.queryParameter("genres"))
        assertEquals("registeredAt", url.queryParameter("sortKey"))
        assertEquals("desc", url.queryParameter("sortOrder"))
        assertEquals("2", url.queryParameter("page"))
        assertEquals("25", url.queryParameter("pageSize"))
        assertEquals("mask", url.queryParameter("sensitiveContent"))
        assertEquals("6", request.getHeader("X-Frontend-Id"))
        assertEquals("0", request.getHeader("X-Frontend-Version"))
        assertNull(request.getHeader("Cookie"))
        assertTrue(request.getHeader("User-Agent")!!.startsWith("Niconeko/"))
    }

    @Test fun `tag scope uses tag parameter instead of keyword`() {
        val url = repository.buildUrl(FeedQuery("初音ミク", SearchScope.Tag, "全部", VideoSort.Hot), page = 1, pageSize = 25)
        assertEquals("初音ミク", url.queryParameter("tag"))
        assertNull(url.queryParameter("keyword"))
        assertEquals("hot", url.queryParameter("sortKey"))
        assertEquals("none", url.queryParameter("sortOrder"))
        assertNull(url.queryParameter("genres"))
    }

    @Test fun `parses owner metadata filters masked and muted items and supports paging`() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"meta":{"status":200},"data":{"totalCount":42,"hasNext":true,"items":[
              {"id":"sm9","title":"初音视频","shortDescription":"简介","duration":125,"registeredAt":"2026-12-09T10:00:00+09:00",
               "thumbnail":{"listingUrl":"http://cdn.example/list.jpg"},
               "count":{"view":100,"comment":20,"like":5},
               "owner":{"ownerType":"user","id":"8","name":"作者A","iconUrl":"http://cdn.example/a.jpg"},
               "isMuted":false,"requireSensitiveMasking":false},
              {"id":"so10","title":"频道视频","duration":60,
               "thumbnail":{"largeUrl":"https://cdn.example/ch.jpg"},
               "count":{"view":50,"comment":1,"like":2},
               "owner":{"ownerType":"channel","id":"ch42","name":"官方频道","iconUrl":"https://cdn.example/ch_icon.jpg"},
               "isMuted":false,"requireSensitiveMasking":false},
              {"id":"sm11","title":"Muted","isMuted":true,"requireSensitiveMasking":false},
              {"id":"sm12","title":"Masked","isMuted":false,"requireSensitiveMasking":true},
              {"id":"sm9","title":"Duplicate","isMuted":false,"requireSensitiveMasking":false}
            ]}}
        """.trimIndent()))
        val page = repository.search(FeedQuery("初音ミク"), page = 1, pageSize = 25)
        assertEquals(42, page.totalCount)
        assertEquals(2, page.nextPage)
        assertEquals(listOf("sm9", "so10"), page.videos.map { it.id })
        val first = page.videos[0]
        assertEquals("https://cdn.example/list.jpg", first.thumbnailUrl)
        assertEquals("作者A", first.author)
        assertEquals(Creator("8", "作者A", "https://cdn.example/a.jpg", CreatorType.User), first.creator)
        assertTrue(first.countsKnown)
        val second = page.videos[1]
        assertEquals(Creator("42", "官方频道", "https://cdn.example/ch_icon.jpg", CreatorType.Channel), second.creator)
    }

    @Test fun `empty items end pagination even if hasNext is true`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"totalCount":500,"hasNext":true,"items":[]}}"""))
        assertNull(repository.search(FeedQuery("test"), page = 2, pageSize = 25).nextPage)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blank query is rejected before sending`() {
        repository.buildUrl(FeedQuery("   "), page = 1, pageSize = 25)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid genre key is rejected before sending`() {
        repository.buildUrl(FeedQuery("test", category = "音楽・サウンド"), page = 1, pageSize = 25)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `page beyond limit is rejected`() {
        repository.buildUrl(FeedQuery("test"), page = VideoSearchRepository.MAX_PAGE + 1, pageSize = 25)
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
