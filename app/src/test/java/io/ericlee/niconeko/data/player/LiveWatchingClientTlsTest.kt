package io.ericlee.niconeko.data.player

import java.net.InetAddress
import java.net.Socket
import java.net.ProtocolException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

/** Real TLS and Upgrade coverage for the watching socket's SNI/ALPN compatibility configuration. */
class LiveWatchingClientTlsTest {
    @Test fun `watching client preserves identity verification and cookie dispatcher while leaving HTTP configuration unchanged`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(WATCH_HOST).build()
        val certificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val jar = object : CookieJar {
            override fun loadForRequest(url: HttpUrl) = emptyList<Cookie>()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }
        val original = trustedClient(certificates).newBuilder().cookieJar(jar).build()
        val specs = original.connectionSpecs.toList()
        val protocols = original.protocols.toList()
        val watching = liveWatchingClient(original)
        try {
            assertSame(original.x509TrustManager, watching.x509TrustManager)
            assertSame(original.hostnameVerifier, watching.hostnameVerifier)
            assertSame(original.cookieJar, watching.cookieJar)
            assertSame(original.dispatcher, watching.dispatcher)
            assertNotSame(original.connectionPool, watching.connectionPool)
            assertEquals(specs, original.connectionSpecs)
            assertEquals(protocols, original.protocols)
            assertTrue(original.connectionSpecs.filter { it.isTls }.any { it.supportsTlsExtensions })
            assertTrue(watching.connectionSpecs.filter { it.isTls }.isNotEmpty())
            assertTrue(watching.connectionSpecs.filter { it.isTls }.all { !it.supportsTlsExtensions })
        } finally { cleanup(original, watching) }
    }

    @Test fun `real TLS websocket retains SNI omits ALPN and leaves normal HTTP2 negotiation working`() {
        val certificate = HeldCertificate.Builder().commonName(WATCH_HOST).addSubjectAlternativeName(WATCH_HOST).build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val serverFactory = RecordingServerSocketFactory(serverCertificates.sslSocketFactory())
        MockWebServer().use { server ->
            server.useHttps(serverFactory, false)
            server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
            val received = CountDownLatch(1)
            val stopped = CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text == "probe") webSocket.send("ack")
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { stopped.countDown() }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { stopped.countDown() }
            }))
            server.enqueue(MockResponse().setBody("normal HTTP metadata"))
            val original = trustedClient(clientCertificates)
            val watching = liveWatchingClient(original)
            val failure = AtomicReference<Throwable?>()
            val socket = watching.newWebSocket(Request.Builder().url(server.url("/seat").newBuilder().host(WATCH_HOST).build()).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("probe") }
                    override fun onMessage(webSocket: WebSocket, text: String) { if (text == "ack") received.countDown() }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        failure.set(t)
                        received.countDown()
                    }
                })
            try {
                assertTrue(received.await(8, TimeUnit.SECONDS))
                assertNull(failure.get())
                val watchingSocket = serverFactory.sockets.single()
                assertEquals("", watchingSocket.applicationProtocol)
                val sni = (watchingSocket.session as ExtendedSSLSession).requestedServerNames
                    .filterIsInstance<SNIHostName>().map { it.asciiName }
                assertEquals(listOf(WATCH_HOST), sni)
                val upgrade = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                assertEquals("websocket", upgrade.getHeader("Upgrade"))
                assertEquals("GET /seat HTTP/1.1", upgrade.requestLine)
                original.newCall(Request.Builder().url(server.url("/metadata").newBuilder().host(WATCH_HOST).build()).build())
                    .execute().use { response ->
                        assertEquals(Protocol.HTTP_2, response.protocol)
                        assertEquals("normal HTTP metadata", response.body?.string())
                    }
                assertTrue(serverFactory.sockets.any { it.applicationProtocol == "h2" })
                assertEquals(2, server.requestCount)
                socket.cancel()
                assertTrue(stopped.await(3, TimeUnit.SECONDS))
            } finally {
                socket.cancel()
                cleanup(original, watching)
            }
        }
    }

    @Test fun `watching TLS still rejects an untrusted server certificate before websocket upgrade`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(WATCH_HOST).build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
            val original = OkHttpClient.Builder().dns(object : okhttp3.Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) })
                .connectTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
            val watching = liveWatchingClient(original)
            try {
                val error = upgradeFailure(watching, server.url("/seat").newBuilder().host(WATCH_HOST).build())
                assertTrue(error is SSLHandshakeException)
                assertEquals(0, server.requestCount)
            } finally { cleanup(original, watching) }
        }
    }

    @Test fun `real TLS route that rejects ALPN upgrade accepts the dedicated watching client`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(WATCH_HOST).build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val serverFactory = RecordingServerSocketFactory(serverCertificates.sslSocketFactory())
        MockWebServer().use { server ->
            server.useHttps(serverFactory, false)
            server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    // Simulate the observed upstream route: the TLS handshake succeeds, but a
                    // negotiated HTTP/1.1 ALPN route rejects the subsequent WebSocket Upgrade.
                    if (serverFactory.sockets.last().applicationProtocol.isNotEmpty()) {
                        return MockResponse().setResponseCode(502)
                    }
                    return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) { webSocket.send("ack") }
                    })
                }
            }
            val original = trustedClient(clientCertificates)
            val watching = liveWatchingClient(original)
            val url = server.url("/seat").newBuilder().host(WATCH_HOST).build()
            val failed = CountDownLatch(1)
            val baselineFailure = AtomicReference<Throwable?>()
            val baselineStatus = AtomicReference<Int?>()
            val baseline = original.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { failed.countDown() }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    baselineFailure.set(t)
                    baselineStatus.set(response?.code)
                    failed.countDown()
                }
            })
            var accepted: WebSocket? = null
            try {
                assertTrue(failed.await(8, TimeUnit.SECONDS))
                assertTrue(baselineFailure.get() is ProtocolException)
                assertEquals(502, baselineStatus.get())
                assertEquals("http/1.1", serverFactory.sockets.single().applicationProtocol)
                val completed = CountDownLatch(1)
                val watchingFailure = AtomicReference<Throwable?>()
                accepted = watching.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("probe") }
                    override fun onMessage(webSocket: WebSocket, text: String) { if (text == "ack") completed.countDown() }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        watchingFailure.set(t)
                        completed.countDown()
                    }
                })
                assertTrue(completed.await(8, TimeUnit.SECONDS))
                assertNull(watchingFailure.get())
                assertEquals("", serverFactory.sockets.last().applicationProtocol)
                val sni = (serverFactory.sockets.last().session as ExtendedSSLSession).requestedServerNames
                    .filterIsInstance<SNIHostName>().map { it.asciiName }
                assertEquals(listOf(WATCH_HOST), sni)
                assertEquals(2, server.requestCount)
            } finally {
                baseline.cancel()
                accepted?.cancel()
                cleanup(original, watching)
            }
        }
    }

    @Test fun `watching TLS still rejects a trusted certificate for another hostname`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("other.example").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
            val original = trustedClient(clientCertificates)
            val watching = liveWatchingClient(original)
            try {
                val error = upgradeFailure(watching, server.url("/seat").newBuilder().host(WATCH_HOST).build())
                assertTrue(error is SSLPeerUnverifiedException)
                assertEquals(0, server.requestCount)
            } finally { cleanup(original, watching) }
        }
    }

    private fun upgradeFailure(client: OkHttpClient, url: HttpUrl): Throwable {
        val completed = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { completed.countDown() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failure.set(t)
                completed.countDown()
            }
        })
        try {
            assertTrue(completed.await(10, TimeUnit.SECONDS))
            return checkNotNull(failure.get()) { "证书验证失败时不应完成 WebSocket 升级" }
        } finally { socket.cancel() }
    }

    private fun trustedClient(certificates: HandshakeCertificates) = OkHttpClient.Builder()
        .sslSocketFactory(certificates.sslSocketFactory(), certificates.trustManager)
        .dns(object : okhttp3.Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) })
        .connectTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()

    private fun cleanup(original: OkHttpClient, watching: OkHttpClient) {
        watching.dispatcher.cancelAll()
        watching.connectionPool.evictAll()
        original.connectionPool.evictAll()
        original.dispatcher.executorService.shutdown()
    }

    /** Records the actual server TLS sockets so assertions inspect negotiated wire state. */
    private class RecordingServerSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        val sockets = CopyOnWriteArrayList<SSLSocket>()
        private fun record(socket: Socket): Socket = socket.also { sockets += it as SSLSocket }
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(): Socket = record(delegate.createSocket())
        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            record(delegate.createSocket(socket, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = record(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            record(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = record(delegate.createSocket(host, port))
        override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket =
            record(delegate.createSocket(host, port, localHost, localPort))
    }

    companion object { private const val WATCH_HOST = "a.live2.nicovideo.jp" }
}
