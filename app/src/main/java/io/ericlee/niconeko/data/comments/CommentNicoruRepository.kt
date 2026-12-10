package io.ericlee.niconeko.data.comments

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.AccountCookieJar
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

data class CommentNicoruResult(
    val nicoruId: String,
    val nicoruCount: Int,
)

class CommentNicoruException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface CommentNicoruSource {
    suspend fun nicoru(
        videoId: String,
        serverUrl: String,
        comment: DanmakuComment,
    ): CommentNicoruResult
}

/**
 * Real Niconico Nicoru ("微笑") operation for video comments:
 * 1. GET https://nvapi.nicovideo.jp/v1/comment/keys/nicoru?threadId=...&fork=... (authenticated)
 * 2. POST {nvCommentServer}/v1/threads/{threadId}/nicorus?pc=1 (authorized by nicoruKey)
 */
class CommentNicoruRepository internal constructor(
    private val sessionCookie: () -> String?,
    private val client: OkHttpClient = NetworkClient.shared,
    private val keyEndpoint: HttpUrl = "https://nvapi.nicovideo.jp/v1/comment/keys/nicoru".toHttpUrl(),
    private val nicoruEndpoint: HttpUrl? = null,
) : CommentNicoruSource {
    override suspend fun nicoru(
        videoId: String,
        serverUrl: String,
        comment: DanmakuComment,
    ): CommentNicoruResult {
        if (!VIDEO_ID_PATTERN.matches(videoId)) throw CommentNicoruException("无效的视频编号，无法进行微笑操作。")
        if (comment.threadId.toLongOrNull()?.let { it > 0 } != true ||
            comment.fork !in VALID_FORKS ||
            comment.commentNo <= 0L) {
            throw CommentNicoruException("这条弹幕暂不支持微笑操作。")
        }
        val server = serverUrl.toHttpUrlOrNull()
        if (server == null || !server.isHttps || server.port != 443 || server.username.isNotEmpty() ||
            server.password.isNotEmpty() || !(server.host == "nvcomment.nicovideo.jp" ||
                server.host.endsWith(".nvcomment.nicovideo.jp"))) {
            throw CommentNicoruException("这个视频的弹幕服务地址暂不受支持。")
        }
        val session = sessionCookie()?.takeIf { it.isNotBlank() }
            ?: throw CommentNicoruException("登录后即可为弹幕点微笑。", requiresLogin = true)
        val keyClient = client.newBuilder().cookieJar(AccountCookieJar { session })
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val keyUrl = keyEndpoint.newBuilder()
            .addQueryParameter("threadId", comment.threadId)
            .addQueryParameter("fork", comment.fork)
            .build()
        val keyData = keyClient.newCall(nvapiHeaders(Request.Builder().url(keyUrl), videoId).get().build())
            .awaitData(writing = false)
        val nicoruKey = keyData.text("nicoruKey")?.takeIf { it.isNotBlank() && it.length <= 16384 }
            ?: throw CommentNicoruException("未取得微笑操作凭证，请重新登录或稍后重试。")
        currentCoroutineContext().ensureActive()
        if (sessionCookie() != session) {
            throw CommentNicoruException("登录状态已变化，请重新尝试微笑操作。", requiresLogin = true)
        }
        val payload = buildJsonObject {
            put("videoId", videoId)
            put("fork", comment.fork)
            put("no", comment.commentNo)
            put("content", comment.body)
            put("nicoruKey", nicoruKey)
        }
        val postUrl = (nicoruEndpoint ?: server).newBuilder()
            .encodedPath("/v1/threads/${comment.threadId}/nicorus")
            .query(null)
            .fragment(null)
            .addQueryParameter("pc", "1")
            .build()
        val nicoruClient = client.newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val data = nicoruClient.newCall(
            Request.Builder().url(postUrl)
                .header("Accept", "application/json")
                .header("User-Agent", ClientIdentity.USER_AGENT)
                .header("X-Frontend-Id", "6")
                .header("X-Frontend-Version", "0")
                .header("X-Client-Os-Type", "others")
                .header("Origin", "https://www.nicovideo.jp")
                .header("Referer", "https://www.nicovideo.jp/watch/$videoId")
                .post(OneShotNicoruBody(payload.toString()))
                .build(),
        ).awaitData(writing = true)
        val nicoruId = data.text("nicoruId")?.takeIf { it.isNotBlank() && it.length <= 256 }
            ?: invalidNicoruResponse()
        val nicoruCount = (data["nicoruCount"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?.takeIf { it >= 0 } ?: invalidNicoruResponse()
        return CommentNicoruResult(nicoruId = nicoruId, nicoruCount = nicoruCount)
    }

    private fun nvapiHeaders(builder: Request.Builder, videoId: String) = builder
        .header("Accept", "application/json")
        .header("User-Agent", ClientIdentity.USER_AGENT)
        .header("X-Frontend-Id", "6")
        .header("X-Frontend-Version", "0")
        .header("X-Request-With", "https://www.nicovideo.jp")
        .header("Origin", "https://www.nicovideo.jp")
        .header("Referer", "https://www.nicovideo.jp/watch/$videoId")

    private suspend fun Call.awaitData(writing: Boolean): JsonObject = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(CommentNicoruException(
                    if (writing) "未能确认微笑操作结果，请稍后刷新评论查看。"
                    else "无法取得微笑操作凭证，请检查网络后重试。",
                ))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val data = response.use {
                        val body = it.body ?: throw CommentNicoruException("弹幕服务没有返回内容。")
                        if (body.contentLength() > MAX_RESPONSE_BYTES || body.source().request(MAX_RESPONSE_BYTES + 1)) {
                            throw CommentNicoruException("弹幕服务返回数据过大，请稍后重试。")
                        }
                        parseCommentNicoruResponse(it.code, body.source().readUtf8())
                    }
                    if (continuation.isActive) continuation.resume(data)
                } catch (error: Exception) {
                    val safeError = error as? CommentNicoruException ?: CommentNicoruException(
                        if (writing) "未能确认微笑操作结果，请稍后刷新评论查看。"
                        else "微笑操作凭证暂时无法读取，请稍后重试。",
                    )
                    if (continuation.isActive) continuation.resumeWithException(safeError)
                }
            }
        })
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 1024L * 1024
        private val VIDEO_ID_PATTERN = Regex("(?:sm|nm|so)?[0-9]+")
        private val VALID_FORKS = setOf("main", "owner", "easy")
    }
}

