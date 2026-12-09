package io.ericlee.niconeko.data.actions

import io.ericlee.niconeko.data.CreatorType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class VideoLibrarySourceTest {
    @Test fun `library pages query real account endpoints one based with stable sorting`() = runBlocking {
        MockWebServer().use { server ->
            val source = VideoActionRepository({ "user_session_verified" }, OkHttpClient(), server.url("/"), server.url("/"))
            server.enqueue(response(page("watchLater", item(), total = 201, next = true)))
            val later = source.libraryPage(null, 2)
            assertTrue(later.hasMore)
            val request = server.takeRequest()
            assertEquals("/v1/users/me/watch-later", request.requestUrl?.encodedPath)
            assertEquals("2", request.requestUrl?.queryParameter("page"))
            assertEquals("100", request.requestUrl?.queryParameter("pageSize"))
            assertEquals("addedAt", request.requestUrl?.queryParameter("sortKey"))
            assertEquals("desc", request.requestUrl?.queryParameter("sortOrder"))
            assertNull(request.getHeader("Cookie"))
            server.enqueue(response(page("mylist", "", total = 0)))
            assertEquals(RemoteVideoPage(emptyList(), 0, false), source.libraryPage("17", 1))
            assertEquals("/v1/users/me/mylists/17", server.takeRequest().requestUrl?.encodedPath)
            for (invalid in listOf(0, -1, 101)) assertTrue(runCatching { source.libraryPage(null, invalid) }.isFailure)
            assertTrue(runCatching { source.libraryPage("../17", 1) }.isFailure)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun `real videos preserve counts uploader and secure images`() {
        val result = parse(page("mylist", item(), total = 1))
        val video = result.videos.single()
        assertEquals("sm9", video.id)
        assertEquals("真实视频", video.title)
        assertEquals(12L, video.viewCount)
        assertEquals(3L, video.commentCount)
        assertEquals(4L, video.likeCount)
        assertTrue(video.countsKnown)
        assertEquals("https://cdn.example/video.jpg", video.thumbnailUrl)
        assertEquals("投稿者", video.author)
        assertEquals("4", video.creator?.id)
        assertEquals(CreatorType.User, video.creator?.type)
        assertEquals("https://cdn.example/avatar.jpg", video.creator?.iconUrl)
        assertFalse(result.hasUnavailableItems)
    }

    @Test fun `deleted and unavailable items preserve raw pagination without fabricated cards`() {
        val deleted = item().replace("\"status\":\"ok\"", "\"status\":\"deleted\"")
        val hidden = """{"itemId":8,"watchId":"sm10","status":"private","video":null}"""
        val result = parse(page("mylist", "$deleted,$hidden", total = 200, next = true, invisible = true))
        assertTrue(result.videos.isEmpty())
        assertTrue(result.hasMore)
        assertTrue(result.hasUnavailableItems)
        assertEquals(200, result.totalCount)
    }

    @Test fun `missing counts stay unknown and channel identity is preserved`() {
        val raw = item().replace("\"count\":{\"view\":12,\"comment\":3,\"like\":4},", "")
            .replace("\"ownerType\":\"user\",\"id\":\"4\"", "\"ownerType\":\"channel\",\"id\":\"ch12\"")
        val video = parse(page("mylist", raw, total = 1)).videos.single()
        assertFalse(video.countsKnown)
        assertEquals(CreatorType.Channel, video.creator?.type)
        assertEquals("12", video.creator?.id)
    }

    @Test fun `malformed mismatched and private video rows are filtered while service totals remain`() {
        for (bad in listOf(item().replace("\"id\":\"sm9\"", "\"id\":\"sm10\""),
            item().replace("\"title\":\"真实视频\"", "\"title\":\"\""),
            item().replace("\"title\":\"真实视频\"", "\"isPrivate\":true,\"title\":\"真实视频\""))) {
            val result = parse(page("mylist", bad, total = 1))
            assertTrue(result.videos.isEmpty())
            assertEquals(1, result.totalCount)
            assertFalse(result.hasMore)
            assertTrue(result.hasUnavailableItems)
        }
    }

    @Test fun `malformed pagination and duplicate raw ids fail explicitly`() {
        for (bad in listOf("{}", page("mylist", "", total = 1, next = true),
            page("mylist", item(), total = -1), page("mylist", "${item()},${item()}", total = 2),
            page("mylist", item(), total = 1, next = true),
            page("mylist", item(), total = 0), page("mylist", item(), total = 1).replace("\"hasNext\":false", "\"hasNext\":\"false\""))) {
            assertTrue(runCatching { parse(bad) }.exceptionOrNull() is VideoActionException)
        }
        assertTrue(runCatching { parseRemoteVideoPage(Json.parseToJsonElement(page("mylist", item(), total = 10001, next = true)).jsonObject,
            false, 100, 100) }.isFailure)
    }

    private fun parse(body: String) = parseRemoteVideoPage(Json.parseToJsonElement(body).jsonObject, false, 1, 100)
    private fun response(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun page(container: String, items: String, total: Int, next: Boolean = false, invisible: Boolean = false): String {
        val totalKey = if (container == "watchLater") "totalCount" else "totalItemCount"
        return """{"meta":{"status":200},"data":{"$container":{"items":[$items],"$totalKey":$total,"hasNext":$next,"hasInvisibleItems":$invisible}}}"""
    }
    private fun item() = """{"itemId":7,"watchId":"sm9","status":"ok","video":{"id":"sm9","title":"真实视频","duration":90,"registeredAt":"2026-12-09T00:00:00Z","count":{"view":12,"comment":3,"like":4},"thumbnail":{"listingUrl":"http://cdn.example/video.jpg"},"owner":{"ownerType":"user","id":"4","name":"投稿者","iconUrl":"http://cdn.example/avatar.jpg"}}}"""
}
