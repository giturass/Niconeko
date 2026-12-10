package io.ericlee.niconeko.data.comments

import io.ericlee.niconeko.data.ClientIdentity
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** A bounded recent comment stream, independent of HLS authorization and playback failures. */
data class LiveCommentsState(
    val comments: List<DanmakuComment> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val connected: Boolean = false,
    val vposBaseTimeMs: Long? = null,
    val requiresLogin: Boolean = false,
    val closed: Boolean = false,
)

class LiveCommentException(message: String, val requiresLogin: Boolean = false) : IOException(message)

/** Reads the current protobuf message server and posts through its existing watching WebSocket. */
class LiveCommentSession internal constructor(
    client: OkHttpClient,
    private val scope: CoroutineScope,
    private val authenticated: Boolean,
    private val send: (String) -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val resolveResource: (HttpUrl) -> HttpUrl = { it },
) : Closeable {
    private val client = client.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private val mutableState = MutableStateFlow(LiveCommentsState())
    val state = mutableState.asStateFlow()
    private val lock = Any()
    private var closed = false
    private var serverClockOffsetMs = 0L
    private var viewUrl: HttpUrl? = null
    private var streamJob: Job? = null
    private var readGeneration = 0L
    private var viewFailure: LiveCommentException? = null
    private var segmentFailure: LiveCommentException? = null
    private var segmentFailureRevision = 0L
    private val activeCalls = mutableSetOf<Call>()
    private val received = linkedMapOf<String, DanmakuComment>()
    private data class PendingPost(val body: String, val continuation: CancellableContinuation<Unit>)
    private var pendingPost: PendingPost? = null
    private val descriptorTimeout = scope.launch {
        delay(15_000)
        synchronized(lock) {
            if (!closed && viewUrl == null) mutableState.value = mutableState.value.copy(
                loading = false, error = "直播暂未提供评论服务。")
        }
    }

    /** Returns true only for messages belonging to the comment protocol. */
    fun onWatchMessage(text: String): Boolean {
        if (text.length > 1024 * 1024) return false
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
        val type = (root["type"] as? JsonPrimitive)?.contentOrNull
        val data = root["data"] as? JsonObject
        when (type) {
            "serverTime" -> {
                liveTimestampMs(data?.get("currentMs"))?.let { time -> synchronized(lock) {
                    if (!closed) serverClockOffsetMs = time - nowMs()
                } }
                return true
            }
            "messageServer" -> {
                val uri = (data?.get("viewUri") as? JsonPrimitive)?.contentOrNull?.let(::liveCommentUrl)
                val base = liveTimestampMs(data?.get("vposBaseTime"))
                if (uri == null || base == null) {
                    failReading("直播评论服务信息无效，请重试。")
                } else synchronized(lock) {
                    if (closed) return true
                    val changed = viewUrl != uri || mutableState.value.vposBaseTimeMs != base
                    if (mutableState.value.vposBaseTimeMs != base) {
                        received.clear()
                        mutableState.value = mutableState.value.copy(comments = emptyList())
                    }
                    viewUrl = uri
                    mutableState.value = mutableState.value.copy(vposBaseTimeMs = base)
                    descriptorTimeout.cancel()
                    if (changed || streamJob?.isActive != true) startReadingLocked(uri)
                }
                return true
            }
            "postCommentResult" -> {
                val chat = data?.get("chat") as? JsonObject
                val body = (chat?.get("content") as? JsonPrimitive)?.contentOrNull
                val restricted = (chat?.get("restricted") as? JsonPrimitive)?.booleanOrNull
                val pending = synchronized(lock) {
                    pendingPost.also { pending ->
                        // Without a request ID, an invalid result cannot release this slot:
                        // its real acknowledgement may still arrive after the caller fails.
                        if (pending != null && chat != null && body == pending.body && restricted != null)
                            pendingPost = null
                    }
                }
                if (pending?.continuation?.isActive == true) {
                    when {
                        chat == null || body != pending.body || restricted == null -> pending.continuation.resumeWithException(
                            LiveCommentException("未能确认直播弹幕发送结果，请先查看评论，避免重复发送。"))
                        restricted -> pending.continuation.resumeWithException(LiveCommentException("服务端限制了这条直播弹幕。"))
                        else -> pending.continuation.resume(Unit)
                    }
                }
                return true
            }
            "error" -> {
                val code = (data?.get("code") as? JsonPrimitive)?.contentOrNull.orEmpty().uppercase()
                if (code !in COMMENT_ERROR_CODES) return false
                if (code in GENERIC_POST_ERROR_CODES && synchronized(lock) { pendingPost == null }) return false
                val error = liveCommentServiceError(code, authenticated)
                val pending = synchronized(lock) { pendingPost.also { pendingPost = null } }
                if (pending?.continuation?.isActive == true) pending.continuation.resumeWithException(error)
                if (code in setOf("NO_THREAD_AVAILABLE", "NO_ROOM_AVAILABLE", "COMMENT_LOCKED"))
                    failReading(error.message.orEmpty(), error.requiresLogin)
                return true
            }
            else -> return false
        }
    }

    fun positionMs(): Long = synchronized(lock) {
        val base = mutableState.value.vposBaseTimeMs ?: return@synchronized 0L
        (nowMs() + serverClockOffsetMs - base).coerceIn(0L, Int.MAX_VALUE.toLong() * 10L)
    }

    suspend fun post(body: String, positionMs: Long, commands: List<String>) {
        val message = liveCommentPostMessage(body, positionMs, commands)
        synchronized(lock) {
            if (closed) throw LiveCommentException("直播评论连接已关闭，请重新打开直播。")
            if (!authenticated) throw LiveCommentException("登录后即可发送直播弹幕。", requiresLogin = true)
            if (viewUrl == null) throw LiveCommentException("直播评论服务尚未就绪，请稍后重试。")
            if (pendingPost != null) throw LiveCommentException("上一条直播弹幕尚未确认，请先查看评论，避免重复发送。")
        }
        try {
            withTimeout(10_000) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val post = PendingPost(body, continuation)
                    synchronized(lock) {
                        if (closed) { continuation.resumeWithException(LiveCommentException("直播评论连接已关闭。")); return@suspendCancellableCoroutine }
                        if (pendingPost != null) { continuation.resumeWithException(LiveCommentException("上一条直播弹幕尚未确认。")); return@suspendCancellableCoroutine }
                        pendingPost = post
                    }
                    // Keep an inactive pending slot after cancellation: this wire protocol has no
                    // request ID, and a late result must never confirm another submission.
                    if (!continuation.isActive) {
                        synchronized(lock) { if (pendingPost === post) pendingPost = null }
                        return@suspendCancellableCoroutine
                    }
                    if (!send(message)) {
                        synchronized(lock) { if (pendingPost === post) pendingPost = null }
                        if (continuation.isActive) continuation.resumeWithException(LiveCommentException("直播弹幕连接已断开，请重新连接后重试。"))
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            throw LiveCommentException("未能确认直播弹幕发送结果，请先查看评论，避免重复发送。")
        }
    }

    /** Restart comment reception only; the watching seat and Media3 player remain unchanged. */
    fun retry() = synchronized(lock) {
        if (!closed) viewUrl?.let(::startReadingLocked)
    }

    private fun startReadingLocked(uri: HttpUrl) {
        streamJob?.cancel()
        val generation = ++readGeneration
        viewFailure = null
        segmentFailure = null
        segmentFailureRevision++
        mutableState.value = mutableState.value.copy(loading = true, error = null, connected = false, requiresLogin = false)
        streamJob = scope.launch {
            val queue = Channel<HttpUrl>(32)
            val seenSegments = linkedSetOf<String>()
            val queuedSegments = mutableSetOf<String>()
            val segmentLock = Any()
            val workers = List(2) {
                launch {
                    for (segment in queue) {
                        var completed = false
                        for (attempt in 0..3) {
                            val failureRevision = synchronized(lock) { segmentFailureRevision }
                            try {
                                val batch = ArrayList<DanmakuComment>(32)
                                var lastFlushNanos = System.nanoTime()
                                try {
                                    requestFrames(segment) { frame ->
                                        val decoded = decodeLiveComment(frame) ?: return@requestFrames
                                        batch.add(decoded)
                                        val now = System.nanoTime()
                                        if (batch.size >= 32 || now - lastFlushNanos >= 80_000_000L) {
                                            receiveBatch(batch, generation)
                                            batch.clear()
                                            lastFlushNanos = now
                                        }
                                    }
                                } finally {
                                    if (batch.isNotEmpty()) {
                                        receiveBatch(batch, generation)
                                        batch.clear()
                                    }
                                }
                                segmentSucceeded(generation, failureRevision)
                                completed = true
                                break
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: Exception) {
                                if (error is LiveCommentException && error.requiresLogin) {
                                    segmentFailed("直播评论读取需要登录，请重新登录后重试。", true, generation)
                                    break
                                }
                                if (attempt < 3) delay(1000L shl attempt)
                                else segmentFailed("直播评论分段读取失败，请重试。", generation = generation)
                            }
                        }
                        synchronized(segmentLock) {
                            queuedSegments.remove(segment.toString())
                            if (completed) {
                                seenSegments += segment.toString()
                                while (seenSegments.size > 256) seenSegments.remove(seenSegments.first())
                            }
                        }
                    }
                }
            }
            try {
                var cursor = "now"
                var failures = 0
                while (true) {
                    var nextCursor: String? = null
                    try {
                        requestFrames(uri.newBuilder().setQueryParameter("at", cursor).build()) { frame ->
                            val entry = decodeLiveCommentEntry(frame)
                            entry.nextAt?.let { nextCursor = it.toString() }
                            entry.segmentUri?.let { raw ->
                                val segment = liveCommentUrl(raw) ?: throw LiveCommentException("直播评论分段地址无效。")
                                synchronized(segmentLock) {
                                    val key = segment.toString()
                                    if (key !in seenSegments && key !in queuedSegments) {
                                        if (!queue.trySend(segment).isSuccess) throw LiveCommentException("直播评论读取暂时繁忙，请重试。")
                                        queuedSegments += key
                                    }
                                }
                            }
                        }
                        synchronized(lock) {
                            if (!closed && readGeneration == generation) {
                                viewFailure = null
                                publishReadingStateLocked()
                            }
                        }
                        if (nextCursor == null) throw LiveCommentException("直播评论续传信息缺失。")
                        cursor = nextCursor!!
                        failures = 0
                        delay(1000)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        if (error is LiveCommentException && error.requiresLogin) {
                            failReading("直播评论读取需要登录，请重新登录后重试。", true, generation)
                            break
                        }
                        if (failures >= 3) {
                            failReading("直播评论连接已中断，请重试。", generation = generation)
                            break
                        }
                        delay(1000L shl failures++)
                    }
                }
            } finally {
                queue.close()
                workers.forEach { it.cancel() }
            }
        }
    }

    private fun receiveBatch(batch: List<DanmakuComment>, generation: Long) = synchronized(lock) {
        if (closed || readGeneration != generation || batch.isEmpty()) return@synchronized
        var added = false
        for (i in batch.indices) {
            val comment = batch[i]
            if (!received.containsKey(comment.id)) {
                received[comment.id] = comment
                added = true
            }
        }
        if (!added) return@synchronized
        while (received.size > 2000) received.remove(received.keys.first())
        val snapshot = ArrayList<DanmakuComment>(received.size)
        var sorted = true
        var previousPos = Long.MIN_VALUE
        for (item in received.values) {
            if (item.positionMs < previousPos) sorted = false
            previousPos = item.positionMs
            snapshot.add(item)
        }
        if (!sorted) snapshot.sortBy { it.positionMs }
        mutableState.value = mutableState.value.copy(comments = snapshot, loading = false)
    }

    private fun failReading(message: String, requiresLogin: Boolean = false, generation: Long? = null) = synchronized(lock) {
        if (!closed && (generation == null || readGeneration == generation)) {
            viewFailure = LiveCommentException(message, requiresLogin)
            publishReadingStateLocked()
        }
    }

    private fun segmentFailed(message: String, requiresLogin: Boolean = false, generation: Long) = synchronized(lock) {
        if (!closed && readGeneration == generation) {
            segmentFailure = LiveCommentException(message, requiresLogin)
            segmentFailureRevision++
            publishReadingStateLocked()
        }
    }

    private fun segmentSucceeded(generation: Long, failureRevision: Long) = synchronized(lock) {
        if (!closed && readGeneration == generation && segmentFailureRevision == failureRevision) {
            // A request already in flight before a newer failure cannot clear that failure.
            segmentFailure = null
            publishReadingStateLocked()
        }
    }

    private fun publishReadingStateLocked() {
        val failure = segmentFailure ?: viewFailure
        mutableState.value = mutableState.value.copy(loading = false, connected = failure == null,
            error = failure?.message, requiresLogin = failure?.requiresLogin == true)
    }

    private suspend fun requestFrames(url: HttpUrl, onFrame: (ByteArray) -> Unit): Unit = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(resolveResource(url)).header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Origin", "https://live.nicovideo.jp").header("Referer", "https://live.nicovideo.jp/")
            .header("Accept", "application/octet-stream").build()
        val call = client.newCall(request)
        synchronized(lock) {
            if (closed) { continuation.cancel(); return@suspendCancellableCoroutine }
            activeCalls += call
        }
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                synchronized(lock) { activeCalls -= call }
                if (continuation.isActive) continuation.resumeWithException(LiveCommentException("直播评论连接失败，请重试。"))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) throw LiveCommentException("直播评论读取失败（HTTP ${it.code}）。", it.code == 401)
                        val source = it.body?.source() ?: throw LiveCommentException("直播评论服务返回空响应。")
                        var frames = 0
                        var bytes = 0L
                        while (continuation.isActive) {
                            val frame = readLiveCommentFrame(source) ?: break
                            bytes += frame.size
                            if (++frames > 20_000 || bytes > 16 * 1024 * 1024) throw LiveCommentException("直播评论分段过大。")
                            onFrame(frame)
                        }
                    }
                    if (continuation.isActive) continuation.resume(Unit)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error as? LiveCommentException
                        ?: LiveCommentException("直播评论数据读取失败，请重试。"))
                } finally { synchronized(lock) { activeCalls -= call } }
            }
        })
    }

    override fun close() {
        val pending = synchronized(lock) {
            if (closed) return
            closed = true
            descriptorTimeout.cancel()
            streamJob?.cancel()
            activeCalls.forEach { it.cancel() }
            activeCalls.clear()
            mutableState.value = mutableState.value.copy(loading = false, connected = false, closed = true)
            pendingPost.also { pendingPost = null }
        }
        if (pending?.continuation?.isActive == true) pending.continuation.resumeWithException(
            LiveCommentException("直播评论连接已关闭。"))
    }
}

