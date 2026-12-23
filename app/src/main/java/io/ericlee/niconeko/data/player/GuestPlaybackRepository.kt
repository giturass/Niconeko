package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.comments.CommentPostTarget
import io.ericlee.niconeko.data.comments.parseCommentPostTarget

import java.io.IOException
import java.io.Closeable
import java.util.concurrent.TimeUnit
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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class PlaybackSource(
    val url: String,
    val heights: List<Int>,
    val comments: JsonObject?,
    val commentPostTarget: CommentPostTarget? = null,
    val title: String? = null,
    val description: String? = null,
    val providerName: String? = null,
    val isLive: Boolean = false,
    val creator: Creator? = null,
    val thumbnailUrl: String? = null,
    val tags: List<String>? = null,
    val viewCount: Long? = null,
    val commentCount: Long? = null,
    val likeCount: Long? = null,
    val durationSeconds: Int? = null,
    val publishedAt: String? = null,
    val viewerLiked: Boolean? = null,
) {
    // Never include signed HLS playback URLs in string representations.
    override fun toString() = "PlaybackSource(heights=$heights, isLive=$isLive, title=$title)"

    fun mergeInto(video: Video): Video {
        val resolvedCreator = creator?.takeIf(Creator::isValid) ?: video.creator
        val validView = viewCount?.takeIf { it >= 0 }
        val validComment = commentCount?.takeIf { it >= 0 }
        val validLike = likeCount?.takeIf { it >= 0 }
        val hasAllCounts = validView != null && validComment != null && validLike != null
        val countsKnown = video.countsKnown || hasAllCounts
        return video.copy(
            title = title?.takeIf(String::isNotBlank) ?: video.title,
            thumbnailUrl = thumbnailUrl?.takeIf(String::isNotBlank) ?: video.thumbnailUrl,
            description = description?.takeIf(String::isNotBlank) ?: video.description,
            tags = tags?.takeIf(List<String>::isNotEmpty) ?: video.tags,
            viewCount = if (hasAllCounts || video.countsKnown) (validView ?: video.viewCount) else video.viewCount,
            commentCount = if (hasAllCounts || video.countsKnown) (validComment ?: video.commentCount) else video.commentCount,
            likeCount = if (hasAllCounts || video.countsKnown) (validLike ?: video.likeCount) else video.likeCount,
            durationSeconds = durationSeconds?.takeIf { it > 0 } ?: video.durationSeconds,
            publishedAt = publishedAt?.takeIf(String::isNotBlank) ?: video.publishedAt,
            author = providerName?.takeIf(String::isNotBlank)
                ?: resolvedCreator?.name?.takeIf(String::isNotBlank)
                ?: video.author,
            countsKnown = countsKnown,
            creator = resolvedCreator,
        )
    }
}

class PlaybackUnavailable(message: String) : IOException(message)

