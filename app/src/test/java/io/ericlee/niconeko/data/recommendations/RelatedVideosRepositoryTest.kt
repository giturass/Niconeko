package io.ericlee.niconeko.data.recommendations

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedVideosRepositoryTest {
    @Test
    fun parsesRelatedVideosAndFiltersMutedSensitiveSelfAndNonVideoItems() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "meta": {"status": 200},
                  "data": {
                    "items": [
                      {
                        "id": "sm9",
                        "contentType": "video",
                        "content": {
                          "id": "sm9",
                          "title": "Self Video",
                          "duration": 100
                        }
                      },
                      {
                        "id": "sm100",
                        "contentType": "video",
                        "content": {
                          "id": "sm100",
                          "title": "Related One",
                          "duration": 215,
                          "registeredAt": "2024-08-05T20:00:00+09:00",
                          "shortDescription": "desc",
                          "count": {"view": 1000, "comment": 50, "like": 20},
                          "thumbnail": {"listingUrl": "https://nicovideo.cdn.nimg.jp/thumbnails/100/100.M"},
                          "owner": {"ownerType": "user", "id": "42", "name": "CreatorA"}
                        }
                      },
                      {
                        "id": "sm101",
                        "contentType": "video",
                        "content": {
                          "id": "sm101",
                          "title": "Muted",
                          "isMuted": true
                        }
                      },
                      {
                        "id": "sm102",
                        "contentType": "video",
                        "content": {
                          "id": "sm102",
                          "title": "Sensitive",
                          "requireSensitiveMasking": true
                        }
                      },
                      {
                        "id": "lv999",
                        "contentType": "live",
                        "content": {"id": "lv999", "title": "Not video"}
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.start()
        try {
            val repo = RelatedVideosRepository(OkHttpClient(), server.url("/v1/recommend"))
            val videos = repo.load("sm9")
            assertEquals(1, videos.size)
            assertEquals("sm100", videos.first().id)
            assertEquals("Related One", videos.first().title)
            assertEquals(1000L, videos.first().viewCount)
            assertEquals("CreatorA", videos.first().author)

            val recorded = server.takeRequest()
            assertEquals("video_watch_recommendation", recorded.requestUrl?.queryParameter("recipeId"))
            assertEquals("sm9", recorded.requestUrl?.queryParameter("videoId"))
            assertEquals("6", recorded.getHeader("X-Frontend-Id"))
        } finally {
            server.shutdown()
        }
    }
}
