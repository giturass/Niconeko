package io.ericlee.niconeko.data.genres

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GenresRepositoryTest {
    @Test fun `loads official keys and original names without inserting local categories`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"genres":[
                {"key":"music_sound","label":"音楽・サウンド"},{"key":"game","label":"ゲーム"},
                {"key":"future_genre","label":"将来のジャンル"}]}}"""))
            val genres = GenresRepository(OkHttpClient(), server.url("/v2/genres")).load()
            assertEquals(listOf("music_sound", "game", "future_genre"), genres.map { it.key })
            assertEquals(listOf("音楽・サウンド", "ゲーム", "将来のジャンル"), genres.map { it.label })
            val request = server.takeRequest()
            assertEquals("/v2/genres", request.path)
            assertEquals("6", request.getHeader("X-Frontend-Id"))
            assertNull(request.getHeader("Cookie"))
        }
    }

    @Test fun `empty missing malformed and failed catalog cannot become a made up list`() {
        listOf("{}", "<html>maintenance</html>", """{"meta":{"status":503},"data":{"genres":[]}}""",
            """{"meta":{"status":200},"data":{"genres":[]}}""",
            """{"meta":{"status":200},"data":{"genres":[{"key":"game","label":""}]}}""",
            """{"meta":{"status":200},"data":{"genres":[{"label":"ゲーム"}]}}"""
        ).forEach { assertTrue(runCatching { parseGenres(it) }.exceptionOrNull() is IOException) }
    }

    @Test fun `HTTP failure is explicit and retry can fetch an updated official directory`() = runBlocking {
        MockWebServer().use { server ->
            val repository = GenresRepository(OkHttpClient(), server.url("/v2/genres"))
            server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))
            assertTrue(runCatching { repository.load() }.exceptionOrNull()?.message.orEmpty().contains("503"))
            server.enqueue(MockResponse().setBody("""{"meta":{"status":200},"data":{"genres":[{"key":"anime","label":"アニメ"}]}}"""))
            assertEquals(listOf(VideoGenre("anime", "アニメ")), repository.load())
        }
    }
}