/** A single playback session. Metadata, authorization and Media3 share its temporary cookie jar. */
class GuestPlaybackRepository internal constructor(
    private val watchBase: HttpUrl = "https://www.nicovideo.jp/".toHttpUrl(),
    private val accessBase: HttpUrl = "https://nvapi.nicovideo.jp/".toHttpUrl(),
    sessionCookie: String? = null,
) : PlaybackRepository {
    private val authenticated = !sessionCookie.isNullOrBlank()
    private val cookies = SessionCookies(sessionCookie)
    override val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookies)
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 10
            },
        )
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    private val lifetime = PlaybackSessionLifetime(
        closeLocal = cookies::close,
        closeNetwork = {
            // evictAll closes pooled TLS sockets synchronously, including TLS close_notify.
            // On Android that is network I/O and cannot run in Compose's main-thread disposal.
            try {
                client.dispatcher.cancelAll()
            } finally {
                try {
                    client.connectionPool.evictAll()
                } finally {
                    client.dispatcher.executorService.shutdown()
                }
            }
        },
    )

    override suspend fun resolve(id: String): PlaybackSource = withContext(Dispatchers.IO) {
        lifetime.whileOpen { Unit }
        require(VIDEO_ID_PATTERN.matches(id)) { "无效的视频编号" }
        val track = "${ClientIdentity.NAME}_${System.currentTimeMillis()}"
        // An access key from v3_guest must never be submitted alongside a user_session cookie.
        // The authenticated v3 path is also used by yt-dlp's current Niconico extractor.
        val version = if (authenticated) "v3" else "v3_guest"
        val watch = watchBase.newBuilder().addPathSegments("api/watch/$version/$id")
            .addQueryParameter("actionTrackId", track).build()
        // This endpoint negotiates its representation before returning JSON. Restricting Accept
        // to application/json causes an Apache 406 response even for public guest videos.
        val response = requestJson(headers(Request.Builder().url(watch))
            .header("Accept", "*/*").build(), stage = "获取视频信息")
        checkStatus(response, authenticated)
        val data = response["data"] as? JsonObject ?: throw PlaybackUnavailable("没有找到视频")
        val media = (data["media"] as? JsonObject)?.get("domand") as? JsonObject
            ?: throw PlaybackUnavailable(if (authenticated) "当前账号没有可用的播放源，请检查会员、购买或视频访问权限"
                else "此视频不支持访客播放，可能需要登录或购买")
        val outputs = availableOutputs(media)
        if (outputs.isEmpty()) throw PlaybackUnavailable("此视频暂无可用画质，请检查当前账号权限或稍后重试")
        val key = media.text("accessRightKey") ?: throw PlaybackUnavailable("播放授权已失效，请重试")
        val actionTrackId = (data["client"] as? JsonObject)?.text("watchTrackId") ?: track
        val url = accessBase.newBuilder().addPathSegments("v1/watch/$id/access-rights/hls")
            .addQueryParameter("actionTrackId", actionTrackId).build()
        val body = JsonObject(mapOf("outputs" to outputs)).toString()
            .toRequestBody("application/json".toMediaType())
        val access = requestJson(headers(Request.Builder().url(url))
            .header("Accept", "application/json")
            .header("X-Access-Right-Key", key).post(body).build(), stage = "获取播放授权")
        checkStatus(access, authenticated)
        val contentUrl = (access["data"] as? JsonObject)?.text("contentUrl")
            ?: throw PlaybackUnavailable("未获取到播放地址")
        val parsed = contentUrl.toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps || !parsed.host.endsWith(".nicovideo.jp")) {
            throw PlaybackUnavailable("播放服务返回了不受支持的地址")
        }
        val heights = (media["videos"] as? JsonArray).orEmpty().mapNotNull { item ->
            val video = item as? JsonObject ?: return@mapNotNull null
            if (video["isAvailable"]?.jsonPrimitive?.booleanOrNull != true) return@mapNotNull null
            video["height"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
        }.distinct().sortedDescending()
        val commentMetadata = data["comment"] as? JsonObject
        val watchMetadata = parseWatchMetadata(data, authenticated = authenticated, expectedVideoId = id)
        PlaybackSource(
            url = contentUrl,
            heights = heights,
            comments = commentMetadata?.get("nvComment") as? JsonObject,
            commentPostTarget = parseCommentPostTarget(commentMetadata),
            title = watchMetadata.title,
            description = watchMetadata.description,
            providerName = watchMetadata.providerName,
            creator = watchMetadata.creator,
            thumbnailUrl = watchMetadata.thumbnailUrl,
            tags = watchMetadata.tags,
            viewCount = watchMetadata.viewCount,
            commentCount = watchMetadata.commentCount,
            likeCount = watchMetadata.likeCount,
            durationSeconds = watchMetadata.durationSeconds,
            publishedAt = watchMetadata.publishedAt,
            viewerLiked = watchMetadata.viewerLiked,
        )
    }

    private fun headers(builder: Request.Builder) = builder
        .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
        .header("X-Request-With", "https://www.nicovideo.jp")
        .header("Origin", "https://www.nicovideo.jp")
        .header("Referer", "https://www.nicovideo.jp/")
        .header("User-Agent", USER_AGENT)

    private suspend fun requestJson(request: Request, stage: String): JsonObject = suspendCancellableCoroutine { continuation ->
        lifetime.whileOpen {
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val text = it.body?.string() ?: throw PlaybackUnavailable("播放服务返回了空响应")
                            val result = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                            if (result == null) throw PlaybackUnavailable(
                                if (it.code == 406) "$stage 失败：服务器不接受当前请求（HTTP 406）"
                                else "$stage 失败：服务返回了无法识别的响应（HTTP ${it.code}）",
                            )
                            if (!it.isSuccessful) {
                                checkStatus(result, authenticated)
                                throw PlaybackUnavailable("播放请求失败（${it.code}）")
                            }
                            if (continuation.isActive) continuation.resume(result)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }
    }

    override fun close() = lifetime.close()

    internal suspend fun awaitClosed() = lifetime.awaitClosed()

    companion object {
        const val USER_AGENT = ClientIdentity.USER_AGENT
        private val VIDEO_ID_PATTERN = Regex("(?:sm|nm|so)?[0-9]+")

        internal fun availableOutputs(media: JsonObject): JsonArray {
            fun available(name: String) = (media[name] as? JsonArray).orEmpty().mapNotNull { item ->
                val stream = item as? JsonObject ?: return@mapNotNull null
                stream.text("id")?.takeIf {
                    stream["isAvailable"]?.jsonPrimitive?.booleanOrNull == true
                }
            }
            return JsonArray(available("videos").flatMap { video ->
                available("audios").map { audio -> JsonArray(listOf(JsonPrimitive(video), JsonPrimitive(audio))) }
            })
        }

        internal fun checkStatus(response: JsonObject, authenticated: Boolean = false) {
            val meta = response["meta"] as? JsonObject
            val status = meta?.get("status")?.jsonPrimitive?.intOrNull
            if (status != null && status in 200..299) return
            val reason = (response["data"] as? JsonObject)?.text("reasonCode")
                ?: meta?.text("errorCode").orEmpty()
            val message = when {
                status == 401 || reason.contains("UNAUTHORIZED") -> "登录已失效，请通过顶部头像重新登录"
                reason.contains("DOMESTIC") || reason.contains("COUNTRY") -> "该视频在当前地区不可播放"
                reason.contains("PREMIUM") || reason.contains("MEMBER") || reason.contains("PPV") ->
                    "该视频需要相应会员或购买权限，登录不会自动解锁"
                reason.contains("HARMFUL") && authenticated -> "该视频受到敏感内容设置或账号权限限制"
                reason.contains("LOGIN") || reason.contains("HARMFUL") || reason.contains("AUTH") ->
                    "该视频需要登录或额外账号权限，请通过顶部头像查看登录状态"
                reason.contains("DELETED") || reason.contains("NOT_FOUND") || status == 404 -> "视频已删除或不存在"
                reason.contains("HIDDEN") || reason.contains("NOT_ALLOWED") -> "该视频未公开或当前账号无权访问"
                status == 429 -> "请求过于频繁，请稍后再试"
                else -> "暂时无法播放此视频，请稍后重试"
            }
            throw PlaybackUnavailable(message)
        }
    }
}

