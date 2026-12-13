package io.ericlee.niconeko.data.live

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FollowedLiveRepositoryTest {
    @Test fun parsesFollowedOnAirNotifyboxContentAndDeduplicatesPrograms() {
        val root = Json.parseToJsonElement(
            """
            {
              "meta": { "status": 200 },
              "data": {
                "notifybox_content": [
                  {
                    "title": "雑談配信",
                    "thumbnail_url": "http://img.nicoprofile.nimg.jp/usericon/100/1001.jpg",
                    "thumbnail_link_url": "https://live.nicovideo.jp/watch/lv352004157?ref=header_notifybox",
                    "community_name": "創作者A",
                    "provider_type": "community",
                    "elapsed_time": 120,
                    "supporter_only": false
                  },
                  {
                    "id": "lv352004157",
                    "title": "重複項目",
                    "thumbnail_url": "https://img.nicoprofile.nimg.jp/usericon/100/1001.jpg",
                    "thumbnail_link_url": "https://live.nicovideo.jp/watch/lv352004157",
                    "community_name": "創作者A"
                  },
                  {
                    "id": "lv352004200",
                    "title": "限定生放送",
                    "thumbnail_url": "https://img.nicoprofile.nimg.jp/usericon/200/2002.jpg",
                    "thumbnail_link_url": "/watch/lv352004200",
                    "community_name": "公式チャンネル",
                    "provider_type": "channel",
                    "supporter_only": true
                  },
                  {
                    "title": "不正なリンク",
                    "thumbnail_link_url": "https://evil.example/watch/lv99999"
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val programs = parseFollowedOnAirLive(root)
        assertEquals(2, programs.size)
        assertEquals("lv352004157", programs[0].id)
        assertEquals("創作者A", programs[0].providerName)
        assertEquals("雑談配信", programs[0].title)
        assertEquals("https://img.nicoprofile.nimg.jp/usericon/100/1001.jpg", programs[0].providerIconUrl)
        assertTrue(programs[0].isOnAir)
        assertFalse(programs[0].isMemberOnly)

        assertEquals("lv352004200", programs[1].id)
        assertEquals("公式チャンネル", programs[1].providerName)
        assertTrue(programs[1].isMemberOnly)
    }

    @Test fun handlesEmptyOrNullNotifyboxContent() {
        val emptyRoot = Json.parseToJsonElement("""{"meta":{"status":200},"data":{"notifybox_content":[]}}""").jsonObject
        val nullRoot = Json.parseToJsonElement("""{"meta":{"status":200},"data":{"notifybox_content":null}}""").jsonObject
        assertTrue(parseFollowedOnAirLive(emptyRoot).isEmpty())
        assertTrue(parseFollowedOnAirLive(nullRoot).isEmpty())
    }

    @Test fun unauthorizedMetaStatusMarksRequiresLogin() {
        val root = Json.parseToJsonElement("""{"meta":{"status":401}}""").jsonObject
        val error = runCatching { parseFollowedOnAirLive(root) }.exceptionOrNull()
        assertTrue(error is LiveDiscoveryException)
        assertTrue((error as LiveDiscoveryException).requiresLogin)
    }

    @Test fun controllerIsolatesAccountsAndIgnoresLateCompletions() = runTest {
        val firstBatch = CompletableDeferred<List<LiveProgram>>()
        var cookie: String? = "user_session_1_aaa"
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> =
                if (sessionCookie == "user_session_1_aaa") firstBatch.await()
                else listOf(LiveProgram(id = "lv200", title = "Account2", providerName = "UP2", status = "ON_AIR"))
        }
        val controller = FollowedLiveController(this, source) { cookie }
        controller.accountChanged(revision = 1, hasSession = true)
        controller.refresh()
        runCurrent()
        assertTrue(controller.state.value.loading)

        // Switching accounts invalidates the pending response from revision 1.
        cookie = "user_session_2_bbb"
        controller.accountChanged(revision = 2, hasSession = true)
        firstBatch.complete(listOf(LiveProgram(id = "lv100", title = "Account1", providerName = "UP1", status = "ON_AIR")))
        advanceUntilIdle()
        assertTrue(controller.state.value.programs.isEmpty())
        assertEquals(2L, controller.state.value.accountRevision)

        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv200"), controller.state.value.programs.map { it.id })
        assertTrue(controller.state.value.loaded)
        assertFalse(controller.state.value.requiresLogin)
    }

    @Test fun controllerClearsProgramsOnUnauthorizedError() = runTest {
        var unauthorized = false
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> {
                if (unauthorized) throw LiveDiscoveryException("登录已失效", requiresLogin = true)
                return listOf(LiveProgram(id = "lv101", title = "Live", providerName = "UP", status = "ON_AIR"))
            }
        }
        val controller = FollowedLiveController(this, source) { "user_session_1_aaa" }
        controller.accountChanged(revision = 1, hasSession = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(1, controller.state.value.programs.size)

        unauthorized = true
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.programs.isEmpty())
        assertTrue(controller.state.value.requiresLogin)
    }
}
