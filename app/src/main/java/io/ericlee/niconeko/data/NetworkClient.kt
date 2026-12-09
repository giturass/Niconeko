package io.ericlee.niconeko.data

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Shared OkHttp pool for stateless API and image requests.
 *
 * Reusing a single ConnectionPool and Dispatcher enables HTTP/2 multiplexing and TLS session reuse
 * across repositories and Coil image loads, while keeping [CookieJar.NO_COOKIES] by default.
 * Playback sessions intentionally build isolated clients with their own temporary cookie jars.
 */
object NetworkClient {
    val shared: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 12
            },
        )
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Dedicated view for image loading: shares connections/TLS sessions without API call timeouts. */
    val imageClient: OkHttpClient = shared.newBuilder()
        .callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun newBuilder(
        connectTimeoutSeconds: Long = 15,
        readTimeoutSeconds: Long = 25,
        callTimeoutSeconds: Long = 30,
    ): OkHttpClient.Builder = shared.newBuilder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
}
