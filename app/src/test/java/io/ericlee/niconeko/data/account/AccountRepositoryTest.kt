package io.ericlee.niconeko.data.account

import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

private const val TEST_SESSION = "user_session_123_test_credential"
private const val TEST_SESSION_2 = "user_session_456_second_test"
private const val PROFILE = """{"meta":{"status":200},"data":{"userId":"123","nickname":"测试用户","hasPremiumOrStrongerRights":true,"icons":{"urls":{"150x150":"https://secure-dcdn.cdn.nimg.jp/nicoaccount/usericon/0/123.jpg"}}}}"""

class AccountRepositoryTest {
    @Test fun `logout persistence runs off the calling thread`() = runBlocking {
        val caller = Thread.currentThread()
        var value: String? = SessionSnapshotCodec.encode(SessionSnapshot(
            listOf(StoredAccount(SavedAccount("123", "测试用户", null), TEST_SESSION)), "123"))
        var clearedOn: Thread? = null
        val store = object : SessionStore {
            override fun read() = value
            override fun write(session: String) { value = session }
            override fun clear() { clearedOn = Thread.currentThread(); value = null }
        }
        val repository = AccountRepository(store)
        repository.logout()
        assertNull(value)
        assertNotNull(clearedOn)
        assertNotEquals(caller, clearedOn)
        assertFalse(repository.state.value.loading)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `canceling queued logout preserves saved accounts and never touches storage`() = runTest {
        val saved = SessionSnapshotCodec.encode(SessionSnapshot(
            listOf(StoredAccount(SavedAccount("123", "测试用户", null), TEST_SESSION)), "123"))
        var reads = 0
        var value: String? = saved
        val store = object : SessionStore {
            override fun read(): String? { reads++; return value }
            override fun write(session: String) { value = session }
            override fun clear() { value = null }
        }
        val repository = AccountRepository(store, ioDispatcher = StandardTestDispatcher(testScheduler))
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { repository.logout() }
        assertTrue(repository.state.value.loading)
        repository.cancelPending()
        runCurrent()
        pending.join()
        assertEquals(saved, value)
        assertEquals(0, reads)
        assertFalse(repository.state.value.loading)
        assertNull(repository.state.value.error)
    }

    @Test fun `multiple verified sessions survive encrypted recreation and switch with their own cookies`() = runBlocking {
        MockWebServer().use { server ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val blobs = MemoryBlobStore()
            val repository = AccountRepository(EncryptedSessionStore(blobs) { key }, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            assertEquals(listOf("123", "456"), repository.state.value.savedAccounts.map { it.userId })
            assertFalse(blobs.value.orEmpty().contains(TEST_SESSION))
            assertFalse(blobs.value.orEmpty().contains("测试用户"))

            val restored = AccountRepository(EncryptedSessionStore(blobs) { key }, AccountService(server.url("/")))
            assertNull(restored.sessionCookie())
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            restored.refresh()
            assertEquals("456", restored.state.value.profile?.userId)
            assertEquals(listOf("123", "456"), restored.state.value.savedAccounts.map { it.userId })
            val revision = restored.state.value.revision
            server.enqueue(MockResponse().setBody(PROFILE))
            restored.switchAccount("123")
            assertEquals(TEST_SESSION, restored.sessionCookie())
            assertEquals(revision + 1, restored.state.value.revision)
            repeat(3) { server.takeRequest() }
            assertEquals("user_session=$TEST_SESSION", server.takeRequest().getHeader("Cookie"))
            val snapshot = SessionSnapshotCodec.decode(EncryptedSessionStore(blobs) { key }.read())
            assertEquals("123", snapshot.activeUserId)
            assertEquals(2, snapshot.accounts.size)
        }
    }

    @Test fun `login with a renewed session replaces the saved credential for that user without duplicates`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION_2)
            assertEquals(1, repository.state.value.savedAccounts.size)
            assertEquals(TEST_SESSION_2, persistedSession(store.value))
            assertFalse(store.value.orEmpty().contains(TEST_SESSION))
        }
    }

    @Test fun `failed saved-account verification and missing account preserve the current identity`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            val before = repository.state.value
            val persisted = store.value
            server.enqueue(MockResponse().setResponseCode(401))
            repository.switchAccount("123")
            assertEquals(before.profile, repository.state.value.profile)
            assertEquals(before.revision, repository.state.value.revision)
            assertEquals(persisted, store.value)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
            repository.switchAccount("789")
            assertEquals(before.profile, repository.state.value.profile)
            assertEquals(3, server.requestCount)
            assertEquals(persisted, store.value)
        }
    }

    @Test fun `mismatched identity cannot silently replace a saved account during switching`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            val before = store.value
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "789")))
            repository.switchAccount("123")
            assertEquals("456", repository.state.value.profile?.userId)
            assertEquals(before, store.value)
            assertEquals(listOf("123", "456"), repository.state.value.savedAccounts.map { it.userId })
            assertTrue(repository.state.value.error.orEmpty().contains("不一致"))
        }
    }

    @Test fun `logout removes only the active account and the remaining account can be selected after restart`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            repository.logout()
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.sessionCookie())
            assertEquals(listOf("123"), repository.state.value.savedAccounts.map { it.userId })
            val saved = SessionSnapshotCodec.decode(store.value)
            assertNull(saved.activeUserId)
            assertEquals(TEST_SESSION, saved.accounts.single().session)

            val restored = AccountRepository(store, AccountService(server.url("/")))
            restored.refresh()
            assertFalse(restored.state.value.hasSession)
            assertEquals(listOf("123"), restored.state.value.savedAccounts.map { it.userId })
            assertEquals(2, server.requestCount)
            server.enqueue(MockResponse().setBody(PROFILE))
            restored.switchAccount("123")
            assertEquals(TEST_SESSION, restored.sessionCookie())
        }
    }

    @Test fun `logout storage failure retains the active account and all saved sessions`() = runBlocking {
        MockWebServer().use { server ->
            var stored: String? = null
            var fail = false
            val store = object : SessionStore {
                override fun read() = stored
                override fun write(session: String) { if (fail) error("disk failure") else stored = session }
                override fun clear() { if (fail) error("disk failure") else stored = null }
            }
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val before = repository.state.value
            val persisted = stored
            fail = true
            repository.logout()
            assertEquals(before.profile, repository.state.value.profile)
            assertEquals(before.revision, repository.state.value.revision)
            assertEquals(before.savedAccounts, repository.state.value.savedAccounts)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(persisted, stored)
            assertFalse(repository.state.value.loading)
            assertNotNull(repository.state.value.error)
        }
    }

    @Test fun `saved-account switch storage failure preserves the previous durable selection`() = runBlocking {
        MockWebServer().use { server ->
            var stored: String? = null
            var fail = false
            val store = object : SessionStore {
                override fun read() = stored
                override fun write(session: String) { if (fail) error("disk failure") else stored = session }
                override fun clear() { stored = null }
            }
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            val before = repository.state.value
            val persisted = stored
            fail = true
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.switchAccount("123")
            assertEquals(before.profile, repository.state.value.profile)
            assertEquals(before.savedAccounts, repository.state.value.savedAccounts)
            assertEquals(before.revision, repository.state.value.revision)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
            assertEquals(persisted, stored)
            assertTrue(repository.state.value.error.orEmpty().contains("安全保存"))
        }
    }

    @Test fun `expired active account is removed without deleting another saved session`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            server.enqueue(MockResponse().setResponseCode(401))
            repository.refresh()
            assertFalse(repository.state.value.hasSession)
            assertEquals(listOf("123"), repository.state.value.savedAccounts.map { it.userId })
            assertEquals(TEST_SESSION, SessionSnapshotCodec.decode(store.value).accounts.single().session)
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.switchAccount("123")
            assertEquals(TEST_SESSION, repository.sessionCookie())
        }
    }

    @Test fun `refresh rejects a changed identity instead of saving the same credential under another user`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            val revision = repository.state.value.revision
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "789")))
            repository.refresh()
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.state.value.profile)
            assertNull(repository.sessionCookie())
            assertEquals(revision + 1, repository.state.value.revision)
            assertEquals(listOf("123"), repository.state.value.savedAccounts.map { it.userId })
            val saved = SessionSnapshotCodec.decode(store.value)
            assertNull(saved.activeUserId)
            assertEquals("123", saved.accounts.single().account.userId)
            assertEquals(TEST_SESSION, saved.accounts.single().session)
            assertFalse(store.value.orEmpty().contains(TEST_SESSION_2))
            assertTrue(repository.state.value.error.orEmpty().contains("失效"))
            repeat(2) { server.takeRequest() }
            assertEquals("user_session=$TEST_SESSION_2", server.takeRequest().getHeader("Cookie"))
        }
    }

    @Test fun `restored saved account rejects a different verified identity and removes its credential`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore(SessionSnapshotCodec.encode(SessionSnapshot(
                listOf(StoredAccount(SavedAccount("123", "测试用户", null), TEST_SESSION)), "123")))
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.refresh()
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.state.value.profile)
            assertNull(repository.sessionCookie())
            assertTrue(repository.state.value.savedAccounts.isEmpty())
            assertNull(store.value)
            assertEquals(1L, repository.state.value.revision)
            repository.refresh()
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `cancelled saved-account switch cannot change either the active identity or stored selection`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            repeat(2) { server.takeRequest() }
            val before = repository.state.value
            val persisted = store.value
            server.enqueue(MockResponse().setBody(PROFILE).setBodyDelay(2, TimeUnit.SECONDS))
            val pending = launch { repository.switchAccount("123") }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            repository.cancelPending()
            pending.join()
            assertEquals(before, repository.state.value)
            assertEquals(persisted, store.value)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
        }
    }

    @Test fun `same official session completing twice retains the identity revision`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val before = repository.state.value
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            assertEquals(before, repository.state.value)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(2, store.writes)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun `cookie headers and malformed returned sessions never reach account verification`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            for (input in listOf("", "arbitrary", " user_session_123_test_credential ",
                "user_session=$TEST_SESSION", "Cookie: user_session=$TEST_SESSION",
                "nicosid=private; user_session=$TEST_SESSION", "user_session=$TEST_SESSION\r\nX: private",
                "$TEST_SESSION;$TEST_SESSION_2", "user_session_" + "a".repeat(5000))) {
                repository.completeLogin(input)
                assertFalse(repository.state.value.hasSession)
                assertFalse(repository.state.value.loading)
                assertNull(repository.sessionCookie())
                assertEquals("登录凭据无效，请重新登录。", repository.state.value.error)
            }
            assertEquals(0, server.requestCount)
            assertEquals(0, store.writes)
            assertNull(store.value)
        }
    }

    @Test fun `malformed completion preserves the existing valid account without forwarding any input`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val revision = repository.state.value.revision
            repository.completeLogin("Cookie: user_session=$TEST_SESSION_2; nicosid=private")
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(TEST_SESSION, persistedSession(store.value))
            assertEquals(revision, repository.state.value.revision)
            assertEquals(1, store.writes)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `profile verification uses only the returned session and ignores unrelated client cookies`() = runBlocking {
        MockWebServer().use { server ->
            val jar = object : CookieJar {
                override fun loadForRequest(url: HttpUrl): List<Cookie> = listOf(
                    Cookie.Builder().name("user_session").value(TEST_SESSION_2).hostOnlyDomain(url.host).path("/").build(),
                    Cookie.Builder().name("nicosid").value("unrelated-browser-cookie").hostOnlyDomain(url.host).path("/").build(),
                )
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = fail("account verification must not retain response cookies")
            }
            val service = AccountService(server.url("/"), OkHttpClient.Builder().cookieJar(jar).build())
            val repository = AccountRepository(MemorySessionStore(), service)
            server.enqueue(MockResponse().setBody(PROFILE).setHeader("Set-Cookie", "user_session=$TEST_SESSION_2; Path=/"))
            repository.completeLogin(TEST_SESSION)
            val request = server.takeRequest()
            assertEquals("user_session=$TEST_SESSION", request.getHeader("Cookie"))
            assertEquals(TEST_SESSION, repository.sessionCookie())
        }
    }

    @Test fun `a newer completion supersedes a pending result and owns all persisted state`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE).setBodyDelay(500, TimeUnit.MILLISECONDS))
            val pending = launch { repository.completeLogin(TEST_SESSION) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            pending.join()
            assertEquals("456", repository.state.value.profile?.userId)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
            assertEquals(TEST_SESSION_2, persistedSession(store.value))
            assertEquals(1, store.writes)
            assertEquals(1L, repository.state.value.revision)
            assertFalse(repository.state.value.loading)
        }
    }

    @Test fun `storage failure during an account switch keeps the verified identity and saved session`() = runBlocking {
        MockWebServer().use { server ->
            var value: String? = null
            var failWrite = false
            val store = object : SessionStore {
                override fun read(): String? = value
                override fun write(session: String) {
                    if (failWrite) error("private filesystem details")
                    value = session
                }
                override fun clear() { value = null }
            }
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val before = repository.state.value
            failWrite = true
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(TEST_SESSION, persistedSession(value))
            assertEquals(before.profile, repository.state.value.profile)
            assertEquals(before.revision, repository.state.value.revision)
            assertTrue(repository.state.value.error.orEmpty().contains("安全保存"))
            assertFalse(repository.state.value.error.orEmpty().contains("private filesystem details"))
        }
    }

    @Test fun `refresh clears an expired verified identity and advances its revision`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val revision = repository.state.value.revision
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401,"errorCode":"NEED_LOGIN"}}"""))
            repository.refresh()
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.state.value.profile)
            assertNull(repository.sessionCookie())
            assertNull(store.value)
            assertEquals(revision + 1, repository.state.value.revision)
            assertEquals("登录已失效，请重新登录。", repository.state.value.error)
        }
    }

    @Test fun `malformed persisted credentials are cleared before any account request`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore("Cookie: user_session=$TEST_SESSION")
            val repository = AccountRepository(store, AccountService(server.url("/")))
            repository.refresh()
            assertNull(store.value)
            assertFalse(repository.state.value.hasSession)
            assertFalse(repository.state.value.loading)
            assertNull(repository.sessionCookie())
            assertEquals("无法恢复登录状态，请重新登录。", repository.state.value.error)
            assertEquals(0, server.requestCount)
            repository.refresh()
            assertNull(repository.state.value.error)
            assertEquals(0, server.requestCount)
        }
    }


    @Test fun `official login session validates identity before persisting and restores after restart`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/api/public/v2/user.json")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            assertTrue(repository.state.value.hasSession)
            assertEquals("123", repository.state.value.profile?.userId)
            assertTrue(repository.state.value.profile?.isPremium == true)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(TEST_SESSION, persistedSession(store.value))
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

    @Test fun `failed login preserves existing verified identity and credential`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val revision = repository.state.value.revision
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401,"errorCode":"NEED_LOGIN"}}"""))
            repository.completeLogin(TEST_SESSION_2)
            assertTrue(repository.state.value.hasSession)
            assertEquals(TEST_SESSION, persistedSession(store.value))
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
            assertEquals(TEST_SESSION, persistedSession(store.value))
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.sessionCookie())
            assertTrue(repository.state.value.error.orEmpty().contains("重试"))
            server.enqueue(MockResponse().setResponseCode(403).setBody("<html>blocked</html>"))
            repository.refresh()
            assertEquals(TEST_SESSION, persistedSession(store.value))
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401,"errorCode":"NEED_LOGIN"}}"""))
            repository.refresh()
            assertNull(store.value)
            assertFalse(repository.state.value.hasSession)
            assertTrue(repository.state.value.error.orEmpty().contains("失效"))
        }
    }

    @Test fun `refresh outage preserves already verified state and changing session advances revision`() = runBlocking {
        MockWebServer().use { server ->
            val repository = AccountRepository(MemorySessionStore(), AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            val revision = repository.state.value.revision
            server.enqueue(MockResponse().setResponseCode(500))
            repository.refresh()
            assertTrue(repository.state.value.hasSession)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION_2)
            assertTrue(repository.state.value.revision > revision)
            assertEquals(TEST_SESSION_2, repository.sessionCookie())
        }
    }

    @Test fun `logout is local clears persistence and cancels an in-flight login`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore(TEST_SESSION)
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE).setBodyDelay(2, TimeUnit.SECONDS))
            val login = launch { repository.completeLogin(TEST_SESSION) }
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
            repository.completeLogin(TEST_SESSION)
            assertFalse(repository.state.value.hasSession)
            assertNull(repository.sessionCookie())
            assertTrue(repository.state.value.error.orEmpty().contains("安全保存"))
        }
    }

    @Test fun `cancelling account switch preserves verified account and never persists cancelled session`() = runBlocking {
        MockWebServer().use { server ->
            val store = MemorySessionStore()
            val repository = AccountRepository(store, AccountService(server.url("/")))
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.completeLogin(TEST_SESSION)
            server.takeRequest()
            val before = repository.state.value
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")).setBodyDelay(2, TimeUnit.SECONDS))
            val switching = launch { repository.completeLogin(TEST_SESSION_2) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            repository.cancelPending()
            switching.join()
            assertEquals(before, repository.state.value)
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals(TEST_SESSION, persistedSession(store.value))
            assertEquals(1, store.writes)

            // A new attempt may proceed after cancellation; old completion cannot reset its state.
            server.enqueue(MockResponse().setBody(PROFILE.replace("123", "456")))
            repository.completeLogin(TEST_SESSION_2)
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
                repository.completeLogin(TEST_SESSION)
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
    @Test fun `accepts only server session value and rejects former import formats`() {
        assertEquals(TEST_SESSION, SessionCookie.parse(TEST_SESSION))
        assertTrue(runCatching { SessionCookie.parse("user_session=$TEST_SESSION") }.isFailure)
        assertTrue(runCatching { SessionCookie.parse("Cookie: nicosid=ignore; user_session=$TEST_SESSION") }.isFailure)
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
    @Test fun `previous official v2 encrypted session is verified and upgraded to the multi-account format`() = runBlocking {
        MockWebServer().use { server ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD("io.ericlee.niconeko.email_password_session.v2".toByteArray(Charsets.UTF_8))
            val ciphertext = cipher.doFinal(TEST_SESSION.toByteArray(Charsets.UTF_8))
            val encoder = java.util.Base64.getEncoder()
            val blobs = MemoryBlobStore("2.${encoder.encodeToString(cipher.iv)}.${encoder.encodeToString(ciphertext)}")
            val store = EncryptedSessionStore(blobs) { key }
            assertEquals(TEST_SESSION, store.read())
            val repository = AccountRepository(store, AccountService(server.url("/")))
            assertNull(repository.sessionCookie())
            server.enqueue(MockResponse().setBody(PROFILE))
            repository.refresh()
            assertEquals(TEST_SESSION, repository.sessionCookie())
            assertEquals("123", repository.state.value.savedAccounts.single().userId)
            assertTrue(blobs.value.orEmpty().startsWith("3."))
            val saved = SessionSnapshotCodec.decode(store.read())
            assertEquals("123", saved.activeUserId)
            assertEquals(TEST_SESSION, saved.accounts.single().session)
        }
    }

    @Test fun `old imported credential is discarded without accessing its encryption key`() {
        val blob = MemoryBlobStore().apply { value = "1.old-iv.old-ciphertext" }
        val store = EncryptedSessionStore(blob) { error("old key must not be accessed") }
        assertNull(store.read())
        assertNull(blob.value)
    }

    @Test fun `encrypted credential survives recreation and logout erases ciphertext`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val blob = MemoryBlobStore()
        val first = EncryptedSessionStore(blob) { key }
        first.write(TEST_SESSION)
        val ciphertext = blob.value
        assertNotNull(ciphertext)
        assertTrue(ciphertext.orEmpty().startsWith("3."))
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

    @Test fun `changing the encrypted format version cannot bypass authenticated storage`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val blob = MemoryBlobStore()
        val store = EncryptedSessionStore(blob) { key }
        store.write(TEST_SESSION)
        blob.value = blob.value!!.replaceFirst("3.", "2.")
        assertTrue(runCatching { store.read() }.isFailure)
    }
}

class SessionSnapshotCodecTest {
    @Test fun `saved account set round trips metadata credentials and an inactive selection`() {
        val accounts = listOf(
            StoredAccount(SavedAccount("123", "测试用户", "https://example.org/icon.jpg"), TEST_SESSION),
            StoredAccount(SavedAccount("456", "账号二", null), TEST_SESSION_2),
        )
        val restored = SessionSnapshotCodec.decode(SessionSnapshotCodec.encode(SessionSnapshot(accounts)))
        assertNull(restored.activeUserId)
        assertNull(restored.activeSession())
        assertEquals(accounts.map { it.account }, restored.metadata())
        assertEquals(listOf(TEST_SESSION, TEST_SESSION_2), restored.accounts.map { it.session })
        assertFalse(restored.metadata().toString().contains(TEST_SESSION))
        assertFalse(restored.toString().contains(TEST_SESSION))
    }

    @Test fun `duplicate users orphan active id and malformed stored session are rejected`() {
        val account = StoredAccount(SavedAccount("123", "测试用户", null), TEST_SESSION)
        val valid = SessionSnapshotCodec.encode(SessionSnapshot(listOf(account), "123"))
        val malformed = listOf(
            SessionSnapshotCodec.encode(SessionSnapshot(listOf(account, account), "123")),
            SessionSnapshotCodec.encode(SessionSnapshot(listOf(account), "456")),
            valid.replace(TEST_SESSION, "Cookie: user_session=$TEST_SESSION"),
            valid.replace("\"version\":1", "\"version\":999"),
            valid.replace("\"nickname\":\"测试用户\"", "\"nickname\":\"\""),
        )
        malformed.forEach { assertTrue(runCatching { SessionSnapshotCodec.decode(it) }.isFailure) }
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

private fun persistedSession(value: String?): String? = SessionSnapshotCodec.decode(value).activeSession()
