package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class GuestPlaybackRepositoryTest {
    @Test fun closedPlaybackRejectsNewRequestsAndClearsCredentialsBeforeCleanupCompletes() = runBlocking {
        MockWebServer().use { server ->
            val repository = GuestPlaybackRepository(server.url("/"), server.url("/"), "user_session_test")
            val official = "https://www.nicovideo.jp/".toHttpUrl()
            assertEquals(1, repository.client.cookieJar.loadForRequest(official).size)
            repository.close()
            assertTrue(repository.client.cookieJar.loadForRequest(official).isEmpty())
            assertTrue(runCatching { repository.resolve("sm9") }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertEquals(0, server.requestCount)
            repository.awaitClosed()
            assertTrue(repository.client.dispatcher.executorService.isShutdown)
            assertEquals(0, repository.client.connectionPool.connectionCount())
        }
    }

    @Test fun closingDuringMetadataCancelsRequestAndNeverStartsAuthorization() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val repository = GuestPlaybackRepository(server.url("/"), server.url("/"))
            val request = async { runCatching { repository.resolve("sm9") } }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            }
            repository.close()
            repository.awaitClosed()
            assertTrue(request.await().isFailure)
            assertEquals(1, server.requestCount)
            assertTrue(repository.client.dispatcher.executorService.isShutdown)
        }
    }

    @Test fun authenticatedMetadataUsesV3AndTheSameSessionForAuthorization() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{
                "meta":{"status":200},"data":{
                    "client":{"watchTrackId":"member-track"},
                    "media":{"domand":{"accessRightKey":"member-key",
                        "videos":[{"id":"video-h264-1080p","height":1080,"isAvailable":true}],
                        "audios":[{"id":"audio-aac-128kbps","isAvailable":true}]}}
                }
            }"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{
                "meta":{"status":201},"data":{"contentUrl":"https://delivery.domand.nicovideo.jp/test/master.m3u8"}
            }"""))
            GuestPlaybackRepository(server.url("/"), server.url("/"), "user_session_test").use { repository ->
                assertEquals(listOf(1080), repository.resolve("sm9").heights)
                val metadata = server.takeRequest()
                assertTrue(metadata.path.orEmpty().startsWith("/api/watch/v3/sm9?"))
                assertEquals("*/*", metadata.getHeader("Accept"))
                val access = server.takeRequest()
                assertEquals("member-key", access.getHeader("X-Access-Right-Key"))
                assertEquals("/v1/watch/sm9/access-rights/hls?actionTrackId=member-track", access.path)
                // A test endpoint cannot receive a real Niconico-scoped session.
                assertNull(metadata.getHeader("Cookie"))
                assertNull(access.getHeader("Cookie"))
                val jar = repository.client.cookieJar
                listOf("https://www.nicovideo.jp/api/watch/v3/sm9", "https://nvapi.nicovideo.jp/v1/watch/sm9/access-rights/hls")
                    .forEach { assertEquals("user_session_test", jar.loadForRequest(it.toHttpUrl()).single().value) }
            }
        }
    }

    @Test fun rejectedSessionIsReportedWithoutFallingBackToGuest() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"meta":{"status":400,"errorCode":"UNAUTHORIZED"}}"""))
            GuestPlaybackRepository(server.url("/"), server.url("/"), "user_session_test").use { repository ->
                val failure = runCatching { repository.resolve("sm9") }.exceptionOrNull()
                assertTrue(failure is PlaybackUnavailable)
                assertTrue(failure?.message.orEmpty().contains("登录已失效"))
                assertFalse(failure?.message.orEmpty().contains("user_session_test"))
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun cancelledMetadataDoesNotStartAuthorization() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            GuestPlaybackRepository(server.url("/"), server.url("/"), "user_session_test").use { repository ->
                val job = launch { repository.resolve("sm9") }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                }
                job.cancelAndJoin()
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun resolvesGuestMetadataAndKeepsHlsSessionCookies() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{
                "meta":{"status":200},"data":{
                    "client":{"watchTrackId":"anonymous-track"},
                    "media":{"domand":{"accessRightKey":"anonymous-key",
                        "videos":[{"id":"video-h264-720p","height":720,"isAvailable":true}],
                        "audios":[{"id":"audio-aac-128kbps","isAvailable":true}]}},
                    "comment":{"nvComment":{"params":{"targets":[]}}}
                }
            }"""))
            server.enqueue(MockResponse().setResponseCode(201)
                .addHeader("Set-Cookie", "domand_bid=guest-session; Path=/; HttpOnly")
                .setBody("""{"meta":{"status":201},"data":{"contentUrl":"https://delivery.domand.nicovideo.jp/test/master.m3u8"}}"""))
            val repository = GuestPlaybackRepository(server.url("/"), server.url("/"))
            val source = repository.resolve("sm9")
            assertEquals(listOf(720), source.heights)
            assertNotNull(source.comments)
            val metadata = server.takeRequest()
            assertTrue(metadata.path.orEmpty().startsWith("/api/watch/v3_guest/sm9?actionTrackId="))
            assertEquals("6", metadata.getHeader("X-Frontend-Id"))
            assertEquals("*/*", metadata.getHeader("Accept"))
            val access = server.takeRequest()
            assertEquals("/v1/watch/sm9/access-rights/hls?actionTrackId=anonymous-track", access.path)
            assertEquals("POST", access.method)
            assertEquals("application/json", access.getHeader("Accept"))
            assertEquals("anonymous-key", access.getHeader("X-Access-Right-Key"))
            assertEquals("""{"outputs":[["video-h264-720p","audio-aac-128kbps"]]}""", access.body.readUtf8())
            assertEquals("guest-session", repository.client.cookieJar.loadForRequest(server.url("/video.m3u8")).single().value)
        }
    }

    @Test fun nonJson406ReportsMetadataStageWithoutSuggestingLogin() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(406)
                .addHeader("Content-Type", "text/html; charset=iso-8859-1")
                .setBody("<html><title>406 Not Acceptable</title></html>"))
            val repository = GuestPlaybackRepository(server.url("/"), server.url("/"))
            val failure = runCatching { repository.resolve("sm9") }.exceptionOrNull()
            assertTrue(failure is PlaybackUnavailable)
            assertTrue(failure?.message.orEmpty().contains("获取视频信息"))
            assertTrue(failure?.message.orEmpty().contains("HTTP 406"))
            assertFalse(failure?.message.orEmpty().contains("登录"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun selectsOnlyAvailableVideoAudioPairs() {
        val media = Json.parseToJsonElement("""{
            "videos":[{"id":"video-h264-720p","isAvailable":true},{"id":"video-h264-1080p","isAvailable":false}],
            "audios":[{"id":"audio-aac-128kbps","isAvailable":true},{"id":"audio-aac-64kbps","isAvailable":true}]
        }""").jsonObject
        val outputs = GuestPlaybackRepository.availableOutputs(media)
        assertEquals(2, outputs.size)
        assertFalse(outputs.toString().contains("1080p"))
        assertTrue(outputs.toString().contains("128kbps"))
    }

    @Test fun givesChineseGuestRestrictionInsteadOfProceeding() {
        val response = Json.parseToJsonElement("""{
            "meta":{"status":403,"errorCode":"FORBIDDEN"},"data":{"reasonCode":"CHANNEL_MEMBER_ONLY"}
        }""").jsonObject
        val failure = runCatching { GuestPlaybackRepository.checkStatus(response) }.exceptionOrNull()
        assertTrue(failure is PlaybackUnavailable)
        assertTrue(failure?.message.orEmpty().contains("会员"))
    }

    @Test fun acceptsCreatedHlsSession() {
        GuestPlaybackRepository.checkStatus(Json.parseToJsonElement("""{"meta":{"status":201}}""").jsonObject)
    }

    @Test fun accountCookieIsSecureScopedAndClearedWhenPlaybackEnds() {
        val jar = SessionCookies("user_session_test")
        val official = "https://delivery.domand.nicovideo.jp/hls/video.m3u8".toHttpUrl()
        assertEquals("user_session", jar.loadForRequest(official).single().name)
        listOf("http://www.nicovideo.jp/", "https://nicovideo.jp.attacker.test/", "https://index-translate.bilibili.com/", "https://attacker.test/")
            .forEach { assertTrue(jar.loadForRequest(it.toHttpUrl()).isEmpty()) }
        val guest = SessionCookies()
        assertTrue(guest.loadForRequest(official).isEmpty())
        jar.close()
        jar.saveFromResponse(official, listOf(Cookie.Builder().name("domand_bid").value("late-response")
            .domain("nicovideo.jp").path("/").secure().build()))
        assertTrue(jar.loadForRequest(official).isEmpty())
    }

    @Test fun loggedInRestrictionsDoNotClaimTheViewerIsAGuest() {
        for (reason in listOf("CHANNEL_MEMBER_ONLY", "PPV_VIDEO", "PREMIUM_ONLY", "HARMFUL_VIDEO")) {
            val response = Json.parseToJsonElement("""{"meta":{"status":403},"data":{"reasonCode":"$reason"}}""").jsonObject
            val message = runCatching { GuestPlaybackRepository.checkStatus(response, authenticated = true) }
                .exceptionOrNull()?.message.orEmpty()
            assertTrue(message.isNotBlank())
            assertFalse(message.contains("访客"))
        }
    }

    @Test fun sessionCookiesHonorDomainSecureAndReplacement() {
        val jar = SessionCookies()
        val api = "https://nvapi.nicovideo.jp/".toHttpUrl()
        val cdn = "https://delivery.domand.nicovideo.jp/hls/video.m3u8".toHttpUrl()
        jar.saveFromResponse(api, listOf(Cookie.Builder().name("domand_bid").value("first")
            .domain("nicovideo.jp").path("/").secure().build()))
        assertEquals("first", jar.loadForRequest(cdn).single().value)
        assertTrue(jar.loadForRequest("https://nicovideo.jp.attacker.test/".toHttpUrl()).isEmpty())
        assertTrue(jar.loadForRequest("http://delivery.domand.nicovideo.jp/".toHttpUrl()).isEmpty())
        jar.saveFromResponse(api, listOf(Cookie.Builder().name("domand_bid").value("second")
            .domain("nicovideo.jp").path("/").secure().build()))
        assertEquals("second", jar.loadForRequest(cdn).single().value)
        jar.saveFromResponse(api, listOf(Cookie.Builder().name("domand_bid").value("")
            .domain("nicovideo.jp").path("/").expiresAt(1).build()))
        assertTrue(jar.loadForRequest(cdn).isEmpty())
    }

    @Test fun malformedContentUrlFailsWithPlaybackUnavailable() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{
                "meta":{"status":200},"data":{
                    "client":{"watchTrackId":"guest-track"},
                    "media":{"domand":{"accessRightKey":"guest-key",
                        "videos":[{"id":"video-h264-720p","height":720,"isAvailable":true}],
                        "audios":[{"id":"audio-aac-128kbps","isAvailable":true}]}}
                }
            }"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{
                "meta":{"status":201},"data":{"contentUrl":"not a valid url"}
            }"""))
            val repository = GuestPlaybackRepository(server.url("/"), server.url("/"))
            try {
                val failure = runCatching { repository.resolve("sm9") }.exceptionOrNull()
                assertTrue(failure is PlaybackUnavailable)
                assertTrue(failure?.message.orEmpty().contains("不受支持的地址"))
            } finally {
                repository.close()
                repository.awaitClosed()
            }
        }
    }

    @Test fun resolvesWatchMetadataForDirectOpenAndReplacesShortDescription() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{
                "meta":{"status":200},"data":{
                    "client":{"watchTrackId":"watch-track"},
                    "video":{
                        "title":"新・豪血寺一族 -煩悩解放 - レッツゴー！陰陽師",
                        "description":"完整简介 <a href=\"https://www.nicovideo.jp/watch/sm9\">sm9</a> 01:23",
                        "count":{"view":25000000,"comment":5000000,"mylist":180000,"like":95000},
                        "duration":319,
                        "thumbnail":{"url":"http://nicovideo.cdn.nimg.jp/thumbnails/9/9","largeUrl":"http://nicovideo.cdn.nimg.jp/thumbnails/9/9.L"},
                        "registeredAt":"2007-03-06T00:33:00+09:00"
                    },
                    "tag":{"items":[{"name":"音楽"},{"name":"陰陽師"},{"name":"音楽"}]},
                    "owner":{"id":4,"nickname":"中の人","iconUrl":"http://secure-dcdn.cdn.nimg.jp/nicoaccount/usericon/defaults/blank.jpg"},
                    "media":{"domand":{"accessRightKey":"guest-key",
                        "videos":[{"id":"video-h264-720p","height":720,"isAvailable":true}],
                        "audios":[{"id":"audio-aac-128kbps","isAvailable":true}]}}
                }
            }"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{
                "meta":{"status":201},"data":{"contentUrl":"https://delivery.domand.nicovideo.jp/secret-token/master.m3u8"}
            }"""))
            GuestPlaybackRepository(server.url("/"), server.url("/")).use { repository ->
                val source = repository.resolve("sm9")
                assertFalse(source.toString().contains("secret-token"))
                assertEquals("新・豪血寺一族 -煩悩解放 - レッツゴー！陰陽師", source.title)
                assertEquals("完整简介 <a href=\"https://www.nicovideo.jp/watch/sm9\">sm9</a> 01:23", source.description)
                assertEquals("https://nicovideo.cdn.nimg.jp/thumbnails/9/9.L", source.thumbnailUrl)
                assertEquals(listOf("音楽", "陰陽師"), source.tags)
                assertEquals(25_000_000L, source.viewCount)
                assertEquals(5_000_000L, source.commentCount)
                assertEquals(95_000L, source.likeCount)
                assertEquals(319, source.durationSeconds)
                assertEquals("2007-03-06T00:33:00+09:00", source.publishedAt)
                assertEquals("中の人", source.providerName)
                assertEquals(
                    Creator("4", "中の人", "https://secure-dcdn.cdn.nimg.jp/nicoaccount/usericon/defaults/blank.jpg", CreatorType.User),
                    source.creator,
                )

                val directPlaceholder = Video("sm9", "sm9", "", countsKnown = false)
                val backfilled = source.mergeInto(directPlaceholder)
                assertEquals("新・豪血寺一族 -煩悩解放 - レッツゴー！陰陽師", backfilled.title)
                assertEquals("https://nicovideo.cdn.nimg.jp/thumbnails/9/9.L", backfilled.thumbnailUrl)
                assertEquals(source.description, backfilled.description)
                assertEquals(listOf("音楽", "陰陽師"), backfilled.tags)
                assertTrue(backfilled.countsKnown)
                assertEquals(25_000_000L, backfilled.viewCount)
                assertEquals(5_000_000L, backfilled.commentCount)
                assertEquals(95_000L, backfilled.likeCount)
                assertEquals(319, backfilled.durationSeconds)
                assertEquals("2007-03-06T00:33:00+09:00", backfilled.publishedAt)
                assertEquals("中の人", backfilled.author)
                assertEquals(source.creator, backfilled.creator)

                val fromSearch = Video(
                    id = "sm9",
                    title = "搜索标题",
                    thumbnailUrl = "https://example.com/search.jpg",
                    description = "被截断的短简介...",
                    tags = listOf("旧标签"),
                )
                val upgraded = source.mergeInto(fromSearch)
                assertEquals(source.description, upgraded.description)
                assertEquals(listOf("音楽", "陰陽師"), upgraded.tags)
            }
        }
    }

    @Test fun resolvesChannelCreatorAndPreservesExistingFieldsWhenWatchMetadataPartial() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{
                "meta":{"status":200},"data":{
                    "client":{"watchTrackId":"ch-track"},
                    "video":{"title":"公式频道视频"},
                    "channel":{"id":"ch2648319","name":"公式频道","thumbnail":{"url":"https://secure-dcdn.cdn.nimg.jp/comch/channel-icon/128x128/ch2648319.jpg"}},
                    "media":{"domand":{"accessRightKey":"guest-key",
                        "videos":[{"id":"video-h264-720p","height":720,"isAvailable":true}],
                        "audios":[{"id":"audio-aac-128kbps","isAvailable":true}]}}
                }
            }"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{
                "meta":{"status":201},"data":{"contentUrl":"https://delivery.domand.nicovideo.jp/test/master.m3u8"}
            }"""))
            GuestPlaybackRepository(server.url("/"), server.url("/")).use { repository ->
                val source = repository.resolve("so40000000")
                assertEquals(
                    Creator("2648319", "公式频道", "https://secure-dcdn.cdn.nimg.jp/comch/channel-icon/128x128/ch2648319.jpg", CreatorType.Channel),
                    source.creator,
                )
                val existing = Video(
                    id = "so40000000",
                    title = "旧标题",
                    thumbnailUrl = "https://example.com/thumb.jpg",
                    description = "保留的简介",
                    tags = listOf("アニメ"),
                    viewCount = 123,
                    countsKnown = true,
                )
                val merged = source.mergeInto(existing)
                assertEquals("公式频道视频", merged.title)
                assertEquals("https://example.com/thumb.jpg", merged.thumbnailUrl)
                assertEquals("保留的简介", merged.description)
                assertEquals(listOf("アニメ"), merged.tags)
                assertEquals(123L, merged.viewCount)
                assertTrue(merged.countsKnown)
                assertEquals("公式频道", merged.author)
            }
        }
    }

    @Test fun partialCountsKeepCountsKnownFalseAndAuthenticatedWatchExposesViewerLiked() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{
                "meta":{"status":200},"data":{
                    "client":{"watchTrackId":"member-track"},
                    "viewer":{"id":42},
                    "video":{
                        "title":"部分计数视频",
                        "count":{"view":1234},
                        "viewer":{"like":{"isLiked":true}}
                    },
                    "media":{"domand":{"accessRightKey":"member-key",
                        "videos":[{"id":"video-h264-720p","height":720,"isAvailable":true}],
                        "audios":[{"id":"audio-aac-128kbps","isAvailable":true}]}}
                }
            }"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{
                "meta":{"status":201},"data":{"contentUrl":"https://delivery.domand.nicovideo.jp/test/master.m3u8"}
            }"""))
            GuestPlaybackRepository(server.url("/"), server.url("/"), "user_session_test").use { repository ->
                val source = repository.resolve("sm9")
                assertEquals(true, source.viewerLiked)
                assertEquals(1234L, source.viewCount)
                assertNull(source.commentCount)
                assertNull(source.likeCount)

                val placeholder = Video("sm9", "sm9", "", countsKnown = false)
                val merged = source.mergeInto(placeholder)
                assertFalse(merged.countsKnown)
                assertEquals(0L, merged.viewCount)

                val known = Video("sm9", "sm9", "", viewCount = 10L, commentCount = 20L, likeCount = 30L, countsKnown = true)
                val mergedKnown = source.mergeInto(known)
                assertTrue(mergedKnown.countsKnown)
                assertEquals(1234L, mergedKnown.viewCount)
                assertEquals(20L, mergedKnown.commentCount)
                assertEquals(30L, mergedKnown.likeCount)
            }
        }
    }
}