private data class WatchVideoMetadata(
    val title: String? = null,
    val description: String? = null,
    val providerName: String? = null,
    val creator: Creator? = null,
    val thumbnailUrl: String? = null,
    val tags: List<String>? = null,
    val viewCount: Long? = null,
    val commentCount: Long? = null,
    val likeCount: Long? = null,
    val durationSeconds: Int? = null,
    val publishedAt: String? = null,
    val viewerLiked: Boolean? = null,
)

private fun parseWatchMetadata(
    data: JsonObject,
    authenticated: Boolean = false,
    expectedVideoId: String? = null,
): WatchVideoMetadata {
    val video = data["video"] as? JsonObject
    val count = video?.get("count") as? JsonObject
    val thumbnail = video?.get("thumbnail") as? JsonObject
    val thumbnailUrl = listOf("largeUrl", "middleUrl", "player", "url", "ogp", "short")
        .firstNotNullOfOrNull { key -> thumbnail?.text(key)?.let(::normalizeHttpsUrl) }
    val tags = ((data["tag"] as? JsonObject)?.get("items") as? JsonArray)
        ?.mapNotNull { item -> (item as? JsonObject)?.text("name")?.trim()?.takeIf(String::isNotBlank) }
        ?.distinct()
        ?.takeIf(List<String>::isNotEmpty)
    val channel = data["channel"] as? JsonObject
    val owner = data["owner"] as? JsonObject
    val creator = when {
        channel != null -> parseWatchCreator(
            value = channel,
            type = CreatorType.Channel,
            nameKey = "name",
            icon = (channel["thumbnail"] as? JsonObject)?.text("url") ?: channel.text("iconUrl"),
        )
        owner != null -> parseWatchCreator(
            value = owner,
            type = CreatorType.User,
            nameKey = "nickname",
            icon = owner.text("iconUrl"),
        )
        else -> null
    }
    val providerName = creator?.name
        ?: channel?.text("name")?.trim()?.takeIf(String::isNotBlank)
        ?: owner?.text("nickname")?.trim()?.takeIf(String::isNotBlank)
    val viewerLiked = if (authenticated) parseViewerLiked(data, video, expectedVideoId) else null
    return WatchVideoMetadata(
        title = video?.text("title")?.trim()?.takeIf(String::isNotBlank),
        description = video?.text("description")?.takeIf(String::isNotBlank),
        providerName = providerName,
        creator = creator,
        thumbnailUrl = thumbnailUrl,
        tags = tags,
        viewCount = count?.long("view"),
        commentCount = count?.long("comment"),
        likeCount = count?.long("like"),
        durationSeconds = video?.int("duration")?.takeIf { it > 0 },
        publishedAt = video?.text("registeredAt")?.trim()?.takeIf(String::isNotBlank),
        viewerLiked = viewerLiked,
    )
}