private val COMMENT_ERROR_CODES = setOf("NO_THREAD_AVAILABLE", "NO_ROOM_AVAILABLE", "COMMENT_LOCKED", "COMMENT_TOO_LONG",
    "COMMENT_EMPTY", "INVALID_MESSAGE", "INVALID_VPOS", "COMMENT_POST_NOT_ALLOWED", "COMMENT_POST_TOO_MANY",
    "COMMENT_POST_TOO_FREQUENT", "COMMENT_POST_DUPLICATED", "COMMENT_POST_FAILED", "COMMENT_POST_NOT_LOGIN", "NOT_LOGIN")
private val GENERIC_POST_ERROR_CODES = setOf("INVALID_MESSAGE", "INVALID_VPOS", "NOT_LOGIN")

private fun liveCommentServiceError(code: String, authenticated: Boolean): LiveCommentException = when (code) {
    "COMMENT_POST_NOT_LOGIN", "NOT_LOGIN" -> LiveCommentException(
        if (authenticated) "登录已失效，请重新登录后发送直播弹幕。" else "登录后即可发送直播弹幕。", true)
    "NO_THREAD_AVAILABLE", "NO_ROOM_AVAILABLE" -> LiveCommentException("直播暂未提供可用的评论服务。")
    "COMMENT_LOCKED", "COMMENT_POST_NOT_ALLOWED" -> LiveCommentException("服务端不允许当前账号发送直播弹幕。")
    "COMMENT_POST_TOO_MANY", "COMMENT_POST_TOO_FREQUENT" -> LiveCommentException("直播弹幕发送过于频繁，请稍后重试。")
    "COMMENT_POST_DUPLICATED" -> LiveCommentException("服务端拒绝了重复的直播弹幕。")
    else -> LiveCommentException("直播弹幕发送失败，请稍后重试。")
}
