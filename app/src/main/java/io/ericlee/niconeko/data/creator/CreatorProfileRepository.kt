package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.videoIdPattern
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

data class CreatorProfile(val creator: Creator, val description: String = "", val followerCount: Long? = null)
data class CreatorVideosPage(val videos: List<Video>, val totalCount: Int, val nextPage: Int?)

interface CreatorProfileSource {
    suspend fun profile(creator: Creator): CreatorProfile
    suspend fun videos(creator: Creator, page: Int = 1, pageSize: Int = 24): CreatorVideosPage
}

/** Public profile and uploader-specific posts. No account credentials or playback authorization. */
class CreatorProfileRepository(
    private val client: OkHttpClient = publicClient,
    private val base: HttpUrl = "https://nvapi.nicovideo.jp/".toHttpUrl(),
    private val channelBase: HttpUrl = "https://ch.nicovideo.jp/".toHttpUrl(),
) : CreatorProfileSource {
    override suspend fun profile(creator: Creator): CreatorProfile {
        require(creator.isValid) { "${creatorLabel(creator.type)}编号无效" }
        if (creator.type == CreatorType.Channel) {
            val document = channelDocument(channelBase.newBuilder().addPathSegment("ch${creator.id}").build(), creator)
            return document.toChannelProfile(creator)
        }
        val data = request(base.newBuilder().addPathSegments("v1/users/${creator.id}").build())
        val user = data.obj("user") ?: invalid()
        if (user.text("id") != creator.id) invalid()
        val name = user.text("nickname")?.takeIf(String::isNotBlank) ?: invalid()
        val icons = user.obj("icons")
        return CreatorProfile(
            creator.copy(name = name, iconUrl = (icons?.text("large") ?: icons?.text("small")).secureImage()),
            description = user.text("description").orEmpty(),
            followerCount = user.long("followerCount")?.takeIf { it >= 0 },
        )
    }

    override suspend fun videos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
        require(creator.isValid) { "${creatorLabel(creator.type)}编号无效" }
        require(page in 1 until Int.MAX_VALUE) { "投稿页码无效" }
        require(pageSize in 1..100) { "投稿分页大小无效" }
        if (creator.type == CreatorType.Channel) return channelVideos(creator, page, pageSize)
        val data = request(base.newBuilder().addPathSegments("v3/users/${creator.id}/videos")
            .addQueryParameter("sortKey", "registeredAt").addQueryParameter("sortOrder", "desc")
            .addQueryParameter("pageSize", pageSize.toString()).addQueryParameter("page", page.toString()).build())
        val total = data.long("totalCount")?.takeIf { it >= 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: invalid()
        val items = data["items"] as? JsonArray ?: invalid()
        return CreatorVideosPage(items.mapNotNull { element ->
            val essential = (element as? JsonObject)?.obj("essential") ?: return@mapNotNull null
            essential.toVideo(creator)
        }.distinctBy { it.id }, total,
            (page + 1).takeIf { it < Int.MAX_VALUE && items.isNotEmpty() && page.toLong() * pageSize < total })
    }

    private suspend fun channelVideos(creator: Creator, page: Int, pageSize: Int): CreatorVideosPage {
        // The official channel list uses fixed 20-item pages. Preserve raw row positions when
        // translating our requested page size, so unavailable/invalid rows cannot shift later posts.
        val start = (page - 1).toLong() * pageSize
        val end = start + pageSize
        val firstPage = start / CHANNEL_PAGE_SIZE + 1
        val lastPage = (end - 1) / CHANNEL_PAGE_SIZE + 1
        var total: Int? = null
        var consumedRows = false
        val videos = mutableListOf<Video>()
        for (servicePage in firstPage..lastPage) {
            val serviceStart = (servicePage - 1) * CHANNEL_PAGE_SIZE
            if (total?.let { serviceStart >= it } == true) break
            val document = channelDocument(channelBase.newBuilder().addPathSegments("ch${creator.id}/video")
                .addQueryParameter("sort", "f").addQueryParameter("order", "d")
                .addQueryParameter("page", servicePage.toString()).build(), creator)
            val article = document.selectFirst("article[data-page-id=ch_video]") ?: invalid(CreatorType.Channel)
            val count = article.selectFirst(".videoListHeader .count var")?.text()?.replace(",", "")
                ?.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: invalid(CreatorType.Channel)
            total = total?.coerceAtMost(count) ?: count
            if (start >= total || (servicePage - 1) * CHANNEL_PAGE_SIZE >= total) break
            val list = article.selectFirst("[data-selector=videoList]") ?: invalid(CreatorType.Channel)
            val rows = list.children().filter { it.tagName() == "li" }
            // A positive total with no rows at this offset is malformed, not an empty channel.
            if (rows.isEmpty() || rows.size > CHANNEL_PAGE_SIZE) invalid(CreatorType.Channel)
            consumedRows = true
            val uploader = document.toChannelProfile(creator).creator
            val from = (start - serviceStart).coerceAtLeast(0).coerceAtMost(rows.size.toLong()).toInt()
            val until = (end - serviceStart).coerceAtLeast(0).coerceAtMost(rows.size.toLong()).toInt()
            rows.subList(from, until).mapNotNullTo(videos) { it.toChannelVideo(uploader) }
        }
        val totalCount = total ?: invalid(CreatorType.Channel)
        return CreatorVideosPage(videos.distinctBy { it.id }, totalCount,
            (page + 1).takeIf { it < Int.MAX_VALUE && consumedRows && end < totalCount })
    }

    private suspend fun channelDocument(url: HttpUrl, creator: Creator): Document {
        val body = requestBody(url, "text/html", CreatorType.Channel)
        val document = withContext(Dispatchers.Default) { Jsoup.parse(body, url.toString()) }
        val script = document.select("script").joinToString("\n") { it.data() }
        val identities = listOfNotNull(
            document.selectFirst("input[name=channel_id]")?.attr("value")?.takeIf(String::isNotBlank)?.removePrefix("ch"),
            CHANNEL_ID.find(script)?.groupValues?.get(1),
            CURRENT_CHANNEL_ID.find(script)?.groupValues?.get(1),
        )
        if (identities.isEmpty() || identities.any { it != creator.id }) invalid(CreatorType.Channel)
        return document
    }

    private fun Document.toChannelProfile(requested: Creator): CreatorProfile {
        val name = selectFirst("h1.channel_name")?.text()?.takeIf(String::isNotBlank)
            ?: selectFirst("#channel-title img[alt]")?.attr("alt")?.takeIf(String::isNotBlank)
            ?: selectFirst("meta[property=og:site_name]")?.attr("content")?.takeIf(String::isNotBlank)
            ?: invalid(CreatorType.Channel)
        return CreatorProfile(requested.copy(name = name,
            iconUrl = selectFirst("meta[property=og:image]")?.attr("content").secureImage()),
            description = selectFirst("meta[property=og:description]")?.attr("content").orEmpty())
    }

    private fun Element.toChannelVideo(uploader: Creator): Video? {
        val link = selectFirst("a.watchLink[href]") ?: return null
        val url = link.attr("abs:href").toHttpUrlOrNull() ?: return null
        if (url.host != "www.nicovideo.jp" || url.pathSegments.size != 2 || url.pathSegments[0] != "watch") return null
        val id = url.pathSegments[1].takeIf { videoIdPattern.matches(it) } ?: return null
        val title = link.selectFirst(".metadata h3")?.text()?.takeIf(String::isNotBlank) ?: return null
        val metadata = link.selectFirst(".metadata") ?: return null
        val counts = metadata.select("dl dd").map { it.text().replace(",", "").toLongOrNull()?.takeIf { n -> n >= 0 } }
        val paragraphs = metadata.select("p")
        val date = CHANNEL_DATE.find(paragraphs.lastOrNull()?.text().orEmpty())?.destructured
        val publishedAt = date?.let { (year, month, day, hour, minute) ->
            runCatching { LocalDateTime.of(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt())
                .atOffset(ZoneOffset.ofHours(9)).toString() }.getOrDefault("")
        }.orEmpty()
        val duration = link.selectFirst("[data-style=videoLength]")?.text()?.split(':')
            ?.map { it.toLongOrNull() }?.takeIf { it.size in 2..3 && it.all { n -> n != null && n >= 0 } }
            ?.fold(0L) { seconds, part -> (seconds * 60 + part!!.coerceAtMost(Int.MAX_VALUE.toLong()))
                .coerceAtMost(Int.MAX_VALUE.toLong()) }?.toInt() ?: 0
        return Video(id, title, link.selectFirst(".thumbnail img")?.attr("src").secureImage(),
            description = paragraphs.firstOrNull()?.takeIf { paragraphs.size > 1 }?.text().orEmpty(),
            viewCount = counts.getOrNull(0) ?: 0, commentCount = counts.getOrNull(1) ?: 0,
            durationSeconds = duration, publishedAt = publishedAt, author = uploader.name,
            creator = uploader, countsKnown = false) // Channel pages do not publish a like count.
    }

    private fun JsonObject.toVideo(requested: Creator): Video? {
        val owner = obj("owner") ?: return null
        // An endpoint response never makes a different uploader's video this person's post.
        if (owner.text("id") != requested.id || (owner.text("ownerType") ?: owner.text("type")) != "user") return null
        val id = text("id")?.takeIf { videoIdPattern.matches(it) } ?: return null
        val title = text("title")?.takeIf(String::isNotBlank) ?: return null
        val uploader = requested.copy(name = owner.text("name")?.takeIf(String::isNotBlank) ?: requested.name,
            iconUrl = owner.text("iconUrl").secureImage())
        val counts = obj("count")
        val thumbnail = obj("thumbnail")
        return Video(id, title, (thumbnail?.text("largeUrl") ?: thumbnail?.text("url")).secureImage(),
            description = text("shortDescription").orEmpty(),
            viewCount = counts?.long("view")?.coerceAtLeast(0) ?: 0,
            commentCount = counts?.long("comment")?.coerceAtLeast(0) ?: 0,
            likeCount = counts?.long("like")?.coerceAtLeast(0) ?: 0,
            durationSeconds = int("duration")?.coerceAtLeast(0) ?: 0,
            publishedAt = text("registeredAt").orEmpty(), author = uploader.name,
            creator = uploader,
            countsKnown = listOf("view", "comment", "like").all { counts?.long(it)?.let { count -> count >= 0 } == true })
    }

    private suspend fun request(url: HttpUrl): JsonObject {
        val body = requestBody(url, "application/json")
        val root = withContext(Dispatchers.Default) {
            try { Json.parseToJsonElement(body) as? JsonObject }
            catch (_: kotlinx.serialization.SerializationException) { null }
        } ?: invalid()
        val status = root.obj("meta")?.int("status") ?: invalid()
        if (status !in 200..299) throw serviceError(status)
        return root.obj("data") ?: invalid()
    }

    private suspend fun requestBody(url: HttpUrl, accept: String, type: CreatorType = CreatorType.User): String = suspendCancellableCoroutine { continuation ->
        // The channel server uses the Android token to select compact HTML with truncated titles
        // and missing durations. Keep our app identity while requesting its full desktop list.
        val userAgent = if (type == CreatorType.Channel) ClientIdentity.USER_AGENT.removeSuffix(" (Android)")
            else ClientIdentity.USER_AGENT
        val call = client.newCall(Request.Builder().url(url).header("Accept", accept)
            .header("User-Agent", userAgent)
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("Origin", "https://www.nicovideo.jp").header("Referer", "https://www.nicovideo.jp/").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(CreatorException("${creatorLabel(type)}主页加载失败，请检查网络后重试。"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!it.isSuccessful) throw serviceError(it.code, type)
                        val body = it.body?.string().orEmpty()
                        if (continuation.isActive) continuation.resume(body)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    companion object {
        private const val CHANNEL_PAGE_SIZE = 20
        private val CHANNEL_ID = Regex("""content\.channel_id\s*=\s*["']ch([1-9][0-9]*)["']""")
        private val CURRENT_CHANNEL_ID = Regex("""\['CurrentChannel'\]\s*=\s*\{\s*ChannelId:\s*([1-9][0-9]*)""")
        private val CHANNEL_DATE = Regex("""([0-9]{4})/([0-9]{2})/([0-9]{2})\([^)]*\)\s*([0-9]{2}):([0-9]{2})""")
        // Profiles opened one after another share the app's public connection pool.
        private val publicClient = NetworkClient.newBuilder(
            connectTimeoutSeconds = 10,
            readTimeoutSeconds = 20,
            callTimeoutSeconds = 25,
        ).retryOnConnectionFailure(false).build()
    }
}

private fun JsonObject.obj(key: String) = get(key) as? JsonObject
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
private fun String?.secureImage() = orEmpty().replaceFirst("http://", "https://")
    .takeIf { it.toHttpUrlOrNull()?.isHttps == true }.orEmpty()
private fun creatorLabel(type: CreatorType) = if (type == CreatorType.Channel) "频道" else "UP 主"
private fun invalid(type: CreatorType = CreatorType.User): Nothing = throw CreatorException("${creatorLabel(type)}主页返回了无法读取的数据，请重试。")
private fun serviceError(status: Int, type: CreatorType = CreatorType.User) = CreatorException(when (status) {
    404 -> "${creatorLabel(type)}主页不存在或已不可访问。"
    401, 403 -> "服务限制访问此 ${creatorLabel(type)}主页，请检查权限或稍后重试。"
    429 -> "${creatorLabel(type)}主页请求过于频繁，请稍后重试。"
    else -> "${creatorLabel(type)}主页加载失败（HTTP $status），请稍后重试。"
})
