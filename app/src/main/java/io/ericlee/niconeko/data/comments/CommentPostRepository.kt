package io.ericlee.niconeko.data.comments

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.AccountCookieJar
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** Safe watch metadata only: authorization keys are acquired inside the repository. */
data class CommentPostTarget(
    val threadId: String,
    val server: String,
    val is184Forced: Boolean = false,
)

class CommentPostException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface CommentPostSource {
    suspend fun post(
        videoId: String,
        target: CommentPostTarget,
        body: String,
        positionMs: Long,
        commands: List<String> = listOf("184"),
    ): DanmakuComment
}

/** Writes once with a fresh post key. Neither network failures nor rejected keys are retried. */
class CommentPostRepository internal constructor(
    private val sessionCookie: () -> String?,
    private val client: OkHttpClient = NetworkClient.shared,
    private val keyEndpoint: HttpUrl = "https://nvapi.nicovideo.jp/v1/comment/keys/post".toHttpUrl(),
    private val postEndpoint: HttpUrl? = null,
    private val solveChallenge: (suspend (siteKey: String) -> String?)? = null,
) : CommentPostSource {
    override suspend fun post(
        videoId: String,
        target: CommentPostTarget,
        body: String,
        positionMs: Long,
        commands: List<String>,
    ): DanmakuComment {
        if (!VIDEO_ID_PATTERN.matches(videoId)) throw CommentPostException("无效的视频编号，无法发送弹幕。")
        if (target.threadId.toLongOrNull()?.let { it > 0 } != true) throw CommentPostException("这个视频没有可发送的弹幕线程。")
        val server = target.server.toHttpUrlOrNull()
        if (server == null || !server.isHttps || server.port != 443 || server.username.isNotEmpty() ||
            server.password.isNotEmpty() || !(server.host == "nvcomment.nicovideo.jp" ||
                server.host.endsWith(".nvcomment.nicovideo.jp"))) {
            throw CommentPostException("这个视频的弹幕服务地址暂不受支持。")
        }
        if (body.isBlank()) throw CommentPostException("请输入弹幕内容。")
        if (commentBodyCodePointCount(body) > MAX_BODY_CODE_POINTS) throw CommentPostException("弹幕最多可输入 $MAX_BODY_CODE_POINTS 个字符。")
        if (body.any { it == '\u0000' || (it.code < 32 && it !in "\n\t") }) throw CommentPostException("弹幕含有不支持的字符。")
        if (positionMs !in 0..Int.MAX_VALUE.toLong()) throw CommentPostException("播放位置无效，请重新打开弹幕输入框。")
        val validatedCommands = try { validateCommentCommands(commands) }
        catch (error: CommentCommandException) { throw CommentPostException(error.message ?: "弹幕命令无效。") }
        val style = (validatedCommands + if (target.is184Forced) listOf("184") else emptyList()).distinct()
        val session = sessionCookie()?.takeIf { it.isNotBlank() }
            ?: throw CommentPostException("登录后即可发送弹幕。", requiresLogin = true)
        val requestClient = client.newBuilder().cookieJar(AccountCookieJar { session })
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val keyUrl = keyEndpoint.newBuilder().addQueryParameter("threadId", target.threadId).build()
        val keyData = requestClient.newCall(headers(Request.Builder().url(keyUrl), videoId).get().build())
            .awaitData(writing = false)
        val key = keyData.text("postKey")?.takeIf { it.isNotBlank() && it.length <= 16384 }
            ?: throw CommentPostException("未取得弹幕发送凭证，请重新登录或稍后重试。")
        currentCoroutineContext().ensureActive()
        if (sessionCookie() != session) throw CommentPostException("登录状态已变化，请重新打开弹幕输入框。", requiresLogin = true)
        val challenge = keyData["challenge"] as? JsonObject
        val challengeToken = if (challenge?.bool("isRequired") == true) {
            val siteKey = challenge.text("siteKey")?.takeIf {
                it.isNotBlank() && it.length <= 256 && it.all { char -> (char.isLetterOrDigit() && char.code < 128) || char in "_-" }
            } ?: throw CommentPostException("弹幕发送的人机验证信息无效，请重新打开输入框。")
            val solver = solveChallenge ?: throw CommentPostException("发送这条弹幕需要完成人机验证。")
            val token = try { solver(siteKey) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { throw CommentPostException("人机验证未完成，请重试。") }
            token?.takeIf { it.isNotBlank() && it.length <= 16384 }
                ?: throw CommentPostException("人机验证未完成，请重试。")
        } else null
        currentCoroutineContext().ensureActive()
        if (sessionCookie() != session) throw CommentPostException("登录状态已变化，请重新打开弹幕输入框。", requiresLogin = true)
        val payload = buildJsonObject {
            put("videoId", videoId)
            put("body", body)
            put("commands", JsonArray(style.map(::JsonPrimitive)))
            put("vposMs", positionMs)
            put("postKey", key)
            if (challengeToken != null) put("challengeToken", challengeToken)
        }
        val postUrl = (postEndpoint ?: server).newBuilder().encodedPath("/v1/threads/${target.threadId}/comments")
            .query(null).fragment(null).build()
        val data = requestClient.newCall(headers(Request.Builder().url(postUrl), videoId)
            .header("X-Client-Os-Type", "others")
            .post(OneShotCommentBody(payload.toString())).build()).awaitData(writing = true)
        val id = data.text("id")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: invalidPostResponse()
        val commentNo = (data["no"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { it > 0 } ?: invalidPostResponse()
        // The response supplies id/no, not a comment object. Display only the acknowledged post,
        // preserving its captured video position; subsequent reads deduplicate by the server id.
        return DanmakuComment(
            id = "${target.threadId}:main:$id",
            body = body,
            positionMs = positionMs,
            commands = style,
            threadId = target.threadId,
            fork = "main",
            commentNo = commentNo,
            isMyPost = true,
        )
    }

    private fun headers(builder: Request.Builder, videoId: String) = builder
        .header("Accept", "application/json").header("User-Agent", ClientIdentity.USER_AGENT)
        .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
        .header("X-Request-With", "https://www.nicovideo.jp")
        .header("Origin", "https://www.nicovideo.jp")
        .header("Referer", "https://www.nicovideo.jp/watch/$videoId")

    private suspend fun Call.awaitData(writing: Boolean): JsonObject = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(CommentPostException(
                    if (writing) "未能确认弹幕发送结果，请先刷新弹幕，避免重复发送。"
                    else "无法取得弹幕发送凭证，请检查网络后重试。",
                ))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val data = response.use {
                        val body = it.body ?: throw CommentPostException("弹幕服务没有返回内容。")
                        if (body.contentLength() > MAX_RESPONSE_BYTES || body.source().request(MAX_RESPONSE_BYTES + 1)) {
                            throw CommentPostException("弹幕服务返回数据过大，请稍后重试。")
                        }
                        parseCommentPostResponse(it.code, body.source().readUtf8())
                    }
                    if (continuation.isActive) continuation.resume(data)
                } catch (error: Exception) {
                    val safeError = error as? CommentPostException ?: CommentPostException(
                        if (writing) "未能确认弹幕发送结果，请先刷新弹幕，避免重复发送。"
                        else "弹幕发送凭证暂时无法读取，请稍后重试。",
                    )
                    if (continuation.isActive) continuation.resumeWithException(safeError)
                }
            }
        })
    }

    companion object {
        /** Client input bound; server-side account and content limits remain authoritative. */
        const val MAX_BODY_CODE_POINTS = 75
        private const val MAX_RESPONSE_BYTES = 1024L * 1024
        private val VIDEO_ID_PATTERN = Regex("(?:sm|nm|so)?[0-9]+")
    }
}

