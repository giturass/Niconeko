package io.ericlee.niconeko.data.account

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

enum class SocialTab {
    Following,
    Followers,
    Channels,
}

data class SocialRelationItem(
    val creator: Creator,
    val isFollowing: Boolean,
    val isPremium: Boolean = false,
)

data class SocialRelationPage(
    val items: List<SocialRelationItem>,
    val hasMore: Boolean,
    val nextCursor: String? = null,
    val totalCount: Long? = null,
)

class SocialRelationsException(
    message: String,
    val requiresLogin: Boolean = false,
) : IOException(message)

interface SocialRelationsSource {
    suspend fun load(tab: SocialTab, cursor: String? = null, pageSize: Int = DEFAULT_PAGE_SIZE): SocialRelationPage

    companion object {
        const val DEFAULT_PAGE_SIZE = 50
    }
}

/** Authenticated Niconico following users, followers, and following channels endpoints. */
class SocialRelationsRepository(
    private val sessionCookie: () -> String?,
    private val client: OkHttpClient = NetworkClient.shared,
    private val nvapiBase: HttpUrl = NVAPI_BASE.toHttpUrl(),
    private val channelBase: HttpUrl = CHANNEL_BASE.toHttpUrl(),
) : SocialRelationsSource {
    override suspend fun load(tab: SocialTab, cursor: String?, pageSize: Int): SocialRelationPage {
        val clampedSize = pageSize.coerceIn(1, 100)
        val session = sessionCookie()?.takeIf { it.isNotBlank() }
            ?: throw SocialRelationsException("请先登录账号", requiresLogin = true)
        val requestClient = client.newBuilder()
            .cookieJar(AccountCookieJar { session })
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val request = when (tab) {
            SocialTab.Following -> buildUserListRequest("v1/users/me/following/users", cursor, clampedSize)
            SocialTab.Followers -> buildUserListRequest("v1/users/me/followed-by/users", cursor, clampedSize)
            SocialTab.Channels -> buildChannelsRequest(cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0, clampedSize)
        }
        return suspendCancellableCoroutine { continuation ->
            val call = requestClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(SocialRelationsException("网络异常，请重试"))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val page = response.use { res ->
                            val body = res.body?.readBoundedString().orEmpty()
                            when (tab) {
                                SocialTab.Following -> parseUserRelationPage(res.code, body, followingList = true)
                                SocialTab.Followers -> parseUserRelationPage(res.code, body, followingList = false)
                                SocialTab.Channels -> parseChannelRelationPage(
                                    httpStatus = res.code,
                                    body = body,
                                    offset = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                                    limit = clampedSize,
                                )
                            }
                        }
                        if (continuation.isActive) continuation.resume(page)
                    } catch (error: Exception) {
                        val safe = error as? SocialRelationsException
                            ?: SocialRelationsException("加载失败，请重试")
                        if (continuation.isActive) continuation.resumeWithException(safe)
                    }
                }
            })
        }
    }

    private fun buildUserListRequest(path: String, cursor: String?, pageSize: Int): Request {
        val url = nvapiBase.newBuilder()
            .addPathSegments(path)
            .addQueryParameter("pageSize", pageSize.toString())
            .apply { if (!cursor.isNullOrBlank()) addQueryParameter("cursor", cursor) }
            .build()
        return baseRequest(url)
    }

    private fun buildChannelsRequest(offset: Int, limit: Int): Request {
        val url = channelBase.newBuilder()
            .addPathSegments("v1/user/followees/channels")
            .addQueryParameter("limit", limit.toString())
            .apply { if (offset > 0) addQueryParameter("offset", offset.toString()) }
            .build()
        return baseRequest(url)
    }

    private fun baseRequest(url: HttpUrl): Request = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("X-Frontend-Id", "6")
        .header("X-Frontend-Version", "0")
        .header("Origin", "https://www.nicovideo.jp")
        .header("Referer", "https://www.nicovideo.jp/")
        .header("User-Agent", ClientIdentity.USER_AGENT)
        .get()
        .build()

    companion object {
        const val NVAPI_BASE = "https://nvapi.nicovideo.jp/"
        const val CHANNEL_BASE = "https://public-api.ch.nicovideo.jp/"
    }
}

