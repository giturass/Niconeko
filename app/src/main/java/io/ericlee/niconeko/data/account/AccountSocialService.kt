package io.ericlee.niconeko.data.account

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.NetworkClient
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class AccountSocialCounts(val followerCount: Long?, val followingCount: Long?)

interface AccountSocialSource {
    suspend fun counts(userId: String): AccountSocialCounts
}

/** Public user profile counts; a failed request never invalidates an account session. */
class AccountSocialService(
    client: OkHttpClient = NetworkClient.shared,
    private val base: HttpUrl = "https://nvapi.nicovideo.jp/".toHttpUrl(),
) : AccountSocialSource {
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).build()

    override suspend fun counts(userId: String): AccountSocialCounts {
        require(userId.toLongOrNull()?.let { it > 0 } == true && userId.all(Char::isDigit)) { "账号编号无效。" }
        val url = base.newBuilder().addPathSegments("v1/users/$userId").build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(Request.Builder().url(url)
                .header("Accept", "application/json")
                .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
                .header("Origin", "https://www.nicovideo.jp")
                .header("Referer", "https://www.nicovideo.jp/")
                .header("User-Agent", ClientIdentity.USER_AGENT).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        IOException("粉丝和关注数加载失败，请检查网络后重试。"),
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val counts = parseAccountSocialCounts(userId, it.code, it.body?.readBoundedString().orEmpty())
                            if (continuation.isActive) continuation.resume(counts)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }
    }
}

internal fun parseAccountSocialCounts(userId: String, httpStatus: Int, body: String): AccountSocialCounts {
    if (httpStatus !in 200..299) throw IOException("粉丝和关注数加载失败（HTTP $httpStatus）。")
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: invalidSocialCounts()
    val meta = root["meta"] as? JsonObject ?: invalidSocialCounts()
    val status = (meta["status"] as? JsonPrimitive)?.intOrNull ?: invalidSocialCounts()
    if (status !in 200..299) throw IOException("粉丝和关注数加载失败（HTTP $status）。")
    val user = ((root["data"] as? JsonObject)?.get("user") as? JsonObject) ?: invalidSocialCounts()
    if ((user["id"] as? JsonPrimitive)?.contentOrNull != userId) invalidSocialCounts()
    fun count(key: String) = (user[key] as? JsonPrimitive)?.takeUnless { it.isString }
        ?.longOrNull?.takeIf { it >= 0 }
    return AccountSocialCounts(count("followerCount"), count("followeeCount"))
}

private fun invalidSocialCounts(): Nothing = throw IOException("粉丝和关注数返回了无法识别的数据，请重试。")
