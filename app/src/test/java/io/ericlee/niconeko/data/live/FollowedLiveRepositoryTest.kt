package io.ericlee.niconeko.data.live

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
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
    @Test fun parsesFollowingProgramsFiltersNonOnAirAndPopulatesCreators() {
        val root = Json.parseToJsonElement(
            """
            {
              "onair": {
                "total": 4,
                "items": [
                  {
                    "id": "lv352004157",
                    "title": "雑談配信",
                    "userId": "1001",
                    "userName": "創作者A",
                    "ownerIconUrl": "http://img.nicoprofile.nimg.jp/usericon/100/1001.jpg",
                    "listingThumbnail": {
                      "middle": "https://nicolive.cdn.nimg.jp/live/simg/img/thumb1.jpg"
                    },
                    "providerType": "community",
                    "status": "ON_AIR",
                    "isMemberOnly": false,
                    "isPayProgram": false,
                    "statistics": { "watchCount": 320, "commentCount": 88 }
                  },
                  {
                    "id": "lv352004157",
                    "title": "重複項目",
                    "userId": "1001",
                    "userName": "創作者A",
                    "status": "ON_AIR"
                  },
                  {
                    "id": "lv352004200",
                    "title": "限定生放送",
                    "providerType": "channel",
                    "status": "ON_AIR",
                    "isMemberOnly": true,
                    "isPayProgram": true,
                    "socialGroup": {
                      "id": "ch2648319",
                      "name": "公式チャンネル",
                      "thumbnailUrl": "https://secure-dcdn.cdn.nimg.jp/comch/channel-icon/ch2648319.jpg"
                    },
                    "statistics": { "watchCount": 1200, "commentCount": 540 }
                  },
                  {
                    "id": "lv352004300",
                    "title": "終了した放送",
                    "userId": "3003",
                    "userName": "終了済み配信者",
                    "status": "ENDED"
                  },
                  {
                    "id": "lv352004400",
                    "title": "放送予定",
                    "userId": "4004",
                    "userName": "予約枠",
                    "status": "BEFORE_RELEASE"
                  },
                  {
                    "id": "invalid_id",
                    "title": "不正なID",
                    "status": "ON_AIR"
                  }
                ]
              },
              "comingsoon": { "total": 0, "items": [] },
              "past": { "total": 0, "items": [] }
            }
            """.trimIndent(),
        ).jsonObject

        val programs = parseFollowedOnAirLive(root)
        assertEquals(2, programs.size)

        val userProgram = programs[0]
        assertEquals("lv352004157", userProgram.id)
        assertEquals("創作者A", userProgram.providerName)
        assertEquals("雑談配信", userProgram.title)
        assertEquals("https://img.nicoprofile.nimg.jp/usericon/100/1001.jpg", userProgram.providerIconUrl)
        assertEquals("https://nicolive.cdn.nimg.jp/live/simg/img/thumb1.jpg", userProgram.thumbnailUrl)
        assertEquals(Creator("1001", "創作者A", "https://img.nicoprofile.nimg.jp/usericon/100/1001.jpg", CreatorType.User), userProgram.creator)
        assertEquals(320L, userProgram.viewerCount)
        assertEquals(88L, userProgram.commentCount)
        assertTrue(userProgram.isOnAir)
        assertFalse(userProgram.isMemberOnly)
        assertFalse(userProgram.isPaid)

        val channelProgram = programs[1]
        assertEquals("lv352004200", channelProgram.id)
        assertEquals("公式チャンネル", channelProgram.providerName)
        assertEquals(
            Creator("2648319", "公式チャンネル", "https://secure-dcdn.cdn.nimg.jp/comch/channel-icon/ch2648319.jpg", CreatorType.Channel),
            channelProgram.creator,
        )
        assertTrue(channelProgram.isMemberOnly)
        assertTrue(channelProgram.isPaid)
    }

    @Test fun handlesEmptyOrNullOnAirItems() {
        val emptyRoot = Json.parseToJsonElement("""{"onair":{"total":0,"items":[]}}""").jsonObject
        val nullRoot = Json.parseToJsonElement("""{"onair":{"total":0,"items":null}}""").jsonObject
        assertTrue(parseFollowedOnAirLive(emptyRoot).isEmpty())
        assertTrue(parseFollowedOnAirLive(nullRoot).isEmpty())
    }

    @Test fun unauthorizedReasonOrMetaMarksRequiresLogin() {
        val reasonRoot = Json.parseToJsonElement("""{"reason":"Unauthorized"}""").jsonObject
        val reasonError = runCatching { parseFollowedOnAirLive(reasonRoot) }.exceptionOrNull()
        assertTrue(reasonError is LiveDiscoveryException)
        assertTrue((reasonError as LiveDiscoveryException).requiresLogin)

        val metaRoot = Json.parseToJsonElement("""{"meta":{"status":401}}""").jsonObject
        val metaError = runCatching { parseFollowedOnAirLive(metaRoot) }.exceptionOrNull()
        assertTrue(metaError is LiveDiscoveryException)
        assertTrue((metaError as LiveDiscoveryException).requiresLogin)
    }

    @Test fun unfollowingRemovesCreatorImmediatelyAndSuppressesStaleResponseUntilRefollowOrExpiry() = runTest {
        var now = 1_000L
        val creatorA = Creator(id = "1001", name = "UP A", type = CreatorType.User)
        val creatorB = Creator(id = "2002", name = "UP B", type = CreatorType.User)
        val programA = LiveProgram(id = "lv1001", title = "Live A", providerName = "UP A", status = "ON_AIR", creator = creatorA)
        val programB = LiveProgram(id = "lv2002", title = "Live B", providerName = "UP B", status = "ON_AIR", creator = creatorB)
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> = listOf(programA, programB)
        }
        val controller = FollowedLiveController(this, source, { "user_session_1_aaa" }, clock = { now })
        controller.accountChanged(revision = 1, hasSession = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv1001", "lv2002"), controller.state.value.programs.map { it.id })

        // Unfollowing immediately removes creator A from the top strip.
        controller.onFollowChanged(creatorA, following = false)
        assertEquals(listOf("lv2002"), controller.state.value.programs.map { it.id })

        // Even if backend returns stale cached data during the grace window, creator A stays hidden.
        controller.reset()
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv2002"), controller.state.value.programs.map { it.id })

        // Re-following clears suppression immediately.
        controller.onFollowChanged(creatorA, following = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv1001", "lv2002"), controller.state.value.programs.map { it.id })

        // After unfollowing and advancing past the grace window, fresh backend truth applies again.
        controller.onFollowChanged(creatorA, following = false)
        assertEquals(listOf("lv2002"), controller.state.value.programs.map { it.id })
        now += 20_000L
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv1001", "lv2002"), controller.state.value.programs.map { it.id })
    }

    @Test fun endedProgramIsRemovedImmediatelyAndSuppressedDuringGraceWindow() = runTest {
        var now = 5_000L
        val programA = LiveProgram(id = "lv3001", title = "Ending Soon", providerName = "UP A", status = "ON_AIR")
        val programB = LiveProgram(id = "lv3002", title = "Still Live", providerName = "UP B", status = "ON_AIR")
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> = listOf(programA, programB)
        }
        val controller = FollowedLiveController(this, source, { "user_session_1_aaa" }, clock = { now })
        controller.accountChanged(revision = 1, hasSession = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv3001", "lv3002"), controller.state.value.programs.map { it.id })

        controller.onProgramEnded("lv3001")
        assertEquals(listOf("lv3002"), controller.state.value.programs.map { it.id })

        // Stale server response within the grace window does not bring the ended broadcast back.
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv3002"), controller.state.value.programs.map { it.id })

        // Switching accounts clears suppression.
        controller.accountChanged(revision = 2, hasSession = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv3001", "lv3002"), controller.state.value.programs.map { it.id })
    }

    @Test fun controllerIsolatesAccountsAndIgnoresLateCompletions() = runTest {
        val firstBatch = CompletableDeferred<List<LiveProgram>>()
        var cookie: String? = "user_session_1_aaa"
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> =
                if (sessionCookie == "user_session_1_aaa") firstBatch.await()
                else listOf(LiveProgram(id = "lv200", title = "Account2", providerName = "UP2", status = "ON_AIR"))
        }
        val controller = FollowedLiveController(this, source, { cookie }, clock = { 0L })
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
        val controller = FollowedLiveController(this, source, { "user_session_1_aaa" }, clock = { 0L })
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
