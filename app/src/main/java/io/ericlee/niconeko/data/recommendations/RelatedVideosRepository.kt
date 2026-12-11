package io.ericlee.niconeko.data.recommendations

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.account.SessionCookie
import io.ericlee.niconeko.data.videoIdPattern
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class RelatedVideosState(
    val videos: List<Video> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * Fetches real watch-page related video recommendations from Niconico nvapi.
 * Works for guests without cookies and optionally sends the active session cookie when logged in.
 */
class RelatedVideosRepository(
    client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
) {
    private val client = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun load(videoId: String, sessionCookie: String? = null, limit: Int = DEFAULT_LIMIT): List<Video> {
        currentCoroutineContext().ensureActive()
        if (!videoIdPattern.matches(videoId)) return emptyList()
        val url = endpoint.newBuilder()
            .addQueryParameter("recipeId", "video_watch_recommendation")
            .addQueryParameter("videoId", videoId)
            .addQueryParameter("site", "nicovideo")
            .addQueryParameter("limit", limit.coerceIn(1, MAX_ITEMS).toString())
            .build()
        val builder = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/watch/$videoId")
            .header("X-Frontend-Id", "6")
            .header("X-Frontend-Version", "0")
        val validSession = sessionCookie?.let { runCatching { SessionCookie.parse(it) }.getOrNull() }
        if (validSession != null) {
            builder.header("Cookie", "user_session=$validSession")
        }
        return parseRelatedVideos(client.newCall(builder.build()).awaitJson(), excludeVideoId = videoId)
    }

    companion object {
        const val ENDPOINT = "https://nvapi.nicovideo.jp/v1/recommend"
        internal const val DEFAULT_LIMIT = 20
        internal const val MAX_ITEMS = 100
    }
}

internal fun parseRelatedVideos(root: JsonObject, excludeVideoId: String? = null): List<Video> {
    val status = (root["meta"] as? JsonObject)?.intField("status") ?: throw IOException("相关推荐数据格式异常")
    if (status != 200) throw IOException("相关推荐暂时无法加载（HTTP $status）")
    val items = (root["data"] as? JsonObject)?.get("items") as? JsonArray ?: return emptyList()
    if (items.size > RelatedVideosRepository.MAX_ITEMS) throw IOException("相关推荐返回数量异常")
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        if (item.strField("contentType") != "video") return@mapNotNull null
        val content = item["content"] as? JsonObject ?: return@mapNotNull null
        if (content.boolField("isMuted") == true || content.boolField("requireSensitiveMasking") == true) {
            return@mapNotNull null
        }
        val id = item.strField("id")?.takeIf { videoIdPattern.matches(it) } ?: return@mapNotNull null
        if (id == excludeVideoId || content.strField("id") != id) return@mapNotNull null
        val title = content.strField("title")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val thumbnail = content["thumbnail"] as? JsonObject
        val count = content["count"] as? JsonObject
        val owner = content["owner"] as? JsonObject
        Video(
            id = id,
            title = title,
            thumbnailUrl = sequenceOf("listingUrl", "largeUrl", "middleUrl", "url")
                .mapNotNull { thumbnail?.strField(it)?.secureHttpsUrl() }
                .firstOrNull().orEmpty(),
            description = content.strField("shortDescription").orEmpty(),
            viewCount = count?.longField("view")?.coerceAtLeast(0L) ?: 0L,
            commentCount = count?.longField("comment")?.coerceAtLeast(0L) ?: 0L,
            likeCount = count?.longField("like")?.coerceAtLeast(0L) ?: 0L,
            countsKnown = listOf("view", "comment", "like").all { count?.longField(it)?.let { n -> n >= 0L } == true },
            durationSeconds = content.longField("duration")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
            publishedAt = content.strField("registeredAt").orEmpty(),
            author = owner?.strField("name").orEmpty(),
            creator = owner?.toRelatedCreator(),
        )
    }.distinctBy { it.id }
}

private suspend fun Call.awaitJson(): JsonObject = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use {
                try {
                    if (!it.isSuccessful) throw IOException("相关推荐暂时无法加载（HTTP ${it.code}）")
                    val body = it.body ?: throw IOException("相关推荐返回为空")
                    val maxBytes = 2 * 1024 * 1024L
                    if (body.contentLength() > maxBytes) throw IOException("相关推荐响应过大")
                    val source = body.source()
                    if (source.request(maxBytes + 1)) throw IOException("相关推荐响应过大")
                    val root = try {
                        Json.parseToJsonElement(source.readUtf8()) as? JsonObject
                            ?: throw IOException("相关推荐数据格式异常")
                    } catch (_: SerializationException) {
                        throw IOException("相关推荐数据格式异常")
                    }
                    if (continuation.isActive) continuation.resume(root)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }
    })
}

private fun JsonObject.toRelatedCreator(): Creator? {
    val type = when (strField("ownerType") ?: strField("type")) {
        "user" -> CreatorType.User
        "channel" -> CreatorType.Channel
        else -> return null
    }
    val id = strField("id")?.let { if (type == CreatorType.Channel) it.removePrefix("ch") else it } ?: return null
    return Creator(id, strField("name").orEmpty(), strField("iconUrl")?.secureHttpsUrl().orEmpty(), type)
        .takeIf { it.isValid }
}

private fun String.secureHttpsUrl(): String? = replaceFirst("http://", "https://").toHttpUrlOrNull()
    ?.takeIf { it.isHttps }?.toString()

private fun JsonObject.strField(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.intField(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
private fun JsonObject.longField(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolField(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
