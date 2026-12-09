package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerUrlsTest {
    @Test fun acceptsPublicVideoIdentifiersOnly() {
        assertEquals("https://www.nicovideo.jp/watch/sm9", PlayerUrls.watch("sm9"))
        assertEquals("https://www.nicovideo.jp/watch/123", PlayerUrls.watch("123"))
        assertNull(PlayerUrls.watch("sm9/../../login"))
        assertNull(PlayerUrls.watch("sm9?redirect=evil"))
        assertNull(PlayerUrls.watch(""))
    }

    @Test fun liveIdentifiersUseTheOfficialLiveHost() {
        assertEquals("https://live.nicovideo.jp/watch/lv9", PlayerUrls.watch("lv9"))
        assertEquals("https://live.nicovideo.jp/watch/lv9223372036854775807",
            PlayerUrls.watch("lv9223372036854775807"))
        assertNull(PlayerUrls.watch("lv0"))
        assertNull(PlayerUrls.watch("lv01"))
        assertNull(PlayerUrls.watch("lv9223372036854775808"))
        assertNull(PlayerUrls.watch("lv99999999999999999999999"))
    }

    @Test fun persistedOrInjectedUrlsCannotReplaceTheGeneratedLiveUrl() {
        listOf(
            "https://live.nicovideo.jp/watch/lv9",
            "https://evil.example/watch/lv9",
            "https://live.nicovideo.jp.evil.example/watch/lv9",
            "https://live.nicovideo.jp@evil.example/watch/lv9",
            "lv9/../../login",
            "lv9?redirect=https://evil.example",
            "lv9#https://evil.example",
            "lv9%2F..%2Flogin",
        ).forEach { assertNull(PlayerUrls.watch(it)) }
    }
}
