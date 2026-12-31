package io.ericlee.niconeko.data.actions

import io.ericlee.niconeko.data.Video
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class VideoActionRepositoryTest {
    @Test fun `numeric channel like status accepts the canonical watch identity`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(watch(true).replace("\"sm9\"", "\"so45005125\"")
                .replace("\"viewer\":{\"id\":4}", "\"client\":{\"watchId\":\"so45005125\"},\"viewer\":{\"id\":4}")))
            assertTrue(source(server).statusLike("1747756024"))
            assertEquals("/api/watch/v3/1747756024", server.takeRequest().requestUrl!!.encodedPath)
        }
    }

    @Test fun `numeric channel like writes use canonical id and retain the captured account`() = runBlocking {
        MockWebServer().use { server ->
            val captured = AtomicInteger()
            val repository = source(server) { captured.incrementAndGet(); "user_session_verified" }
            server.enqueue(json(watch(false).replace("\"sm9\"", "\"so45005125\"")
                .replace("\"viewer\":{\"id\":4}", "\"client\":{\"watchId\":\"so45005125\"},\"viewer\":{\"id\":4}")))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            assertTrue(repository.setLike("1747756024", true))
            server.takeRequest()
            val write = server.takeRequest()
            assertEquals("POST", write.method)
            assertEquals("so45005125", write.requestUrl!!.queryParameter("videoId"))
            assertEquals(1, captured.get())
        }
    }

    @Test fun `unconfirmed numeric alias never submits a like write`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(watch(false).replace("\"sm9\"", "\"so45005125\"")))
            assertTrue(runCatching { source(server).setLike("1747756024", true) }.exceptionOrNull() is VideoActionException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `load state uses authenticated watch like and actual complete lists with one captured identity`() = runBlocking {
        MockWebServer().use { server ->
            val sessions = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/api/watch/v3/sm9" -> json(watch(true))
                    "/v1/users/me/mylists" -> json(lists())
                    "/v1/users/me/watch-later" -> json(page("watchLater", "sm9", "7", total = 1))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val source = source(server) { sessions.incrementAndGet(); "user_session_verified" }
            assertEquals(VideoRemoteState(true, true, false), source.loadState("sm9"))
            assertEquals(1, sessions.get())
            assertEquals(3, server.requestCount)
            repeat(3) {
                val request = server.takeRequest()
                assertNull(request.getHeader("Cookie"))
                assertEquals("6", request.getHeader("X-Frontend-Id"))
                if (request.path!!.startsWith("/api/watch/")) {
                    assertEquals("*/*", request.getHeader("Accept"))
                    assertNotNull(request.requestUrl?.queryParameter("actionTrackId"))
                }
            }
        }
    }

    @Test fun `like and unlike send correct methods query and no insecure credential`() = runBlocking {
        MockWebServer().use { server ->
            val source = source(server)
            for (desired in listOf(true, false)) {
                server.enqueue(json("""{"meta":{"status":200},"data":{"thanksMessage":"谢谢"}}"""))
                assertEquals(desired, source.setLike("sm9", desired))
                val request = server.takeRequest()
                assertEquals(if (desired) "POST" else "DELETE", request.method)
                assertEquals("/v1/users/me/likes/items?videoId=sm9", request.path)
                assertEquals("https://www.nicovideo.jp/watch/sm9", request.getHeader("X-Request-With"))
                assertEquals(0L, request.bodySize)
                assertNull(request.getHeader("Cookie"))
            }
        }
    }

    @Test fun `watch later add uses form and delete uses every actual item id across pages`() = runBlocking {
        MockWebServer().use { server ->
            val sessions = AtomicInteger()
            val source = source(server) { sessions.incrementAndGet(); "user_session_verified" }
            server.enqueue(json("""{"meta":{"status":201}}"""))
            assertTrue(source.setWatchLater("sm9", true))
            val add = server.takeRequest()
            assertEquals("POST", add.method)
            assertEquals("/v1/users/me/watch-later", add.path)
            assertEquals("watchId=sm9&memo=", add.body.readUtf8())
            assertTrue(add.getHeader("Content-Type")!!.startsWith("application/x-www-form-urlencoded"))
            server.enqueue(json(page("watchLater", "sm9", "7", total = 2, next = true)))
            server.enqueue(json(page("watchLater", "sm9", "8", total = 2)))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            assertFalse(source.setWatchLater("sm9", false))
            assertEquals("1", server.takeRequest().requestUrl?.queryParameter("page"))
            assertEquals("2", server.takeRequest().requestUrl?.queryParameter("page"))
            val remove = server.takeRequest()
            assertEquals("DELETE", remove.method)
            assertEquals("7,8", remove.requestUrl?.queryParameter("itemIds"))
            assertEquals(2, sessions.get())
        }
    }

    @Test fun `favorite lists preserve memberships across multiple fully read collections`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(lists("1", "2")))
            server.enqueue(json(page("mylist", "sm9", "41", total = 2, next = true)))
            server.enqueue(json(page("mylist", "sm10", "42", total = 2)))
            server.enqueue(json(page("mylist", "sm10", "43", total = 1)))
            val result = source(server).favoriteLists("sm9")
            assertEquals(listOf("1", "2"), result.lists.map { it.id })
            assertEquals(setOf("1"), result.memberships)
            assertEquals("/v1/users/me/mylists?sampleItemCount=0", server.takeRequest().path)
            assertEquals("/v1/users/me/mylists/1", server.takeRequest().requestUrl?.encodedPath)
            assertEquals("2", server.takeRequest().requestUrl?.queryParameter("page"))
            assertEquals("/v1/users/me/mylists/2", server.takeRequest().requestUrl?.encodedPath)
        }
    }

    @Test fun `favorite add and remove keep watch id distinct from service item id`() = runBlocking {
        MockWebServer().use { server ->
            val source = source(server)
            server.enqueue(json("""{"meta":{"status":201}}"""))
            assertTrue(source.setFavorite("sm9", "1", true))
            val add = server.takeRequest()
            assertEquals("POST", add.method)
            assertEquals("/v1/users/me/mylists/1/items?itemId=sm9", add.path)
            server.enqueue(json(page("mylist", "sm9", "456", total = 1)))
            server.enqueue(MockResponse().setResponseCode(204))
            assertFalse(source.setFavorite("sm9", "1", false))
            server.takeRequest()
            val remove = server.takeRequest()
            assertEquals("DELETE", remove.method)
            assertEquals("/v1/users/me/mylists/1/items?itemIds=456", remove.path)
        }
    }

    @Test fun `confirmed empty list is idempotent removal without a write`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(page("watchLater")))
            assertFalse(source(server).setWatchLater("sm9", false))
            assertEquals(1, server.requestCount)
            assertEquals("GET", server.takeRequest().method)
        }
    }

    @Test fun `independent like status does not request possibly unavailable account libraries`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(watch(false)))
            assertFalse(source(server).statusLike("sm9"))
            assertEquals(1, server.requestCount)
            assertEquals("/api/watch/v3/sm9", server.takeRequest().requestUrl?.encodedPath)
        }
    }

    @Test fun `visible match proves watch later presence despite invisible rows but absence stays unknown`() = runBlocking {
        MockWebServer().use { server ->
            val source = source(server)
            server.enqueue(json(page("watchLater", "sm9", "7", total = 2, invisible = true)))
            assertTrue(source.statusWatchLater("sm9"))
            server.enqueue(json(page("watchLater", total = 1, invisible = true)))
            assertTrue(runCatching { source.statusWatchLater("sm9") }.exceptionOrNull() is VideoActionException)
        }
    }

    @Test fun `favorite presence remains known when another collection cannot prove absence`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(lists("1", "2")))
            server.enqueue(json(page("mylist", total = 1, invisible = true)))
            server.enqueue(json(page("mylist", "sm9", "8", total = 1)))
            assertTrue(source(server).statusFavorite("sm9"))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun `deleting visible watch later item rechecks hidden list without claiming complete removal`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(page("watchLater", "sm9", "7", total = 2, invisible = true)))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(json(page("watchLater", total = 1, invisible = true)))
            assertTrue(runCatching { source(server).setWatchLater("sm9", false) }.exceptionOrNull() is VideoActionException)
            assertEquals("GET", server.takeRequest().method)
            val write = server.takeRequest()
            assertEquals("DELETE", write.method)
            assertEquals("7", write.requestUrl?.queryParameter("itemIds"))
            assertEquals("GET", server.takeRequest().method)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun `hidden favorite removal returns a still visible official membership when recheck finds it`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(page("mylist", "sm9", "7", total = 2, invisible = true)))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(json(page("mylist", "sm9", "9", total = 1)))
            assertTrue(source(server).setFavorite("sm9", "1", false))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun `create favorite list is private form and confirms returned id in official directory`() = runBlocking {
        MockWebServer().use { server ->
            val source = source(server)
            server.enqueue(json(lists()))
            server.enqueue(json("""{"meta":{"status":201},"data":{"mylistId":17}}"""))
            server.enqueue(json(createdLists("17")))
            assertEquals(FavoriteList("17", "音乐"), source.createFavoriteList(" 音乐 "))
            assertEquals("GET", server.takeRequest().method)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v1/users/me/mylists", request.path)
            val form = request.body.readUtf8()
            assertTrue(form.contains("isPublic=false"))
            assertTrue(form.contains("defaultSortKey=addedAt"))
            assertTrue(form.contains("defaultSortOrder=desc"))
            assertEquals("GET", server.takeRequest().method)
            assertTrue(runCatching { source.createFavoriteList(" ") }.isFailure)
            assertTrue(runCatching { source.createFavoriteList("字".repeat(101)) }.isFailure)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun `successful creation without recognized id confirms unique new private list with one identity`() = runBlocking {
        val acknowledgments = listOf(json("""{"meta":{"status":201}}"""),
            json("""{"meta":{"status":201},"data":{}}"""),
            json("""{"meta":{"status":201},"data":{"id":17}}"""),
            MockResponse().setResponseCode(204))
        for (acknowledgment in acknowledgments) MockWebServer().use { server ->
            val identities = AtomicInteger()
            server.enqueue(json(createdLists("1")))
            server.enqueue(acknowledgment)
            server.enqueue(json(createdLists("1", "17")))
            val repository = source(server) { identities.incrementAndGet(); "user_session_verified" }
            assertEquals(FavoriteList("17", "音乐"), repository.createFavoriteList("音乐"))
            assertEquals(1, identities.get())
            assertEquals(listOf("GET", "POST", "GET"), List(3) { server.takeRequest().method })
        }
    }

    @Test fun `string id and returned list object are confirmed using real directory metadata`() = runBlocking {
        val data = listOf("""{"mylistId":"17"}""",
            """{"mylist":{"id":17,"name":"音乐","isPublic":false,"itemsCount":99}}""")
        for (value in data) MockWebServer().use { server ->
            server.enqueue(json(lists()))
            server.enqueue(json("""{"meta":{"status":201},"data":$value}"""))
            server.enqueue(json(createdLists("17")))
            assertEquals(FavoriteList("17", "音乐"), source(server).createFavoriteList("音乐"))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun `delayed created directory is automatically reread without replaying post`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(lists()))
            server.enqueue(json("""{"meta":{"status":201}}"""))
            server.enqueue(json(lists()))
            server.enqueue(json(createdLists("17")))
            assertEquals(FavoriteList("17", "音乐"), source(server).createFavoriteList("音乐"))
            assertEquals(listOf("GET", "POST", "GET", "GET"), List(4) { server.takeRequest().method })
        }
    }

    @Test fun `creation cannot reuse existing same name or accept ambiguous public or unrelated new lists`() = runBlocking {
        val catalogs = listOf(createdLists("1"), createdLists("1", "17", "18"),
            createdLists("1", "17").replace("\"isPublic\":false", "\"isPublic\":true"),
            createdLists("1", "17").replace("音乐", "其他"))
        for (catalog in catalogs) MockWebServer().use { server ->
            server.enqueue(json(createdLists("1")))
            server.enqueue(json("""{"meta":{"status":201}}"""))
            repeat(3) { server.enqueue(json(catalog)) }
            assertTrue(runCatching { source(server).createFavoriteList("音乐") }.exceptionOrNull() is VideoActionException)
            val methods = List(server.requestCount) { server.takeRequest().method }
            assertEquals(1, methods.count { it == "POST" })
            assertTrue(methods.size in 3..5)
        }
    }

    @Test fun `recognized creation id must match a new private list and rereads are bounded`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(lists()))
            server.enqueue(json("""{"meta":{"status":201},"data":{"mylistId":17}}"""))
            repeat(3) { server.enqueue(json(createdLists("18"))) }
            assertTrue(runCatching { source(server).createFavoriteList("音乐") }.exceptionOrNull() is VideoActionException)
            assertEquals(listOf("GET", "POST", "GET", "GET", "GET"), List(5) { server.takeRequest().method })
        }
    }

    @Test fun `creation rejects failed acknowledgment without readback or mutation replay`() = runBlocking {
        val failures = listOf(json("{}"), json("""{"meta":{"status":200,"errorCode":"FAILED"}}"""),
            MockResponse().setResponseCode(401), MockResponse().setResponseCode(403),
            MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
            MockResponse().setResponseCode(307).setHeader("Location", "/unexpected"))
        for (failure in failures) MockWebServer().use { server ->
            server.enqueue(json(lists()))
            server.enqueue(failure)
            assertTrue(runCatching { source(server).createFavoriteList("音乐") }.exceptionOrNull() is VideoActionException)
            assertEquals(listOf("GET", "POST"), List(2) { server.takeRequest().method })
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun `creation does not write without valid baseline or succeed after failed directory confirmation`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("{}"))
            assertTrue(runCatching { source(server).createFavoriteList("音乐") }.isFailure)
            assertEquals(1, server.requestCount)
            assertEquals("GET", server.takeRequest().method)
            server.enqueue(json(lists()))
            server.enqueue(json("""{"meta":{"status":201}}"""))
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(runCatching { source(server).createFavoriteList("音乐") }.isFailure)
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun `successful creation updates favorite picker automatically with real repository`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(lists()))
            server.enqueue(json(lists()))
            server.enqueue(json("""{"meta":{"status":201}}"""))
            server.enqueue(json(createdLists("17")))
            server.enqueue(json(createdLists("17")))
            server.enqueue(json(page("mylist")))
            var changed = 0
            val controller = VideoActionController(this, source(server)) { changed++ }
            controller.accountChanged(1, true)
            controller.openFavorites(Video("sm9", "视频", ""))
            withTimeout(5000) { controller.favoriteDialog.first { it != null && !it.loading } }
            controller.createFavoriteList(" 音乐 ")
            val state = withTimeout(5000) { controller.favoriteDialog.first { it != null && !it.updating } }!!
            assertEquals(listOf(FavoriteList("17", "音乐")), state.lists)
            assertNull(state.error)
            assertTrue(state.memberships.isEmpty())
            assertEquals(1, changed)
            assertEquals(listOf("GET", "GET", "POST", "GET", "GET", "GET"),
                List(6) { server.takeRequest().method })
        }
    }

    @Test fun `canceling creation baseline or post cancels physical call without dependent requests`() = runBlocking {
        for (cancelPost in listOf(false, true)) MockWebServer().use { server ->
            if (cancelPost) server.enqueue(json(lists()))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val repository = VideoActionRepository({ "user_session_verified" }, client, server.url("/"), server.url("/"))
            val job = launch(Dispatchers.IO) { repository.createFavoriteList("音乐") }
            val expected = if (cancelPost) 2 else 1
            repeat(expected) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            job.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(expected, server.requestCount)
        }
    }

    @Test fun `unknown guest or malformed liked state cannot silently become false`() = runBlocking {
        MockWebServer().use { server ->
            for (body in listOf(watch(false).replace("\"isLiked\":false", "\"isLiked\":\"false\""),
                watch(false).replace("\"viewer\":{\"id\":4}", "\"viewer\":null"), watch(false).replace("\"isLiked\":false", ""))) {
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest) = json(when (request.requestUrl?.encodedPath) {
                        "/api/watch/v3/sm9" -> body
                        "/v1/users/me/mylists" -> lists()
                        else -> page("watchLater")
                    })
                }
                assertTrue(runCatching { source(server).loadState("sm9") }.isFailure)
            }
        }
    }

    @Test fun `incomplete repeated changed invisible or malformed pages never produce false or delete`() = runBlocking {
        val cases = listOf(
            listOf(page("watchLater", total = 1)),
            listOf(page("watchLater", invisible = true)),
            listOf(page("watchLater", "sm9", "7", total = 2, next = true), page("watchLater", "sm9", "7", total = 2)),
            listOf(page("watchLater", "sm9", "7", total = 2, next = true), page("watchLater", "sm10", "8", total = 3)),
            listOf(page("watchLater", total = 2, next = true)),
            listOf(page("watchLater").replace("\"hasNext\":false", "\"hasNext\":\"false\"")),
        )
        for (responses in cases) MockWebServer().use { server ->
            responses.forEach { server.enqueue(json(it)) }
            assertTrue(runCatching { source(server).setWatchLater("sm9", false) }.isFailure)
            repeat(server.requestCount) { assertEquals("GET", server.takeRequest().method) }
        }
    }

    @Test fun `anonymous and malformed identifiers issue no network requests`() = runBlocking {
        MockWebServer().use { server ->
            val guest = source(server) { null }
            assertTrue((runCatching { guest.setLike("sm9", true) }.exceptionOrNull() as VideoActionException).requiresLogin)
            val source = source(server)
            for (id in listOf("../sm9", "sm0", "0", "", "https://nicovideo.jp/watch/sm9")) {
                assertTrue(runCatching { source.setLike(id, true) }.isFailure)
            }
            assertTrue(runCatching { source.setFavorite("sm9", "../1", true) }.isFailure)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `http and business failures remain errors and never expose response secrets`() = runBlocking {
        MockWebServer().use { server ->
            val source = source(server)
            for (status in listOf(401, 403, 404, 409, 429, 500)) {
                server.enqueue(MockResponse().setResponseCode(status).setBody("secret-cookie-marker"))
                val error = runCatching { source.setLike("sm9", true) }.exceptionOrNull() as VideoActionException
                assertEquals(status == 401, error.requiresLogin)
                assertFalse(error.toString().contains("secret-cookie-marker"))
            }
            server.enqueue(json("""{"meta":{"status":401,"errorCode":"UNAUTHORIZED"}}"""))
            assertTrue((runCatching { source.setLike("sm9", true) }.exceptionOrNull() as VideoActionException).requiresLogin)
            server.enqueue(json("""{"meta":{"status":200,"errorCode":"secret-error-marker"}}"""))
            val rejected = runCatching { source.setLike("sm9", true) }.exceptionOrNull() as VideoActionException
            assertFalse(rejected.toString().contains("secret-error-marker"))
            server.enqueue(json("""{"meta":{"status":200,"errorCode":"NEED_LOGIN"}}"""))
            assertTrue((runCatching { source.setLike("sm9", true) }.exceptionOrNull() as VideoActionException).requiresLogin)
            for (body in listOf("{}", "[]", "not json", """{"meta":{"status":"200"}}""")) {
                server.enqueue(json(body))
                assertTrue(runCatching { source.setLike("sm9", true) }.isFailure)
            }
        }
    }

    @Test fun `redirects and retry after zero never replay either mutation method`() = runBlocking {
        for (desired in listOf(true, false)) for (status in listOf(307, 503)) MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "0")
                .setHeader("Location", server.url("/unexpected")))
            server.enqueue(json("""{"meta":{"status":200}}"""))
            assertTrue(runCatching { source(server).setLike("sm9", desired) }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `canceling list lookup cancels physical call and never sends dependent delete`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val source = VideoActionRepository({ "user_session_verified" }, client, server.url("/"), server.url("/"))
            val job = launch(Dispatchers.IO) { source.setWatchLater("sm9", false) }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `whole favorite list deletion uses its own endpoint and confirms absence with one fixed account`() = runBlocking {
        MockWebServer().use { server ->
            val identities = AtomicInteger()
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(json(lists("2")))
            source(server) { identities.incrementAndGet(); "user_session_verified" }.deleteFavoriteList("1")
            val delete = server.takeRequest()
            assertEquals("DELETE", delete.method)
            assertEquals("/v1/users/me/mylists/1", delete.path)
            assertEquals(0L, delete.bodySize)
            assertEquals("https://www.nicovideo.jp", delete.getHeader("X-Request-With"))
            assertNull(delete.getHeader("Cookie"))
            assertEquals("GET", server.takeRequest().method)
            assertEquals(1, identities.get())
        }
    }

    @Test fun `empty 204 deletion requires a confirmed official directory and a remaining list is not success`() = runBlocking {
        MockWebServer().use { server ->
            val source = source(server)
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(json(lists()))
            source.deleteFavoriteList("1")
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(json(lists("1")))
            assertTrue(runCatching { source.deleteFavoriteList("1") }.exceptionOrNull() is VideoActionException)
            server.enqueue(json("""{"meta":{"status":200}}"""))
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(runCatching { source.deleteFavoriteList("1") }.exceptionOrNull() is VideoActionException)
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun `favorite list delete cannot accept malformed acknowledgment permission errors or replay redirects and retry after`() = runBlocking {
        val failures = listOf(json("{}"), json("""{"meta":{"status":200,"errorCode":"FAILED"}}"""),
            MockResponse().setResponseCode(401), MockResponse().setResponseCode(403),
            MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
            MockResponse().setResponseCode(307).setHeader("Location", "/unexpected"))
        for (response in failures) MockWebServer().use { server ->
            server.enqueue(response)
            server.enqueue(json("""{"meta":{"status":200}}"""))
            assertTrue(runCatching { source(server).deleteFavoriteList("1") }.exceptionOrNull() is VideoActionException)
            assertEquals(1, server.requestCount)
            assertEquals("DELETE", server.takeRequest().method)
        }
    }

    @Test fun `anonymous invalid or pseudo watch later collection cannot be deleted`() = runBlocking {
        MockWebServer().use { server ->
            assertTrue((runCatching { source(server) { null }.deleteFavoriteList("1") }.exceptionOrNull() as VideoActionException).requiresLogin)
            for (id in listOf("../1", "", "0", "watch-later", "deflist", "sm9")) {
                assertTrue(runCatching { source(server).deleteFavoriteList(id) }.isFailure)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `canceling whole collection deletion cancels its real call and does not query as if confirmed`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stopped = CountDownLatch(1)
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { stopped.countDown() }
            }).build()
            val source = VideoActionRepository({ "user_session_verified" }, client, server.url("/"), server.url("/"))
            val job = launch(Dispatchers.IO) { source.deleteFavoriteList("1") }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(stopped.await(5, TimeUnit.SECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `favorite presence stops on a match without reading the next page or list`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json(lists("1", "2")))
            server.enqueue(json(page("mylist", "sm9", total = 101, next = true)))
            val repository = source(server)
            assertTrue(repository.statusFavorite("sm9"))
            assertTrue(repository.statusFavorite("sm9"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun `complete favorite snapshot answers other videos and expires without crossing accounts`() = runBlocking {
        MockWebServer().use { server ->
            var clock = 1000L
            var session = "user_session_first"
            server.enqueue(json(lists("1")))
            server.enqueue(json(page("mylist", "sm9", total = 1)))
            val repository = VideoActionRepository({ session }, OkHttpClient(), server.url("/"), server.url("/"), now = { clock })
            assertTrue(repository.statusFavorite("sm9"))
            assertFalse(repository.statusFavorite("sm10"))
            assertEquals(2, server.requestCount)
            clock += 30_001
            server.enqueue(json(lists()))
            assertFalse(repository.statusFavorite("sm9"))
            assertEquals(3, server.requestCount)
            session = "user_session_second"
            server.enqueue(json(lists("1")))
            server.enqueue(json(page("mylist", "sm9", total = 1)))
            assertTrue(repository.statusFavorite("sm9"))
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun `favorite write invalidates a cached complete snapshot before requery`() = runBlocking {
        MockWebServer().use { server ->
            var present = true
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.method == "DELETE" -> { present = false; MockResponse().setResponseCode(204) }
                    request.requestUrl!!.encodedPath == "/v1/users/me/mylists" -> json(lists("1"))
                    else -> json(if (present) page("mylist", "sm9", total = 1) else page("mylist"))
                }
            }
            val repository = source(server)
            assertTrue(repository.statusFavorite("sm9"))
            assertFalse(repository.setFavorite("sm9", "1", false))
            assertFalse(repository.statusFavorite("sm9"))
            assertEquals(6, server.requestCount)
        }
    }

    private fun source(server: MockWebServer, session: () -> String? = { "user_session_verified" }) =
        VideoActionRepository(session, OkHttpClient(), server.url("/"), server.url("/"))
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun watch(liked: Boolean) = """{"meta":{"status":200},"data":{"viewer":{"id":4},"video":{"id":"sm9","viewer":{"like":{"isLiked":$liked}}}}}"""
    private fun lists(vararg ids: String) = """{"meta":{"status":200},"data":{"mylists":[${ids.joinToString(",") { """{"id":$it,"name":"列表 $it","isPublic":false,"itemsCount":2}""" }}]}}"""
    private fun createdLists(vararg ids: String) = """{"meta":{"status":200},"data":{"mylists":[${ids.joinToString(",") { """{"id":$it,"name":"音乐","isPublic":false,"itemsCount":0}""" }}]}}"""
    private fun page(container: String, watchId: String? = null, itemId: String = "7", total: Int = 0,
        next: Boolean = false, invisible: Boolean = false): String {
        val items = if (watchId == null) "" else """{"itemId":$itemId,"watchId":"$watchId"}"""
        val totalKey = if (container == "watchLater") "totalCount" else "totalItemCount"
        return """{"meta":{"status":200},"data":{"$container":{"items":[$items],"$totalKey":$total,"hasNext":$next,"hasInvisibleItems":$invisible}}}"""
    }
}
