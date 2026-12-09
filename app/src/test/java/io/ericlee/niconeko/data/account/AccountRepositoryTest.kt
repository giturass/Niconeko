package io.ericlee.niconeko.data.account

import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

private const val TEST_SESSION = "user_session_123_test_credential"
private const val TEST_SESSION_2 = "user_session_456_second_test"
private const val PROFILE = """{"meta":{"status":200},"data":{"userId":"123","nickname":"测试用户","hasPremiumOrStrongerRights":true,"icons":{"urls":{"150x150":"https://secure-dcdn.cdn.nimg.jp/nicoaccount/usericon/0/123.jpg"}}}}"""

class AccountRepositoryTest {
    @Test fun `import validates identity before persisting and restores with verification`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/api/public/v2/user.json")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.login("Cookie: unrelated=ignored; user_session=$TEST_SESSION; other=ignored")
            assertTrue(repository.state.value.hasSession)
            assertEquals("123", repository.state.value.profile?.userId)
            assertTrue(repository.state.value.profile?.isPremium == true)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(TEST_SESSION, store.value)
            val request = server.takeRequest()
            assertEquals("/api/public/v2/user.json", request.path)
            assertEquals("user_session=$TEST_SESSION", request.getHeader("Cookie"))
            assertEquals("GET", request.method)
            val restored = AccountRepository(store, AccountService(server.url("/api/public/v2/user.json")))
            assertFalse(restored.state.value.hasSession)
            assertNull(restored.sessionCookie())
            server.enqueue(MockResponse().setBody(PROFILE))
            restored.refresh()
            assertTrue(restored.state.value.hasSession)
            assertEquals("测试用户", restored.state.value.profile?.nickname)
        }
    }

    @Test fun `failed import preserves existing verified identity and credential`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.login(TEST_SESSION)
            val revision = repository.state.value.revision
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401,"errorCode":"NEED_LOGIN"}}"""))
            repository.login(TEST_SESSION_2)
            assertTrue(repository.state.value.hasSession)
            assertEquals(TEST_SESSION, store.value)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(revision, repository.state.value.revision)
            assertNotNull(repository.state.value.error)
        }
    }

    @Test fun `expired restored session is cleared but network or edge errors are retryable`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore(TEST_SESSION)
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setResponseCode(503).setBody("maintenance"))
            repository.refresh()
            assertEquals(TEST_SESSION, store.value)
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.sessionCookie())
            assertTrue(repository.state.value.error.orEmpty().contains("重试"))
            server.enqueue(MockResponse().setResponseCode(403).setBody("<html>blocked</html>"))
            repository.refresh()
            assertEquals(TEST_SESSION, store.value)
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401,"errorCode":"NEED_LOGIN"}}"""))
            repository.refresh()
            assertNull(store.value)
            assertFalse(repository.state.value.hasSession)
            assertTrue(repository.state.value.error.orEmpty().contains("失效"))
        }
    }

    @Test fun `refresh outage preserves already verified state and changing cookie advances revision`() = runBlocking {
        MockWebServer().use { server ->
            val repository = AccountRepository(MemorySessionStore(), AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.login(TEST_SESSION)
            val revision = repository.state.value.revision
            server.enqueue(MockResponse().setResponseCode(500))
            repository.refresh()
            assertTrue(repository.state.value.hasSession)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.login(TEST_SESSION_2)
            assertTrue(repository.state.value.revision > revision)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
        }
    }

    @Test fun `logout is local clears persistence and cancels an in-flight login`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore(TEST_SESSION)
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE).setBodyDelay(2, TimeUnit.SECONDS))
            val login = launch { repository.login(TEST_SESSION) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            repository.logout()
            login.join()
            assertFalse(repository.state.value.hasSession)
            assertFalse(repository.state.value.loading)
            assertNull(repository.sessionCookie())
            assertNull(store.value)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `persistence failure does not activate an unpersisted session`() = runBlocking {
        MockWebServer().use { server ->
            val store = object : SessionStore {
                override fun read(): String? = null
                override fun write(session: String) { error("disk failure") }
                override fun clear() = Unit
            }
            server.enqueue(MockResponse().setBody(PROFILE))
            val repository = AccountRepository(store, AccountService(server.url("/")))
            repository.login(TEST_SESSION)
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.sessionCookie())
            assertTrue(repository.state.value.error.orEmpty().contains("安全保存"))
        }
    }

    @Test fun `cancelling account switch preserves verified account and never persists cancelled cookie`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.login(TEST_SESSION)
            server.takeRequest()
            val before = repository.state.value
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")).setBodyDelay(2, TimeUnit.SECONDS))
            val switching = launch { repository.login(TEST_SESSION_2) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            repository.cancelPending()
            switching.join()
            assertEquals(before, repository.state.value)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(TEST_SESSION, store.value)
            assertEquals(1, store.writes)

            // A new attempt may proceed after cancellation; old completion cannot reset its state.
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.login(TEST_SESSION_2)
            assertEquals("456", repository.state.value.profile?.userId)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
            assertEquals(2, store.writes)
            assertTrue(repository.state.value.revision > before.revision)
        }
    }

    @Test fun `account verification refuses redirects without forwarding cookies`() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { target ->
                target.enqueue(MockResponse().setBody(PROFILE))
                server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", target.url("/capture")))
                val repository = AccountRepository(MemorySessionStore(), AccountService(server.url("/")))
                repository.login(TEST_SESSION)
                assertFalse(repository.state.value.hasSession)
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun `malformed profile does not turn into a login or reveal response bodies`() {
        for (body in listOf("<html>$TEST_SESSION</html>", """{"meta":{"status":200},"data":{"userId":"abc","nickname":"n"}}""")) {
            val error = runCatching { parseAccountResponse(200, body) }.exceptionOrNull()
            assertNotNull(error)
            assertFalse(error is SessionRejected)
            assertFalse(error?.message.orEmpty().contains(TEST_SESSION))
        }
    }
}