/** Use only the default active regular thread selected by watch data, never an owner/easy fork. */
fun parseCommentPostTarget(comment: JsonObject?): CommentPostTarget? {
    val server = (comment?.get("nvComment") as? JsonObject)?.text("server") ?: return null
    val thread = (comment["threads"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull {
        it.bool("isActive") == true && it.bool("isDefaultPostTarget") == true &&
            it.text("forkLabel") == "main" && it.bool("isOwnerThread") != true
    } ?: return null
    val id = thread.text("id")?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true } ?: return null
    return CommentPostTarget(id, server, thread.bool("is184Forced") == true)
}

fun commentBodyCodePointCount(body: String): Int = body.codePointCount(0, body.length)

internal fun parseCommentPostResponse(httpStatus: Int, body: String): JsonObject {
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val meta = root?.get("meta") as? JsonObject
    val status = (meta?.get("status") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    val code = meta?.text("errorCode").orEmpty()
    if (httpStatus !in 200..299 || (status != null && status !in 200..299) || code.isNotEmpty()) {
        throw commentPostServiceError(if (httpStatus !in 200..299) httpStatus else status ?: httpStatus, code)
    }
    if (status == null) invalidPostResponse()
    return root?.get("data") as? JsonObject ?: invalidPostResponse()
}

private fun commentPostServiceError(status: Int, code: String) = CommentPostException(when {
    status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION", "SESSION_EXPIRED") ->
        "登录已失效，请重新登录后发送弹幕。"
    code.contains("EXPIRED") || code.contains("INVALID_TOKEN") || code.contains("INVALID_POST_KEY") ->
        "弹幕发送凭证已失效，请重新打开输入框后重试。"
    code.contains("PREMIUM") || code.contains("MEMBER") || code.contains("PAYMENT") || code.contains("PURCHASE") ->
        "发送弹幕需要相应会员或购买权限，当前账号未满足要求。"
    code.contains("TOO_LONG") || code.contains("BODY_LENGTH") -> "弹幕超过服务端允许的长度，请缩短后重试。"
    code.contains("NG") || code.contains("BANNED") || code.contains("RESTRICTED") || code.contains("COMMENT_NOT_ALLOWED") ->
        "服务端禁止当前账号或这个视频发送弹幕，请检查账号和视频限制。"
    status == 429 || code.contains("RATE_LIMIT") || code.contains("TOO_MANY") -> "弹幕发送过于频繁，请稍后再试。"
    status == 403 -> "服务端拒绝发送弹幕，请检查账号权限或视频评论限制。"
    status == 404 -> "这个视频或弹幕线程已不可用，请重新打开视频。"
    status == 409 -> "服务端检测到重复或冲突的弹幕，请刷新弹幕后再试。"
    status == 400 -> "服务端未接受这条弹幕，请检查内容或重新打开视频。"
    else -> "弹幕服务暂不可用（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION", "SESSION_EXPIRED"))

private fun invalidPostResponse(): Nothing = throw CommentPostException("未能确认弹幕发送结果，请先刷新弹幕，避免重复发送。")
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.bool(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

/** A one-shot body also suppresses OkHttp follow-ups such as 503 with Retry-After: 0. */
private class OneShotCommentBody(private val json: String) : RequestBody() {
    private val bytes = json.toByteArray(Charsets.UTF_8)
    override fun contentType() = "application/json; charset=UTF-8".toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
}
