package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import org.junit.Assert.*
import org.junit.Test

class LivePlaybackMetadataTest {
    @Test fun `shared playback metadata preserves real user or channel identity without video actions`() {
        for (type in CreatorType.entries) {
            val creator = Creator("123", "主播", "https://example.com/icon.png", type)
            val source = LivePlaybackSource("https://example.com/master.m3u8", listOf(720), "直播标题",
                "直播简介", "主播", creator = creator)
            val playback = source.asPlaybackSource()
            assertEquals(creator, playback.creator)
            assertEquals("直播标题", playback.title)
            assertEquals("直播简介", playback.description)
            assertEquals("主播", playback.providerName)
            assertTrue(playback.isLive)
            assertNull(playback.comments)
            assertNull(playback.commentPostTarget)
        }
    }

    @Test fun `broadcaster display name alone does not invent a followable identity`() {
        val source = LivePlaybackSource("https://example.com/master.m3u8", emptyList(), "直播",
            providerName = "社区名称")
        assertNull(source.asPlaybackSource().creator)
    }
}
