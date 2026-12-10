package io.ericlee.niconeko.data.comments

import io.ericlee.niconeko.data.ClientIdentity

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class DanmakuComment(
    val id: String,
    val body: String,
    val positionMs: Long,
    val commands: List<String> = emptyList(),
    val userId: String = "",
    val score: Int = 0,
    val postedAt: String = "",
    val threadId: String = "",
    val fork: String = "",
    val commentNo: Long = 0L,
    val nicoruCount: Int = 0,
    val nicoruId: String? = null,
    val isMyPost: Boolean = false,
)

class CommentLoadException(message: String, val requiresLogin: Boolean = false) : IOException(message)

/** Video comments and the on-screen danmaku are two views of the same real nvComment threads. */
class CommentRepository internal constructor(private val client: OkHttpClient, private val endpoint: HttpUrl? = null) {
    suspend fun load(nvComment: JsonObject): List<DanmakuComment> = withContext(Dispatchers.IO) {
        val server = (nvComment["server"] as? JsonPrimitive)?.contentOrNull?.toHttpUrlOrNull()
            ?: throw CommentLoadException("这个视频暂时没有可用的评论服务。")
        if (!server.isHttps || server.port != 443 || server.username.isNotEmpty() || server.password.isNotEmpty() ||
            !(server.host == "nvcomment.nicovideo.jp" || server.host.endsWith(".nvcomment.nicovideo.jp"))) {
            throw CommentLoadException("这个视频的评论服务地址暂不受支持。")
        }
        val threadKey = (nvComment["threadKey"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() && it.length <= 16384 }
            ?: throw CommentLoadException("评论凭证已失效，请重新打开视频。")
        val params = nvComment["params"] as? JsonObject
            ?: throw CommentLoadException("这个视频暂时没有可用的评论线程。")
        val targets = params["targets"] as? JsonArray
            ?: throw CommentLoadException("这个视频暂时没有可用的评论线程。")
        if (targets.size > 32 || targets.any { value ->
                val target = value as? JsonObject
                val id = (target?.get("id") as? JsonPrimitive)?.contentOrNull
                val fork = (target?.get("fork") as? JsonPrimitive)?.contentOrNull
                id?.toLongOrNull()?.let { it > 0 } != true || fork !in setOf("main", "owner", "easy")
            }) throw CommentLoadException("这个视频的评论线程暂时无法读取。")
        if (targets.isEmpty()) return@withContext emptyList()
        val payload = buildJsonObject {
            put("additionals", buildJsonObject {})
            put("params", params)
            put("threadKey", threadKey)
        }
        val url = (endpoint ?: server).newBuilder().encodedPath("/v1/threads").query(null).fragment(null)
            .addQueryParameter("pc", "1").build()
        val request = Request.Builder().url(url)
            .header("X-Frontend-Id", "6")
            .header("X-Frontend-Version", "0")
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/")
            .post(payload.toString().toRequestBody("text/plain;charset=UTF-8".toMediaType()))
            .build()
        client.newBuilder().followRedirects(false).followSslRedirects(false).build()
            .newCall(request).awaitComments()
    }

    private suspend fun Call.awaitComments(): List<DanmakuComment> = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(CommentLoadException("评论加载失败，请检查网络后重试。"))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val body = response.body ?: throw CommentLoadException("评论服务没有返回内容。")
                        if (body.contentLength() > MAX_COMMENT_RESPONSE_BYTES) throw oversizedCommentResponse()
                        val source = body.source()
                        if (source.request(MAX_COMMENT_RESPONSE_BYTES + 1)) throw oversizedCommentResponse()
                        val comments = parseComments(source.readUtf8(), response.code)
                        if (continuation.isActive) continuation.resume(comments)
                    }
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(
                        error as? CommentLoadException ?: CommentLoadException("评论数据暂时无法读取，请稍后重试。"))
                }
            }
        })
    }
}