internal fun parseUserRelationPage(
    httpStatus: Int,
    body: String,
    followingList: Boolean,
): SocialRelationPage {
    if (httpStatus !in 200..299) throw statusException(httpStatus)
    val root = parseJsonObject(body)
    val meta = root["meta"] as? JsonObject ?: invalidData()
    val status = (meta["status"] as? JsonPrimitive)?.intOrNull ?: invalidData()
    if (status !in 200..299) throw statusException(status)
    val data = root["data"] as? JsonObject ?: invalidData()
    val rawItems = data["items"] as? JsonArray ?: invalidData()
    val seen = HashSet<String>(rawItems.size)
    val items = rawItems.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && (it.toLongOrNull() ?: 0L) > 0L }
            ?: return@mapNotNull null
        val nickname = (obj["nickname"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "UID $id"
        val icons = obj["icons"] as? JsonObject
        val iconUrl = (icons?.get("large") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: (icons?.get("small") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: ""
        val isPremium = (obj["isPremium"] as? JsonPrimitive)?.booleanOrNull == true
        val sessionUser = (obj["relationships"] as? JsonObject)?.get("sessionUser") as? JsonObject
        val isFollowing = if (followingList) {
            (sessionUser?.get("isFollowing") as? JsonPrimitive)?.booleanOrNull ?: true
        } else {
            (sessionUser?.get("isFollowing") as? JsonPrimitive)?.booleanOrNull == true
        }
        val creator = Creator(id = id, name = nickname, type = CreatorType.User, iconUrl = iconUrl)
        if (!creator.isValid || !seen.add(creator.key)) return@mapNotNull null
        SocialRelationItem(creator = creator, isFollowing = isFollowing, isPremium = isPremium)
    }
    val summary = data["summary"] as? JsonObject
    val totalKey = if (followingList) "followees" else "followers"
    val totalCount = (summary?.get(totalKey) as? JsonPrimitive)?.takeUnless { it.isString }
        ?.longOrNull?.takeIf { it >= 0L }
    val cursor = (summary?.get("cursor") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    val hasNext = (summary?.get("hasNext") as? JsonPrimitive)?.booleanOrNull == true && cursor != null
    return SocialRelationPage(
        items = items,
        hasMore = hasNext,
        nextCursor = if (hasNext) cursor else null,
        totalCount = totalCount,
    )
}

internal fun parseChannelRelationPage(
    httpStatus: Int,
    body: String,
    offset: Int,
    limit: Int,
): SocialRelationPage {
    if (httpStatus !in 200..299) throw statusException(httpStatus)
    val root = parseJsonObject(body)
    val meta = root["meta"] as? JsonObject ?: invalidData()
    val status = (meta["status"] as? JsonPrimitive)?.intOrNull ?: invalidData()
    if (status !in 200..299) throw statusException(status)
    val rawItems = root["data"] as? JsonArray ?: invalidData()
    val seen = HashSet<String>(rawItems.size)
    val items = rawItems.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val rawId = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val id = rawId.removePrefix("ch").takeIf {
            it.isNotEmpty() && it.all(Char::isDigit) && (it.toLongOrNull() ?: 0L) > 0L
        } ?: return@mapNotNull null
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "ch$id"
        val iconUrl = (obj["thumbnailSmallUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: (obj["thumbnailUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: ""
        val creator = Creator(id = id, name = name, type = CreatorType.Channel, iconUrl = iconUrl)
        if (!creator.isValid || !seen.add(creator.key)) return@mapNotNull null
        SocialRelationItem(creator = creator, isFollowing = true)
    }
    val totalCount = (meta["total"] as? JsonPrimitive)?.takeUnless { it.isString }
        ?.longOrNull?.takeIf { it >= 0L }
    val nextOffset = offset + limit
    val hasMore = rawItems.isNotEmpty() && totalCount != null && nextOffset.toLong() < totalCount
    return SocialRelationPage(
        items = items,
        hasMore = hasMore,
        nextCursor = if (hasMore) nextOffset.toString() else null,
        totalCount = totalCount,
    )
}

private fun parseJsonObject(body: String): JsonObject = try {
    Json.parseToJsonElement(body) as? JsonObject ?: invalidData()
} catch (_: SerializationException) {
    invalidData()
}

private fun invalidData(): Nothing = throw SocialRelationsException("数据解析失败，请重试")

private fun statusException(status: Int): SocialRelationsException = when (status) {
    401 -> SocialRelationsException("登录已失效，请重新登录", requiresLogin = true)
    403 -> SocialRelationsException("暂无访问权限")
    429 -> SocialRelationsException("请求过于频繁，请稍后重试")
    else -> SocialRelationsException("加载失败（HTTP $status）")
}
