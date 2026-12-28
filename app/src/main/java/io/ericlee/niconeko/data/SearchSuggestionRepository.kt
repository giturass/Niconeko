package io.ericlee.niconeko.data

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

fun interface SearchSuggestionSource {
    suspend fun suggest(query: String): List<String>
}

/** The web header requests tag candidates without credentials, even when signed in. */
class SearchSuggestionRepository(
    client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
) : SearchSuggestionSource {
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .build()

    override suspend fun suggest(query: String): List<String> {
        if (query.isBlank() || query.length > MAX_QUERY_LENGTH) return emptyList()
        val request = Request.Builder().url(endpoint.newBuilder().addPathSegment(query).build())
            .header("Accept", "application/json")
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/").build()
        return parseSearchSuggestions(client.newCall(request).awaitBody())
    }

    companion object {
        const val ENDPOINT = "https://sug.search.nicovideo.jp/suggestion/expand/"
        const val MAX_QUERY_LENGTH = 512
    }
}

internal fun parseSearchSuggestions(body: String): List<String> {
    val root = try { Json.parseToJsonElement(body) as? JsonObject }
    catch (_: SerializationException) { null }
    val candidates = root?.get("candidates") as? JsonArray ?: throw IOException("联想词返回了无法读取的数据。")
    return candidates.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
        .filter { it.isNotBlank() && it.length <= SearchSuggestionRepository.MAX_QUERY_LENGTH }
        .distinct().take(10)
}

private suspend fun Call.awaitBody(): String = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use {
                try {
                    if (!it.isSuccessful) throw IOException("联想词加载失败（${it.code}）。")
                    val body = it.body ?: throw IOException("联想词没有返回内容。")
                    val maxBytes = 64 * 1024L
                    if (body.contentLength() > maxBytes || body.source().request(maxBytes + 1)) {
                        throw IOException("联想词返回了无法读取的数据。")
                    }
                    val text = body.source().readUtf8()
                    if (continuation.isActive) continuation.resume(text)
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        }
    })
}
