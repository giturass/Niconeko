package io.ericlee.niconeko.data.notifications

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.SessionCookie
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class NotificationItem(
    val id: String,
    val title: String,
    val body: String,
    val iconUrl: String?,
    val createdAt: String,
    val read: Boolean,
    val targetUrl: String?,
)

data class NotificationPage(
    val items: List<NotificationItem>,
    val nextOffset: Int?,
    val importantUnreadCount: Int? = null,
)

class NotificationsException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface NotificationSource {
    fun captureSession(): String?
    suspend fun bell(sessionCookie: String? = captureSession()): Boolean
    suspend fun page(offset: Int = 0, sessionCookie: String? = captureSession()): NotificationPage
    suspend fun markRead(id: String, sessionCookie: String? = captureSession())
}

/** Official oshirasebox API used by the current common header and notifications site. */
class NotificationsRepository(
    private val sessionProvider: () -> String?,
    client: OkHttpClient = NetworkClient.shared,
    private val base: HttpUrl = "https://api.oshirasebox.nicovideo.jp/".toHttpUrl(),
) : NotificationSource {
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    override fun captureSession(): String? = sessionProvider()

    override suspend fun bell(sessionCookie: String?): Boolean {
        val data = request(base.newBuilder().addPathSegments("v1/bell").build(), sessionCookie)
        return (data["badge"] as? JsonPrimitive)?.booleanOrNull ?: invalid()
    }

    override suspend fun page(offset: Int, sessionCookie: String?): NotificationPage {
        require(offset in 0..MAX_OFFSET) { "消息分页位置无效。" }
        val url = base.newBuilder().addPathSegments("v1/box").addQueryParameter("offset", offset.toString())
            .addQueryParameter("importantOnly", "false").build()
        val data = request(url, sessionCookie)
        return parseNotificationPage(data, offset, base)
    }

    override suspend fun markRead(id: String, sessionCookie: String?) {
        require(notificationIdPattern.matches(id)) { "消息编号无效。" }
        val url = base.newBuilder().addPathSegments("v1/notifications").addPathSegment(id)
            .addPathSegment("read").addQueryParameter("header", "pc").build()
        request(url, sessionCookie, read = true)
    }

    private suspend fun request(url: HttpUrl, session: String?, read: Boolean = false): JsonObject {
        val fixed = session ?: throw NotificationsException("登录后查看消息通知。", requiresLogin = true)
        try { SessionCookie.parse(fixed) } catch (_: IllegalArgumentException) {
            throw NotificationsException("登录已失效，请重新登录。", requiresLogin = true)
        }
        return suspendCancellableCoroutine { continuation ->
            val builder = Request.Builder().url(url).header("Cookie", "user_session=$fixed")
                .header("Accept", "application/json").header("X-Frontend-Id", "6")
                .header("X-Request-With", "https://www.nicovideo.jp/")
                .header("Origin", "https://www.nicovideo.jp").header("Referer", "https://www.nicovideo.jp/")
                .header("User-Agent", ClientIdentity.USER_AGENT)
            if (read) builder.put(ByteArray(0).toRequestBody())
            val call = client.newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        NotificationsException("消息通知加载失败，请检查网络后重试。"))
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val body = it.body?.source()?.let { source ->
                                source.request(MAX_BODY_BYTES + 1)
                                if (source.buffer.size > MAX_BODY_BYTES) invalid()
                                source.buffer.readUtf8()
                            }.orEmpty()
                            val data = parseNotificationResponse(it.code, body)
                            if (continuation.isActive) continuation.resume(data)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(
                                error as? NotificationsException ?: NotificationsException("消息通知返回了无法识别的数据，请重试。"))
                        }
                    }
                }
            })
        }
    }

    companion object {
        const val MAX_OFFSET = 100_000
        private const val MAX_BODY_BYTES = 2L * 1024 * 1024
    }
}

internal fun parseNotificationResponse(httpStatus: Int, body: String): JsonObject {
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val meta = root?.get("meta") as? JsonObject
    val status = (meta?.get("status") as? JsonPrimitive)?.intOrNull ?: httpStatus
    val errorCode = (meta?.get("errorCode") as? JsonPrimitive)?.contentOrNull
    if (httpStatus == 401 || status == 401 || errorCode in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION")) {
        throw NotificationsException("登录已失效，请重新登录。", requiresLogin = true)
    }
    if (httpStatus !in 200..299 || status !in 200..299) {
        throw NotificationsException(when (httpStatus) {
            403 -> "消息通知受到服务访问限制，请稍后重试。"
            429 -> "消息通知请求过于频繁，请稍后重试。"
            else -> "消息通知加载失败（HTTP $httpStatus），请稍后重试。"
        })
    }
    if (root == null || meta == null || (meta["status"] as? JsonPrimitive)?.intOrNull == null) invalid()
    // Successful mark-read responses may contain only meta; no local read state is changed before this success.
    return (root["data"] as? JsonObject) ?: JsonObject(emptyMap())
}

internal fun parseNotificationPage(data: JsonObject, offset: Int, base: HttpUrl): NotificationPage {
    val raw = data["notifications"] as? JsonArray ?: invalid()
    if (raw.size > 100) invalid()
    val items = raw.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = item.text("id")?.takeIf(notificationIdPattern::matches) ?: return@mapNotNull null
        val title = item.text("title")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val read = (item["read"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null
        val content = item["content"] as? JsonObject
        val onClick = item["onClick"] as? JsonObject
        NotificationItem(id, title, content?.text("title").orEmpty(),
            (content?.text("icon") ?: item.text("icon")).secureUrl(), item.text("createdAt").orEmpty(), read,
            onClick?.text("pc").officialUrl() ?: onClick?.text("sp").officialUrl())
    }.distinctBy { it.id }
    if (raw.isNotEmpty() && items.isEmpty()) invalid()
    val next = data.text("nextUrl")?.takeIf(String::isNotBlank)?.let { value ->
        val url = base.resolve(value) ?: invalid()
        if (!url.isHttps || url.host != base.host || url.port != base.port || url.username.isNotEmpty() ||
            url.password.isNotEmpty() || url.encodedPath != "/v1/box" || url.fragment != null) invalid()
        val values = url.queryParameterValues("offset")
        val n = values.singleOrNull()?.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: invalid()
        if (n <= offset || n > NotificationsRepository.MAX_OFFSET) invalid()
        n.takeIf { raw.isNotEmpty() }
    }
    val important = (data["importantUnreadCount"] as? JsonPrimitive)?.takeUnless { it.isString }
        ?.intOrNull?.takeIf { it >= 0 }
    return NotificationPage(items, next, important)
}

private val notificationIdPattern = Regex("[A-Za-z0-9_-]{1,256}")
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun String?.secureUrl(): String? = this?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty()
}?.toString()
private val officialNotificationDomains = setOf(
    "nicovideo.jp",
    "nico.ms",
    "niconico.jp",
    "chokaigi.jp",
    "vocaloid-collection.jp",
    "dwango.co.jp",
)
private fun String?.officialUrl(): String? = secureUrl()?.takeIf { url ->
    val host = url.toHttpUrl().host.lowercase()
    officialNotificationDomains.any { domain -> host == domain || host.endsWith(".$domain") }
}
private fun invalid(): Nothing = throw NotificationsException("消息通知返回了无法识别的数据，请重试。")
