package io.ericlee.niconeko.data

import io.ericlee.niconeko.data.account.SessionCookie
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class FeedQuery(
    val query: String = "",
    val scope: SearchScope = SearchScope.Keyword,
    /** Official genre key from /v2/genres (e.g. "music_sound"), or "全部" for all genres. */
    val category: String = "全部",
    val sort: VideoSort = VideoSort.Hot,
)

data class VideoPage(val videos: List<Video>, val totalCount: Int, val nextPage: Int?)

interface VideoSource {
    fun captureSession(): String? = null
    suspend fun search(query: FeedQuery, page: Int = 1, sessionCookie: String? = captureSession()): VideoPage
}

class VideoServiceException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Official web video search BFF, including account filtering and server pagination. */
class VideoSearchRepository(
    client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
    private val sessionCookie: () -> String? = { null },
) : VideoSource {
    private val client = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile private var retryAfterNanos = 0L

    override fun captureSession(): String? = sessionCookie()

    override suspend fun search(query: FeedQuery, page: Int, sessionCookie: String?): VideoPage =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (System.nanoTime() < retryAfterNanos) {
                throw VideoServiceException("服务暂时繁忙，请稍后再试。")
            }
            val session = sessionCookie?.let {
                try { SessionCookie.parse(it) }
                catch (_: IllegalArgumentException) { throw VideoServiceException("登录凭据无效，请重新登录。") }
            }
            val url = buildUrl(query, page)
            val request = Request.Builder()
                .url(url)
                // The web BFF rejects application/json with HTTP 406.
                .header("Accept", "*/*")
                .header("User-Agent", ClientIdentity.USER_AGENT)
                .header("Origin", "https://www.nicovideo.jp")
                .header("Referer", url.newBuilder().removeAllQueryParameters("responseType").build().toString())
                .header("X-Frontend-Id", "6")
                .header("X-Frontend-Version", "0")
                .apply { if (session != null) header("Cookie", "user_session=$session") }
                .build()
            val body = client.newCall(request).awaitBody()
            parseVideoSearchResponse(body, page, loggedIn = session != null)
        }

    internal fun buildUrl(query: FeedQuery, page: Int): HttpUrl {
        val trimmed = query.query.trim()
        require(trimmed.isNotEmpty()) { "Search query must not be blank" }
        require(page in 1..MAX_PAGE) { "Page must be between 1 and $MAX_PAGE" }
        return endpoint.newBuilder()
            .addPathSegment(if (query.scope == SearchScope.Tag) "tag" else "search")
            .addPathSegment(trimmed)
            .addQueryParameter("responseType", "json")
            .addQueryParameter("sort", query.sort.webKey)
            .apply { if (query.sort != VideoSort.Hot) addQueryParameter("order", "desc") }
            .addQueryParameter("page", page.toString())
            .apply {
                if (query.category != "全部") {
                    require(GENRE_KEY_PATTERN.matches(query.category)) { "Genre key must be a valid official key" }
                    addQueryParameter("genre", query.category)
                }
            }
            .build()
    }

    internal fun parseVideoSearchResponse(body: String, page: Int, loggedIn: Boolean = false): VideoPage {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (error: SerializationException) {
            throw VideoServiceException("搜索服务返回了无法读取的数据。", error)
        } ?: invalidResponse()

        val status = root.obj("meta")?.integer("status") ?: invalidResponse()
        if (status != 200) throw serviceError(status)
        val data = root.obj("data") ?: invalidResponse()
        val response = data.obj("response") ?: invalidResponse()
        if (loggedIn && data.obj("googleTagManager")?.obj("user")?.text("login_status") == "not_login") {
            throw VideoServiceException("登录已失效，请重新登录后重试。")
        }
        val result = response.obj("$" + "getSearchVideoV2") ?: invalidResponse()
        result.obj("error")?.let { error ->
            val message = listOfNotNull(error.text("heading"), error.text("message"))
                .filter(String::isNotBlank).joinToString("：").take(500)
            throw VideoServiceException(if (message.isEmpty()) "搜索服务返回了错误，请稍后重试。" else "搜索失败：$message")
        }
        val search = result.obj("data") ?: invalidResponse()
        val pagination = response.obj("page")?.obj("common")?.obj("pagination") ?: invalidResponse()
        val currentPage = pagination.integer("page") ?: invalidResponse()
        val maxPage = pagination.integer("maxPage") ?: invalidResponse()
        if (currentPage != page || maxPage < 0) invalidResponse()
        val items = search["items"] as? JsonArray ?: invalidResponse()
        val total = (pagination.number("totalCount") ?: invalidResponse())
            .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val hasNext = search.boolean("hasNext") ?: invalidResponse()
        val videos = items.mapNotNull { element -> (element as? JsonObject)?.toVideo() }.distinctBy { it.id }
        return VideoPage(
            videos = videos,
            totalCount = total,
            nextPage = (page + 1).takeIf { hasNext && items.isNotEmpty() && page < minOf(maxPage, MAX_PAGE) },
        )
    }

    private fun invalidResponse(): Nothing = throw VideoServiceException("搜索服务返回了无法读取的数据。")

    private suspend fun Call.awaitBody(): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!response.isSuccessful) {
                            throw serviceError(response.code, response.header("Retry-After")?.toLongOrNull())
                        }
                        val body = response.body ?: throw VideoServiceException("搜索服务没有返回内容。")
                        if (body.contentLength() > MAX_RESPONSE_BYTES) {
                            throw VideoServiceException("搜索服务返回了无法读取的数据。")
                        }
                        val source = body.source()
                        if (source.request(MAX_RESPONSE_BYTES + 1)) {
                            throw VideoServiceException("搜索服务返回了无法读取的数据。")
                        }
                        val text = source.readUtf8()
                        if (continuation.isActive) continuation.resume(text)
                    }
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun serviceError(status: Int, retryAfter: Long? = null): IOException {
        if (status == 429 || status == 503) {
            val seconds = (retryAfter ?: if (status == 503) 300L else 30L).coerceIn(
                if (status == 503) 300L else 30L,
                86_400L,
            )
            retryAfterNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        }
        return VideoServiceException(
            when (status) {
                400 -> "搜索条件无法识别，请修改关键词后重试。"
                401 -> "登录已失效，请重新登录后重试。"
                403 -> "搜索服务拒绝访问，请检查账号权限或稍后重试。"
                429 -> "请求过于频繁，请稍后再试。"
                503 -> "Niconico 正在维护，请稍后重试。"
                else -> "搜索服务暂时不可用（$status），请稍后再试。"
            },
        )
    }

    companion object {
        const val ENDPOINT = "https://www.nicovideo.jp/"
        const val MAX_PAGE = 157
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024L
        private val GENRE_KEY_PATTERN = Regex("[a-z][a-z0-9_]*")
    }
}

