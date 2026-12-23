package io.ericlee.niconeko.ui.navigation

import io.ericlee.niconeko.data.CreatorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkParserTest {
    @Test
    fun parsesVideoLiveAndUserUrls() {
        assertEquals(DeepLinkTarget.Video("sm9"), parseNiconicoDeepLink("https://www.nicovideo.jp/watch/sm9?ref=pc"))
        assertEquals(DeepLinkTarget.Video("so43891948"), parseNiconicoDeepLink("https://sp.nicovideo.jp/watch/so43891948"))
        assertEquals(DeepLinkTarget.Video("sm9"), parseNiconicoDeepLink("https://nico.ms/sm9"))
        assertEquals(DeepLinkTarget.Live("lv345678901"), parseNiconicoDeepLink("https://live.nicovideo.jp/watch/lv345678901"))
        assertEquals(DeepLinkTarget.Live("lv345678901"), parseNiconicoDeepLink("https://nico.ms/lv345678901"))

        val user = parseNiconicoDeepLink("https://www.nicovideo.jp/user/12345/video") as DeepLinkTarget.User
        assertEquals("12345", user.creator.id)
        assertEquals(CreatorType.User, user.creator.type)

        val channel = parseNiconicoDeepLink("https://nico.ms/ch2640001") as DeepLinkTarget.User
        assertEquals("2640001", channel.creator.id)
        assertEquals(CreatorType.Channel, channel.creator.type)

        val channelHost = parseNiconicoDeepLink("https://ch.nicovideo.jp/ch2640001/video") as DeepLinkTarget.User
        assertEquals("2640001", channelHost.creator.id)
        assertEquals(CreatorType.Channel, channelHost.creator.type)
    }

    @Test
    fun rejectsUnsupportedHostsAndInvalidIds() {
        assertNull(parseNiconicoDeepLink("https://example.com/watch/sm9"))
        assertNull(parseNiconicoDeepLink("https://www.nicovideo.jp/watch/invalid"))
        assertNull(parseNiconicoDeepLink("https://www.nicovideo.jp/watch/sm01"))
        assertNull(parseNiconicoDeepLink("https://www.nicovideo.jp/watch/sm9/extra"))
        assertNull(parseNiconicoDeepLink("https://evil@www.nicovideo.jp/watch/sm9"))
        assertNull(parseNiconicoDeepLink("https://www.nicovideo.jp:8443/watch/sm9"))
        assertNull(parseNiconicoDeepLink("javascript:alert(1)"))
        assertNull(parseNiconicoDeepLink(""))
    }

    @Test
    fun parsesDirectNavigationTargetsAcrossVideoLiveUserAndChannelWithoutRewritingFreeText() {
        assertEquals(DeepLinkTarget.Video("sm9"), parseDirectNavigationTarget("SM9"))
        assertEquals(DeepLinkTarget.Video("sm9"), parseDirectNavigationTarget("分享视频 https://nico.ms/sm9"))
        assertEquals(DeepLinkTarget.Live("lv345678901"), parseDirectNavigationTarget("lv345678901"))
        assertEquals(DeepLinkTarget.Live("lv345678901"), parseDirectNavigationTarget("live2.nicovideo.jp/watch/lv345678901"))
        assertEquals(DeepLinkTarget.Live("lv345678901"), parseDirectNavigationTarget("直播开始啦 https://nico.ms/lv345678901!"))

        val user = parseDirectNavigationTarget("www.nicovideo.jp/user/12345") as DeepLinkTarget.User
        assertEquals("12345", user.creator.id)
        assertEquals(CreatorType.User, user.creator.type)

        val channelBare = parseDirectNavigationTarget("ch2640001") as DeepLinkTarget.User
        assertEquals("2640001", channelBare.creator.id)
        assertEquals(CreatorType.Channel, channelBare.creator.type)

        val channelUrl = parseDirectNavigationTarget("推荐频道 ch.nicovideo.jp/ch2640001") as DeepLinkTarget.User
        assertEquals("2640001", channelUrl.creator.id)
        assertEquals(CreatorType.Channel, channelUrl.creator.type)

        // Free-text queries and hostile URLs must not be rewritten or hijacked.
        assertNull(parseDirectNavigationTarget("初音ミク"))
        assertNull(parseDirectNavigationTarget("sm9 音MAD"))
        assertNull(parseDirectNavigationTarget("ch2640001 动画"))
        assertNull(parseDirectNavigationTarget("https://evil.example/watch/sm9"))
    }
}
