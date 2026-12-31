package io.ericlee.niconeko.data.player

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import javax.crypto.BadPaddingException
import javax.net.ssl.SSLException

internal fun isTransientLiveDecoderError(errorCode: Int): Boolean =
    errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED

/** Classify only safe types and status codes; exception messages may contain signed HLS URLs. */
internal fun liveMediaFailure(error: PlaybackException): LivePlaybackException {
    return liveMediaFailure(error.errorCode, error)
}

internal fun liveMediaFailure(errorCode: Int, error: Throwable?): LivePlaybackException {
    val causes = generateSequence(error) { it.cause }.take(16).toList()
    if (causes.any { it is SSLException || it is java.security.cert.CertificateException }) {
        return LivePlaybackException("播放安全连接验证失败，请检查系统时间或网络后重试。")
    }
    causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.let { failure ->
        return LivePlaybackException("播放数据请求失败（HTTP ${failure.responseCode}），请重新连接。",
            httpStatus = failure.responseCode,
            retryable = failure.responseCode in setOf(401, 403, 404, 408, 410) || failure.responseCode in 500..599)
    }
    if (causes.any { it is BadPaddingException }) {
        return LivePlaybackException("直播分片解密失败，请重新连接。", retryable = true)
    }
    if (errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
        return LivePlaybackException("直播进度已超出当前可用范围，请重新连接。", retryable = true)
    }
    if (errorCode in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_TIMEOUT) ||
        errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED && causes.any { it is IOException }) {
        return LivePlaybackException("播放网络连接中断，请检查网络。", retryable = true)
    }
    return LivePlaybackException(when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "设备暂时无法解码这个播放源，请尝试其他画质。"
        else -> "播放源暂时无法读取，请重新连接。"
    })
}
