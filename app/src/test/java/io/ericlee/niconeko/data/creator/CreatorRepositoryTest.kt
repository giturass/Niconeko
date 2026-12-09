package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CreatorRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: CreatorRepository
    private var now = 0L
    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        repository = CreatorRepository(OkHttpClient(), server.url("/"), server.url("/")) { now }
    }
    @After fun tearDown() = server.shutdown()

    @Test fun `snapshot identity resolves current nickname and shares cache across videos`() = runBlocking {
        server.enqueue(MockResponse().setBody(user()))
        val result = repository.resolve(video())!!
        assertEquals(Creator("4", "中の", "https://example.org/icon.jpg"), result)
        assertEquals(result, repository.resolve(video().copy(id = "sm20")))
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()!!
        assertEquals("/v1/users/4", request.path)
        assertEquals("application/json", request.getHeader("Accept"))
        assertNull(request.getHeader("Cookie"))
        assertEquals("6", request.getHeader("X-Frontend-Id"))
    }

    @Test fun `legacy videos resolve real identity without treating author placeholders as names`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"owner":{"id":4,"nickname":"中の","iconUrl":"https://example.org/u.jpg"},"channel":null}}"""))
        val legacy = Json.decodeFromString<Video>("""{"id":"sm9","title":"Title","thumbnailUrl":"","author":"UP主 #4"}""")
        assertNull(legacy.creator)
        val result = repository.resolve(legacy)!!
        assertEquals("中の", result.name)
        assertEquals("4", result.id)
        val request = server.takeRequest()!!
        assertEquals("/api/watch/v3_guest/sm9", request.requestUrl!!.encodedPath)
        assertEquals("*/*", request.getHeader("Accept"))
        assertNotNull(request.requestUrl!!.queryParameter("actionTrackId"))
        assertEquals(1, server.requestCount) // No HLS authorization request.
    }

    @Test fun `channel metadata remains readable in actual restricted watch envelope`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""
            {"meta":{"status":400,"errorCode":"FORBIDDEN"},"data":{"reasonCode":"DOMESTIC_VIDEO","data":{
              "owner":null,"channel":{"id":"ch4","name":"频道名称","thumbnail":{"url":"https://example.org/ch.jpg"}}
            }}}
        """.trimIndent()))
        val result = repository.resolve(video().copy(creator = Creator("4", "", type = CreatorType.Channel)))!!
        assertEquals(Creator("4", "频道名称", "https://example.org/ch.jpg", CreatorType.Channel), result)
        server.enqueue(MockResponse().setBody(user()))
        assertEquals(CreatorType.User, repository.resolve(video())!!.type)
        assertEquals(2, server.requestCount) // Same number does not alias a user and a channel.
    }

    @Test fun `known ranking identities avoid redundant requests`() = runBlocking {
        val creator = Creator("4", "真实名称", "https://example.org/u.jpg")
        assertEquals(creator, repository.resolve(video().copy(creator = creator)))
        assertEquals(0, server.requestCount)
    }

    @Test fun `missing owner stays absent and missing metadata is a retryable error`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"owner":null,"channel":null}}"""))
        assertNull(repository.resolve(video().copy(creator = null)))
        server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{}}"""))
        expectError { repository.resolve(video()) }
        server.enqueue(MockResponse().setBody(user()))
        assertEquals("中の", repository.resolve(video())!!.name)
    }

    @Test fun `wrong returned identity malformed JSON and HTTP errors are never accepted`() = runBlocking {
        val responses = listOf(
            MockResponse().setBody(user(id = "5")),
            MockResponse().setBody(user(id = "0")),
            MockResponse().setBody("<html>error</html>"),
            MockResponse().setBody("""{"meta":{"status":403},"data":{"user":{"id":4,"nickname":"hidden"}}}"""),
            MockResponse().setResponseCode(429),
        )
        responses.forEach {
            server.enqueue(it)
            expectError { repository.resolve(video()) }
        }
        assertEquals(responses.size, server.requestCount)
    }

    @Test fun `duplicate visible video requests serialize and reuse successful metadata`() = runBlocking {
        server.enqueue(MockResponse().setBody(user()).setBodyDelay(100, TimeUnit.MILLISECONDS))
        val first = async { repository.resolve(video()) }
        val second = async { repository.resolve(video().copy(id = "sm10")) }
        assertEquals(first.await(), second.await())
        assertEquals(1, server.requestCount)
    }

    @Test fun `leaving card cancels request and releases slot for next creator`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val pending = launch { repository.resolve(video()) }
        yield()
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        pending.cancelAndJoin()
        server.enqueue(MockResponse().setBody(user()))
        assertEquals("中の", repository.resolve(video())!!.name)
        assertEquals(2, server.requestCount)
    }

    @Test fun `expired metadata refetches renamed creator`() = runBlocking {
        server.enqueue(MockResponse().setBody(user()))
        repository.resolve(video())
        now += TimeUnit.MINUTES.toNanos(16)
        server.enqueue(MockResponse().setBody(user(name = "改名了")))
        assertEquals("改名了", repository.resolve(video())!!.name)
        assertEquals(2, server.requestCount)
    }

    @Test fun `cache evicts least recently used identities after bound`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val id = request.requestUrl!!.pathSegments.last()
                return MockResponse().setBody(user(id)).setHeader("Connection", "close")
            }
        }
        repeat(CreatorRepository.CACHE_LIMIT + 1) { index ->
            repository.resolve(video().copy(creator = Creator((index + 1).toString(), "")))
        }
        repository.resolve(video().copy(creator = Creator("1", "")))
        assertEquals(CreatorRepository.CACHE_LIMIT + 2, server.requestCount)
    }

    @Test fun `peekCached returns non-expired entry and cached resolve does not block on in-flight network`() = runBlocking {
        server.enqueue(MockResponse().setBody(user(id = "4", name = "中の")))
        assertNull(repository.peekCached(video()))
        val resolved = repository.resolve(video())!!
        assertEquals(resolved, repository.peekCached(video()))

        // Start a hanging request for a different creator and verify cached creator still resolves immediately.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val hanging = launch { repository.resolve(video().copy(id = "sm99", creator = Creator("99", ""))) }
        yield()
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        assertEquals(resolved, repository.resolve(video()))
        hanging.cancelAndJoin()

        now += TimeUnit.MINUTES.toNanos(16)
        assertNull(repository.peekCached(video()))
    }

    private fun video() = Video("sm9", "Title", "", creator = Creator("4", ""))
    private fun user(id: String = "4", name: String = "中の") = """
        {"meta":{"status":200},"data":{"user":{"id":$id,"nickname":"$name","icons":{"large":"http://example.org/icon.jpg"}},
          "relationships":{"sessionUser":{"isFollowing":false}}}}
    """.trimIndent()
    private suspend fun expectError(block: suspend () -> Any?): CreatorException {
        try { block(); fail("Expected creator error") }
        catch (error: CreatorException) { return error }
        throw AssertionError("Missing error")
    }
}
