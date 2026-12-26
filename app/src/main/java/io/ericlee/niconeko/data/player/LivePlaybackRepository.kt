package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.readBoundedString

import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.comments.LiveCommentSession
import io.ericlee.niconeko.data.live.liveCreator
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

data class LivePlaybackSource(
    val url: String,
    val heights: List<Int>,
    val title: String,
    val description: String = "",
    val providerName: String = "",
    val thumbnailUrl: String = "",
    val creator: Creator? = null,
) {
    override fun toString() = "LivePlaybackSource(heights=$heights, title=$title)"
}

data class LivePlaybackState(
    val source: LivePlaybackSource? = null,
    val error: String? = null,
    val ended: Boolean = false,
    val closed: Boolean = false,
    val failure: LivePlaybackException? = null,
)

enum class LivePlaybackStage { WatchPage, WatchingHandshake, WatchingSession, HlsMaster }
enum class LiveConnectionFailure { Http, Tls, Dns, Timeout, Protocol, Network }
class LivePlaybackException(
    message: String,
    val requiresLogin: Boolean = false,
    val ended: Boolean = false,
    val stage: LivePlaybackStage? = null,
    val httpStatus: Int? = null,
    val failure: LiveConnectionFailure? = null,
    val retryable: Boolean = false,
) : IOException(message)

