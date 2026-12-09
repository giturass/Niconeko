package io.ericlee.niconeko.data.player

import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class LiveConnectionDiagnosticsTest {
    @Test fun `failed upgrade retains actual http status and stage without the signed cause`() {
        val error = liveConnectionError(ProtocolException("signed-url-and-cookie-must-not-appear"),
            502, LivePlaybackStage.WatchingHandshake, false)
        assertEquals(LivePlaybackStage.WatchingHandshake, error.stage)
        assertEquals(502, error.httpStatus)
        assertEquals(LiveConnectionFailure.Http, error.failure)
        assertTrue(error.message.orEmpty().contains("HTTP 502"))
        assertTrue(error.message.orEmpty().contains("握手"))
        assertFalse(error.message.orEmpty().contains("signed-url"))
        assertNull(error.cause)
    }

    @Test fun `transport failures expose category and never original messages`() {
        val cases = listOf(
            SSLHandshakeException("private-authorized-url") to LiveConnectionFailure.Tls,
            UnknownHostException("private-authorized-url") to LiveConnectionFailure.Dns,
            SocketTimeoutException("private-authorized-url") to LiveConnectionFailure.Timeout,
            ProtocolException("private-authorized-url") to LiveConnectionFailure.Protocol,
        )
        for ((cause, category) in cases) {
            val error = liveConnectionError(cause, null, LivePlaybackStage.WatchingHandshake, false)
            assertEquals(category, error.failure)
            assertEquals(LivePlaybackStage.WatchingHandshake, error.stage)
            assertNull(error.httpStatus)
            assertFalse(error.message.orEmpty().contains("private-authorized-url"))
        }
    }

    @Test fun `login rejection and hls failure remain distinct requests`() {
        val login = liveConnectionError(ProtocolException(), 401, LivePlaybackStage.WatchingHandshake, false)
        val master = liveConnectionError(ProtocolException(), 403, LivePlaybackStage.HlsMaster, true)
        assertTrue(login.requiresLogin)
        assertFalse(master.requiresLogin)
        assertEquals(LivePlaybackStage.HlsMaster, master.stage)
        assertEquals(403, master.httpStatus)
        assertTrue(master.message.orEmpty().contains("主列表"))
    }
}
