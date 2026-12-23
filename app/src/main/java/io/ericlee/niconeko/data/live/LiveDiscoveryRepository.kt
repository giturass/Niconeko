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
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class LiveProgram(
    val id: String,
    val title: String,
    val thumbnailUrl: String = "",
    val providerName: String = "",
    val description: String = "",
    val status: String = "UNKNOWN",
    val viewerCount: Long? = null,
    val commentCount: Long? = null,
    val providerIconUrl: String = "",
    val startedAt: String = "",
    val isMemberOnly: Boolean = false,
    val isPaid: Boolean = false,
    val creator: Creator? = null,
) {
    val isOnAir: Boolean get() = status == "ON_AIR"
    val watchUrl: String get() = "https://live.nicovideo.jp/watch/$id"
}

data class LivePage(val programs: List<LiveProgram>, val nextPage: Int?, val totalCount: Int)

interface LiveSource {
    /** Empty query uses official account/guest recommendations; non-empty text searches on-air programs. */
    suspend fun feed(query: String = "", page: Int = 1, sessionCookie: String? = null): LivePage
}

class LiveDiscoveryException(message: String, val requiresLogin: Boolean = false) : IOException(message)

class LiveDiscoveryRepository(
    client: OkHttpClient = NetworkClient.shared,
    private val recommendationEndpoint: HttpUrl = RECOMMENDATION_ENDPOINT.toHttpUrl(),
    private val searchEndpoint: HttpUrl = SEARCH_ENDPOINT.toHttpUrl(),
) : LiveSource {
    // A request owns its frozen identity; a shared client jar cannot substitute another account.
    private val client = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    override suspend fun feed(query: String, page: Int, sessionCookie: String?): LivePage {
        currentCoroutineContext().ensureActive()
        if (query.length > 512 || query.any { it.code < 32 }) throw LiveDiscoveryException("直播关键词格式不正确或超过 512 个字符。")
        if (page !in 1..100) throw LiveDiscoveryException("直播列表分页超出可读取范围，请刷新后重试。")
        val text = query.trim()
        val session = try { sessionCookie?.let(SessionCookie::parse) }
        catch (_: IllegalArgumentException) { throw LiveDiscoveryException("登录凭据格式不正确，请重新登录。", requiresLogin = true) }
        if (text.isEmpty() && page != 1) throw LiveDiscoveryException("官方推荐直播不提供下一页，请刷新列表。")
        val url = if (text.isEmpty()) recommendationEndpoint.newBuilder()
            .addQueryParameter("recipe", if (session == null) "live_top_guest" else "live_top")
            .addQueryParameter("v", if (session == null) "2" else "1")
            .addQueryParameter("site", "nicolive").addQueryParameter("content_meta", "true")
            .addQueryParameter("frontend_id", "9").build()
        else searchEndpoint.newBuilder().addQueryParameter("keyword", text)
            .addQueryParameter("status", "onAir").addQueryParameter("page", page.toString())
            .addQueryParameter("sort", "recentDesc").build()
        val request = Request.Builder().url(url).header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Accept", "application/json").header("X-Frontend-Id", "9")
            .header("X-Frontend-Version", "0").header("Origin", "https://live.nicovideo.jp")
            .header("Referer", "https://live.nicovideo.jp/")
            .apply { session?.let { header("Cookie", "user_session=$it") } }.build()
        val root = client.newCall(request).awaitJson()
        return if (text.isEmpty()) parseRecommendedLive(root) else parseLiveSearch(root, page)
    }

    companion object {
        const val RECOMMENDATION_ENDPOINT = "https://live.nicovideo.jp/front/api/v2/recommend-contents"
        const val SEARCH_ENDPOINT = "https://api.live2.nicovideo.jp/api/v1/search/program/list"
    }
}

/** Extract a live ID only from an ID or an exact official watch host/path, never arbitrary URLs. */
fun parseLiveProgramId(input: String): String? {
    if (input.length > 4096 || input.any { it.code < 32 }) return null
    val text = input.trim()
    if (validLiveId(text)) return text
    val url = text.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.port != if (url.isHttps) 443 else 80) return null
    val host = url.host.lowercase()
    val candidate = when (host) {
        "live.nicovideo.jp", "live2.nicovideo.jp", "sp.live.nicovideo.jp" ->
            LIVE_WATCH_PATH_PATTERN.matchEntire(url.encodedPath)?.groupValues?.getOrNull(1)
        "nico.ms", "www.nico.ms" ->
            LIVE_SHORT_PATH_PATTERN.matchEntire(url.encodedPath)?.groupValues?.getOrNull(1)
        else -> null
    } ?: return null
    return candidate.takeIf(::validLiveId)
}

