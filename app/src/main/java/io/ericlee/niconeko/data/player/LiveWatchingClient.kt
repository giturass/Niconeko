package io.ericlee.niconeko.data.player

import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol

/** The live watching endpoint rejects HTTP/1.1 Upgrade on its ALPN-selected route. */
internal fun liveWatchingClient(httpClient: OkHttpClient): OkHttpClient {
    val trustManager = httpClient.x509TrustManager
        ?: throw LivePlaybackException("无法初始化直播观看连接的证书验证。")
    return httpClient.newBuilder()
        .sslSocketFactory(LiveWatchingSocketFactory(httpClient.sslSocketFactory), trustManager)
        // Disable OkHttp's ALPN setup; the factory retains SNI and the original TLS trust.
        .connectionSpecs(httpClient.connectionSpecs.map { spec ->
            // OkHttp 5 still has no replacement for suppressing ALPN on just this connection.
            // LiveWatchingClientTlsTest verifies both the wire behavior and certificate checks.
            @Suppress("DEPRECATION")
            if (spec.isTls) ConnectionSpec.Builder(spec).supportsTlsExtensions(false).build() else spec
        })
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool())
        .build()
}

/** No trust-all manager or hostname override: only the watching connection omits ALPN. */
internal class LiveWatchingSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
    override fun createSocket(): Socket = configure(delegate.createSocket(), null)
    override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        configure(delegate.createSocket(socket, host, port, autoClose), host)
    override fun createSocket(host: String, port: Int): Socket = configure(delegate.createSocket(host, port), host)
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, local, localPort), host)
    override fun createSocket(host: InetAddress, port: Int): Socket = configure(delegate.createSocket(host, port), null)
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, local, localPort), null)

    private fun configure(socket: Socket, host: String?): Socket {
        val tls = socket as? SSLSocket ?: throw LivePlaybackException("直播观看连接未能创建安全套接字。")
        val parameters = tls.sslParameters
        if (host != null) parameters.serverNames = listOf(SNIHostName(host))
        // Public API on JDK 9+ / Android 29+. Earlier Android factories do not set ALPN themselves.
        try {
            parameters.javaClass.getMethod("setApplicationProtocols", Array<String>::class.java)
                .invoke(parameters, emptyArray<String>())
        } catch (_: NoSuchMethodException) {
            // OkHttp's TLS extension setup is disabled above, including on Android 26-28.
        }
        tls.sslParameters = parameters
        return tls
    }
}
