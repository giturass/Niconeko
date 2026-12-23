package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import org.junit.Assert.*
import org.junit.Test

class LivePlaybackMetadataTest {
    @Test fun `shared playback metadata preserves real user or channel identity without video actions`() {
        for (type in CreatorType.entries) {
            val creator = Creator("123", "主播", "https://example.com/icon.png", type)
            val source = LivePlaybackSource("https://example.com/master.m3u8", listOf(720), "直播标题",
                "直播简介", "主播", thumbnailUrl = "https://example.com/live.jpg", creator = creator)
            val playback = source.asPlaybackSource()
            assertEquals(creator, playback.creator)
            assertEquals("直播标题", playback.title)
            assertEquals("直播简介", playback.description)
            assertEquals("主播", playback.providerName)
            assertEquals("https://example.com/live.jpg", playback.thumbnailUrl)
            assertTrue(playback.isLive)
            assertNull(playback.comments)
            assertNull(playback.commentPostTarget)
            val merged = playback.mergeInto(Video("lv123456", "lv123456", "", countsKnown = false))
            assertEquals("直播标题", merged.title)
            assertEquals("https://example.com/live.jpg", merged.thumbnailUrl)
            assertEquals("主播", merged.author)
            assertFalse(merged.countsKnown)
        }
    }

    @Test fun `broadcaster display name alone does not invent a followable identity`() {
        val source = LivePlaybackSource("https://example.com/master.m3u8", emptyList(), "直播",
            providerName = "社区名称")
        assertNull(source.asPlaybackSource().creator)
    }
}
