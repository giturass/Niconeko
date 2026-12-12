package io.ericlee.niconeko.data.account

import io.ericlee.niconeko.data.CreatorType
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class SocialRelationsRepositoryTest {
    @Test fun `loads following users with cursor pagination and auth cookie`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "meta": {"status": 200},
                      "data": {
                        "items": [
                          {
                            "id": 39040725,
                            "nickname": "インコさん",
                            "icons": {"small": "https://img.example/s.jpg", "large": "https://img.example/l.jpg"},
                            "isPremium": true,
                            "relationships": {"sessionUser": {"isFollowing": true}}
                          }
                        ],
                        "summary": {"followees": 90, "followers": 10, "hasNext": true, "cursor": "cur_1"}
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val repo = SocialRelationsRepository(
                sessionCookie = { "user_session_test" },
                nvapiBase = server.url("/"),
                channelBase = server.url("/"),
            )
            val page = repo.load(SocialTab.Following, cursor = "prev_cur", pageSize = 20)
            assertEquals(1, page.items.size)
            val item = page.items.single()
            assertEquals("39040725", item.creator.id)
            assertEquals("インコさん", item.creator.name)
            assertEquals(CreatorType.User, item.creator.type)
            assertEquals("https://img.example/l.jpg", item.creator.iconUrl)
            assertTrue(item.isFollowing)
            assertTrue(item.isPremium)
            assertTrue(page.hasMore)
            assertEquals("cur_1", page.nextCursor)
            assertEquals(90L, page.totalCount)

            val req = server.takeRequest()
            assertEquals("GET", req.method)
            assertEquals("/v1/users/me/following/users?pageSize=20&cursor=prev_cur", req.path)
            assertEquals("6", req.getHeader("X-Frontend-Id"))
            assertNull(req.getHeader("Cookie"))

            val jar = AccountCookieJar { "user_session_test" }
            assertEquals(
                "user_session_test",
                jar.loadForRequest("https://nvapi.nicovideo.jp/v1/users/me/following/users".toHttpUrl()).single().value,
            )
            assertEquals(
                "user_session_test",
                jar.loadForRequest("https://public-api.ch.nicovideo.jp/v1/user/followees/channels".toHttpUrl()).single().value,
            )
        }
    }

    @Test fun `loads followers and preserves sessionUser follow back state`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "meta": {"status": 200},
                      "data": {
                        "items": [
                          {
                            "id": 101,
                            "nickname": "Alice",
                            "icons": {"small": "https://img.example/a.jpg"},
                            "relationships": {"sessionUser": {"isFollowing": false}}
                          },
                          {
                            "id": 102,
                            "nickname": "Bob",
                            "icons": {"large": "https://img.example/b.jpg"},
                            "relationships": {"sessionUser": {"isFollowing": true}}
                          }
                        ],
                        "summary": {"followees": 5, "followers": 2, "hasNext": false, "cursor": ""}
                      }
                    }
                    """.trimIndent(),
                ),
            )
            val repo = SocialRelationsRepository(
                sessionCookie = { "user_session_test" },
                nvapiBase = server.url("/"),
                channelBase = server.url("/"),
            )
            val page = repo.load(SocialTab.Followers)
            assertEquals(2, page.items.size)
            assertFalse(page.items[0].isFollowing)
            assertTrue(page.items[1].isFollowing)
            assertFalse(page.hasMore)
            assertNull(page.nextCursor)
            assertEquals(2L, page.totalCount)
            assertEquals("/v1/users/me/followed-by/users?pageSize=50", server.takeRequest().path)
        }
    }

    @Test fun `loads following channels with offset pagination`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "meta": {"status": 200, "total": 3},
                      "data": [
                        {
                          "id": 2606432,
                          "name": "Channel One",
                          "thumbnailSmallUrl": "https://img.example/ch1.jpg"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val repo = SocialRelationsRepository(
                sessionCookie = { "user_session_test" },
                nvapiBase = server.url("/"),
                channelBase = server.url("/"),
            )
            val page = repo.load(SocialTab.Channels, cursor = "1", pageSize = 1)
            assertEquals(1, page.items.size)
            val item = page.items.single()
            assertEquals("2606432", item.creator.id)
            assertEquals("Channel One", item.creator.name)
            assertEquals(CreatorType.Channel, item.creator.type)
            assertEquals("https://img.example/ch1.jpg", item.creator.iconUrl)
            assertTrue(item.isFollowing)
            assertTrue(page.hasMore)
            assertEquals("2", page.nextCursor)
            assertEquals(3L, page.totalCount)
            assertEquals("/v1/user/followees/channels?limit=1&offset=1", server.takeRequest().path)
        }
    }

    @Test fun `requires login on missing session or 401 and refuses redirects`() = runBlocking {
        MockWebServer().use { server ->
            val unauthRepo = SocialRelationsRepository(
                sessionCookie = { null },
                nvapiBase = server.url("/"),
                channelBase = server.url("/"),
            )
            val unauthErr = runCatching { unauthRepo.load(SocialTab.Following) }.exceptionOrNull() as? SocialRelationsException
            assertNotNull(unauthErr)
            assertTrue(unauthErr!!.requiresLogin)
            assertEquals(0, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"meta":{"status":401}}"""))
            val repo = SocialRelationsRepository(
                sessionCookie = { "expired" },
                nvapiBase = server.url("/"),
                channelBase = server.url("/"),
            )
            val err401 = runCatching { repo.load(SocialTab.Followers) }.exceptionOrNull() as? SocialRelationsException
            assertNotNull(err401)
            assertTrue(err401!!.requiresLogin)

            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://example.invalid/"))
            val err302 = runCatching { repo.load(SocialTab.Channels) }.exceptionOrNull() as? SocialRelationsException
            assertNotNull(err302)
            assertFalse(err302!!.requiresLogin)
        }
    }
}
