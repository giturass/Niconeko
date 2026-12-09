package io.ericlee.niconeko.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** The recent window is fixed for every page of a feed, so pages use identical filters. */
data class FeedQuery(
    val query: String = "",
    /** Official genre label from /v2/genres; translated display text must never be sent here. */
    val category: String = "全部",
    val sort: VideoSort = VideoSort.Popular,
    val recentSince: String? = null,
)

data class VideoPage(val videos: List<Video>, val totalCount: Int, val nextOffset: Int?)

interface VideoSource {
    suspend fun search(query: FeedQuery, offset: Int = 0, limit: Int = 24): VideoPage
}

class VideoServiceException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Official, read-only Snapshot API. It returns indexed metadata, not live rankings. */
class SnapshotRepository(
    private val client: OkHttpClient = NetworkClient.newBuilder()
        .retryOnConnectionFailure(false)
        .build(),
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
) : VideoSource {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var retryAfterNanos = 0L

    override suspend fun search(query: FeedQuery, offset: Int, limit: Int): VideoPage =
        withContext(Dispatchers.IO) {
            if (System.nanoTime() < retryAfterNanos) {
                throw VideoServiceException("服务暂时繁忙，请稍后再试。")
            }
            val request = Request.Builder()
                .url(buildUrl(query, offset, limit))
                .header("User-Agent", ClientIdentity.USER_AGENT)
                .header("Accept", "application/json")
                .build()
            val body = client.newCall(request).awaitBody()
            val response = try {
                json.decodeFromString<SnapshotResponse>(body)
            } catch (error: kotlinx.serialization.SerializationException) {
                throw VideoServiceException("视频服务返回了无法读取的数据。", error)
            }
            val status = response.meta.status
            if (status != 200) {
                throw serviceError(status ?: 500)
            }
            val total = (response.meta.totalCount ?: 0).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            val consumed = offset + response.data.size
            VideoPage(
                videos = response.data.mapNotNull { it.toVideo() }.distinctBy { it.id },
                totalCount = total,
                nextOffset = consumed.takeIf {
                    response.data.isNotEmpty() && it < total && it <= MAX_OFFSET
                },
            )
        }

    internal fun buildUrl(query: FeedQuery, offset: Int, limit: Int): HttpUrl {
        require(offset in 0..MAX_OFFSET) { "Offset must be between 0 and $MAX_OFFSET" }
        require(limit in 1..100) { "Limit must be between 1 and 100" }
        require(query.query.isNotBlank() || query.recentSince != null) {
            "Keyword-free searches must be bounded by a publication window"
        }
        return endpoint.newBuilder()
            .addQueryParameter("q", query.query.trim())
            .addQueryParameter("targets", "title,description,tags")
            .addQueryParameter("fields", FIELDS)
            .addQueryParameter("_sort", query.sort.apiValue)
            .addQueryParameter("_offset", offset.toString())
            .addQueryParameter("_limit", limit.toString())
            .addQueryParameter("_context", ClientIdentity.NAME)
            .apply {
                if (query.category != "全部") {
                    require(query.category.isNotBlank()) { "Genre label must not be blank" }
                    addQueryParameter("filters[genre.keyword][0]", query.category)
                }
                query.recentSince?.let { addQueryParameter("filters[startTime][gte]", it) }
            }
            .build()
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
                        if (!response.isSuccessful) {
                            throw serviceError(response.code, response.header("Retry-After")?.toLongOrNull())
                        }
                        val text = response.body?.string() ?: throw VideoServiceException("视频服务没有返回内容。")
                        if (continuation.isActive) continuation.resume(text)
                    }
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun serviceError(status: Int, retryAfter: Long? = null): IOException {
        if (status == 429 || status == 503) {
            // The official guide asks clients to wait at least five minutes during maintenance.
            val seconds = (retryAfter ?: if (status == 503) 300L else 30L).coerceIn(
                if (status == 503) 300L else 30L, 86_400L,
            )
            retryAfterNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        }
        return VideoServiceException(when (status) {
            400 -> "搜索条件无法识别，请修改关键词后重试。"
            401, 403 -> "当前网络无法访问视频服务，请稍后重试。"
            429 -> "请求过于频繁，请稍后再试。"
            503 -> "Niconico 正在维护，请至少 5 分钟后重试。"
            else -> "视频服务暂时不可用（$status），请稍后再试。"
        })
    }

    companion object {
        const val ENDPOINT = "https://snapshot.search.nicovideo.jp/api/v2/snapshot/video/contents/search"
        const val MAX_OFFSET = 100_000
        private const val FIELDS = "contentId,title,thumbnailUrl,description,tags,viewCounter," +
            "commentCounter,likeCounter,lengthSeconds,startTime,userId,channelId"
    }
}

@Serializable
private data class SnapshotResponse(
    val meta: SnapshotMeta,
    val data: List<SnapshotVideo> = emptyList(),
)

@Serializable
private data class SnapshotMeta(val status: Int? = null, val totalCount: Long? = null)

// Every Snapshot field is nullable according to the official API specification.
@Serializable
private data class SnapshotVideo(
    val contentId: String? = null,
    val title: String? = null,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val tags: String? = null,
    val viewCounter: Long? = null,
    val commentCounter: Long? = null,
    val likeCounter: Long? = null,
    val lengthSeconds: Int? = null,
    val startTime: String? = null,
    val userId: Long? = null,
    val channelId: Long? = null,
) {
    fun toVideo(): Video? {
        val id = contentId?.takeIf { videoIdPattern.matches(it) } ?: return null
        return Video(
            id = id,
            title = title?.takeIf { it.isNotBlank() } ?: "未命名视频",
            thumbnailUrl = thumbnailUrl.orEmpty().replaceFirst("http://", "https://"),
            description = description.orEmpty(),
            tags = tags.orEmpty().split(WHITESPACE_PATTERN).filter { it.isNotBlank() },
            viewCount = (viewCounter ?: 0).coerceAtLeast(0),
            commentCount = (commentCounter ?: 0).coerceAtLeast(0),
            likeCount = (likeCounter ?: 0).coerceAtLeast(0),
            durationSeconds = (lengthSeconds ?: 0).coerceAtLeast(0),
            publishedAt = startTime.orEmpty(),
            creator = channelId?.takeIf { it > 0 }?.let {
                Creator(it.toString(), "", type = CreatorType.Channel)
            } ?: userId?.takeIf { it > 0 }?.let { Creator(it.toString(), "") },
            countsKnown = viewCounter != null && commentCounter != null && likeCounter != null,
        )
    }
}

private val WHITESPACE_PATTERN = Regex("\\s+")
