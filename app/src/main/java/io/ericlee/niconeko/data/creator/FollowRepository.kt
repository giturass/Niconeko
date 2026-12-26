package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.AccountCookieJar
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

class FollowException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface FollowSource {
    suspend fun status(creator: Creator): Boolean
    suspend fun setFollowing(creator: Creator, following: Boolean): Boolean
}

/** Account follow relation only; no local substitute or optimistic success. */
class FollowRepository(
    private val sessionCookie: () -> String?,
    private val client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
    private val channelEndpoint: HttpUrl = CHANNEL_ENDPOINT.toHttpUrl(),
) : FollowSource {
    override suspend fun status(creator: Creator): Boolean = request(creator, null)

    override suspend fun setFollowing(creator: Creator, following: Boolean): Boolean = request(creator, following)

    private suspend fun request(creator: Creator, following: Boolean?): Boolean {
        val label = if (creator.type == CreatorType.Channel) "频道" else "UP 主"
        if (!creator.isValid) throw FollowException("${label}编号无效，无法关注。")
        val session = sessionCookie()?.takeIf { it.isNotBlank() }
            ?: throw FollowException("登录后即可关注${label}。", requiresLogin = true)
        // Capture one verified identity for the entire call, including connection establishment.
        // Never retry a write or forward the credential through a redirect.
        val requestClient = client.newBuilder().cookieJar(AccountCookieJar { session })
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val request = when (creator.type) {
            CreatorType.User -> buildUserRequest(creator, following)
            CreatorType.Channel -> buildChannelRequest(creator, following)
        }
        return requestClient.newCall(request).awaitResult(creator.type, following)
    }

    private fun buildUserRequest(creator: Creator, following: Boolean?): Request {
        val url = endpoint.newBuilder().addPathSegment("${creator.id}.json").build()
        return Request.Builder().url(url)
            .header("Accept", "application/json").header("User-Agent", ClientIdentity.USER_AGENT)
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("X-Request-With", "https://www.nicovideo.jp")
            .header("Origin", "https://www.nicovideo.jp").header("Referer", "https://www.nicovideo.jp/")
            .apply {
                when (following) {
                    true -> post(OneShotEmptyBody())
                    false -> delete(OneShotEmptyBody())
                    null -> get()
                }
            }.build()
    }

    private fun buildChannelRequest(creator: Creator, following: Boolean?): Request {
        val builder = Request.Builder()
            .header("Accept", "application/json").header("User-Agent", ClientIdentity.USER_AGENT)
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("Origin", "https://www.nicovideo.jp").header("Referer", "https://www.nicovideo.jp/")
        if (following == null) {
            val url = channelEndpoint.newBuilder()
                .addPathSegments("followees/channel")
                .addPathSegment(creator.id)
                .build()
            return builder.url(url).get().build()
        }
        val channelId = creator.id.toLongOrNull() ?: throw FollowException("频道编号无效，无法关注。")
        val payload = buildJsonObject {
            put("channelId", channelId)
            put("mode", if (following) "add" else "delete")
        }.toString()
        val url = channelEndpoint.newBuilder().addPathSegment("follow").build()
        return builder.url(url)
            .header("X-Requested-With", "https://www.nicovideo.jp")
            .post(OneShotJsonBody(payload))
            .build()
    }

    private suspend fun Call.awaitResult(type: CreatorType, desired: Boolean?): Boolean = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(
                    FollowException(if (desired == null) "关注状态加载失败，请检查网络后重试。"
                        else "未能确认关注操作结果，请刷新状态后重试。"),
                )
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (!it.isSuccessful) throw serviceError(it.code, type)
                        val body = it.body?.readBoundedString() ?: invalidResponse()
                        val root = try { Json.parseToJsonElement(body) as? JsonObject ?: invalidResponse() }
                        catch (_: kotlinx.serialization.SerializationException) { invalidResponse() }
                        val meta = root["meta"] as? JsonObject ?: invalidResponse()
                        val status = (meta["status"] as? JsonPrimitive)?.intOrNull ?: invalidResponse()
                        if (status != 200) throw serviceError(status, type)
                        val data = root["data"] as? JsonObject
                        val field = data?.get("following")
                        // The official write endpoint can acknowledge success without a data object.
                        // GET must contain a Boolean: absent/unknown is never treated as unfollowed.
                        if (field == null && desired != null) desired
                        else (field as? JsonPrimitive)?.takeUnless { value -> value.isString }
                            ?.booleanOrNull ?: invalidResponse()
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: Exception) {
                    val safeError = error as? FollowException ?: FollowException(
                        if (desired == null) "关注状态加载失败，请稍后重试。"
                        else "未能确认关注操作结果，请刷新状态后重试。",
                    )
                    if (continuation.isActive) continuation.resumeWithException(safeError)
                }
            }
        })
    }

    companion object {
        const val ENDPOINT = "https://user-follow-api.nicovideo.jp/v1/user/followees/niconico-users/"
        const val CHANNEL_ENDPOINT = "https://public-api.ch.nicovideo.jp/v1/user/"
    }
}

/** OkHttp may follow up a 503 + Retry-After: 0 even with connection retries disabled. */
private class OneShotEmptyBody : RequestBody() {
    override fun contentType() = null
    override fun contentLength() = 0L
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) = Unit
}

private class OneShotJsonBody(json: String) : RequestBody() {
    private val bytes = json.toByteArray(Charsets.UTF_8)
    override fun contentType() = JSON_MEDIA_TYPE
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private fun invalidResponse(): Nothing = throw FollowException("关注服务返回了无法识别的数据，请刷新状态后重试。")
private fun serviceError(status: Int, type: CreatorType) = FollowException(when (status) {
    400 -> if (type == CreatorType.Channel) "无法完成关注操作，请检查目标频道或账号限制。"
        else "无法完成关注操作，请检查目标用户或账号限制。"
    401 -> "登录已失效，请重新登录后再试。"
    403 -> "服务拒绝关注请求，请检查账号权限或稍后重试。"
    404 -> if (type == CreatorType.Channel) "未找到此频道，可能已关闭。" else "未找到这位 UP 主，可能已注销。"
    409 -> "关注状态已变化，请刷新后重试。"
    429 -> "关注请求过于频繁，请稍后重试。"
    else -> "关注服务暂时不可用（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401)
