package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.readBoundedString
import io.ericlee.niconeko.data.videoIdPattern
import java.io.IOException
import java.io.StringReader
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class CreatorProfile(val creator: Creator, val description: String = "", val followerCount: Long? = null)
data class CreatorVideosPage(val videos: List<Video>, val totalCount: Int?, val nextPage: Int?)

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
        require(creator.isValid) { "UP 主或频道编号无效" }
        if (creator.type == CreatorType.Channel) return channelProfile(creator)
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
        require(creator.isValid) { "UP 主或频道编号无效" }
        require(page in 1 until Int.MAX_VALUE) { "投稿页码无效" }
        require(pageSize in 1..100) { "投稿分页大小无效" }
        if (creator.type == CreatorType.Channel) return channelVideos(creator, page)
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

    private suspend fun request(url: HttpUrl): JsonObject = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("Origin", "https://www.nicovideo.jp").header("Referer", "https://www.nicovideo.jp/").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(CreatorException("主页加载失败，请检查网络后重试。"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!it.isSuccessful) throw serviceError(it.code)
                        val root = try { Json.parseToJsonElement(it.body?.readBoundedString().orEmpty()) as? JsonObject }
                        catch (_: kotlinx.serialization.SerializationException) { null }
                        if (root == null) invalid()
                        val status = root.obj("meta")?.int("status") ?: invalid()
                        if (status !in 200..299) throw serviceError(status)
                        val data = root.obj("data") ?: invalid()
                        if (continuation.isActive) continuation.resume(data)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    private suspend fun channelProfile(creator: Creator): CreatorProfile = withContext(Dispatchers.IO) {
        val html = requestText(channelBase.newBuilder().addPathSegment("ch${creator.id}").build(), "text/html")
        val heading = Regex("<h1\\b[^>]*class=[\"']([^\"']*channel_name[^\"']*)[\"'][^>]*>(.*?)</h1>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(2)
        val meta = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).map { htmlAttributes(it.value) }
            .associate { (it["property"] ?: it["name"]).orEmpty() to it["content"].orEmpty() }
        val name = heading?.plainHtml()?.takeIf { it.isNotBlank() }
            ?: meta["og:title"]?.plainHtml()?.removeSuffix(" - ニコニコチャンネル")
                ?.trim()?.takeIf { it.isNotBlank() && it !in setOf("ニコニコチャンネル", "niconico") }
            ?: invalid()
        CreatorProfile(creator.copy(name = name, iconUrl = meta["og:image"].secureImage()),
            description = meta["og:description"].orEmpty().plainHtml())
    }

    private suspend fun channelVideos(creator: Creator, page: Int): CreatorVideosPage = withContext(Dispatchers.IO) {
        require(page in 1..MAX_CHANNEL_PAGES) { "频道投稿页码无效" }
        val url = channelBase.newBuilder().addPathSegment("ch${creator.id}").addPathSegment("video")
            .addQueryParameter("rss", "2.0").addQueryParameter("page", page.toString()).build()
        val xml = requestText(url, "application/rss+xml")
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) invalid()
        val builder = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        val document = try { builder.parse(InputSource(StringReader(xml))) } catch (_: Exception) { invalid() }
        if (document.documentElement.tagName != "rss") invalid()
        val channel = document.documentElement.child("channel") ?: invalid()
        val identity = channel.text("link").toHttpUrlOrNull() ?: invalid()
        val channelPath = identity.pathSegments.filter { it.isNotEmpty() }
        if (identity.host !in setOf("ch.nicovideo.jp", "www.ch.nicovideo.jp") || channelPath.size != 2 ||
            channelPath.last() != "video") invalid()
        if (channelPath.first().matches(Regex("ch[0-9]+")) && channelPath.first() != "ch${creator.id}") invalid()
        val uploader = creator.copy(name = channel.getElementsByTagNameNS("http://purl.org/dc/elements/1.1/", "creator")
            .item(0)?.textContent?.takeIf { it.isNotBlank() } ?: creator.name)
        val items = channel.getElementsByTagName("item")
        if (items.length > CHANNEL_PAGE_SIZE) invalid()
        val videos = (0 until items.length).mapNotNull { index ->
            val item = items.item(index) as? Element ?: return@mapNotNull null
            val watch = item.text("link").toHttpUrlOrNull() ?: return@mapNotNull null
            if (watch.host !in setOf("www.nicovideo.jp", "nicovideo.jp", "sp.nicovideo.jp")) return@mapNotNull null
            val id = watch.pathSegments.takeIf { it.size == 2 && it.first() == "watch" }?.last()
                ?.takeIf { videoIdPattern.matches(it) } ?: return@mapNotNull null
            val title = item.text("title").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val description = item.text("description")
            val thumbnail = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE).find(description)
                ?.value?.let { htmlAttributes(it)["src"] }.secureImage()
            val body = rssHtmlField(description, "nico-description").plainHtml()
            val duration = rssHtmlField(description, "nico-info-length").plainHtml().split(':')
                .takeIf { it.size in 2..3 }?.map { it.toLongOrNull() }
                ?.takeIf { parts -> parts.all { it != null && it >= 0 } && parts.drop(1).all { it!! < 60 } }
                ?.fold(0L) { seconds, value -> (seconds * 60 + value!!).coerceAtMost(Int.MAX_VALUE.toLong()) }
                ?.toInt() ?: 0
            val published = runCatching { ZonedDateTime.parse(item.text("pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toString() }.getOrDefault("")
            Video(id, title, thumbnail, description = body, durationSeconds = duration, publishedAt = published,
                author = uploader.name, countsKnown = false, creator = uploader)
        }.distinctBy { it.id }
        CreatorVideosPage(videos, totalCount = null,
            nextPage = (page + 1).takeIf { items.length == CHANNEL_PAGE_SIZE && page < MAX_CHANNEL_PAGES })
    }

    private suspend fun requestText(url: HttpUrl, accept: String): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).header("Accept", accept)
            .header("User-Agent", CHANNEL_USER_AGENT).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(CreatorException("频道主页连接失败，请检查网络后重试。"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!it.isSuccessful) throw serviceError(it.code)
                        val text = it.body?.readBoundedString() ?: invalid()
                        if (continuation.isActive) continuation.resume(text)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

    companion object {
        internal const val CHANNEL_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val CHANNEL_PAGE_SIZE = 20
        private const val MAX_CHANNEL_PAGES = 100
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
private fun invalid(): Nothing = throw CreatorException("主页返回了无法读取的数据，请重试。")
private fun serviceError(status: Int) = CreatorException(when (status) {
    404 -> "主页不存在或已不可访问。"
    401, 403 -> "服务限制访问此主页，请检查权限或稍后重试。"
    429 -> "主页请求过于频繁，请稍后重试。"
    else -> "主页加载失败（HTTP $status），请稍后重试。"
})

private fun Element.child(name: String): Element? = (0 until childNodes.length)
    .mapNotNull { childNodes.item(it) as? Element }.firstOrNull { it.tagName == name }
private fun Element.text(name: String): String = child(name)?.textContent.orEmpty()
private fun htmlAttributes(tag: String): Map<String, String> =
    Regex("([\\w:-]+)\\s*=\\s*([\"'])(.*?)\\2", RegexOption.DOT_MATCHES_ALL).findAll(tag)
        .associate { it.groupValues[1].lowercase() to it.groupValues[3].decodeHtmlEntities() }
private fun rssHtmlField(html: String, cssClass: String): String =
    Regex("<([a-z]+)\\b[^>]*class=[\"']$cssClass[\"'][^>]*>(.*?)</\\1>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(2).orEmpty()
private fun String.plainHtml(): String = replace(Regex("<br\\s*/?>|</p>", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("<[^>]+>"), "").decodeHtmlEntities().trim()
private fun String.decodeHtmlEntities(): String = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")
    .replace(this) { match ->
        when (val entity = match.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            else -> {
                val number = if (entity.startsWith("#x")) entity.drop(2).toIntOrNull(16) else entity.drop(1).toIntOrNull()
                number?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: match.value
            }
        }
    }
