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
        assertNull(parseNiconicoDeepLink("javascript:alert(1)"))
        assertNull(parseNiconicoDeepLink(""))
    }
}
