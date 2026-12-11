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
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

interface RecommendationsSource {
    /** Called synchronously by the controller before dispatching an account request. */
    fun captureSession(): String? = null
    /** The official page returns the entire batch; it has no network pagination. */
    suspend fun load(sessionCookie: String? = captureSession()): List<Video>
}

class RecommendationsException(message: String, val requiresLogin: Boolean = false) : IOException(message)

/** Official recommendations page BFF, rendered by the application as native video cards. */
class RecommendationsRepository(
    private val sessionCookie: () -> String?,
    client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
) : RecommendationsSource {
    // Explicit request credentials stay frozen even if the selected account changes in flight.
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    override fun captureSession(): String? = sessionCookie()

    override suspend fun load(sessionCookie: String?): List<Video> {
        currentCoroutineContext().ensureActive()
        val session = if (sessionCookie == null) {
            null
        } else {
            try { SessionCookie.parse(sessionCookie) }
            catch (_: IllegalArgumentException) { throw loginRequired() }
        }
        val request = Request.Builder().url(endpoint.newBuilder().addQueryParameter("responseType", "json").build())
            // application/json is rejected with HTTP 406 by this page BFF.
            .header("Accept", "*/*")
            .apply { if (session != null) header("Cookie", "user_session=$session") }
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/recommendations")
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0").build()
        return parseRecommendations(client.newCall(request).awaitJson(loggedIn = session != null), requireLogin = session != null)
    }

    companion object {
        const val ENDPOINT = "https://www.nicovideo.jp/recommendations"
        internal const val MAX_ITEMS = 1000
    }
}

internal fun parseRecommendations(root: JsonObject, requireLogin: Boolean = true): List<Video> {
    val meta = root.obj("meta") ?: invalidResponse()
    val status = meta.integer("status") ?: invalidResponse()
    if (status != 200) throw serviceError(status)
    val data = root.obj("data") ?: invalidResponse()
    val response = data.obj("response") ?: invalidResponse()
    // A stale Cookie can receive HTTP 200 and the guest page. Keep that distinct from account recommendations.
    val loginStatus = data.obj("googleTagManager")?.obj("user")?.text("login_status")
    if (requireLogin && (loginStatus == "not_login" || data.boolean("isLoggedIn") == false ||
            response.boolean("isLoggedIn") == false)) throw loginRequired()
    val result = response.obj("$" + "getRecommend")?.obj("data") ?: invalidResponse()
    val items = result["items"] as? JsonArray ?: invalidResponse()
    if (items.size > RecommendationsRepository.MAX_ITEMS) invalidResponse()
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: invalidResponse()
        if (item.text("contentType") != "video") return@mapNotNull null
        val content = item.obj("content") ?: invalidResponse()
        // Honor the server's muted and sensitive-masking decisions; these cards do not expose a masking override.
        if (content.boolean("isMuted") == true || content.boolean("requireSensitiveMasking") == true) return@mapNotNull null
        val id = item.text("id")?.takeIf { videoIdPattern.matches(it) } ?: invalidResponse()
        if (content.text("id") != id) invalidResponse()
        val title = content.text("title")?.takeIf(String::isNotBlank) ?: invalidResponse()
        val thumbnail = content.obj("thumbnail")
        val count = content.obj("count")
        val owner = content.obj("owner")
        Video(
            id, title, sequenceOf("listingUrl", "largeUrl", "middleUrl", "url")
                .mapNotNull { thumbnail?.text(it)?.secureImage() }.firstOrNull().orEmpty(),
            description = content.text("shortDescription").orEmpty(),
            viewCount = count?.number("view")?.coerceAtLeast(0) ?: 0,
            commentCount = count?.number("comment")?.coerceAtLeast(0) ?: 0,
            likeCount = count?.number("like")?.coerceAtLeast(0) ?: 0,
            countsKnown = listOf("view", "comment", "like").all { count?.number(it)?.let { n -> n >= 0 } == true },
            durationSeconds = content.number("duration")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
            publishedAt = content.text("registeredAt").orEmpty(), author = owner?.text("name").orEmpty(),
            creator = owner?.toCreator(),
        )
    }.distinctBy { it.id }
}

private suspend fun Call.awaitJson(loggedIn: Boolean = true): JsonObject = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            response.use {
                try {
                    if (!it.isSuccessful) throw serviceError(it.code, loggedIn)
                    val body = it.body ?: invalidResponse()
                    val maxBytes = 4 * 1024 * 1024L
                    if (body.contentLength() > maxBytes) invalidResponse()
                    val source = body.source()
                    if (source.request(maxBytes + 1)) invalidResponse()
                    val text = source.readUtf8()
                    val root = try { Json.parseToJsonElement(text) as? JsonObject ?: invalidResponse() }
                    catch (_: SerializationException) { invalidResponse() }
                    if (continuation.isActive) continuation.resume(root)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }
    })
}

private fun JsonObject.toCreator(): Creator? {
    val type = when (text("ownerType") ?: text("type")) {
        "user" -> CreatorType.User
        "channel" -> CreatorType.Channel
        else -> return null
    }
    val id = text("id")?.let { if (type == CreatorType.Channel) it.removePrefix("ch") else it } ?: return null
    return Creator(id, text("name").orEmpty(), text("iconUrl")?.secureImage().orEmpty(), type).takeIf { it.isValid }
}

private fun String.secureImage(): String? = replaceFirst("http://", "https://").toHttpUrlOrNull()
    ?.takeIf { it.isHttps }?.toString()
private fun JsonObject.obj(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.integer(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolean(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun invalidResponse(): Nothing = throw RecommendationsException("推荐服务返回了无法读取的数据，请刷新后重试。")
private fun loginRequired() = RecommendationsException("登录已失效，请重新登录后重试。", requiresLogin = true)
private fun serviceError(status: Int, loggedIn: Boolean = true): RecommendationsException = when (status) {
    401 -> loginRequired()
    301, 302, 303, 307, 308 -> if (loggedIn) {
        RecommendationsException("推荐服务发生跳转，请重新登录后重试。", requiresLogin = true)
    } else {
        RecommendationsException("推荐服务暂时不可用，请稍后重试。")
    }
    403 -> RecommendationsException("推荐服务拒绝访问，请检查账号权限或稍后重试。")
    429 -> RecommendationsException("请求过于频繁，请稍后再试。")
    else -> RecommendationsException("推荐暂时无法加载（HTTP $status），请稍后重试。")
}
