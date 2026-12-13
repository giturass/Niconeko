package io.ericlee.niconeko.data.player

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.net.SocketTimeoutException
import javax.crypto.BadPaddingException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class LivePlaybackConfigTest {
    private val policy = LiveLoadErrorHandlingPolicy()

    @Test fun liveMediaConfigurationProvidesSafeBufferCushionAndGentleSpeedBounds() {
        val config = LivePlaybackConfig.mediaLiveConfiguration()
        assertEquals(LivePlaybackConfig.TARGET_OFFSET_MS, config.targetOffsetMs)
        assertEquals(LivePlaybackConfig.MIN_OFFSET_MS, config.minOffsetMs)
        assertEquals(LivePlaybackConfig.MAX_OFFSET_MS, config.maxOffsetMs)
        assertTrue(config.minOffsetMs < config.targetOffsetMs)
        assertTrue(config.targetOffsetMs < config.maxOffsetMs)
        assertTrue(config.minPlaybackSpeed in 0.95f..0.99f)
        assertTrue(config.maxPlaybackSpeed in 1.01f..1.05f)
    }

    @Test fun transientNetworkAndServerErrorsRetryWithFastCappedBackoff() {
        assertEquals(6, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
        assertEquals(300L, policy.retryDelayMsFor(SocketTimeoutException("timeout"), 1))
        assertEquals(600L, policy.retryDelayMsFor(IOException("http 503"), 2, httpResponseCode = 503))
        assertEquals(1_200L, policy.retryDelayMsFor(IOException("http 500"), 3, httpResponseCode = 500))
        assertEquals(2_000L, policy.retryDelayMsFor(IOException("http 429"), 4, httpResponseCode = 429))
        assertEquals(3_000L, policy.retryDelayMsFor(IOException("http 408"), 5, httpResponseCode = 408))
        assertEquals(3_000L, policy.retryDelayMsFor(IOException("reset"), 6))
    }

    @Test fun transientPartNotFoundRetriesTwiceThenStops() {
        assertEquals(300L, policy.retryDelayMsFor(IOException("http 404"), 1, httpResponseCode = 404))
        assertEquals(600L, policy.retryDelayMsFor(IOException("http 404"), 2, httpResponseCode = 404))
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(IOException("http 404"), 3, httpResponseCode = 404))
    }

    @Test fun authTlsDecryptionAndParseErrorsDoNotRetryAtChunkLevel() {
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(IOException("http 401"), 1, httpResponseCode = 401))
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(IOException("http 403"), 1, httpResponseCode = 403))
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(IOException("http 410"), 1, httpResponseCode = 410))
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(SSLHandshakeException("tls"), 1))
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(IOException("decrypt", BadPaddingException("key")), 1))
        assertEquals(C.TIME_UNSET, policy.retryDelayMsFor(ParserException.createForMalformedManifest("bad", null), 1))
    }

    @Test fun liveEdgeResyncGuardRateLimitsFastResyncAndResetsOnNewSeat() {
        var now = 1_000L
        val guard = LiveEdgeResyncGuard(clock = { now }, cooldownMs = 10_000L)
        assertTrue(guard.tryConsume())
        now = 5_000L
        assertFalse(guard.tryConsume())
        now = 11_000L
        assertTrue(guard.tryConsume())
        now = 12_000L
        assertFalse(guard.tryConsume())
        guard.reset()
        assertTrue(guard.tryConsume())
    }
}
