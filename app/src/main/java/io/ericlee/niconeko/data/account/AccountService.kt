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
import okhttp3.Response

data class AccountProfile(val userId: String, val nickname: String, val avatarUrl: String?, val isPremium: Boolean)

internal class SessionRejected : IOException("登录已失效，请重新登录。")

/** Read-only account endpoint used by account.nicovideo.jp, also documented in niconicojs. */
internal class AccountService(
    private val endpoint: HttpUrl = "https://account.nicovideo.jp/api/public/v2/user.json".toHttpUrl(),
    client: OkHttpClient = NetworkClient.newBuilder(
        connectTimeoutSeconds = 15,
        readTimeoutSeconds = 20,
        callTimeoutSeconds = 25,
    ).build(),
) {
    // A verified account cookie is fixed per request and cannot be forwarded by redirects.
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).build()

    suspend fun verify(session: String): AccountProfile = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(endpoint)
            .header("Cookie", "user_session=$session")
            .header("Accept", "application/json")
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("Origin", "https://www.nicovideo.jp")
            .header("Referer", "https://www.nicovideo.jp/")
            .header("User-Agent", ClientIdentity.USER_AGENT).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(IOException("无法连接登录服务，请检查网络后重试。"))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        val profile = parseAccountResponse(it.code, it.body?.readBoundedString().orEmpty())
                        if (continuation.isActive) continuation.resume(profile)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }
}

internal fun parseAccountResponse(httpStatus: Int, text: String): AccountProfile {
    val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    val meta = root?.get("meta") as? JsonObject
    val status = (meta?.get("status") as? JsonPrimitive)?.intOrNull ?: httpStatus
    val code = (meta?.get("errorCode") as? JsonPrimitive)?.contentOrNull
    // A generic HTML 403 may be an edge/network block, not an invalid user session.
    if (httpStatus == 401 || status == 401 || code in setOf("NEED_LOGIN", "UNAUTHORIZED", "INVALID_SESSION", "SESSION_EXPIRED")) {
        throw SessionRejected()
    }
    if (httpStatus !in 200..299 || status !in 200..299) {
        throw IOException("登录验证暂时失败（HTTP $httpStatus），请稍后重试。")
    }
    val data = root?.get("data") as? JsonObject ?: throw IOException("登录服务返回了无法识别的数据，请稍后重试。")
    fun string(name: String) = (data[name] as? JsonPrimitive)?.contentOrNull
    val id = string("userId")?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }
        ?: throw IOException("登录服务未返回有效的账号资料，请稍后重试。")
    val name = string("nickname")?.takeIf { it.isNotBlank() }
        ?: throw IOException("登录服务未返回有效的账号资料，请稍后重试。")
    val urls = (data["icons"] as? JsonObject)?.get("urls") as? JsonObject
    val avatar = sequenceOf("150x150", "50x50").mapNotNull { (urls?.get(it) as? JsonPrimitive)?.contentOrNull }
        .firstOrNull { it.toHttpUrlOrNull()?.isHttps == true }
    return AccountProfile(id, name, avatar, (data["hasPremiumOrStrongerRights"] as? JsonPrimitive)?.booleanOrNull == true)
}
