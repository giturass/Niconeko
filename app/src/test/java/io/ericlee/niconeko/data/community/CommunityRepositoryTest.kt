package io.ericlee.niconeko.data.community

import java.util.concurrent.TimeUnit
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CommunityRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: CommunityRepository
    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        repository = CommunityRepository(OkHttpClient(), server.url("/ranking/genre/"), server.url("/activities"))
    }
    @After fun tearDown() = server.shutdown()

    @Test fun `ranking uses real BFF path and period while preserving server order and counters`() = runBlocking {
        server.enqueue(MockResponse().setBody(ranking(items = """
            {"id":"sm20","title":"Second","count":{"view":123,"comment":5,"like":6},"duration":60,
             "owner":{"name":"Author"},"thumbnail":{"url":"http://example.com/2.jpg"}},
            {"id":"sm9","title":"First","count":{"view":999}}
        """)))
        val page = repository.ranking(RankingTerm.Weekly)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("*/*", request.getHeader("Accept")) // JSON Accept returns HTTP 406 on this BFF.
        val url = request.requestUrl!!
        assertEquals("/ranking/genre/e9uj2uks", url.encodedPath)
        assertEquals("json", url.queryParameter("responseType"))
        assertEquals("week", url.queryParameter("term"))
        assertEquals("1", url.queryParameter("page"))
        assertEquals(listOf("sm20", "sm9"), page.videos.map { it.id })
        assertEquals(123L, page.videos.first().viewCount)
        assertTrue(page.videos.first().countsKnown)
        assertFalse(page.videos.last().countsKnown)
        assertEquals("Author", page.videos.first().author)
        assertEquals("https://example.com/2.jpg", page.videos.first().thumbnailUrl)
        assertEquals(2, page.nextPage)
        assertEquals(listOf(RankingGenre("e9uj2uks", "総合")), page.genres)
    }

    @Test fun `ranking terminal page stops even when hasNext is inconsistent`() = runBlocking {
        server.enqueue(MockResponse().setBody(ranking(maxPage = "1")))
        assertNull(repository.ranking().nextPage)
        server.enqueue(MockResponse().setBody(ranking(items = "")))
        assertNull(repository.ranking().nextPage)
        server.enqueue(MockResponse().setBody(ranking(totalCount = 100)))
        assertNull(repository.ranking().nextPage)
    }

    @Test fun `ranking preserves distinct user and channel identities and rejects unknown owner types`() = runBlocking {
        server.enqueue(MockResponse().setBody(ranking(items = """
            {"id":"sm9","title":"User","owner":{"type":"user","id":"4","name":"中の","iconUrl":"http://example.org/u.jpg"}},
            {"id":"so10","title":"Channel","owner":{"ownerType":"channel","id":"ch4","name":"频道"}},
            {"id":"sm11","title":"Hidden","owner":{"type":"user","id":null,"name":"Hidden"}},
            {"id":"sm12","title":"Unknown","owner":{"type":"group","id":"4","name":"Group"}}
        """)))
        val videos = repository.ranking().videos
        assertEquals(Creator("4", "中の", "https://example.org/u.jpg"), videos[0].creator)
        assertEquals(Creator("4", "频道", type = CreatorType.Channel), videos[1].creator)
        assertNull(videos[2].creator)
        assertNull(videos[3].creator)
    }

    @Test fun `ranking skips unsupported IDs and deduplicates while retaining next page`() = runBlocking {
        server.enqueue(MockResponse().setBody(ranking(items = """
            {"id":"sm9","title":"first"}, {"id":"sm9","title":"duplicate"},
            {"id":"lv100","title":"live"}, {"id":null}, {"id":"sm10"}
        """)))
        val result = repository.ranking()
        assertEquals(listOf("sm9"), result.videos.map { it.id })
        assertEquals(2, result.nextPage)
    }

    @Test fun `ranking missing shape or wrong page is an error not a fabricated empty list`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"response":{}}}"""))
        expectError { repository.ranking() }
        server.enqueue(MockResponse().setBody(ranking()))
        expectError { repository.ranking(page = 2) }
        server.enqueue(MockResponse().setBody("<html>error</html>"))
        expectError { repository.ranking() }
        Unit
    }

    @Test fun `activity consumes actual video content and encodes opaque cursor`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":"ok","activities":[$activity],"nextCursor":"next/+=token"}"""))
        val page = repository.activities("cursor +/=")
        val url = server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!
        assertEquals("my_timeline", url.queryParameter("context"))
        assertEquals("25", url.queryParameter("limit"))
        assertEquals("cursor +/=", url.queryParameter("cursor"))
        assertEquals("next/+=token", page.nextCursor)
        val entry = page.activities.single()
        assertEquals("activity1", entry.id)
        assertEquals("Author", entry.actorName)
        assertNull(entry.actor)
        assertNull(entry.video.creator)
        assertTrue(entry.video.author.isEmpty())
        assertEquals("sm9", entry.video.id)
        assertEquals(60, entry.video.durationSeconds)
        assertEquals("2026-12-08T00:00:00+09:00", entry.createdAt)
    }

    @Test fun `activity preserves user and channel actors separately from video uploader`() = runBlocking {
        server.enqueue(MockResponse().setBody(activitiesWithActors(
            """{"type":"user","id":4,"name":"User","iconUrl":"http://example.org/u.jpg"}""",
            """{"type":"channel","id":"ch4","name":"Channel"}""",
        )))
        val entries = repository.activities().activities
        assertEquals(Creator("4", "User", "https://example.org/u.jpg"), entries[0].actor)
        assertEquals(Creator("4", "Channel", type = CreatorType.Channel), entries[1].actor)
        assertTrue(entries.all { it.video.creator == null && it.video.author.isEmpty() })
    }

    @Test fun `activity missing or unknown actor identities remain unavailable for profile navigation`() = runBlocking {
        server.enqueue(MockResponse().setBody(activitiesWithActors(
            "null",
            """{"id":"4","name":"Missing type"}""",
            """{"type":"group","id":"4","name":"Unknown"}""",
            """{"type":"user","id":null,"name":"Missing ID"}""",
            """{"type":"user","id":"0","name":"Invalid ID"}""",
            """{"type":"channel","id":"chinvalid","name":"Invalid channel"}""",
        )))
        val entries = repository.activities().activities
        assertEquals(6, entries.size)
        assertTrue(entries.all { it.actor == null })
        assertTrue(entries.all { it.video.id == "sm9" })
    }

    @Test fun `activity ends on null empty repeated cursor or empty raw page`() = runBlocking {
        listOf("null", "\"\"", "\"current\"").forEach { cursor ->
            server.enqueue(MockResponse().setBody("""{"code":"ok","activities":[$activity],"nextCursor":$cursor}"""))
            assertNull(repository.activities("current").nextCursor)
        }
        server.enqueue(MockResponse().setBody("""{"code":"ok","activities":[],"nextCursor":"next"}"""))
        assertNull(repository.activities().nextCursor)
    }

    @Test fun `unsupported feed items do not prematurely end valid pagination`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"code":"ok","activities":[{"id":"live","content":{"id":"lv1","title":"live"}}],"nextCursor":"next"}"""))
        val page = repository.activities()
        assertTrue(page.activities.isEmpty())
        assertEquals("next", page.nextCursor)
    }

    @Test fun `only unauthorized requires login while forbidden and network errors preserve account`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"unauthorized"}"""))
        assertTrue(expectError { repository.activities() }.requiresLogin)
        server.enqueue(MockResponse().setBody("""{"code":"unauthorized"}"""))
        assertTrue(expectError { repository.activities() }.requiresLogin)
        server.enqueue(MockResponse().setResponseCode(403))
        assertFalse(expectError { repository.activities() }.requiresLogin)
        server.enqueue(MockResponse().setResponseCode(503))
        assertFalse(expectError { repository.activities() }.requiresLogin)
        server.enqueue(MockResponse().setBody("""{"code":"badRequest"}"""))
        assertFalse(expectError { repository.activities() }.requiresLogin)
    }

    @Test fun `invalid limit and page are rejected before request`() = runBlocking {
        try { repository.activities(limit = 51); fail() } catch (_: IllegalArgumentException) { }
        try { repository.ranking(page = 0); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(0, server.requestCount)
    }

    private suspend fun expectError(block: suspend () -> Any): CommunityException {
        try { block(); fail("Expected a community error") }
        catch (error: CommunityException) { return error }
        throw AssertionError("Missing error")
    }

    private fun ranking(
        items: String = """{"id":"sm9","title":"Title"}""", maxPage: String = "null", totalCount: Int = 1000,
    ) = """
      {"meta":{"status":200},"data":{"response":{
        "${'$'}getTeibanRanking":{"data":{"label":"総合","items":[$items],"hasNext":true}},
        "${'$'}getTeibanRankingFeaturedKeys":{"data":{"items":[
          {"featuredKey":"e9uj2uks","label":"総合","isEnabled":true},
          {"featuredKey":"old","label":"old","isEnabled":false}
        ]}},
        "page":{"pagination":{"page":1,"pageSize":100,"totalCount":$totalCount,"maxPage":$maxPage}}
      }}}
    """.trimIndent()

    private fun activitiesWithActors(vararg actors: String): String {
        val entries = actors.mapIndexed { index, actor ->
            """{"id":"actor$index","actor":$actor,"content":{"id":"sm9","title":"Title","video":{"duration":60}}}"""
        }.joinToString(",")
        return """{"code":"ok","activities":[$entries],"nextCursor":null}"""
    }

    private val activity = """
      {"id":"activity1","createdAt":"2026-12-08T00:00:00+09:00","thumbnailUrl":"https://example.com/image.jpg",
       "actor":{"name":"Author","iconUrl":"https://example.com/icon.jpg"},
       "content":{"type":"video","id":"sm9","title":"Title","video":{"duration":60}}}
    """.trimIndent()
}
