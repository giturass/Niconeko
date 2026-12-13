package io.ericlee.niconeko.data.live

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
                    "userId": "99999",
                    "userName": "管理ユーザー",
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

    @Test fun parsesCreatorOnAirLiveForUserAndChannelAndIgnoresEndedPrograms() {
        val userCreator = Creator("132489282", "ユーザー配信", type = CreatorType.User)
        val userRoot = Json.parseToJsonElement(
            """
            {
              "meta": { "status": 200 },
              "data": {
                "programsList": [
                  {
                    "id": { "value": "lv352009999" },
                    "program": {
                      "title": "次の予約枠",
                      "provider": "COMMUNITY",
                      "schedule": { "status": "BEFORE_RELEASE" }
                    }
                  },
                  {
                    "id": { "value": "lv352004501" },
                    "program": {
                      "title": "今やってる雑談",
                      "provider": "COMMUNITY",
                      "schedule": { "status": "ON_AIR" }
                    },
                    "programProvider": {
                      "name": "配信者U",
                      "icons": { "uri150x150": "https://secure-dcdn.cdn.nimg.jp/nicoaccount/usericon/13248/132489282.jpg" }
                    },
                    "thumbnail": {
                      "listing": { "middle": "https://nicolive.cdn.nimg.jp/live/simg/img/u_mid.jpg" }
                    },
                    "statistics": {
                      "viewers": { "value": 420 },
                      "comments": { "value": 95 }
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val userProgram = parseCreatorOnAirLive(userRoot, userCreator)
        assertNotNull(userProgram)
        assertEquals("lv352004501", userProgram!!.id)
        assertEquals("配信者U", userProgram.providerName)
        assertEquals("https://secure-dcdn.cdn.nimg.jp/nicoaccount/usericon/13248/132489282.jpg", userProgram.providerIconUrl)
        assertEquals("https://nicolive.cdn.nimg.jp/live/simg/img/u_mid.jpg", userProgram.thumbnailUrl)
        assertEquals(CreatorType.User, userProgram.creator?.type)
        assertEquals("132489282", userProgram.creator?.id)
        assertEquals(420L, userProgram.viewerCount)
        assertEquals(95L, userProgram.commentCount)

        val channelCreator = Creator("2648319", "仮チャンネル", type = CreatorType.Channel)
        val channelRoot = Json.parseToJsonElement(
            """
            {
              "meta": { "status": 200 },
              "data": {
                "programsList": [
                  {
                    "id": { "value": "lv352004602" },
                    "program": {
                      "title": "チャンネル公式放送",
                      "provider": "CHANNEL",
                      "schedule": { "status": "ON_AIR" }
                    },
                    "socialGroup": {
                      "socialGroupId": "ch2648319",
                      "name": "公式チャンネル名",
                      "thumbnail": "https://secure-dcdn.cdn.nimg.jp/comch/channel-icon/ch2648319.jpg"
                    },
                    "thumbnail": {
                      "listing": { "xlarge": { "value": "https://nicolive.cdn.nimg.jp/live/simg/img/ch_xl.jpg" } }
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val channelProgram = parseCreatorOnAirLive(channelRoot, channelCreator)
        assertNotNull(channelProgram)
        assertEquals("lv352004602", channelProgram!!.id)
        assertEquals("公式チャンネル名", channelProgram.providerName)
        assertEquals("https://secure-dcdn.cdn.nimg.jp/comch/channel-icon/ch2648319.jpg", channelProgram.providerIconUrl)
        assertEquals("https://nicolive.cdn.nimg.jp/live/simg/img/ch_xl.jpg", channelProgram.thumbnailUrl)
        assertEquals(CreatorType.Channel, channelProgram.creator?.type)
        assertEquals("2648319", channelProgram.creator?.id)

        val endedRoot = Json.parseToJsonElement(
            """
            {
              "meta": { "status": 200 },
              "data": {
                "programsList": [
                  {
                    "id": { "value": "lv352004700" },
                    "program": {
                      "title": "終わった枠",
                      "provider": "COMMUNITY",
                      "schedule": { "status": "ENDED" }
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject
        assertNull(parseCreatorOnAirLive(endedRoot, userCreator))
    }

    @Test fun creatorOnAirSendsOfficialProviderParametersForUsersAndChannels() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"meta":{"status":200},"data":{"programsList":[]}}""",
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    """{"meta":{"status":200},"data":{"programsList":[]}}""",
                ),
            )
            val repo = FollowedLiveRepository(
                client = OkHttpClient(),
                endpoint = server.url("/api/programs/following"),
                creatorHistoryEndpoint = server.url("/front/api/v2/user-broadcast-history"),
            )

            assertNull(repo.creatorOnAir(Creator("132489282", "U", type = CreatorType.User)))
            assertNull(repo.creatorOnAir(Creator("2648319", "C", type = CreatorType.Channel)))

            val userReq = server.takeRequest()
            assertEquals("132489282", userReq.requestUrl?.queryParameter("providerId"))
            assertEquals("user", userReq.requestUrl?.queryParameter("providerType"))
            assertEquals("no-cache", userReq.getHeader("Cache-Control"))

            val channelReq = server.takeRequest()
            assertEquals("ch2648319", channelReq.requestUrl?.queryParameter("providerId"))
            assertEquals("channel", channelReq.requestUrl?.queryParameter("providerType"))
        }
    }

    @Test fun newlyFollowedLiveCreatorAppearsImmediatelyBeforeFollowingEndpointPropagates() = runTest {
        var now = 1_000L
        val creatorNew = Creator(id = "777", name = "New Live UP", type = CreatorType.User)
        val creatorExisting = Creator(id = "888", name = "Existing UP", type = CreatorType.User)
        val liveNew = LiveProgram(id = "lv777", title = "Fresh Live", providerName = "New Live UP", status = "ON_AIR", creator = creatorNew)
        val liveExisting = LiveProgram(id = "lv888", title = "Existing Live", providerName = "Existing UP", status = "ON_AIR", creator = creatorExisting)
        var serverSynced = false
        var probeCalls = 0
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> =
                if (serverSynced) listOf(liveExisting, liveNew) else listOf(liveExisting)

            override suspend fun creatorOnAir(creator: Creator): LiveProgram? {
                probeCalls += 1
                return if (creator.key == creatorNew.key) liveNew else null
            }
        }
        val controller = FollowedLiveController(this, source, { "user_session_1_aaa" }, clock = { now })
        controller.accountChanged(revision = 1, hasSession = true)

        // User follows a creator who is currently broadcasting and opens Activity immediately.
        controller.onFollowChanged(creatorNew, following = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv777", "lv888"), controller.state.value.programs.map { it.id })
        assertEquals(1, probeCalls)

        // Once the following endpoint catches up, no duplicate is emitted and probing stops.
        serverSynced = true
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv888", "lv777"), controller.state.value.programs.map { it.id })
        assertEquals(2, probeCalls)

        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv888", "lv777"), controller.state.value.programs.map { it.id })
        assertEquals(2, probeCalls)
    }

    @Test fun unfollowingOrEndingNewlyFollowedCreatorRemovesItAndProbeFailureDegradesGracefully() = runTest {
        val creatorNew = Creator(id = "777", name = "New Live UP", type = CreatorType.User)
        val creatorBroken = Creator(id = "999", name = "Timeout UP", type = CreatorType.Channel)
        val liveNew = LiveProgram(id = "lv777", title = "Fresh Live", providerName = "New Live UP", status = "ON_AIR", creator = creatorNew)
        val liveExisting = LiveProgram(id = "lv888", title = "Existing Live", providerName = "Existing UP", status = "ON_AIR")
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> = listOf(liveExisting)
            override suspend fun creatorOnAir(creator: Creator): LiveProgram? = when (creator.key) {
                creatorNew.key -> liveNew
                creatorBroken.key -> throw LiveDiscoveryException("timeout")
                else -> null
            }
        }
        val controller = FollowedLiveController(this, source, { "user_session_1_aaa" }, clock = { 1_000L })
        controller.accountChanged(revision = 1, hasSession = true)
        controller.onFollowChanged(creatorNew, following = true)
        controller.onFollowChanged(creatorBroken, following = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv777", "lv888"), controller.state.value.programs.map { it.id })

        // Ending the newly followed broadcast removes it immediately and keeps it suppressed.
        controller.onProgramEnded("lv777")
        assertEquals(listOf("lv888"), controller.state.value.programs.map { it.id })
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv888"), controller.state.value.programs.map { it.id })

        // Switching accounts clears pending follow probes so they never leak across accounts.
        controller.accountChanged(revision = 2, hasSession = true)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(listOf("lv888"), controller.state.value.programs.map { it.id })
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
