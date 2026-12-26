package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class VideoDetailsTest {
    @Test fun `actual watch fields fill a bare detail and deduplicate tags`() {
        val data = Json.parseToJsonElement("""{"video":{"id":"sm9","title":"真实标题","description":"完整<br>简介",
            "duration":68,"count":{"view":10,"comment":20,"like":30}},"tag":{"items":[{"name":" 日本語 "},{"name":"音楽"},{"name":"音楽"}]},
            "owner":{"id":4,"nickname":"真实UP"}}""").jsonObject
        val detail = requireNotNull(parseVideoDetails(data, "sm9"))
        val video = detail.applyTo(Video("sm9", "sm9", "", countsKnown = false))
        assertEquals("真实标题", video.title)
        assertEquals("完整<br>简介", video.description)
        assertEquals(listOf("日本語", "音楽"), video.tags)
        assertEquals(68, video.durationSeconds)
        assertTrue(video.countsKnown)
        assertEquals("4", video.creator!!.id)
    }

    @Test fun `missing metadata preserves existing tags while explicit empty tags remain empty`() {
        val seed = Video("sm9", "已知标题", "", description = "已知简介", tags = listOf("保留"))
        val partial = requireNotNull(parseVideoDetails(Json.parseToJsonElement("""{"video":{"id":"sm9"}}""").jsonObject, "sm9"))
        assertEquals(seed, partial.applyTo(seed))
        val empty = requireNotNull(parseVideoDetails(Json.parseToJsonElement("""{"video":{"id":"sm9"},"tag":{"items":[]}}""").jsonObject, "sm9"))
        assertTrue(empty.applyTo(seed).tags.isEmpty())
        assertEquals(listOf("保留"), partial.withFallback(VideoDetails("sm9", tags = listOf("保留"))).tags)
    }

    @Test fun `real numeric channel aliases keep requested and canonical identities separate`() {
        val data = Json.parseToJsonElement("""{"video":{"id":"so45005125","title":"频道投稿"},"client":{"watchId":"so45005125"},
            "tag":{"items":[{"name":"标签"}]}}""").jsonObject
        val details = requireNotNull(parseVideoDetails(data, "1747756024"))
        assertEquals("1747756024", details.id)
        assertEquals("so45005125", details.canonicalId)
        assertEquals(listOf("标签"), details.tags)
        assertNull(parseVideoDetails(data, "sm9"))
    }
}