internal fun parseComments(body: String, httpStatus: Int = 200): List<DanmakuComment> {
    if (body.length > MAX_COMMENT_RESPONSE_BYTES) throw oversizedCommentResponse()
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val meta = root?.get("meta") as? JsonObject
    val status = (meta?.get("status") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    val code = (meta?.get("errorCode") as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (httpStatus !in 200..299 || (status != null && status != 200) || code.isNotEmpty()) {
        throw commentLoadServiceError(if (httpStatus !in 200..299) httpStatus else status ?: httpStatus, code)
    }
    if (status != 200) throw invalidCommentResponse()
    val threads = (root?.get("data") as? JsonObject)?.get("threads") as? JsonArray ?: throw invalidCommentResponse()
    val comments = linkedMapOf<String, DanmakuComment>()
    threads.forEach threadLoop@ { thread ->
        val item = thread as? JsonObject ?: return@threadLoop
        val threadId = (item["id"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true } ?: return@threadLoop
        val fork = when ((item["fork"] as? JsonPrimitive)?.contentOrNull) {
            "main", "0" -> "main"
            "owner", "1" -> "owner"
            "easy", "2" -> "easy"
            else -> return@threadLoop
        }
        val entries = item["comments"] as? JsonArray ?: throw invalidCommentResponse()
        entries.forEach commentLoop@ { element ->
            if (comments.size >= MAX_VIDEO_COMMENTS) return@commentLoop
            val comment = element as? JsonObject ?: return@commentLoop
            val text = (comment["body"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() && it.length <= 4096 } ?: return@commentLoop
            val position = (comment["vposMs"] as? JsonPrimitive)?.longOrNull
                ?.takeIf { it in 0..Int.MAX_VALUE.toLong() } ?: return@commentLoop
            val id = (comment["id"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return@commentLoop
            val parsed = DanmakuComment(
                id = "$threadId:$fork:$id",
                positionMs = position,
                body = text,
                commands = (comment["commands"] as? JsonArray).orEmpty()
                    .asSequence().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { value -> value.length <= 32 } }
                    .take(32).toList(),
                userId = (comment["userId"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(256),
                score = (comment["score"] as? JsonPrimitive)?.intOrNull ?: 0,
                postedAt = (comment["postedAt"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(128),
                threadId = threadId,
                fork = fork,
                commentNo = (comment["no"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                    ?.takeIf { it > 0 } ?: 0L,
                nicoruCount = (comment["nicoruCount"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                    ?.coerceAtLeast(0) ?: 0,
                nicoruId = (comment["nicoruId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?.takeIf { it.isNotBlank() && it.length <= 256 },
                isMyPost = (comment["isMyPost"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true,
            )
            comments.putIfAbsent(parsed.id, parsed)
        }
    }
    return comments.values.sortedBy { it.positionMs }
}

const val MAX_VIDEO_COMMENTS = 10_000
private const val MAX_COMMENT_RESPONSE_BYTES = 8L * 1024 * 1024
private fun oversizedCommentResponse() = CommentLoadException("评论数据过大，请稍后重试。")
private fun invalidCommentResponse() = CommentLoadException("评论数据暂时无法读取，请稍后重试。")
private fun commentLoadServiceError(status: Int, code: String) = CommentLoadException(when {
    status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION") -> "登录后才能读取这个视频的评论。"
    code.contains("EXPIRED") || code.contains("INVALID_TOKEN") -> "评论凭证已失效，请重新打开视频。"
    code.contains("PREMIUM") || code.contains("MEMBER") || code.contains("PURCHASE") || code.contains("PAYMENT") ->
        "读取评论需要相应会员或购买权限。"
    status == 429 || code.contains("RATE_LIMIT") || code.contains("TOO_MANY") -> "评论读取过于频繁，请稍后再试。"
    status == 403 -> "服务端拒绝读取评论，请检查账号或视频访问权限。"
    status == 404 -> "这个视频或评论线程已不可用。"
    else -> "评论服务暂不可用，请稍后重试。"
}, requiresLogin = status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION"))