/** One live seat. HTTP metadata, WebSocket authorization and all Media3 HLS requests share its jar. */
class LivePlaybackRepository internal constructor(
    sessionCookie: String? = null,
    private val watchBase: HttpUrl = "https://live.nicovideo.jp/".toHttpUrl(),
    baseClient: OkHttpClient = OkHttpClient(),
    private val socketFactory: (OkHttpClient, Request, WebSocketListener) -> WebSocket = { client, request, listener ->
        client.newWebSocket(request, listener)
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : Closeable {
    private val authenticated = !sessionCookie.isNullOrBlank()
    private val cookies = SessionCookies(sessionCookie)
    val client: OkHttpClient = baseClient.newBuilder().cookieJar(cookies)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private val watchingClient = liveWatchingClient(client)
    private val mutableState = MutableStateFlow(LivePlaybackState())
    val state = mutableState.asStateFlow()
    private val lock = Any()
    private var started = false
    private var closed = false
    private var terminalError: LivePlaybackException? = null
    private var socket: WebSocket? = null
    private var socketOpened = false
    private var seatJob: Job? = null
    private var pending: CancellableContinuation<LiveStreamMessage>? = null
    private var latestStream: LiveStreamMessage? = null
    private val commentSession = LiveCommentSession(client, scope, authenticated, send = { message ->
        synchronized(lock) { !closed && socketOpened && socket?.send(message) == true }
    })
    val comments = commentSession.state
    private val lifetime = PlaybackSessionLifetime(closeLocal = {
        synchronized(lock) {
            closed = true
            mutableState.value = mutableState.value.copy(closed = true)
            pending?.cancel(CancellationException("直播会话已关闭"))
            pending = null
            seatJob?.cancel()
            seatJob = null
            socket?.cancel()
            socket = null
            latestStream = null
            commentSession.close()
            cookies.close()
            scope.cancel()
        }
    }, closeNetwork = {
        try { client.dispatcher.cancelAll() }
        finally {
            try { client.connectionPool.evictAll() }
            finally {
                try { watchingClient.connectionPool.evictAll() }
                finally { client.dispatcher.executorService.shutdown() }
            }
        }
    })

    suspend fun resolve(lvId: String): LivePlaybackSource = withContext(Dispatchers.IO) {
        synchronized(lock) {
            ensureOpen()
            if (started) throw LivePlaybackException("直播会话已经使用，请重新打开直播。")
            started = true
        }
        try {
            if (!LV_ID_PATTERN.matches(lvId) || lvId.removePrefix("lv").toLongOrNull() == null) {
                throw LivePlaybackException("无效的直播编号。")
            }
            val url = watchBase.newBuilder().addPathSegments("watch/$lvId").build()
            val html = requestText(headers(Request.Builder().url(url)).header("Accept", "text/html").build(), LivePlaybackStage.WatchPage)
            val metadata = parseLiveWatchPage(html, lvId, authenticated)
            val stream = withTimeout(30_000) { connect(metadata) }
            val master = requestText(headers(Request.Builder().url(stream.url)).build(), LivePlaybackStage.HlsMaster)
            val heights = parseLiveHlsHeights(master).ifEmpty { liveQualityHeights(stream.qualities) }
            val result = LivePlaybackSource(stream.url, heights, metadata.title, metadata.description,
                metadata.providerName, metadata.thumbnailUrl, metadata.creator)
            synchronized(lock) {
                ensureOpen()
                val latest = latestStream
                val current = if (latest != null && latest.url != result.url) result.copy(url = latest.url,
                    heights = liveQualityHeights(latest.qualities).ifEmpty { result.heights }) else result
                mutableState.value = mutableState.value.copy(source = current)
                current
            }
        } catch (_: TimeoutCancellationException) {
            val error = LivePlaybackException("直播播放授权超时，请重新打开直播。", retryable = true)
            terminate(error)
            throw error
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        } catch (failure: Exception) {
            val error = failure as? LivePlaybackException ?: LivePlaybackException("直播加载失败，请检查网络后重试。")
            terminate(error)
            throw error
        }
    }

    private suspend fun connect(metadata: LiveWatchMetadata): LiveStreamMessage = suspendCancellableCoroutine { continuation ->
        synchronized(lock) { ensureOpen(); pending = continuation }
        continuation.invokeOnCancellation { close() }
        val request = headers(Request.Builder().url(metadata.webSocketUrl))
            .header("Sec-WebSocket-Protocol", "msg.nicovideo.jp#json").build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (synchronized(lock) { if (closed) true else { socketOpened = true; false } }) { webSocket.cancel(); return }
                if (!webSocket.send(liveStartWatchingMessage(authenticated))) terminate(LivePlaybackException("直播连接未能开始，请重试。", retryable = true))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (synchronized(lock) { closed }) return
                if (commentSession.onWatchMessage(text)) return
                try {
                    when (val message = parseLiveWatchMessage(text, authenticated)) {
                        LivePingMessage -> {
                            if (!webSocket.send("{\"type\":\"pong\"}") || !webSocket.send("{\"type\":\"keepSeat\"}")) {
                                terminate(LivePlaybackException("直播连接已中断，请重试。", retryable = true))
                            }
                        }
                        is LiveSeatMessage -> synchronized(lock) {
                            if (closed) return@synchronized
                            seatJob?.cancel()
                            seatJob = scope.launch {
                                while (true) {
                                    if (!webSocket.send("{\"type\":\"keepSeat\"}")) {
                                        terminate(LivePlaybackException("直播观看席位已断开，请重试。", retryable = true))
                                        break
                                    }
                                    delay(message.intervalSeconds * 1000L)
                                }
                            }
                        }
                        is LiveStreamMessage -> {
                            val waiting = synchronized(lock) {
                                if (closed) return@synchronized null
                                cookies.saveFromResponse(message.url.toHttpUrl(), message.cookies)
                                latestStream = message
                                // The server can rotate the delivery resource while the seat remains valid.
                                mutableState.value.source?.let { source ->
                                    if (source.url != message.url) mutableState.value = mutableState.value.copy(
                                        source = source.copy(url = message.url,
                                            heights = liveQualityHeights(message.qualities).ifEmpty { source.heights }))
                                }
                                pending.also { pending = null }
                            }
                            if (waiting?.isActive == true) waiting.resume(message)
                        }
                        is LiveTerminalMessage -> terminate(message.error)
                        LiveIgnoredMessage -> Unit
                    }
                } catch (error: Exception) {
                    terminate(error as? LivePlaybackException ?: LivePlaybackException("直播服务返回了无法识别的消息，请重试。"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val status = response?.code
                response?.body?.close()
                terminate(liveConnectionError(t, status, if (synchronized(lock) { socketOpened })
                    LivePlaybackStage.WatchingSession else LivePlaybackStage.WatchingHandshake, authenticated))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
                terminate(LivePlaybackException("直播连接已关闭，请重新打开直播。", retryable = true))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                terminate(LivePlaybackException("直播连接已关闭，请重新打开直播。", retryable = true))
            }
        }
        try {
            val created = socketFactory(watchingClient, request, listener)
            synchronized(lock) { if (closed) created.cancel() else socket = created }
        } catch (_: Exception) { terminate(LivePlaybackException("无法建立直播连接，请重试。")) }
    }

    private fun headers(builder: Request.Builder) = builder
        .header("User-Agent", ClientIdentity.USER_AGENT)
        .header("Origin", "https://live.nicovideo.jp").header("Referer", "https://live.nicovideo.jp/")

    private suspend fun requestText(request: Request, stage: LivePlaybackStage): String = suspendCancellableCoroutine { continuation ->
        lifetime.whileOpen {
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(liveConnectionError(e, null, stage, authenticated))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val text = response.use {
                            if (!it.isSuccessful) throw liveConnectionError(IOException(), it.code, stage, authenticated)
                            if ((it.body?.contentLength() ?: 0) > 8 * 1024 * 1024) throw LivePlaybackException("直播服务返回的数据过大，请重试。")
                            val body = it.body?.readBoundedString() ?: throw LivePlaybackException("直播服务返回了空响应。")
                            if (body.length > 8 * 1024 * 1024) throw LivePlaybackException("直播服务返回的数据过大，请重试。")
                            body
                        }
                        if (continuation.isActive) continuation.resume(text)
                    } catch (failure: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(failure as? LivePlaybackException
                            ?: LivePlaybackException("直播服务返回的数据暂时无法读取，请重试。"))
                    }
                }
            })
        }
    }

    private fun ensureOpen() {
        terminalError?.let { throw it }
        if (closed) throw CancellationException("直播会话已关闭")
    }

    private fun terminate(error: LivePlaybackException) {
        val waiting = synchronized(lock) {
            if (closed || terminalError != null) return
            terminalError = error
            mutableState.value = mutableState.value.copy(error = error.message, ended = error.ended, failure = error)
            pending.also { pending = null }
        }
        // Seal the seat before waking the caller; it must not observe a live connection after failure.
        close()
        if (waiting?.isActive == true) waiting.resumeWithException(error)
    }

    override fun close() = lifetime.close()
    internal suspend fun awaitClosed() = lifetime.awaitClosed()
    suspend fun postComment(body: String, positionMs: Long, commands: List<String>) = commentSession.post(body, positionMs, commands)
    fun commentPositionMs(): Long = commentSession.positionMs()
    fun retryComments() = commentSession.retry()
}