internal fun parseCommentNicoruResponse(httpStatus: Int, body: String): JsonObject {
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val meta = root?.get("meta") as? JsonObject
    val status = (meta?.get("status") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    val code = meta?.text("errorCode").orEmpty()
    if (httpStatus !in 200..299 || (status != null && status !in 200..299) || code.isNotEmpty()) {
        throw commentNicoruServiceError(if (httpStatus !in 200..299) httpStatus else status ?: httpStatus, code)
    }
    if (status == null) invalidNicoruResponse()
    return root?.get("data") as? JsonObject ?: invalidNicoruResponse()
}

private fun commentNicoruServiceError(status: Int, code: String) = CommentNicoruException(when {
    status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION", "SESSION_EXPIRED") ->
        "登录已失效，请重新登录后再使用微笑操作。"
    code.contains("EXPIRED") || code.contains("INVALID_TOKEN") || code.contains("INVALID_KEY") || code.contains("INVALID_NICORU_KEY") ->
        "微笑操作凭证已失效，请重试。"
    code == "PREMIUM_ONLY" || code == "FORBIDDEN" || code.contains("PREMIUM") || code.contains("MEMBER") ->
        "当前账号的微笑权限或次数已达限制，可能需要 Niconico 会员。"
    status == 409 || code.contains("ALREADY") || code.contains("CONFLICT") ->
        "你已经对这条弹幕点过微笑了。"
    status == 429 || code.contains("RATE_LIMIT") || code.contains("TOO_MANY") ->
        "微笑操作过于频繁，请稍后再试。"
    status == 403 -> "服务端拒绝了此次微笑操作，请检查账号权限。"
    status == 404 -> "这条弹幕或评论线程已不可用。"
    status == 400 -> "服务端未接受此次微笑操作，请刷新评论后再试。"
    else -> "微笑操作失败（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION", "SESSION_EXPIRED"))

private fun invalidNicoruResponse(): Nothing = throw CommentNicoruException("未能确认微笑操作结果，请稍后刷新评论查看。")
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull

private class OneShotNicoruBody(private val json: String) : RequestBody() {
    private val bytes = json.toByteArray(Charsets.UTF_8)
    override fun contentType() = "text/plain; charset=UTF-8".toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
}
