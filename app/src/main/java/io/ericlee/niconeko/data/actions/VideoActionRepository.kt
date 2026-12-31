package io.ericlee.niconeko.data.actions

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.canonicalVideoId
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.AccountCookieJar
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

data class FavoriteList(
    val id: String,
    val name: String,
    val isPublic: Boolean = false,
    val itemCount: Int = 0,
)

data class VideoRemoteState(val liked: Boolean, val watchLater: Boolean, val favorite: Boolean)
data class FavoriteSnapshot(val lists: List<FavoriteList>, val memberships: Set<String>)

class VideoActionException(message: String, val requiresLogin: Boolean = false) : IOException(message)

interface FavoriteListDeletionSource {
    suspend fun deleteFavoriteList(listId: String) {
        throw VideoActionException("暂未接入收藏夹删除。")
    }
}

interface VideoActionSource : FavoriteListDeletionSource {
    suspend fun loadState(videoId: String): VideoRemoteState
    suspend fun statusLike(videoId: String): Boolean = loadState(videoId).liked
    suspend fun statusWatchLater(videoId: String): Boolean = loadState(videoId).watchLater
    suspend fun statusFavorite(videoId: String): Boolean = loadState(videoId).favorite
    suspend fun favoriteLists(videoId: String): FavoriteSnapshot
    suspend fun setLike(videoId: String, desired: Boolean): Boolean
    suspend fun setWatchLater(videoId: String, desired: Boolean): Boolean
    suspend fun setFavorite(videoId: String, listId: String, desired: Boolean): Boolean
    suspend fun createFavoriteList(name: String): FavoriteList
}