private val DIRECT_VIDEO_ID_PATTERN = Regex("^(sm|nm|so)([1-9][0-9]{0,18})$", RegexOption.IGNORE_CASE)
private val VIDEO_WATCH_HOSTS = setOf(
    "nicovideo.jp",
    "www.nicovideo.jp",
    "sp.nicovideo.jp",
    "m.nicovideo.jp",
    "embed.nicovideo.jp",
)
private val VIDEO_SHORT_HOSTS = setOf("nico.ms", "www.nico.ms")
private val VIDEO_WATCH_PATH_PATTERN = Regex("^/watch/((?:sm|nm|so)?[1-9][0-9]{0,18})/?$", RegexOption.IGNORE_CASE)
private val VIDEO_SHORT_PATH_PATTERN = Regex("^/((?:sm|nm|so)?[1-9][0-9]{0,18})/?$", RegexOption.IGNORE_CASE)
private val VIDEO_URL_CANDIDATE_PATTERN = Regex(
    """https?://[!#$%&*+,./0-9:;=?@A-Z^_`a-z|~-]+|(?<![A-Za-z0-9._/@:-])(?:(?:www\.|sp\.|m\.|embed\.)?nicovideo\.jp/watch/|(?:www\.)?nico\.ms/)[!#$%&*+,./0-9:;=?@A-Z^_`a-z|~-]+""",
    RegexOption.IGNORE_CASE,
)
private val VIDEO_URL_TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?')

