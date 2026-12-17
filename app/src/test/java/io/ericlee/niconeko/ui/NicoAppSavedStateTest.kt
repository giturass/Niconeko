package io.ericlee.niconeko.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NicoAppSavedStateTest {
    @Test
    fun decodeSavedVideoIgnoresUnknownFieldsAndMalformedJson() {
        val withExtraField = """{"id":"lv123","title":"直播测试","thumbnailUrl":"","isLive":true,"futureField":"ignored"}"""
        val decoded = decodeSavedVideo(withExtraField)
        assertEquals("lv123", decoded?.id)
        assertEquals("直播测试", decoded?.title)
        assertEquals(true, decoded?.isLive)

        assertNull(decodeSavedVideo("{malformed json"))
        assertNull(decodeSavedVideo(""))
    }
}