/** Account actions are acknowledged by Niconico; local library marks are never used as fallback. */
class VideoActionRepository(
    private val sessionCookie: () -> String?,
    private val client: OkHttpClient = NetworkClient.shared,
    private val apiBase: HttpUrl = "https://nvapi.nicovideo.jp/".toHttpUrl(),
    private val watchBase: HttpUrl = "https://www.nicovideo.jp/".toHttpUrl(),
    private val now: () -> Long = System::currentTimeMillis,
) : VideoActionSource, VideoLibrarySource {
    private data class CachedPresence(val value: Boolean, val time: Long)
    private data class CachedList(val videos: Set<String>, val time: Long)
    private val cacheLock = Any()
    private var cachedSession: String? = null
    private var cacheRevision = 0L
    private var cachedCatalog: Pair<Long, List<FavoriteList>>? = null
    private val cachedPresence = LinkedHashMap<String, CachedPresence>(16, 0.75f, true)
    private val cachedLists = LinkedHashMap<String, CachedList>(16, 0.75f, true)

    private fun invalidateLookupCache() = synchronized(cacheLock) {
        ++cacheRevision
        cachedCatalog = null
        cachedPresence.clear()
        cachedLists.clear()
    }

    override suspend fun libraryLists(): List<FavoriteList> = account().lists()

    override suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage {
        if (listId != null && !validId(listId)) throw VideoActionException("收藏夹编号无效，请刷新列表。")
        if (page !in 1..MAX_PAGES) throw VideoActionException("列表分页超出可读取范围，请刷新后重试。")
        val account = account()
        val path = if (listId == null) "v1/users/me/watch-later" else "v1/users/me/mylists/$listId"
        val root = account.get(account.api(path).newBuilder().addQueryParameter("page", page.toString())
            .addQueryParameter("pageSize", PAGE_SIZE.toString()).addQueryParameter("sortKey", "addedAt")
            .addQueryParameter("sortOrder", "desc").build())
        return parseRemoteVideoPage(root, listId == null, page, PAGE_SIZE)
    }

    override suspend fun loadState(videoId: String): VideoRemoteState {
        validateVideoId(videoId)
        val account = account()
        return coroutineScope {
            val like = async { account.likeStatus(videoId) }
            val later = async { account.readItems("v1/users/me/watch-later", "watchLater", videoId, stopAfterMatch = true).knownPresence() }
            val favorites = async { account.favoriteStatus(videoId) }
            VideoRemoteState(like.await(), later.await(), favorites.await())
        }
    }

    override suspend fun statusLike(videoId: String): Boolean {
        validateVideoId(videoId)
        return account().likeStatus(videoId)
    }

    override suspend fun statusWatchLater(videoId: String): Boolean {
        validateVideoId(videoId)
        return account().readItems("v1/users/me/watch-later", "watchLater", videoId, stopAfterMatch = true).knownPresence()
    }

    override suspend fun statusFavorite(videoId: String): Boolean {
        validateVideoId(videoId)
        return account().favoriteStatus(videoId)
    }

    override suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
        validateVideoId(videoId)
        return account().favoriteLists(videoId)
    }

    override suspend fun setLike(videoId: String, desired: Boolean): Boolean {
        validateVideoId(videoId)
        val account = account()
        val id = if (videoId.all { it in '0'..'9' }) account.likeState(videoId).canonicalId else videoId
        account.write(account.api("v1/users/me/likes/items").newBuilder()
            .addQueryParameter("videoId", id).build(), desired, videoId)
        return desired
    }

    override suspend fun setWatchLater(videoId: String, desired: Boolean): Boolean {
        validateVideoId(videoId)
        val account = account()
        val url = account.api("v1/users/me/watch-later")
        if (desired) {
            account.write(url, true, videoId, FormBody.Builder().add("watchId", videoId).add("memo", "").build())
        } else {
            val match = account.readItems("v1/users/me/watch-later", "watchLater", videoId)
            if (match.knownPresence()) {
                account.write(url.newBuilder().addQueryParameter("itemIds", match.ids.joinToString(",")).build(), false, videoId)
                // Acknowledging removal of visible rows says nothing about hidden rows.
                if (!match.complete) return account.readItems("v1/users/me/watch-later", "watchLater", videoId).knownPresence()
            }
        }
        return desired
    }

    override suspend fun setFavorite(videoId: String, listId: String, desired: Boolean): Boolean {
        invalidateLookupCache()
        validateVideoId(videoId)
        if (!validId(listId)) throw VideoActionException("收藏夹编号无效，请刷新列表。")
        val account = account()
        val path = "v1/users/me/mylists/$listId"
        val url = account.api("$path/items")
        if (desired) {
            account.write(url.newBuilder().addQueryParameter("itemId", videoId).build(), true, videoId)
        } else {
            val match = account.readItems(path, "mylist", videoId)
            if (match.knownPresence()) {
                account.write(url.newBuilder().addQueryParameter("itemIds", match.ids.joinToString(",")).build(), false, videoId)
                if (!match.complete) return account.readItems(path, "mylist", videoId).knownPresence()
            }
        }
        return desired
    }

    override suspend fun createFavoriteList(name: String): FavoriteList {
        invalidateLookupCache()
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > 100 || trimmed.any { it.code < 32 }) {
            throw VideoActionException("收藏夹名称须为 1–100 个字符。")
        }
        val account = account()
        val previousIds = account.lists().map { it.id }.toSet()
        val body = FormBody.Builder().add("name", trimmed).add("description", "")
            .add("isPublic", "false").add("defaultSortKey", "addedAt").add("defaultSortOrder", "desc").build()
        val root = account.write(account.api("v1/users/me/mylists"), true, null, body)
        val data = root?.get("data") as? JsonObject
        val returnedId = (data?.text("mylistId") ?: (data?.get("mylist") as? JsonObject)?.text("id"))
            ?.takeIf(::validId)
        // Successful acknowledgments can omit the created object. Confirm a unique new private
        // list from the same account instead of treating a different response shape as failure.
        repeat(3) { attempt ->
            currentCoroutineContext().ensureActive()
            val candidates = account.lists().filter {
                it.id !in previousIds && it.name == trimmed && !it.isPublic &&
                    (returnedId == null || it.id == returnedId)
            }
            if (candidates.size == 1) return candidates.single()
            if (candidates.size > 1) throw VideoActionException("新建收藏夹结果无法唯一确认，请重新读取收藏夹。")
            // Only repeat reads while the directory catches up; never replay the POST.
            if (attempt < 2) delay(250L * (attempt + 1))
        }
        throw VideoActionException("未能确认新建收藏夹结果，请重新读取收藏夹。")
    }

    override suspend fun deleteFavoriteList(listId: String) {
        invalidateLookupCache()
        if (!validId(listId)) throw VideoActionException("收藏夹编号无效，请刷新列表。")
        val account = account()
        account.write(account.api("v1/users/me/mylists/$listId"), false, null)
        // Confirm the directory with the same account, including services that acknowledge DELETE
        // with an empty 204. A transport interruption or a still-present list is never local success.
        if (account.lists().any { it.id == listId }) {
            throw VideoActionException("收藏夹删除结果尚未确认，请刷新收藏夹后重试。")
        }
    }

    private fun account(): AccountRequest {
        val session = sessionCookie()?.takeIf { it.isNotBlank() }
            ?: throw VideoActionException("登录后即可点赞、发送弹幕并同步收藏和稍后再看。", requiresLogin = true)
        val revision = synchronized(cacheLock) {
            if (cachedSession != session) {
                cachedSession = session
                invalidateLookupCache()
            }
            cacheRevision
        }
        // One immutable credential for every page and subsequent write in this operation.
        return AccountRequest(client.newBuilder().cookieJar(AccountCookieJar { session })
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build(), session, revision)
    }

    private inner class AccountRequest(private val client: OkHttpClient, private val session: String, private val revision: Long) {
        private fun cacheCurrent(): Boolean = cachedSession == session && cacheRevision == revision
        private fun fresh(time: Long): Boolean = now() - time in 0..30_000L

        private suspend fun statusLists(): List<FavoriteList> {
            synchronized(cacheLock) {
                cachedCatalog?.takeIf { cacheCurrent() && fresh(it.first) }?.let { return it.second }
            }
            val lists = lists()
            synchronized(cacheLock) { if (cacheCurrent()) cachedCatalog = now() to lists }
            return lists
        }

        private fun rememberPresence(videoId: String, value: Boolean): Boolean {
            synchronized(cacheLock) {
                if (cacheCurrent()) {
                    cachedPresence[videoId] = CachedPresence(value, now())
                    while (cachedPresence.size > 64) cachedPresence.remove(cachedPresence.keys.first())
                }
            }
            return value
        }

        private fun rememberList(id: String, match: ItemMatches) {
            if (!match.complete) return
            synchronized(cacheLock) {
                if (cacheCurrent()) {
                    cachedLists[id] = CachedList(match.watchIds, now())
                    while (cachedLists.size > 32 || cachedLists.values.sumOf { it.videos.size } > 20_000) {
                        cachedLists.remove(cachedLists.keys.first())
                    }
                }
            }
        }

        fun api(path: String): HttpUrl = apiBase.newBuilder().addPathSegments(path).build()

        suspend fun lists(): List<FavoriteList> {
            val root = get(api("v1/users/me/mylists").newBuilder().addQueryParameter("sampleItemCount", "0").build())
            val lists = ((root["data"] as? JsonObject)?.get("mylists") as? JsonArray ?: invalidResponse())
                .map { parseFavoriteList(it as? JsonObject ?: invalidResponse()) }
            if (lists.size > MAX_LISTS || lists.map { it.id }.distinct().size != lists.size) incompleteLists()
            return lists
        }

        suspend fun favoriteLists(videoId: String): FavoriteSnapshot {
            val lists = lists()
            val memberships = linkedSetOf<String>()
            for (list in lists) {
                currentCoroutineContext().ensureActive()
                if (findItems("v1/users/me/mylists/${list.id}", "mylist", videoId).isNotEmpty()) memberships += list.id
            }
            return FavoriteSnapshot(lists, memberships)
        }

        suspend fun favoriteStatus(videoId: String): Boolean {
            synchronized(cacheLock) {
                cachedPresence[videoId]?.takeIf { cacheCurrent() && fresh(it.time) }?.let { return it.value }
            }
            var unknown: VideoActionException? = null
            for (list in statusLists()) {
                currentCoroutineContext().ensureActive()
                try {
                    val cached = synchronized(cacheLock) {
                        cachedLists[list.id]?.takeIf { cacheCurrent() && fresh(it.time) }
                    }
                    if (cached != null) {
                        if (videoId in cached.videos) return rememberPresence(videoId, true)
                        continue
                    }
                    val match = readItems("v1/users/me/mylists/${list.id}", "mylist", videoId, stopAfterMatch = true)
                    rememberList(list.id, match)
                    if (match.knownPresence()) return rememberPresence(videoId, true)
                } catch (error: VideoActionException) {
                    if (error.requiresLogin) throw error
                    if (unknown == null) unknown = error
                }
            }
            unknown?.let { throw it }
            return rememberPresence(videoId, false)
        }

        suspend fun likeStatus(videoId: String): Boolean = likeState(videoId).liked

        suspend fun likeState(videoId: String): WatchLikeState {
            val url = watchBase.newBuilder().addPathSegments("api/watch/v3/$videoId")
                .addQueryParameter("actionTrackId", "${ClientIdentity.NAME}_${System.currentTimeMillis()}").build()
            val root = get(url, accept = "*/*")
            val data = root["data"] as? JsonObject ?: invalidResponse()
            // A guest response must never silently produce false for the imported account.
            val viewer = data["viewer"] as? JsonObject
                ?: throw VideoActionException("登录已失效，请重新登录后再试。", requiresLogin = true)
            if (!validId(viewer.text("id").orEmpty())) invalidResponse()
            val video = data["video"] as? JsonObject ?: invalidResponse()
            val id = canonicalVideoId(data, videoId) ?: invalidResponse()
            val like = ((video["viewer"] as? JsonObject)?.get("like") as? JsonObject) ?: invalidResponse()
            return WatchLikeState(id, like.boolean("isLiked") ?: invalidResponse())
        }

        suspend fun findItems(path: String, container: String, videoId: String): List<String> {
            val match = readItems(path, container, videoId)
            match.knownPresence()
            return match.ids
        }

        /** Writes read every matching item; presence checks can stop at the first confirmed match. */
        suspend fun readItems(path: String, container: String, videoId: String, stopAfterMatch: Boolean = false): ItemMatches {
            val seen = linkedSetOf<String>()
            val matching = linkedSetOf<String>()
            val watchIds = linkedSetOf<String>()
            var total: Long? = null
            var invisible = false
            for (page in 1..MAX_PAGES) {
                currentCoroutineContext().ensureActive()
                val root = get(api(path).newBuilder().addQueryParameter("page", page.toString())
                    .addQueryParameter("pageSize", PAGE_SIZE.toString()).addQueryParameter("sortKey", "addedAt")
                    .addQueryParameter("sortOrder", "asc").build())
                val list = (root["data"] as? JsonObject)?.get(container) as? JsonObject ?: invalidResponse()
                val items = list["items"] as? JsonArray ?: invalidResponse()
                val hasNext = list.boolean("hasNext") ?: invalidResponse()
                invisible = invisible || (list.boolean("hasInvisibleItems") ?: invalidResponse())
                val reportedTotal = list.number(if (container == "watchLater") "totalCount" else "totalItemCount")
                    ?.takeIf { it >= 0 } ?: invalidResponse()
                if (total != null && total != reportedTotal) incompleteLists()
                total = reportedTotal
                if (items.size > PAGE_SIZE) incompleteLists()
                for (element in items) {
                    val item = element as? JsonObject ?: invalidResponse()
                    val id = item.text("itemId")?.takeIf(::validId) ?: invalidResponse()
                    val watchId = item.text("watchId")?.takeIf { VIDEO_ID.matches(it) } ?: invalidResponse()
                    // Repeated pages indicate a changed list or a broken pagination response.
                    if (!seen.add(id)) incompleteLists()
                    watchIds += watchId
                    if (watchId == videoId) matching += id
                }
                if (!hasNext) {
                    if (seen.size.toLong() > reportedTotal || (!invisible && seen.size.toLong() != total)) incompleteLists()
                    return ItemMatches(matching.toList(), complete = !invisible, watchIds = watchIds)
                }
                if (items.isEmpty() || seen.size.toLong() >= reportedTotal) incompleteLists()
                if (stopAfterMatch && matching.isNotEmpty()) return ItemMatches(matching.toList(), complete = false)
            }
            incompleteLists()
        }

        private fun headers(url: HttpUrl, videoId: String?, accept: String = "application/json") = Request.Builder()
            .url(url).header("Accept", accept).header("User-Agent", ClientIdentity.USER_AGENT)
            .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
            .header("X-Niconico-Language", "ja-jp")
            .header("X-Request-With", if (videoId == null) "https://www.nicovideo.jp" else "https://www.nicovideo.jp/watch/$videoId")
            .header("Origin", "https://www.nicovideo.jp").header("Referer", "https://www.nicovideo.jp/")

        suspend fun get(url: HttpUrl, accept: String = "application/json"): JsonObject {
            currentCoroutineContext().ensureActive()
            return client.newCall(headers(url, null, accept).get().build()).awaitResponse(false) ?: invalidResponse()
        }

        suspend fun write(url: HttpUrl, post: Boolean, videoId: String?, body: RequestBody? = null): JsonObject? {
            currentCoroutineContext().ensureActive()
            val request = headers(url, videoId).apply {
                val once = OneShotBody(body)
                if (post) this.post(once) else this.delete(once)
            }.build()
            return client.newCall(request).awaitResponse(true)
        }
    }

    companion object {
        private val VIDEO_ID = Regex("(?:sm|nm|so)?[0-9]+")
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 100
        private const val MAX_LISTS = 100

        private fun validateVideoId(videoId: String) {
            if (!VIDEO_ID.matches(videoId) || videoId.filter { it in '0'..'9' }.toLongOrNull()?.let { it > 0 } != true) {
                throw VideoActionException("视频编号无效，无法完成操作。")
            }
        }
    }
}

