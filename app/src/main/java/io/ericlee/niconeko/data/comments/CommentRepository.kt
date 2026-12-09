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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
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
)

/** Fetches public comments using the short-lived guest thread key supplied by watch metadata. */
class CommentRepository(private val client: OkHttpClient) {
    suspend fun load(nvComment: JsonObject): List<DanmakuComment> = withContext(Dispatchers.IO) {
        val server = nvComment["server"]?.jsonPrimitive?.contentOrNull?.toHttpUrlOrNull()
            ?: throw IOException("这个视频暂时没有可用的弹幕服务。")
        require(server.isHttps && (server.host == "nvcomment.nicovideo.jp" ||
            server.host.endsWith(".nvcomment.nicovideo.jp"))) { "Invalid comment server" }
        val threadKey = nvComment["threadKey"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: throw IOException("弹幕凭证已失效，请重新打开视频。")
        val params = nvComment["params"] as? JsonObject
            ?: throw IOException("这个视频暂时没有可用的弹幕。")
        val payload = buildJsonObject {
            put("additionals", buildJsonObject {})
            put("params", params)
            put("threadKey", threadKey)
        }
        val url = server.newBuilder().encodedPath("/v1/threads").query(null)
            .addQueryParameter("pc", "1").build()
        val request = Request.Builder().url(url)
            .header("X-Frontend-Id", "6")
            .header("X-Frontend-Version", "0")
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/")
            .post(payload.toString().toRequestBody("text/plain;charset=UTF-8".toMediaType()))
            .build()
        val body = client.newCall(request).awaitBody()
        parseComments(body)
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
                        if (!response.isSuccessful) throw IOException("弹幕加载失败（${response.code}），请稍后重试。")
                        val body = response.body?.string() ?: throw IOException("弹幕服务没有返回内容。")
                        if (continuation.isActive) continuation.resume(body)
                    }
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }
}

internal fun parseComments(body: String): List<DanmakuComment> {
    val root = try {
        Json.parseToJsonElement(body).jsonObject
    } catch (error: Exception) {
        throw IOException("弹幕数据暂时无法读取。", error)
    }
    if (((root["meta"] as? JsonObject)?.get("status") as? JsonPrimitive)?.intOrNull != 200) {
        throw IOException("弹幕服务暂不可用，请重新打开视频。")
    }
    val threads = (root["data"] as? JsonObject)?.get("threads") as? JsonArray ?: return emptyList()
    return threads.flatMap { thread ->
        val item = thread as? JsonObject ?: return@flatMap emptyList()
        val threadId = (item["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val fork = (item["fork"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        (item["comments"] as? JsonArray).orEmpty().mapNotNull { element ->
            val comment = element as? JsonObject ?: return@mapNotNull null
            val text = (comment["body"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val position = (comment["vposMs"] as? JsonPrimitive)?.longOrNull
                ?.takeIf { it >= 0 } ?: return@mapNotNull null
            val id = (comment["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            DanmakuComment(
                id = "$threadId:$fork:$id",
                positionMs = position,
                body = text,
                commands = (comment["commands"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                userId = (comment["userId"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                score = (comment["score"] as? JsonPrimitive)?.intOrNull ?: 0,
                postedAt = (comment["postedAt"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            )
        }
    }.distinctBy { it.id }.sortedBy { it.positionMs }
}
