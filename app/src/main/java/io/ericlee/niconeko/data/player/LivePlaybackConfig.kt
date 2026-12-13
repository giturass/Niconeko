package io.ericlee.niconeko.data.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.Loader
import java.io.FileNotFoundException
import javax.crypto.BadPaddingException
import javax.net.ssl.SSLException

/**
 * Tuning for Niconico LL-HLS live playback.
 *
 * Niconico publishes 3s segments with 0.5s parts, a ~15-18s sliding window, rotating AES-128 keys,
 * and `PART-HOLD-BACK=1.00000`. Because encrypted preload hints are stripped to prevent key mismatch
 * decryption failures, playing at a 1.0s live edge leaves almost no headroom for blocking playlist
 * reloads, key fetches, and separate audio/video part requests. Keeping a 4.5s target live offset
 * absorbs normal network jitter without stalling while staying safely inside the sliding window.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object LivePlaybackConfig {
    const val TARGET_OFFSET_MS = 4_500L
    const val MIN_OFFSET_MS = 3_000L
    const val MAX_OFFSET_MS = 9_000L
    const val MIN_PLAYBACK_SPEED = 0.97f
    const val MAX_PLAYBACK_SPEED = 1.03f
    const val UNIT_SPEED_OFFSET_DEADBAND_MS = 400L

    const val MIN_BUFFER_MS = 8_000
    const val MAX_BUFFER_MS = 20_000
    const val BUFFER_FOR_PLAYBACK_MS = 1_500
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000

    const val CONNECT_TIMEOUT_SECONDS = 10L
    const val READ_TIMEOUT_SECONDS = 12L
    const val FAST_RESYNC_COOLDOWN_MS = 10_000L

    const val ABR_MIN_DURATION_FOR_QUALITY_INCREASE_MS = 12_000
    const val ABR_MAX_DURATION_FOR_QUALITY_DECREASE_MS = 25_000
    const val ABR_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS = 25_000
    const val ABR_BANDWIDTH_FRACTION = 0.65f

    fun mediaLiveConfiguration(): MediaItem.LiveConfiguration =
        MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(TARGET_OFFSET_MS)
            .setMinOffsetMs(MIN_OFFSET_MS)
            .setMaxOffsetMs(MAX_OFFSET_MS)
            .setMinPlaybackSpeed(MIN_PLAYBACK_SPEED)
            .setMaxPlaybackSpeed(MAX_PLAYBACK_SPEED)
            .build()

    fun livePlaybackSpeedControl(): DefaultLivePlaybackSpeedControl =
        DefaultLivePlaybackSpeedControl.Builder()
            .setFallbackMinPlaybackSpeed(MIN_PLAYBACK_SPEED)
            .setFallbackMaxPlaybackSpeed(MAX_PLAYBACK_SPEED)
            .setMaxLiveOffsetErrorMsForUnitSpeed(UNIT_SPEED_OFFSET_DEADBAND_MS)
            .build()
}

/**
 * Retries transient live CDN / network errors rapidly before escalating to full seat recovery,
 * while immediately failing authorization and decryption errors so seat refresh runs without delay.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(MIN_RETRY_COUNT) {
    override fun getMinimumLoadableRetryCount(dataType: Int): Int = MIN_RETRY_COUNT

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        retryDelayMsFor(
            error = loadErrorInfo.exception,
            errorCount = loadErrorInfo.errorCount,
        )

    internal fun retryDelayMsFor(
        error: Throwable,
        errorCount: Int,
        httpResponseCode: Int? = findCause<HttpDataSource.InvalidResponseCodeException>(error)?.responseCode,
    ): Long {
        if (error is ParserException ||
            error is FileNotFoundException ||
            error is HttpDataSource.CleartextNotPermittedException ||
            error is Loader.UnexpectedLoaderException ||
            (error is java.io.IOException && DataSourceException.isCausedByPositionOutOfRange(error)) ||
            hasCause<SSLException>(error) ||
            hasCause<BadPaddingException>(error)
        ) {
            return C.TIME_UNSET
        }
        if (httpResponseCode != null) {
            return when (httpResponseCode) {
                401, 403, 410 -> C.TIME_UNSET
                404 -> if (errorCount <= TRANSIENT_404_MAX_RETRIES) {
                    retryDelay(errorCount)
                } else {
                    C.TIME_UNSET
                }
                408, 429, in 500..599 -> retryDelay(errorCount)
                else -> C.TIME_UNSET
            }
        }
        return retryDelay(errorCount)
    }

    private fun retryDelay(errorCount: Int): Long {
        val index = (errorCount - 1).coerceIn(0, RETRY_DELAYS_MS.lastIndex)
        return RETRY_DELAYS_MS[index]
    }

    private inline fun <reified T : Throwable> hasCause(error: Throwable): Boolean =
        findCause<T>(error) != null

    private inline fun <reified T : Throwable> findCause(error: Throwable): T? =
        generateSequence<Throwable>(error) { it.cause }.take(16).filterIsInstance<T>().firstOrNull()

    private companion object {
        const val MIN_RETRY_COUNT = 6
        const val TRANSIENT_404_MAX_RETRIES = 2
        val RETRY_DELAYS_MS = longArrayOf(300L, 600L, 1_200L, 2_000L, 3_000L, 3_000L)
    }
}

/** Allows a quick seek-to-live-edge on BehindLiveWindow without tearing down the WSS seat. */
internal class LiveEdgeResyncGuard(
    private val clock: () -> Long,
    private val cooldownMs: Long = LivePlaybackConfig.FAST_RESYNC_COOLDOWN_MS,
) {
    private var lastResyncAt: Long = Long.MIN_VALUE

    fun tryConsume(): Boolean {
        val now = clock()
        if (lastResyncAt != Long.MIN_VALUE && now - lastResyncAt < cooldownMs) return false
        lastResyncAt = now
        return true
    }

    fun reset() {
        lastResyncAt = Long.MIN_VALUE
    }
}