private data class WatchLikeState(val canonicalId: String, val liked: Boolean)

private data class ItemMatches(val ids: List<String>, val complete: Boolean, val watchIds: Set<String> = emptySet()) {
    fun knownPresence(): Boolean {
        if (ids.isNotEmpty()) return true
        if (!complete) incompleteLists()
        return false
    }
}

/** Prevent OkHttp followups from replaying mutations (including DELETE and 503 Retry-After: 0). */
private class OneShotBody(private val delegate: RequestBody?) : RequestBody() {
    override fun contentType() = delegate?.contentType()
    override fun contentLength() = delegate?.contentLength() ?: 0L
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { delegate?.writeTo(sink) }
}

private suspend fun Call.awaitResponse(write: Boolean): JsonObject? = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(VideoActionException(
                if (write) "未能确认操作结果，请刷新状态后重试。" else "账号视频状态加载失败，请检查网络后重试。"))
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                val root = response.use {
                    val text = it.body.readBoundedString()
                    val result = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                    val meta = result?.get("meta") as? JsonObject
                    val status = meta?.number("status")?.takeIf { status -> status in 100L..599L }?.toInt()
                    val code = meta?.text("errorCode")?.takeIf { it.isNotBlank() }
                    if (!it.isSuccessful || (status != null && status !in 200..299) || code != null) {
                        throw serviceError(if (!it.isSuccessful) it.code else status ?: it.code, code)
                    }
                    if (write && it.code == 204 && text.isBlank()) null
                    else if (result == null || status == null) invalidResponse()
                    else result
                }
                if (continuation.isActive) continuation.resume(root)
            } catch (error: Exception) {
                val safe = error as? VideoActionException ?: VideoActionException(
                    if (write) "未能确认操作结果，请刷新状态后重试。" else "账号视频状态加载失败，请稍后重试。")
                if (continuation.isActive) continuation.resumeWithException(safe)
            }
        }
    })
}