private fun parseViewerLiked(
    data: JsonObject,
    video: JsonObject?,
    expectedVideoId: String?,
): Boolean? {
    val viewerId = (data["viewer"] as? JsonObject)?.text("id").orEmpty()
    if (!viewerId.all { it in '0'..'9' } || viewerId.toLongOrNull()?.let { it > 0 } != true) return null
    val responseVideoId = video?.text("id")
    if (expectedVideoId != null && responseVideoId != null && responseVideoId != expectedVideoId) return null
    val like = (video?.get("viewer") as? JsonObject)?.get("like") as? JsonObject ?: return null
    return (like["isLiked"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
}

private fun parseWatchCreator(
    value: JsonObject,
    type: CreatorType,
    nameKey: String,
    icon: String?,
): Creator? {
    val rawId = value.text("id")?.trim() ?: return null
    val id = if (type == CreatorType.Channel) rawId.removePrefix("ch") else rawId
    val name = value.text(nameKey)?.trim()?.takeIf(String::isNotBlank) ?: return null
    val image = icon?.let(::normalizeHttpsUrl).orEmpty()
    return Creator(id, name, image, type).takeIf(Creator::isValid)
}

private fun normalizeHttpsUrl(raw: String): String? =
    raw.trim().replaceFirst("http://", "https://").takeIf { it.toHttpUrlOrNull()?.isHttps == true }

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String) = (get(key) as? JsonPrimitive)?.longOrNull

/** Temporary playback cookies; the imported credential is only attached to secure Niconico hosts. */
internal class SessionCookies(sessionCookie: String? = null) : CookieJar {
    private val cookies = mutableListOf<Cookie>()
    private var closed = false
    init {
        sessionCookie?.takeIf { it.isNotBlank() }?.let {
            cookies += Cookie.Builder().name("user_session").value(it)
                .domain("nicovideo.jp").path("/").secure().httpOnly().build()
        }
    }
    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (closed) return
        cookies.forEach { fresh ->
            this.cookies.removeAll { it.name == fresh.name && it.domain == fresh.domain && it.path == fresh.path }
            if (fresh.expiresAt > System.currentTimeMillis()) this.cookies += fresh
        }
    }
    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        cookies.removeAll { it.expiresAt <= System.currentTimeMillis() }
        return cookies.filter { it.matches(url) }
    }
    @Synchronized fun close() { closed = true; cookies.clear() }
}
