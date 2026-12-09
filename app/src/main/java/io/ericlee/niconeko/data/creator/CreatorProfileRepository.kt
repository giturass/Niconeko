package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.videoIdPattern
import java.io.IOException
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
data class CreatorVideosPage(val videos: List<Video>, val totalCount: Int, val nextPage: Int?)

interface CreatorProfileSource {
    suspend fun profile(creator: Creator): CreatorProfile
    suspend fun videos(creator: Creator, page: Int = 1, pageSize: Int = 24): CreatorVideosPage
}

/** Public profile and uploader-specific posts. No account credentials or playback authorization. */
class CreatorProfileRepository(
    private val client: OkHttpClient = publicClient,
    private val base: HttpUrl = "https://nvapi.nicovideo.jp/".toHttpUrl(),
) : CreatorProfileSource {
    override suspend fun profile(creator: Creator): CreatorProfile {
        requireUser(creator)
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
        requireUser(creator)
        require(page in 1 until Int.MAX_VALUE) { "投稿页码无效" }
        require(pageSize in 1..100) { "投稿分页大小无效" }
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
                if (continuation.isActive) continuation.resumeWithException(CreatorException("UP 主主页加载失败，请检查网络后重试。"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!it.isSuccessful) throw serviceError(it.code)
                        val root = try { Json.parseToJsonElement(it.body?.string().orEmpty()) as? JsonObject }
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

    private fun requireUser(creator: Creator) {
        require(creator.isValid) { "UP 主编号无效" }
        if (creator.type != CreatorType.User) throw CreatorException("频道投稿页暂未接入。")
    }

    companion object {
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
private fun invalid(): Nothing = throw CreatorException("UP 主主页返回了无法读取的数据，请重试。")
private fun serviceError(status: Int) = CreatorException(when (status) {
    404 -> "UP 主主页不存在或已不可访问。"
    401, 403 -> "服务限制访问此 UP 主主页，请检查权限或稍后重试。"
    429 -> "UP 主主页请求过于频繁，请稍后重试。"
    else -> "UP 主主页加载失败（HTTP $status），请稍后重试。"
})