private fun parseFavoriteList(item: JsonObject): FavoriteList {
    val id = item.text("id")?.takeIf(::validId) ?: invalidResponse()
    val name = item.text("name")?.takeIf { it.isNotBlank() } ?: invalidResponse()
    val public = item.boolean("isPublic") ?: invalidResponse()
    val count = item.number("itemsCount")?.takeIf { it >= 0 } ?: invalidResponse()
    return FavoriteList(id, name, public, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
}

private fun validId(id: String) = id.all { it in '0'..'9' } && id.toLongOrNull()?.let { it > 0 } == true
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolean(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun invalidResponse(): Nothing = throw VideoActionException("账号服务返回了无法识别的数据，请刷新状态后重试。")
private fun incompleteLists(): Nothing = throw VideoActionException("列表发生变化或暂时无法完整读取，请刷新后重试。")
private fun serviceError(status: Int, code: String?) = VideoActionException(when {
    status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION", "SESSION_EXPIRED") -> "登录已失效，请重新登录后再试。"
    code?.contains("PREMIUM") == true || code?.contains("LIMIT") == true || code?.contains("MAX") == true -> "操作受到账号权限或列表容量限制，请检查官方账号额度。"
    status == 400 -> "服务拒绝了操作参数，请刷新视频或列表后重试。"
    status == 403 -> "当前账号无权完成此操作，请检查视频权限或账号限制。"
    status == 404 -> "视频或收藏夹已删除或不存在，请刷新后重试。"
    status == 409 -> "账号列表状态已变化，请刷新后重试。"
    status == 429 -> "请求过于频繁，请稍后重试。"
    code != null -> "账号视频服务拒绝了操作，请刷新状态后重试。"
    else -> "账号视频服务暂不可用（HTTP $status），请稍后重试。"
}, requiresLogin = status == 401 || code in setOf("UNAUTHORIZED", "NEED_LOGIN", "INVALID_SESSION", "SESSION_EXPIRED"))
