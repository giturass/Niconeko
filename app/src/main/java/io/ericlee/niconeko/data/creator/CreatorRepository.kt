package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.videoIdPattern
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class CreatorException(message: String) : IOException(message)

/** Public metadata only. No session, playback authorization, or relationship state is cached here. */
class CreatorRepository(
    private val client: OkHttpClient = NetworkClient.newBuilder(
        connectTimeoutSeconds = 10,
        readTimeoutSeconds = 15,
        callTimeoutSeconds = 20,
    ).retryOnConnectionFailure(false).build(),
    private val userBase: HttpUrl = "https://nvapi.nicovideo.jp/".toHttpUrl(),
    private val watchBase: HttpUrl = "https://www.nicovideo.jp/".toHttpUrl(),
    private val nowNanos: () -> Long = System::nanoTime,
) {
    // Bounded concurrency across distinct creators, while per-key locks coalesce duplicate lookups.
    private val permits = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val keyLocksGuard = Any()
    private data class KeyLock(val mutex: Mutex = Mutex(), var refs: Int = 0)
    private val keyLocks = HashMap<String, KeyLock>()
    private val cacheLock = Any()
    private data class CacheEntry(val creator: Creator?, val expiresAt: Long)
    private val cache = object : LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?) = size > CACHE_LIMIT
    }

    /** Fast non-blocking lookup for already-resolved creators so scrolling never flashes loading state. */
    fun peekCached(video: Video): Creator? {
        val known = video.creator?.takeIf { it.isValid }
        if (known != null && known.name.isNotBlank()) return known
        if (!videoIdPattern.matches(video.id)) return null
        val cacheKey = known?.key ?: "video:${video.id}"
        return synchronized(cacheLock) {
            cache[cacheKey]?.takeIf { it.expiresAt > nowNanos() }?.creator
        }
    }

    suspend fun resolve(video: Video): Creator? {
        currentCoroutineContext().ensureActive()
        val known = video.creator?.takeIf { it.isValid }
        if (known != null && known.name.isNotBlank()) return known
        require(videoIdPattern.matches(video.id)) { "无效的视频编号" }
        val cacheKey = known?.key ?: "video:${video.id}"
        synchronized(cacheLock) {
            cache[cacheKey]?.takeIf { it.expiresAt > nowNanos() }
        }?.let { return it.creator }
        val keyLock = synchronized(keyLocksGuard) {
            keyLocks.getOrPut(cacheKey) { KeyLock() }.also { it.refs++ }
        }
        try {
            return keyLock.mutex.withLock {
                currentCoroutineContext().ensureActive()
                synchronized(cacheLock) {
                    cache[cacheKey]?.takeIf { it.expiresAt > nowNanos() }
                }?.let { return@withLock it.creator }
                permits.withPermit {
                    currentCoroutineContext().ensureActive()
                    val creator = if (known?.type == CreatorType.User) {
                        val data = request(userBase.newBuilder().addPathSegments("v1/users/${known.id}").build())
                        val user = data.obj("user") ?: invalid()
                        parseCreator(user, CreatorType.User, nameKey = "nickname", icon = user.obj("icons")?.text("large")
                            ?: user.obj("icons")?.text("small")) ?: invalid()
                    } else {
                        // Old saved videos and channel search hits may lack names/identities. Watch metadata
                        // provides them without resolving a playback source or requesting access rights.
                        val data = request(watchBase.newBuilder().addPathSegments("api/watch/v3_guest/${video.id}")
                            .addQueryParameter("actionTrackId", "${ClientIdentity.NAME}_${System.currentTimeMillis()}").build(),
                            accept = "*/*", allowRestrictedMetadata = true)
                        val channel = data.obj("channel")
                        val owner = data.obj("owner")
                        when {
                            channel != null -> parseCreator(channel, CreatorType.Channel, "name",
                                channel.obj("thumbnail")?.text("url") ?: channel.text("iconUrl")) ?: invalid()
                            owner != null -> parseCreator(owner, CreatorType.User, "nickname", owner.text("iconUrl")) ?: invalid()
                            else -> null // Removed/anonymous uploader: never turn a numeric placeholder into a person.
                        }
                    }
                    if (known != null && creator != null && creator.key != known.key) invalid()
                    currentCoroutineContext().ensureActive()
                    val entry = CacheEntry(creator, nowNanos() + TimeUnit.MINUTES.toNanos(if (creator == null) 1 else 15))
                    synchronized(cacheLock) {
                        cache[cacheKey] = entry
                        creator?.let { cache[it.key] = entry }
                    }
                    creator
                }
            }
        } finally {
            synchronized(keyLocksGuard) {
                keyLock.refs--
                if (keyLock.refs <= 0) keyLocks.remove(cacheKey, keyLock)
            }
        }
    }

    private suspend fun request(
        url: HttpUrl, accept: String = "application/json", allowRestrictedMetadata: Boolean = false,
    ): JsonObject =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("Accept", accept)
                .header("User-Agent", ClientIdentity.USER_AGENT)
                .header("X-Frontend-Id", "6").header("X-Frontend-Version", "0")
                .header("X-Request-With", "https://www.nicovideo.jp")
                .header("Origin", "https://www.nicovideo.jp")
                .header("Referer", "https://www.nicovideo.jp/").build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(CreatorException("UP 主资料加载失败，请检查网络后重试。"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val root = try { Json.parseToJsonElement(it.body?.readBoundedString().orEmpty()) as? JsonObject }
                            catch (_: kotlinx.serialization.SerializationException) { null }
                            // Restricted watch responses may still carry public creator metadata.
                            // Reading it does not grant playback rights or suppress the player's error.
                            val restricted = root?.obj("data")?.obj("data")?.takeIf { data ->
                                allowRestrictedMetadata && root.obj("meta")?.text("errorCode") == "FORBIDDEN" &&
                                    (data.obj("owner") != null || data.obj("channel") != null)
                            }
                            if (restricted != null) {
                                if (continuation.isActive) continuation.resume(restricted)
                                return
                            }
                            if (!it.isSuccessful) throw serviceError(it.code)
                            if (root == null) invalid()
                            root.obj("meta")?.int("status")?.takeIf { status -> status !in 200..299 }
                                ?.let { status -> throw serviceError(status) }
                            val data = root.obj("data") ?: invalid()
                            if (continuation.isActive) continuation.resume(data)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }

    companion object {
        internal const val CACHE_LIMIT = 256
        private const val MAX_CONCURRENT_REQUESTS = 3
    }
}

private fun parseCreator(value: JsonObject, type: CreatorType, nameKey: String, icon: String?): Creator? {
    val rawId = value.text("id") ?: return null
    val id = if (type == CreatorType.Channel) rawId.removePrefix("ch") else rawId
    val name = value.text(nameKey)?.takeIf { it.isNotBlank() } ?: return null
    val image = icon.orEmpty().replaceFirst("http://", "https://")
        .takeIf { it.toHttpUrlOrNull()?.isHttps == true }.orEmpty()
    return Creator(id, name, image, type).takeIf { it.isValid }
}

private fun JsonObject.obj(key: String) = get(key) as? JsonObject
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
private fun invalid(): Nothing = throw CreatorException("UP 主服务返回了无法读取的资料，请重试。")
private fun serviceError(status: Int) = CreatorException(when (status) {
    404 -> "UP 主资料不存在或视频已不可访问。"
    401, 403 -> "服务暂不允许读取此 UP 主资料，请稍后重试。"
    429 -> "UP 主资料请求过于频繁，请稍后重试。"
    else -> "UP 主资料加载失败（HTTP $status），请稍后重试。"
})
