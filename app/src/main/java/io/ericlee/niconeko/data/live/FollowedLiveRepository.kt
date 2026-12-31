package io.ericlee.niconeko.data.live

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.SessionCookie
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

interface FollowedLiveSource {
    suspend fun followedOnAir(sessionCookie: String): List<LiveProgram>
    suspend fun creatorOnAir(creator: Creator): LiveProgram? = null
}

/**
 * Fetches currently on-air programs from followed users and channels via Niconico Live's
 * real-time following programs endpoint (`sp.live.nicovideo.jp/api/programs/following`),
 * and probes individual creators via `live.nicovideo.jp/front/api/v2/user-broadcast-history`
 * to bridge Niconico's short follow-graph propagation delay right after a new follow.
 */
class FollowedLiveRepository(
    client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
    private val creatorHistoryEndpoint: HttpUrl = CREATOR_HISTORY_ENDPOINT.toHttpUrl(),
) : FollowedLiveSource {
    private val client = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> {
        currentCoroutineContext().ensureActive()
        val session = try {
            SessionCookie.parse(sessionCookie)
        } catch (_: IllegalArgumentException) {
            throw LiveDiscoveryException("登录凭据格式不正确，请重新登录。", requiresLogin = true)
        }
        val url = endpoint.newBuilder()
            .addQueryParameter("onairLimit", DEFAULT_ONAIR_LIMIT.toString())
            .addQueryParameter("onairOffset", "0")
            .addQueryParameter("comingsoonLimit", "0")
            .addQueryParameter("comingsoonOffset", "0")
            .addQueryParameter("pastLimit", "0")
            .addQueryParameter("pastOffset", "0")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .header("Origin", "https://sp.live.nicovideo.jp")
            .header("Referer", "https://sp.live.nicovideo.jp/follow")
            .header("Cookie", "user_session=$session")
            .build()
        val root = client.newCall(request).awaitFollowedLiveJson()
        return parseFollowedOnAirLive(root)
    }

    override suspend fun creatorOnAir(creator: Creator): LiveProgram? {
        currentCoroutineContext().ensureActive()
        if (!creator.isValid) return null
        val (providerId, providerType) = when (creator.type) {
            CreatorType.User -> creator.id to "user"
            CreatorType.Channel -> "ch${creator.id}" to "channel"
        }
        val url = creatorHistoryEndpoint.newBuilder()
            .addQueryParameter("providerId", providerId)
            .addQueryParameter("providerType", providerType)
            .addQueryParameter("offset", "0")
            .addQueryParameter("limit", CREATOR_HISTORY_LIMIT.toString())
            .addQueryParameter("withTotalCount", "false")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .build()
        val root = client.newCall(request).awaitFollowedLiveJson()
        return parseCreatorOnAirLive(root, creator)
    }

    companion object {
        const val ENDPOINT = "https://sp.live.nicovideo.jp/api/programs/following"
        const val CREATOR_HISTORY_ENDPOINT = "https://live.nicovideo.jp/front/api/v2/user-broadcast-history"
        private const val DEFAULT_ONAIR_LIMIT = 100
        private const val CREATOR_HISTORY_LIMIT = 3
    }
}

private suspend fun Call.awaitFollowedLiveJson(): JsonObject = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
                continuation.resumeWithException(LiveDiscoveryException("关注直播加载失败，请检查网络后重试。"))
            }
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                val root = response.use {
                    if (!it.isSuccessful) throw followedLiveError(it.code)
                    val body = it.body
                    val source = body.source()
                    source.request(2 * 1024 * 1024L + 1)
                    val bytes = source.buffer.readByteArray()
                    if (bytes.size > 2 * 1024 * 1024) throw invalidFollowedLiveResponse()
                    runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }
                        .getOrNull() ?: throw invalidFollowedLiveResponse()
                }
                if (continuation.isActive) continuation.resume(root)
            } catch (error: Exception) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        error as? LiveDiscoveryException ?: invalidFollowedLiveResponse(),
                    )
                }
            }
        }
    })
}
