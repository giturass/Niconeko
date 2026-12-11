package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.ui.navigation.DeepLinkTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DescriptionLinksTest {
    @Test
    fun extractsUrlsMediaIdsAndTimestampsWithoutOverlap() {
        val text = "原曲: https://www.nicovideo.jp/watch/sm9. 外部链接 https://example.com/path?a=1，" +
            "前作 sm8628149 直播 lv123456 高能 01:23 以及 1:02:03"
        val spans = extractDescriptionLinks(text, allowSeek = true)

        assertEquals(6, spans.size)
        assertEquals(DescriptionLinkAction.OpenDeepLink(DeepLinkTarget.Video("sm9")), spans[0].action)
        assertEquals(DescriptionLinkAction.OpenExternalUrl("https://example.com/path?a=1"), spans[1].action)
        assertEquals(DescriptionLinkAction.OpenDeepLink(DeepLinkTarget.Video("sm8628149")), spans[2].action)
        assertEquals(DescriptionLinkAction.OpenDeepLink(DeepLinkTarget.Live("lv123456")), spans[3].action)
        assertEquals(DescriptionLinkAction.SeekTo(83_000L), spans[4].action)
        assertEquals(DescriptionLinkAction.SeekTo(3_723_000L), spans[5].action)
    }

    @Test
    fun disablesTimestampSeekForLiveDescriptions() {
        val spans = extractDescriptionLinks("开播时间 12:34 前作 sm9", allowSeek = false)
        assertEquals(1, spans.size)
        assertTrue(spans.first().action is DescriptionLinkAction.OpenDeepLink)
    }
}
