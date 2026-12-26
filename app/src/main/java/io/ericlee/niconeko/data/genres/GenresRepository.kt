package io.ericlee.niconeko.data.genres

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.NetworkClient

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Official identifier and original label. Translation belongs to presentation only. */
data class VideoGenre(val key: String, val label: String)

/** Current video genres; these differ from ranking BFF's featured ranking lists. */
class GenresRepository(
    private val client: OkHttpClient = NetworkClient.newBuilder(
        connectTimeoutSeconds = 15,
        readTimeoutSeconds = 20,
        callTimeoutSeconds = 25,
    ).build(),
    private val endpoint: HttpUrl = "https://nvapi.nicovideo.jp/v2/genres".toHttpUrl(),
) {
    suspend fun load(): List<VideoGenre> = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(endpoint)
            .header("Accept", "application/json")
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("X-Request-With", "https://www.nicovideo.jp")
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/")
            .header("User-Agent", ClientIdentity.USER_AGENT).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("官方分区加载失败，请检查网络后重试。"))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!it.isSuccessful) throw IOException("官方分区加载失败（HTTP ${it.code}），请稍后重试。")
                        val genres = parseGenres(it.body?.readBoundedString().orEmpty())
                        if (continuation.isActive) continuation.resume(genres)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }
}

internal fun parseGenres(text: String): List<VideoGenre> {
    val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        ?: throw IOException("官方分区目录暂时无法读取，请重试。")
    val status = ((root["meta"] as? JsonObject)?.get("status") as? JsonPrimitive)?.intOrNull
    if (status != 200) throw IOException("官方分区服务暂不可用，请稍后重试。")
    val items = (root["data"] as? JsonObject)?.get("genres") as? JsonArray
        ?: throw IOException("官方分区目录暂时无法读取，请重试。")
    val genres = items.map { element ->
        val item = element as? JsonObject ?: throw IOException("官方分区目录暂时无法读取，请重试。")
        val key = (item["key"] as? JsonPrimitive)?.contentOrNull?.takeIf { GENRE_KEY_PATTERN.matches(it) }
            ?: throw IOException("官方分区目录暂时无法读取，请重试。")
        val label = (item["label"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("官方分区目录暂时无法读取，请重试。")
        VideoGenre(key, label)
    }.distinctBy { it.key }
    if (genres.isEmpty()) throw IOException("官方分区目录暂为空，请稍后重试。")
    return genres
}

private val GENRE_KEY_PATTERN = Regex("[a-z][a-z0-9_]*")