class SessionCookieTest {
    @Test fun `accepts raw value and header but drops unrelated cookies`() {
        assertEquals(TEST_SESSION, SessionCookie.parse(TEST_SESSION))
        assertEquals(TEST_SESSION, SessionCookie.parse("user_session=$TEST_SESSION"))
        assertEquals(TEST_SESSION, SessionCookie.parse("Cookie: nicosid=ignore; user_session=$TEST_SESSION; tracking=ignore"))
    }

    @Test fun `rejects header injection duplicate sessions wrong names and missing tokens`() {
        listOf("", "arbitrary", "user_session_secure=$TEST_SESSION", "user_session=$TEST_SESSION\r\nX: y",
            "user_session=$TEST_SESSION; user_session=$TEST_SESSION_2", "user_session=", "user_session=a b",
            "user_session_" + "a".repeat(5000)).forEach {
            assertTrue(runCatching { SessionCookie.parse(it) }.isFailure)
        }
    }

    @Test fun `cookie jar reads latest session and enforces HTTPS domain boundaries`() {
        var session: String? = TEST_SESSION
        val jar = AccountCookieJar { session }
        assertEquals(TEST_SESSION, jar.loadForRequest("https://nvapi.nicovideo.jp/v1/users/me".toHttpUrl()).single().value)
        listOf("http://nvapi.nicovideo.jp/", "https://nicovideo.jp.attacker.test/", "https://evilnicovideo.jp/",
            "https://example.org/", "https://api.siliconflow.cn/").forEach {
            assertTrue(jar.loadForRequest(it.toHttpUrl()).isEmpty())
        }
        session = TEST_SESSION_2
        assertEquals(TEST_SESSION_2, jar.loadForRequest("https://account.nicovideo.jp/".toHttpUrl()).single().value)
        session = null
        assertTrue(jar.loadForRequest("https://nvapi.nicovideo.jp/".toHttpUrl()).isEmpty())
    }
}

class EncryptedSessionStoreTest {
    @Test fun `encrypted credential survives recreation and logout erases ciphertext`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val blob = MemoryBlobStore()
        val first = EncryptedSessionStore(blob) { key }
        first.write(TEST_SESSION)
        val ciphertext = blob.value
        assertNotNull(ciphertext)
        assertFalse(ciphertext.orEmpty().contains(TEST_SESSION))
        val restored = EncryptedSessionStore(blob) { key }
        assertEquals(TEST_SESSION, restored.read())
        restored.write(TEST_SESSION)
        assertNotEquals(ciphertext, blob.value)
        restored.clear()
        assertNull(blob.value)
        assertNull(first.read())
    }

    @Test fun `corrupted ciphertext and changed key are rejected instead of restoring login`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val blob = MemoryBlobStore()
        val store = EncryptedSessionStore(blob) { key }
        store.write(TEST_SESSION)
        assertTrue(runCatching { EncryptedSessionStore(blob) { other }.read() }.isFailure)
        val parts = blob.value!!.split('.').toMutableList()
        val bytes = java.util.Base64.getDecoder().decode(parts[2])
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        parts[2] = java.util.Base64.getEncoder().encodeToString(bytes)
        blob.value = parts.joinToString(".")
        assertTrue(runCatching { store.read() }.isFailure)
    }
}

private class MemorySessionStore(var value: String? = null) : SessionStore {
    var writes = 0
    override fun read(): String? = value
    override fun write(session: String) { value = session; writes += 1 }
    override fun clear() { value = null }
}

private class MemoryBlobStore(var value: String? = null) : CredentialBlobStore {
    override fun read(): String? = value
    override fun write(value: String?) { this.value = value }
}