internal fun parseRecommendedLive(root: JsonObject): LivePage {
    checkLiveMeta(root)
    val values = root.obj("data")?.get("values") as? JsonArray ?: invalidLiveResponse()
    if (values.size > 100) invalidLiveResponse()
    val programs = values.mapNotNull { element ->
        val value = element as? JsonObject ?: return@mapNotNull null
        if (value.text("content_type") != "live") return@mapNotNull null
        val meta = value.obj("content_meta") ?: return@mapNotNull null
        val id = meta.text("content_id")?.takeIf(::validLiveId) ?: return@mapNotNull null
        val title = meta.text("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        LiveProgram(
            id = id, title = title,
            thumbnailUrl = sequenceOf("thumbnail_listing_large", "thumbnail_listing_middle", "thumbnail_huge_s640x360", "thumbnail_url")
                .mapNotNull { meta.text(it)?.secureImage() }.firstOrNull().orEmpty(),
            providerName = meta.text("user_nickname")?.takeIf { it.isNotBlank() } ?: meta.text("community_text").orEmpty(),
            providerIconUrl = (meta.text("user_icon_150x150") ?: meta.text("community_icon"))?.secureImage().orEmpty(),
            description = meta.text("description").orEmpty(), status = normalizeLiveStatus(meta.text("live_status")),
            viewerCount = meta.count("view_counter"), commentCount = meta.count("comment_counter"),
            startedAt = meta.text("start_time").orEmpty(), isMemberOnly = meta.boolean("member_only") == true,
            isPaid = meta.boolean("is_product_stream") == true,
            creator = when (meta.text("provider_type")?.lowercase()) {
                "channel" -> liveCreator(meta.text("channel_id"), meta.text("community_text"),
                    meta.text("community_icon"), CreatorType.Channel)
                "community", "user" -> liveCreator(meta.text("user_id"), meta.text("user_nickname"),
                    meta.text("user_icon_150x150") ?: meta.text("user_icon_50x50"), CreatorType.User)
                else -> null
            },
        )
    }.distinctBy { it.id }
    if (values.isNotEmpty() && programs.isEmpty() && values.any { (it as? JsonObject)?.text("content_type") == "live" }) invalidLiveResponse()
    // This API returns a bounded recommendation batch and exposes no page/cursor.
    return LivePage(programs, nextPage = null, totalCount = programs.size)
}