internal class LiveWatchMetadata(val webSocketUrl: String, val title: String, val description: String,
    val providerName: String, val thumbnailUrl: String, val creator: Creator? = null)
internal sealed interface LiveWatchMessage
internal data object LivePingMessage : LiveWatchMessage
internal data object LiveIgnoredMessage : LiveWatchMessage
internal class LiveSeatMessage(val intervalSeconds: Int) : LiveWatchMessage
internal class LiveStreamMessage(val url: String, val qualities: List<String>, val cookies: List<Cookie>) : LiveWatchMessage
internal class LiveTerminalMessage(val error: LivePlaybackException) : LiveWatchMessage

internal fun liveStartWatchingMessage(commentable: Boolean = false): String = buildJsonObject {
    put("type", "startWatching")
    put("data", buildJsonObject {
        put("reconnect", false)
        put("stream", buildJsonObject {
            put("quality", "abr"); put("protocol", "hls"); put("latency", "high")
            put("chasePlay", false); put("accessRightMethod", "single_cookie")
        })
        put("room", buildJsonObject { put("protocol", "webSocket"); put("commentable", commentable) })
    })
}.toString()

internal fun parseLiveWatchPage(html: String, expectedId: String, authenticated: Boolean): LiveWatchMetadata {
    val attributes = SCRIPT_TAG_PATTERN.findAll(html)
        .map { tag -> SCRIPT_ATTR_PATTERN.findAll(tag.value)
            .associate { it.groupValues[1].lowercase() to decodeLiveHtmlAttribute(it.groupValues[2].ifEmpty { it.groupValues[3] }) } }
        .firstOrNull { it["id"] == "embedded-data" } ?: throw LivePlaybackException("直播信息暂时无法读取，节目可能不存在或受到访问限制。")
    val data = runCatching { Json.parseToJsonElement(attributes["data-props"].orEmpty()) as? JsonObject }.getOrNull()
        ?: throw LivePlaybackException("直播信息暂时无法读取，请稍后重试。")
    val program = data.obj("program") ?: throw LivePlaybackException("没有找到直播节目。")
    if (program.text("nicoliveProgramId") != expectedId) throw LivePlaybackException("直播服务返回了其他节目，请重试。")
    when (program.text("status")?.uppercase()) {
        "ENDED" -> throw LivePlaybackException("直播已结束，暂未接入时光机回放。", ended = true)
        "BEFORE_RELEASE", "RELEASED", "COMINGSOON", "COMING_SOON", "RESERVED" -> throw LivePlaybackException("直播尚未开始，请在开播后重试。")
        "ON_AIR", "ONAIR" -> Unit
        else -> throw LivePlaybackException("节目当前没有可用的直播状态，请稍后重试。")
    }
    val watch = data.obj("userProgramWatch")
    val reasons = (watch?.get("rejectedReasons") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    reasons.firstOrNull()?.let { throw liveRestriction(it, authenticated) }
    if (watch?.bool("canWatch") == false) {
        val reason = when {
            watch.bool("isCountryRestrictionTarget") == true -> "COUNTRY_RESTRICTED"
            data.obj("programWatch")?.obj("condition")?.bool("needLogin") == true && data.obj("user")?.bool("isLoggedIn") != true -> "notLogin"
            else -> "NO_PERMISSION"
        }
        throw liveRestriction(reason, authenticated)
    }
    val site = data.obj("site") ?: throw LivePlaybackException("直播未提供观看服务，请稍后重试。")
    val raw = site.obj("relive")?.text("webSocketUrl")?.takeIf { it.startsWith("wss://") }
        ?: throw LivePlaybackException("这个直播未提供可用的播放授权，请检查登录、会员或购买权限。")
    val socket = raw.replaceFirst("wss://", "https://").toHttpUrlOrNull()
        ?: throw LivePlaybackException("直播授权地址暂不受支持。")
    if (!trustedLiveUrl(socket, socketOnly = true)) throw LivePlaybackException("直播授权地址暂不受支持。")
    val frontend = site.text("frontendId")?.toIntOrNull()?.takeIf { it in 1..1000 } ?: 9
    val socketUrl = socket.newBuilder().setQueryParameter("frontend_id", frontend.toString()).build().toString()
        .replaceFirst("https://", "wss://")
    val title = program.text("title")?.takeIf { it.isNotBlank() } ?: throw LivePlaybackException("直播缺少有效的节目名称。")
    val thumbnail = program.obj("thumbnail")
    val image = sequenceOf("large", "middle", "small").mapNotNull { thumbnail?.text(it) }
        .firstOrNull { it.toHttpUrlOrNull()?.isHttps == true }.orEmpty()
    val supplier = program.obj("supplier")
    val group = data.obj("socialGroup")
    val creator = if (group?.text("type")?.lowercase() == "channel" && group.text("id")?.startsWith("ch") == true) {
        liveCreator(group.text("id"), group.text("name"),
            group.text("thumbnailImageUrl") ?: group.text("thumbnailSmallImageUrl"), CreatorType.Channel)
    } else if (program.text("providerType")?.lowercase() != "channel" && supplier?.text("supplierType")?.lowercase() != "channel") {
        val icons = supplier?.obj("icons")
        liveCreator(supplier?.text("programProviderId"), supplier?.text("name"),
            icons?.text("uri150x150") ?: icons?.text("uri50x50"), CreatorType.User)
    } else null
    return LiveWatchMetadata(socketUrl, title, program.text("description").orEmpty(),
        creator?.name ?: supplier?.text("name").orEmpty(), image, creator)
}

internal fun parseLiveWatchMessage(text: String, authenticated: Boolean = false): LiveWatchMessage {
    if (text.length > 1024 * 1024) throw LivePlaybackException("直播服务消息过大，请重试。")
    val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        ?: throw LivePlaybackException("直播服务返回了无法识别的消息，请重试。")
    val data = root.obj("data") ?: root.obj("body")
    return when (root.text("type")) {
        "ping" -> LivePingMessage
        "seat" -> {
            val seconds = (data?.get("keepIntervalSec") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                ?.takeIf { it in 1..3600 } ?: throw LivePlaybackException("直播席位保活参数无效，请重试。")
            LiveSeatMessage(seconds)
        }
        "stream" -> {
            if (data?.text("protocol") != "hls") throw LivePlaybackException("这个直播没有提供原生 HLS 播放源。")
            val url = data.text("uri")?.toHttpUrlOrNull()?.takeIf { trustedLiveUrl(it) }
                ?: throw LivePlaybackException("直播播放地址暂不受支持。")
            val qualities = (data["availableQualities"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .take(64)
            val rawCookies = data["cookies"] as? JsonArray ?: throw LivePlaybackException("直播授权缺少临时凭据，请重试。")
            if (rawCookies.size > 32) throw LivePlaybackException("直播返回的临时凭据过多，请重试。")
            val cookies = rawCookies.mapNotNull { item ->
                val cookie = item as? JsonObject ?: throw LivePlaybackException("直播临时凭据格式无效，请重试。")
                parseLiveCookie(cookie, url)
            }
            LiveStreamMessage(url.toString(), qualities, cookies)
        }
        "error" -> {
            val code = data?.text("code").orEmpty()
            if (code in setOf("NO_THREAD_AVAILABLE", "NO_ROOM_AVAILABLE", "COMMENT_LOCKED")) LiveIgnoredMessage
            else LiveTerminalMessage(liveRestriction(code, authenticated))
        }
        "disconnect" -> LiveTerminalMessage(liveRestriction(data?.text("reason").orEmpty(), authenticated))
        "reconnect" -> LiveTerminalMessage(LivePlaybackException("直播服务要求重新建立观看连接，请重试。", retryable = true))
        else -> LiveIgnoredMessage
    }
}

private fun parseLiveCookie(item: JsonObject, url: HttpUrl): Cookie? {
    val name = item.text("name") ?: throw LivePlaybackException("直播临时凭据格式无效，请重试。")
    if (name.startsWith("user_session")) return null
    val value = item.text("value") ?: throw LivePlaybackException("直播临时凭据格式无效，请重试。")
    val domain = item.text("domain")?.removePrefix(".") ?: throw LivePlaybackException("直播临时凭据缺少域限制。")
    val path = item.text("path") ?: throw LivePlaybackException("直播临时凭据缺少路径限制。")
    if (!COOKIE_NAME_PATTERN.matches(name) || value.length > 16384 ||
        listOf(value, domain, path).any { field -> field.any { it.code < 32 || it == ';' } } ||
        !path.startsWith('/') || !(url.host == domain || url.host.endsWith(".$domain")) ||
        !(domain == "nicovideo.jp" || domain.endsWith(".nicovideo.jp") || domain == "dmc.nico" || domain.endsWith(".dmc.nico"))) {
        throw LivePlaybackException("直播临时凭据的域或格式不受支持。")
    }
    val expires = item.text("expires")?.takeIf { it.isNotBlank() }
    if (expires != null && expires.any { it.code < 32 || it == ';' }) throw LivePlaybackException("直播临时凭据的有效期无效。")
    if (expires != null && runCatching {
            java.time.ZonedDateTime.parse(expires, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        }.isFailure) throw LivePlaybackException("直播临时凭据的有效期无效。")
    val header = "$name=$value; Domain=$domain; Path=$path; Secure" + (expires?.let { "; Expires=$it" } ?: "")
    return Cookie.parse(url, header)?.takeIf { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
        ?: throw LivePlaybackException("直播临时凭据已失效，请重新打开直播。")
}

private fun trustedLiveUrl(url: HttpUrl, socketOnly: Boolean = false): Boolean = url.isHttps && url.port == 443 &&
    url.username.isEmpty() && url.password.isEmpty() &&
    (url.host.endsWith(".nicovideo.jp") || (!socketOnly && url.host.endsWith(".dmc.nico")))

internal fun liveQualityHeights(qualities: List<String>): List<Int> = qualities.mapNotNull {
    LIVE_QUALITY_HEIGHT_PATTERN.find(it)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { height -> height in 1..4320 }
}.distinct().sortedDescending()

internal fun parseLiveHlsHeights(master: String): List<Int> {
    if (!master.trimStart().startsWith("#EXTM3U")) throw LivePlaybackException("直播 HLS 列表无法读取，请重新打开直播。")
    return master.lineSequence().filter { it.startsWith("#EXT-X-STREAM-INF:") }.mapNotNull {
        HLS_RESOLUTION_PATTERN.find(it.substringAfter(':'))
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { height -> height in 1..4320 }
    }.distinct().sortedDescending().toList()
}

internal fun liveRestriction(rawCode: String, authenticated: Boolean): LivePlaybackException {
    val code = rawCode.uppercase().replace("_", "")
    val login = code in setOf("401", "NOTLOGIN", "NEEDLOGIN", "UNAUTHORIZED", "INVALIDSESSION", "SESSIONEXPIRED")
    val ended = code in setOf("ENDPROGRAM", "ENDED")
    return LivePlaybackException(when {
        login -> if (authenticated) "直播登录已失效，请重新登录后重试。" else "这个直播需要登录后观看。"
        ended -> "直播已结束。"
        code.contains("COUNTRY") || code.contains("REGION") || code.contains("DOMESTIC") -> "这个直播在当前地区不可观看。"
        code.contains("PREMIUM") || code.contains("MEMBER") || code == "NOTSOCIALGROUPMEMBER" -> "这个直播需要相应会员或频道观看权限。"
        code.contains("TICKET") || code.contains("PURCHASE") || code.contains("PAYMENT") -> "这个直播需要购买或有效观看票，登录不会自动解锁。"
        code in setOf("NOTONAIR", "PROGRAMNOTBEGUN", "CONTENTNOTREADY") -> "直播尚未开始或播放源尚未准备好，请稍后重试。"
        code in setOf("BROADCASTNOTFOUND", "404") -> "直播节目不存在或已删除。"
        code in setOf("NOPERMISSION", "403") -> "服务端拒绝观看这个直播，请检查登录、会员、购买或节目访问权限。"
        code in setOf("CROWDED", "TAKEOVER") -> "直播席位已满或观看席位被替换，请稍后重试。"
        code in setOf("TOOMANYCONNECTIONS", "TOOMANYWATCHINGS", "429") -> "直播观看连接过多，请关闭其他观看会话后重试。"
        code == "PINGTIMEOUT" -> "直播连接保活超时，请重新打开直播。"
        code == "MAINTENANCEIN" -> "直播服务正在维护，请稍后重试。"
        code == "NOSTREAMAVAILABLE" -> "这个直播暂时没有可用的播放源。"
        else -> "直播服务暂时不可用，请稍后重试。"
    }, requiresLogin = login, ended = ended,
        retryable = code in setOf("PINGTIMEOUT", "MAINTENANCEIN", "NOSTREAMAVAILABLE", "CONTENTNOTREADY"))
}

/** Never include Throwable.message or the response body: either can contain signed URLs. */
internal fun liveConnectionError(error: Throwable, status: Int?, stage: LivePlaybackStage, authenticated: Boolean): LivePlaybackException {
    val label = when (stage) {
        LivePlaybackStage.WatchPage -> "直播信息请求"
        LivePlaybackStage.WatchingHandshake -> "直播观看连接握手"
        LivePlaybackStage.WatchingSession -> "直播观看连接"
        LivePlaybackStage.HlsMaster -> "直播 HLS 主列表请求"
    }
    if (status != null) {
        val restriction = liveRestriction(status.toString(), authenticated)
        return LivePlaybackException("$label 失败（HTTP $status）。${restriction.message}",
            requiresLogin = restriction.requiresLogin, ended = restriction.ended,
            stage = stage, httpStatus = status, failure = LiveConnectionFailure.Http,
            retryable = status in 500..599 || status == 408)
    }
    val (failure, detail) = when (error) {
        is javax.net.ssl.SSLException -> LiveConnectionFailure.Tls to "安全连接验证失败，请检查系统时间或网络后重试。"
        is java.net.UnknownHostException -> LiveConnectionFailure.Dns to "域名解析失败，请检查网络后重试。"
        is java.net.SocketTimeoutException -> LiveConnectionFailure.Timeout to "连接超时，请检查网络后重试。"
        is java.net.ProtocolException -> LiveConnectionFailure.Protocol to "协议协商失败，请重新打开直播。"
        else -> LiveConnectionFailure.Network to "网络连接中断，请检查网络后重试。"
    }
    return LivePlaybackException("$label：$detail", stage = stage, failure = failure,
        retryable = failure in setOf(LiveConnectionFailure.Dns, LiveConnectionFailure.Timeout, LiveConnectionFailure.Network))
}

private val LV_ID_PATTERN = Regex("lv[1-9][0-9]{0,18}")
private val SCRIPT_TAG_PATTERN = Regex("<script\\b[^>]*>", RegexOption.IGNORE_CASE)
private val SCRIPT_ATTR_PATTERN = Regex("([\\w-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
private val COOKIE_NAME_PATTERN = Regex("[A-Za-z0-9_-]{1,128}")
private val LIVE_QUALITY_HEIGHT_PATTERN = Regex("([0-9]{2,4})p(?:[0-9]+fps)?")
private val HLS_RESOLUTION_PATTERN = Regex("(?:^|,)RESOLUTION=[0-9]+x([0-9]+)(?:,|$)")
private val HTML_ENTITY_PATTERN = Regex("&(?:quot|apos|amp|lt|gt|#[0-9]+|#x[0-9a-fA-F]+);")

private fun decodeLiveHtmlAttribute(text: String): String = HTML_ENTITY_PATTERN.replace(text) {
    when (val name = it.value.removePrefix("&").removeSuffix(";")) {
        "quot" -> "\""; "apos" -> "'"; "amp" -> "&"; "lt" -> "<"; "gt" -> ">"
        else -> {
            val value = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
            if (value != null && Character.isValidCodePoint(value)) String(Character.toChars(value)) else it.value
        }
    }
}

private fun JsonObject.obj(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.bool(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
