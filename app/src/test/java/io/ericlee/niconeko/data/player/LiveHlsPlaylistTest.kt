package io.ericlee.niconeko.data.player

import org.junit.Assert.*
import org.junit.Test

class LiveHlsPlaylistTest {
    @Test fun `future encrypted part is withheld until published with its actual rotated key`() {
        val before = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:100
            #EXT-X-PART-INF:PART-TARGET=0.5
            #EXT-X-SERVER-CONTROL:CAN-BLOCK-RELOAD=YES,PART-HOLD-BACK=1.0
            #EXT-X-KEY:METHOD=AES-128,URI="key-a",IV=0x01
            #EXT-X-PART:DURATION=0.5,URI="part-100"
            #EXTINF:3.0,
            segment-100
            #EXT-X-PRELOAD-HINT:TYPE=PART,URI="part-101"
        """.trimIndent()
        val filtered = publishedLivePartsOnly(before)
        assertFalse(filtered.contains("PRELOAD-HINT"))
        assertTrue(filtered.contains("URI=\"part-100\""))
        assertTrue(filtered.contains("segment-100"))
        assertTrue(filtered.contains("MEDIA-SEQUENCE:100"))
        assertTrue(filtered.contains("PART-HOLD-BACK=1.0"))
        assertTrue(filtered.contains("URI=\"key-a\",IV=0x01"))

        val published = before.substringBefore("#EXT-X-PRELOAD-HINT") +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key-b\",IV=0x02\n#EXT-X-PART:DURATION=0.5,URI=\"part-101\""
        assertEquals(published, publishedLivePartsOnly(published))
    }

    @Test fun `unencrypted preload master and other encryption methods are preserved`() {
        for (method in listOf("NONE", "SAMPLE-AES", "SAMPLE-AES-CTR")) {
            val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=$method\n#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"future\""
            assertEquals(playlist, publishedLivePartsOnly(playlist))
        }
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nvariant.m3u8"
        assertEquals(master, publishedLivePartsOnly(master))
    }

    @Test fun `METHOD NONE stops filtering and MAP hints are not part hints`() {
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n" +
            "#EXT-X-PRELOAD-HINT:TYPE=MAP,URI=\"init\"\n#EXT-X-KEY:METHOD=NONE\n" +
            "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"clear-part\""
        assertEquals(playlist, publishedLivePartsOnly(playlist))
    }
}