internal fun parseLiveSearch(root: JsonObject, page: Int): LivePage {
    checkLiveMeta(root)
    val total = root.obj("meta")?.number("totalCount")?.takeIf { it in 0..Int.MAX_VALUE.toLong() } ?: invalidLiveResponse()
    val items = root["data"] as? JsonArray ?: invalidLiveResponse()
    if (items.size > 50 || (total == 0L && items.isNotEmpty())) invalidLiveResponse()
    val programs = items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = item.text("programId")?.takeIf(::validLiveId) ?: return@mapNotNull null
        val program = item.obj("program") ?: return@mapNotNull null
        val title = program.text("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val thumbnail = item.obj("thumbnail")
        val provider = item.obj("programProvider")
        val group = item.obj("socialGroup")
        val icons = provider?.obj("icons") ?: provider?.obj("large")
        val schedule = program.obj("schedule")
        val enabled = (item.obj("features")?.get("enabled") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        LiveProgram(
            id = id, title = title,
            thumbnailUrl = sequenceOf(thumbnail?.obj("listing")?.text("large"), thumbnail?.obj("huge")?.text("s640x360"),
                thumbnail?.obj("screenshot")?.text("large"), thumbnail?.text("large"), thumbnail?.text("small"))
                .mapNotNull { it?.secureImage() }.firstOrNull().orEmpty(),
            providerName = provider?.text("name")?.takeIf { it.isNotBlank() } ?: group?.text("name").orEmpty(),
            providerIconUrl = sequenceOf(icons?.text("uri150x150"), icons?.text("uri50x50"), group?.text("thumbnail"), group?.text("thumbnailSmall"))
                .mapNotNull { it?.secureImage() }.firstOrNull().orEmpty(),
            description = program.text("description").orEmpty(), status = normalizeLiveStatus(schedule?.text("status")),
            viewerCount = item.obj("statistics")?.count("viewers"), commentCount = item.obj("statistics")?.count("comments"),
            startedAt = schedule?.text("beginTime").orEmpty(), isMemberOnly = "MEMBER_ONLY" in enabled,
            isPaid = "PAY_PROGRAM" in enabled,
            creator = if (group?.text("socialGroupId")?.startsWith("ch") == true) {
                liveCreator(group.text("socialGroupId"), group.text("name"),
                    group.text("thumbnail") ?: group.text("thumbnailSmall"), CreatorType.Channel)
            } else if (program.text("provider")?.lowercase() != "channel") {
                liveCreator(provider?.text("programProviderId"), provider?.text("name"),
                    icons?.text("uri150x150") ?: icons?.text("uri50x50"), CreatorType.User)
            } else null,
        )
    }.distinctBy { it.id }
    if (items.isNotEmpty() && programs.isEmpty()) invalidLiveResponse()
    val offset = (page.toLong() - 1) * 50
    if (items.isEmpty() && total > offset) throw LiveDiscoveryException("直播列表已变化，请刷新后重试。")
    val hasMore = items.isNotEmpty() && page.toLong() * 50 < total
    if (hasMore && page >= 100) throw LiveDiscoveryException("直播搜索达到分页上限，请缩小关键词范围。")
    return LivePage(programs, if (hasMore) page + 1 else null, total.toInt())
}

private suspend fun Call.awaitJson(): JsonObject = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(LiveDiscoveryException("直播列表加载失败，请检查网络后重试。"))
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                val root = response.use {
                    if (!it.isSuccessful) throw liveServiceError(it.code, null)
                    val body = it.body ?: invalidLiveResponse()
                    val source = body.source()
                    source.request(2 * 1024 * 1024L + 1)
                    val bytes = source.buffer.readByteArray()
                    if (bytes.size > 2 * 1024 * 1024) invalidLiveResponse()
                    val parsed = runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: invalidLiveResponse()
                    checkLiveMeta(parsed)
                    parsed
                }
                if (continuation.isActive) continuation.resume(root)
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWithException(error as? LiveDiscoveryException
                    ?: LiveDiscoveryException("直播列表返回了无法读取的数据，请稍后重试。"))
            }
        }
    })
}

private fun checkLiveMeta(root: JsonObject) {
    val meta = root.obj("meta") ?: invalidLiveResponse()
    val status = meta.number("status")?.takeIf { it in 100L..599L }?.toInt() ?: invalidLiveResponse()
    val code = meta.text("errorCode")?.takeIf { it.isNotBlank() && it != "OK" }
    if (status !in 200..299 || code != null) throw liveServiceError(status, code)
}

private val LIVE_ID_PATTERN = Regex("lv[1-9][0-9]{0,18}")
private val LIVE_WATCH_PATH_PATTERN = Regex("/watch/(lv[1-9][0-9]{0,18})/?")
private val LIVE_SHORT_PATH_PATTERN = Regex("/(lv[1-9][0-9]{0,18})/?")

private fun validLiveId(id: String) = LIVE_ID_PATTERN.matches(id) && id.removePrefix("lv").toLongOrNull() != null
private fun normalizeLiveStatus(status: String?): String = when (status?.uppercase()) {
    "ONAIR", "ON_AIR", "ONAIR_PROGRAM" -> "ON_AIR"
    "BEFORE_RELEASE", "BEFORE_OPEN", "RESERVED" -> "BEFORE_RELEASE"
    "ENDED", "END", "CLOSED" -> "ENDED"
    else -> status?.takeIf { it.isNotBlank() } ?: "UNKNOWN"
}
private fun JsonObject.obj(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolean(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun JsonObject.count(name: String) = number(name)?.takeIf { it >= 0 }
private fun String.secureImage(): String? = replaceFirst("http://", "https://").toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()
private fun invalidLiveResponse(): Nothing = throw LiveDiscoveryException("直播服务返回了无法识别的数据，请刷新后重试。")
private fun liveServiceError(status: Int, code: String?) = LiveDiscoveryException(when {
    status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN") -> "此直播接口需要登录，请检查账号后重试。"
    status == 403 -> "直播服务拒绝访问，请检查地区或账号权限后重试。"
    status == 400 -> "直播搜索参数暂不被服务接受，请修改关键词后重试。"
    status == 404 -> "直播列表接口暂不可用，请稍后重试。"
    status == 429 -> "直播请求过于频繁，请稍后重试。"
    code != null -> "直播服务拒绝了请求，请稍后重试。"
    else -> "直播服务暂不可用（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN"))
