package io.ericlee.niconeko.data.community

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.videoIdPattern
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

enum class RankingTerm(val label: String, val apiValue: String) {
    Hourly("每小时", "hour"), Daily("24 小时", "24h"), Weekly("周榜", "week"),
    Monthly("月榜", "month"), AllTime("总榜", "total"),
}

data class RankingGenre(val featuredKey: String, val label: String)
data class RankingPage(
    val videos: List<Video>, val nextPage: Int?, val genres: List<RankingGenre>, val label: String,
)

/** The feed does not provide counters: its Video is for opening playback, not displaying counts. */
data class FollowActivity(
    val id: String, val video: Video, val actorName: String, val actorIconUrl: String, val createdAt: String,
    val actor: Creator? = null,
)
data class ActivityPage(val activities: List<FollowActivity>, val nextCursor: String?)

class CommunityException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface CommunitySource {
    suspend fun ranking(
        term: RankingTerm = RankingTerm.Daily, page: Int = 1,
        featuredKey: String = CommunityRepository.ALL_KEY,
    ): RankingPage
    suspend fun activities(cursor: String? = null, limit: Int = 25): ActivityPage
}

/** Read-only web ranking BFF and following feed. Authentication is supplied by the client's CookieJar. */
class CommunityRepository(
    private val client: OkHttpClient = NetworkClient.newBuilder()
        .retryOnConnectionFailure(false).build(),
    private val rankingEndpoint: HttpUrl = RANKING_ENDPOINT.toHttpUrl(),
    private val activityEndpoint: HttpUrl = ACTIVITY_ENDPOINT.toHttpUrl(),
) : CommunitySource {
    override suspend fun ranking(term: RankingTerm, page: Int, featuredKey: String): RankingPage {
        require(page > 0 && page < Int.MAX_VALUE)
        require(FEATURED_KEY_PATTERN.matches(featuredKey))
        val url = rankingEndpoint.newBuilder().addPathSegment(featuredKey)
            .addQueryParameter("responseType", "json").addQueryParameter("term", term.apiValue)
            .addQueryParameter("page", page.toString()).build()
        val body = request(url, accept = "*/*")
        body.obj("meta")?.int("status")?.takeIf { it != 200 }?.let { throw serviceError(it) }
        val response = body.obj("data")?.obj("response") ?: invalidResponse()
        val ranking = response.obj("\$getTeibanRanking")?.obj("data") ?: invalidResponse()
        val items = ranking["items"] as? JsonArray ?: invalidResponse()
        val pagination = response.obj("page")?.obj("pagination")
        // A mismatched page must not loop over the first page indefinitely.
        if (pagination?.int("page")?.let { it != page } == true) invalidResponse()
        val maxPage = pagination?.int("maxPage")
        val total = pagination?.int("totalCount")
        val pageSize = pagination?.int("pageSize")
        val consumedAll = total != null && pageSize != null && pageSize > 0 && page.toLong() * pageSize >= total
        val nextPage = (page + 1).takeIf {
            ranking.bool("hasNext") == true && items.isNotEmpty() && !consumedAll && (maxPage == null || page < maxPage)
        }
        val genres = response.obj("\$getTeibanRankingFeaturedKeys")?.obj("data")?.array("items")
            .orEmpty().mapNotNull { element ->
                val genre = element as? JsonObject ?: return@mapNotNull null
                val key = genre.string("featuredKey") ?: return@mapNotNull null
                val label = genre.string("label") ?: return@mapNotNull null
                if (genre.bool("isEnabled") == true) RankingGenre(key, label) else null
            }
        return RankingPage(
            videos = items.mapNotNull { (it as? JsonObject)?.toVideo() }.distinctBy { it.id },
            nextPage = nextPage, genres = genres, label = ranking.string("label").orEmpty(),
        )
    }

    override suspend fun activities(cursor: String?, limit: Int): ActivityPage {
        require(limit in 1..50)
        require(cursor == null || cursor.length <= 4096)
        val normalizedCursor = cursor?.takeIf { it.isNotBlank() }
        val url = activityEndpoint.newBuilder().addQueryParameter("context", "my_timeline")
            .addQueryParameter("limit", limit.toString())
            .apply { normalizedCursor?.let { addQueryParameter("cursor", it) } }.build()
        val body = request(url)
        when (body.string("code")) {
            "ok" -> Unit
            "unauthorized" -> throw serviceError(401)
            "forbidden" -> throw serviceError(403)
            else -> throw CommunityException("动态服务返回了无法识别的结果，请稍后重试。")
        }
        val items = body["activities"] as? JsonArray ?: invalidResponse()
        val next = body.string("nextCursor")?.takeIf {
            it.isNotBlank() && it != normalizedCursor && items.isNotEmpty() && it.length <= 4096
        }
        return ActivityPage(items.mapNotNull { (it as? JsonObject)?.toActivity() }.distinctBy { it.id }, next)
    }

    private suspend fun request(url: HttpUrl, accept: String = "application/json"): JsonObject {
        val request = Request.Builder().url(url).header("Accept", accept)
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/")
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0").build()
        val body = client.newCall(request).awaitBody()
        return try { Json.parseToJsonElement(body) as? JsonObject ?: invalidResponse() }
        catch (_: kotlinx.serialization.SerializationException) { invalidResponse() }
    }

    private suspend fun Call.awaitBody(): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) throw serviceError(it.code)
                        val body = it.body?.readBoundedString() ?: invalidResponse()
                        if (continuation.isActive) continuation.resume(body)
                    }
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun JsonObject.toVideo(): Video? {
        val id = string("id")?.takeIf { videoIdPattern.matches(it) } ?: return null
        val title = string("title")?.takeIf { it.isNotBlank() } ?: return null
        val thumbnail = obj("thumbnail")
        return Video(
            id, title, (thumbnail?.string("largeUrl") ?: thumbnail?.string("url")).secureImage(),
            description = string("shortDescription").orEmpty(),
            viewCount = obj("count")?.long("view")?.coerceAtLeast(0) ?: 0,
            commentCount = obj("count")?.long("comment")?.coerceAtLeast(0) ?: 0,
            likeCount = obj("count")?.long("like")?.coerceAtLeast(0) ?: 0,
            durationSeconds = int("duration")?.coerceAtLeast(0) ?: 0,
            publishedAt = string("registeredAt").orEmpty(), author = obj("owner")?.string("name").orEmpty(),
            creator = obj("owner")?.toCreator(),
            countsKnown = listOf("view", "comment", "like").all { key -> obj("count")?.long(key)?.let { it >= 0 } == true },
        )
    }

    private fun JsonObject.toActivity(): FollowActivity? {
        val content = obj("content") ?: return null
        val videoId = content.string("id")?.takeIf { videoIdPattern.matches(it) } ?: return null
        val title = content.string("title")?.takeIf { it.isNotBlank() } ?: return null
        // Ignore live broadcasts, illustrations and unsupported content even if the feed expands in future.
        val video = content.obj("video") ?: return null
        val actor = obj("actor")
        val createdAt = string("createdAt").orEmpty()
        return FollowActivity(
            id = string("id") ?: "$videoId:$createdAt", actorName = actor?.string("name").orEmpty(),
            actorIconUrl = actor?.string("iconUrl").secureImage(), createdAt = createdAt,
            actor = actor?.toCreator(),
            video = Video(videoId, title, string("thumbnailUrl").secureImage(),
                durationSeconds = video.int("duration")?.coerceAtLeast(0) ?: 0,
                // The activity actor can be someone sharing a video. Resolve the uploader from
                // watch metadata before attaching an identity to an account follow action.
                publishedAt = content.string("startedAt") ?: createdAt, countsKnown = false),
        )
    }

    companion object {
        const val ALL_KEY = "e9uj2uks"
        const val RANKING_ENDPOINT = "https://www.nicovideo.jp/ranking/genre/"
        const val ACTIVITY_ENDPOINT = "https://api.feed.nicovideo.jp/v1/activities/followings/video"
        private val FEATURED_KEY_PATTERN = Regex("[a-zA-Z0-9_-]{1,64}")
    }
}

private fun JsonObject.obj(key: String) = get(key) as? JsonObject
private fun JsonObject.array(key: String) = get(key) as? JsonArray
private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
private fun JsonObject.bool(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.toCreator(): Creator? {
    val type = when (string("ownerType") ?: string("type")) {
        "user" -> CreatorType.User
        "channel" -> CreatorType.Channel
        else -> return null
    }
    val rawId = string("id") ?: return null
    val id = if (type == CreatorType.Channel) rawId.removePrefix("ch") else rawId
    return Creator(id, string("name").orEmpty(), string("iconUrl").secureImage(), type).takeIf { it.isValid }
}
private fun String?.secureImage(): String = orEmpty().replaceFirst("http://", "https://")
private fun invalidResponse(): Nothing = throw CommunityException("服务返回了无法读取的数据，请稍后重试。")
private fun serviceError(status: Int) = CommunityException(when (status) {
    401 -> "登录已失效，请重新登录后重试。"
    403 -> "服务拒绝访问，请检查账号权限或稍后重试。"
    429 -> "请求过于频繁，请稍后再试。"
    else -> "内容暂时无法加载（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401)