/** Extracts a canonical video ID from an explicit ID or an official watch/share link. */
fun parseDirectVideoId(input: String): String? {
    if (input.length > 4096 || input.any { it.code < 32 && it != '\n' && it != '\r' && it != '\t' }) return null
    val text = input.trim { it.isWhitespace() }
    if (text.isEmpty()) return null
    DIRECT_VIDEO_ID_PATTERN.matchEntire(text)?.let { match ->
        val digits = match.groupValues[2]
        return if (digits.toLongOrNull() != null) "${match.groupValues[1].lowercase()}$digits" else null
    }
    for (match in VIDEO_URL_CANDIDATE_PATTERN.findAll(text)) {
        parseVideoIdFromUrl(match.value)?.let { return it }
    }
    return null
}

private fun parseVideoIdFromUrl(rawCandidate: String): String? {
    val cleaned = rawCandidate.trimEnd { it in VIDEO_URL_TRAILING_PUNCTUATION }
    val withScheme = if (cleaned.startsWith("http://", ignoreCase = true) ||
        cleaned.startsWith("https://", ignoreCase = true)
    ) cleaned else "https://$cleaned"
    val url = withScheme.toHttpUrlOrNull() ?: return null
    if (url.scheme !in setOf("https", "http") || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.port != if (url.isHttps) 443 else 80
    ) return null
    val rawId = when (url.host.lowercase()) {
        in VIDEO_WATCH_HOSTS -> VIDEO_WATCH_PATH_PATTERN.matchEntire(url.encodedPath)?.groupValues?.getOrNull(1)
        in VIDEO_SHORT_HOSTS -> VIDEO_SHORT_PATH_PATTERN.matchEntire(url.encodedPath)?.groupValues?.getOrNull(1)
        else -> null
    } ?: return null
    val normalized = rawId.lowercase()
    val digits = normalized.removePrefix("sm").removePrefix("nm").removePrefix("so")
    return normalized.takeIf { digits.toLongOrNull() != null }
}

private fun JsonObject.toVideo(): Video? {
    if (boolean("isMuted") == true || boolean("requireSensitiveMasking") == true) return null
    val id = text("id")?.takeIf { videoIdPattern.matches(it) } ?: return null
    val title = text("title")?.takeIf { it.isNotBlank() } ?: "未命名视频"
    val thumbnail = obj("thumbnail")
    val count = obj("count")
    val owner = obj("owner")
    val creator = owner?.toCreator()
    return Video(
        id = id,
        title = title,
        thumbnailUrl = sequenceOf("listingUrl", "largeUrl", "middleUrl", "url")
            .mapNotNull { thumbnail?.text(it)?.secureImage() }
            .firstOrNull()
            .orEmpty(),
        description = text("shortDescription").orEmpty(),
        viewCount = count?.number("view")?.coerceAtLeast(0) ?: 0,
        commentCount = count?.number("comment")?.coerceAtLeast(0) ?: 0,
        likeCount = count?.number("like")?.coerceAtLeast(0) ?: 0,
        durationSeconds = number("duration")?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
        publishedAt = text("registeredAt").orEmpty(),
        author = creator?.name ?: owner?.text("name").orEmpty(),
        countsKnown = listOf("view", "comment", "like").all { count?.number(it)?.let { n -> n >= 0 } == true },
        creator = creator,
    )
}

private fun JsonObject.toCreator(): Creator? {
    val type = when (text("ownerType") ?: text("type")) {
        "user" -> CreatorType.User
        "channel" -> CreatorType.Channel
        else -> return null
    }
    val id = text("id")?.let { if (type == CreatorType.Channel) it.removePrefix("ch") else it } ?: return null
    return Creator(
        id = id,
        name = text("name").orEmpty(),
        iconUrl = text("iconUrl")?.secureImage().orEmpty(),
        type = type,
    ).takeIf { it.isValid }
}

private fun String.secureImage(): String? = replaceFirst("http://", "https://").toHttpUrlOrNull()
    ?.takeIf { it.isHttps }?.toString()

private fun JsonObject.obj(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.integer(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolean(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
