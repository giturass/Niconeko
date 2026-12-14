package io.ericlee.niconeko.data.player

import androidx.media3.common.PlaybackException
import java.io.IOException
import javax.crypto.BadPaddingException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class LivePlaybackFailureTest {
    @Test fun nestedCertificateFailureCannotBeRetriedAsAnUnspecifiedNetworkError() {
        val result = liveMediaFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            IOException("private transport", SSLHandshakeException("private handshake")))
        assertFalse(result.retryable)
        assertTrue(result.message.orEmpty().contains("安全连接验证失败"))
    }

    @Test fun encryptedPartFailureAllowsBoundedRecoveryWithoutClaimingAuthorizationExpiry() {
        val result = liveMediaFailure(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            IOException("https://private.invalid/?credential=secret", BadPaddingException("private key detail")))
        assertTrue(result.retryable)
        assertTrue(result.message.orEmpty().contains("分片解密失败"))
        assertFalse(result.message.orEmpty().contains("secret"))
        assertFalse(result.message.orEmpty().contains("授权"))
        assertFalse(result.message.orEmpty().contains("private"))
    }

    @Test fun behindLiveWindowCanRecoverButUnsupportedDecoderIsTerminal() {
        assertTrue(liveMediaFailure(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, null).retryable)
        assertFalse(liveMediaFailure(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, null).retryable)
        assertFalse(liveMediaFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null).retryable)
    }

    @Test fun networkTimeoutRecoversWhileUnknownPlaybackFailureDoesNotGuessItsCause() {
        assertTrue(liveMediaFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null).retryable)
        val unknown = liveMediaFailure(PlaybackException.ERROR_CODE_UNSPECIFIED, IllegalStateException("private source"))
        assertFalse(unknown.retryable)
        assertFalse(unknown.message.orEmpty().contains("private"))
        assertFalse(unknown.message.orEmpty().contains("授权"))
    }

    @Test fun transientLiveDecoderErrorsAllowInPlaceRecoveryWhileUnsupportedFormatsDoNot() {
        assertTrue(isTransientLiveDecoderError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(isTransientLiveDecoderError(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(isTransientLiveDecoderError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertFalse(isTransientLiveDecoderError(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertFalse(isTransientLiveDecoderError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }
}
