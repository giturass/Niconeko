package io.ericlee.niconeko.data.player

import java.io.Closeable
import okhttp3.OkHttpClient

/** One repository owns the temporary cookies used by metadata and every HLS request. */
interface PlaybackRepository : Closeable {
    val client: OkHttpClient
    suspend fun resolve(id: String): PlaybackSource
}
