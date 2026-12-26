package io.ericlee.niconeko.data.history

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.account.AccountCookieJar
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class WatchHistoryItem(val video: Video, val viewedAt: String)
data class WatchHistoryPage(
    val items: List<WatchHistoryItem>,
    val nextCursor: String?,
    val hasUnavailableItems: Boolean = false,
)

class WatchHistoryException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface WatchHistorySource {
    fun captureSession(): String? = null
    suspend fun page(cursor: String? = null, limit: Int = 10, sessionCookie: String? = captureSession()): WatchHistoryPage
}

/** Official account history only. Playback reporting and local resume positions are separate protocols. */
class WatchHistoryRepository(
    private val sessionCookie: () -> String?,
    private val client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
) : WatchHistorySource {
    override fun captureSession(): String? = sessionCookie()?.takeIf { it.isNotBlank() }

    override suspend fun page(cursor: String?, limit: Int, sessionCookie: String?): WatchHistoryPage {
        require(limit in 1..100)
        require(cursor == null || (cursor.isNotBlank() && cursor.length <= MAX_CURSOR_LENGTH))
        val session = sessionCookie?.takeIf { it.isNotBlank() }
            ?: throw WatchHistoryException("请先登录。", requiresLogin = true)
        // Freeze the verified account for this request and never forward it to a redirect target.
        val requestClient = client.newBuilder().cookieJar(AccountCookieJar { session })
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val url = endpoint.newBuilder().addQueryParameter("selectContentType", "long")
            .addQueryParameter("limit", limit.toString())
            .apply { cursor?.let { addQueryParameter("cursor", it) } }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json;charset=utf-8")
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/my/history/video").build()
        return requestClient.newCall(request).awaitPage(cursor, limit)
    }

    private suspend fun Call.awaitPage(cursor: String?, limit: Int): WatchHistoryPage =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        WatchHistoryException("观看记录加载失败，请检查网络后重试。"),
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            if (!it.isSuccessful) throw serviceError(it.code)
                            parseWatchHistoryPage(it.body?.readBoundedString() ?: invalidResponse(), cursor, limit)
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (error: Exception) {
                        val safeError = error as? WatchHistoryException
                            ?: WatchHistoryException("观看记录加载失败，请稍后重试。")
                        if (continuation.isActive) continuation.resumeWithException(safeError)
                    }
                }
            })
        }

    companion object {
        const val ENDPOINT = "https://nvapi.nicovideo.jp/v2/users/me/watch/history"
        internal const val MAX_CURSOR_LENGTH = 4096
    }
}

internal fun parseWatchHistoryPage(body: String, cursor: String?, limit: Int): WatchHistoryPage {
    val root = try { Json.parseToJsonElement(body) as? JsonObject ?: invalidResponse() }
    catch (_: kotlinx.serialization.SerializationException) { invalidResponse() }
    val status = root.obj("meta")?.number("status") ?: invalidResponse()
    if (status != 200L) throw serviceError(status.toInt())
    val data = root.obj("data") ?: invalidResponse()
    val raw = data["items"] as? JsonArray ?: invalidResponse()
    if (raw.size > limit) invalidResponse()
    val nextField = data["nextCursor"] ?: invalidResponse()
    val next = when (nextField) {
        JsonNull -> null
        is JsonPrimitive -> nextField.takeIf { it.isString }?.contentOrNull
            ?.takeIf { it.isNotBlank() && it.length <= WatchHistoryRepository.MAX_CURSOR_LENGTH }
            ?: invalidResponse()
        else -> invalidResponse()
    }
    // Advance from the raw server page, even if inaccessible videos were filtered out.
    if (next != null && (raw.isEmpty() || next == cursor)) invalidResponse()
    val items = raw.mapNotNull { (it as? JsonObject)?.toHistoryItem() }.distinctBy { it.video.id }
    return WatchHistoryPage(items, next, hasUnavailableItems = items.size != raw.size)
}

private fun JsonObject.toHistoryItem(): WatchHistoryItem? {
    val video = obj("video") ?: return null
    if (video.bool("isDeleted") == true || video.bool("isPrivate") == true || video.bool("isMuted") == true ||
        video.text("status")?.lowercase() in setOf("deleted", "private", "hidden", "unavailable", "not_found")) return null
    val id = video.text("id")?.takeIf { videoIdPattern.matches(it) } ?: return null
    val title = video.text("title")?.takeIf { it.isNotBlank() } ?: return null
    val count = video.obj("count")
    val thumbnail = video.obj("thumbnail")
    val owner = video.obj("owner")
    val ownerType = when (owner?.text("ownerType")) {
        "user" -> CreatorType.User
        "channel" -> CreatorType.Channel
        else -> null
    }
    val creator = ownerType?.let { type ->
        owner?.text("id")?.removePrefix(if (type == CreatorType.Channel) "ch" else "")?.let { ownerId ->
            Creator(ownerId, owner.text("name").orEmpty(), owner.text("iconUrl").secureImage(), type)
                .takeIf { it.isValid }
        }
    }
    return WatchHistoryItem(
        video = Video(
            id = id, title = title,
            thumbnailUrl = sequenceOf("listingUrl", "largeUrl", "middleUrl", "url")
                .mapNotNull { thumbnail?.text(it)?.secureImage()?.takeIf(String::isNotEmpty) }.firstOrNull().orEmpty(),
            description = video.text("shortDescription") ?: video.text("description").orEmpty(),
            viewCount = count?.number("view")?.coerceAtLeast(0) ?: 0,
            commentCount = count?.number("comment")?.coerceAtLeast(0) ?: 0,
            likeCount = count?.number("like")?.coerceAtLeast(0) ?: 0,
            countsKnown = listOf("view", "comment", "like").all { count?.number(it)?.let { n -> n >= 0 } == true },
            durationSeconds = video.number("duration")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
            publishedAt = video.text("registeredAt").orEmpty(),
            author = owner?.text("name").orEmpty(), creator = creator,
        ),
        viewedAt = text("viewedAt").orEmpty(),
    )
}

private fun String?.secureImage(): String = orEmpty().replaceFirst("http://", "https://").toHttpUrlOrNull()
    ?.takeIf { it.isHttps }?.toString().orEmpty()
private fun JsonObject.obj(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.bool(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun invalidResponse(): Nothing = throw WatchHistoryException("观看记录返回了无法读取的数据，请刷新后重试。")
private fun serviceError(status: Int) = WatchHistoryException(when (status) {
    401 -> "登录已失效，请重新登录。"
    403 -> "观看记录访问被拒绝，请检查账号权限。"
    429 -> "请求过于频繁，请稍后再试。"
    else -> "观看记录暂时无法加载（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401)
