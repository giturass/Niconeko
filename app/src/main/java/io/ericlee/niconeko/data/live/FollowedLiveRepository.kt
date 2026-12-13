package io.ericlee.niconeko.data.live

import android.os.SystemClock
import io.ericlee.niconeko.data.ClientIdentity
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.NetworkClient
import io.ericlee.niconeko.data.account.SessionCookie
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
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

interface FollowedLiveSource {
    suspend fun followedOnAir(sessionCookie: String): List<LiveProgram>
    suspend fun creatorOnAir(creator: Creator): LiveProgram? = null
}

data class FollowedLiveState(
    val programs: List<LiveProgram> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val requiresLogin: Boolean = false,
    val accountRevision: Long = 0,
)

/**
 * Fetches currently on-air programs from followed users and channels via Niconico Live's
 * real-time following programs endpoint (`sp.live.nicovideo.jp/api/programs/following`),
 * and probes individual creators via `live.nicovideo.jp/front/api/v2/user-broadcast-history`
 * to bridge Niconico's short follow-graph propagation delay right after a new follow.
 */
class FollowedLiveRepository(
    client: OkHttpClient = NetworkClient.shared,
    private val endpoint: HttpUrl = ENDPOINT.toHttpUrl(),
    private val creatorHistoryEndpoint: HttpUrl = CREATOR_HISTORY_ENDPOINT.toHttpUrl(),
) : FollowedLiveSource {
    private val client = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> {
        currentCoroutineContext().ensureActive()
        val session = try {
            SessionCookie.parse(sessionCookie)
        } catch (_: IllegalArgumentException) {
            throw LiveDiscoveryException("登录凭据格式不正确，请重新登录。", requiresLogin = true)
        }
        val url = endpoint.newBuilder()
            .addQueryParameter("onairLimit", DEFAULT_ONAIR_LIMIT.toString())
            .addQueryParameter("onairOffset", "0")
            .addQueryParameter("comingsoonLimit", "0")
            .addQueryParameter("comingsoonOffset", "0")
            .addQueryParameter("pastLimit", "0")
            .addQueryParameter("pastOffset", "0")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .header("Origin", "https://sp.live.nicovideo.jp")
            .header("Referer", "https://sp.live.nicovideo.jp/follow")
            .header("Cookie", "user_session=$session")
            .build()
        val root = client.newCall(request).awaitFollowedLiveJson()
        return parseFollowedOnAirLive(root)
    }

    override suspend fun creatorOnAir(creator: Creator): LiveProgram? {
        currentCoroutineContext().ensureActive()
        if (!creator.isValid) return null
        val (providerId, providerType) = when (creator.type) {
            CreatorType.User -> creator.id to "user"
            CreatorType.Channel -> "ch${creator.id}" to "channel"
        }
        val url = creatorHistoryEndpoint.newBuilder()
            .addQueryParameter("providerId", providerId)
            .addQueryParameter("providerType", providerType)
            .addQueryParameter("offset", "0")
            .addQueryParameter("limit", CREATOR_HISTORY_LIMIT.toString())
            .addQueryParameter("withTotalCount", "false")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ClientIdentity.USER_AGENT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .build()
        val root = client.newCall(request).awaitFollowedLiveJson()
        return parseCreatorOnAirLive(root, creator)
    }

    companion object {
        const val ENDPOINT = "https://sp.live.nicovideo.jp/api/programs/following"
        const val CREATOR_HISTORY_ENDPOINT = "https://live.nicovideo.jp/front/api/v2/user-broadcast-history"
        private const val DEFAULT_ONAIR_LIMIT = 100
        private const val CREATOR_HISTORY_LIMIT = 3
    }
}

internal fun parseFollowedOnAirLive(root: JsonObject): List<LiveProgram> {
    val reason = root.textField("reason")?.trim()
    if (!reason.isNullOrBlank()) {
        if (reason.equals("Unauthorized", ignoreCase = true)) throw followedLiveError(401)
        throw invalidFollowedLiveResponse()
    }
    val meta = root["meta"] as? JsonObject
    val status = meta?.longField("status")?.takeIf { it in 100L..599L }?.toInt()
    if (status != null && status !in 200..299) {
        throw followedLiveError(status)
    }
    val onair = root["onair"] as? JsonObject ?: throw invalidFollowedLiveResponse()
    val rawItems = onair["items"] ?: return emptyList()
    if (rawItems is JsonNull) return emptyList()
    val items = rawItems as? JsonArray ?: throw invalidFollowedLiveResponse()
    if (items.size > 100) throw invalidFollowedLiveResponse()
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = item.textField("id")?.let(::parseLiveProgramId) ?: return@mapNotNull null
        val normalizedStatus = item.textField("status")?.trim()?.uppercase()
        if (normalizedStatus != null && normalizedStatus != "ON_AIR" && normalizedStatus != "ONAIR") {
            return@mapNotNull null
        }
        val providerType = item.textField("providerType")?.trim()?.lowercase()
        val socialGroup = item["socialGroup"] as? JsonObject
        val userId = item.textField("userId")?.trim()
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && (it.toLongOrNull() ?: 0L) > 0L }
        val userName = item.textField("userName")?.trim().orEmpty()
        val ownerIconUrl = item.textField("ownerIconUrl")?.secureHttpsImage().orEmpty()
        val groupName = socialGroup?.textField("name")?.trim().orEmpty()
        val groupIconUrl = socialGroup?.textField("thumbnailUrl")?.secureHttpsImage().orEmpty()
        val channelId = socialGroup?.textField("id")?.trim()
            ?.takeIf { it.startsWith("ch") }
            ?.removePrefix("ch")
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && (it.toLongOrNull() ?: 0L) > 0L }
        val isChannel = providerType == "channel" || channelId != null
        val creator = when {
            isChannel && channelId != null -> Creator(
                id = channelId,
                name = groupName.ifBlank { userName },
                iconUrl = groupIconUrl.ifBlank { ownerIconUrl },
                type = CreatorType.Channel,
            ).takeIf(Creator::isValid)
            userId != null -> Creator(
                id = userId,
                name = userName,
                iconUrl = ownerIconUrl,
                type = CreatorType.User,
            ).takeIf(Creator::isValid)
            else -> null
        }
        val providerName = if (isChannel) groupName.ifBlank { userName } else userName.ifBlank { groupName }
        val providerIconUrl = if (isChannel) groupIconUrl.ifBlank { ownerIconUrl } else ownerIconUrl.ifBlank { groupIconUrl }
        val listingThumbnail = item["listingThumbnail"] as? JsonObject
        val thumbnailUrl = listingThumbnail?.textField("middle")?.secureHttpsImage()
            ?: listingThumbnail?.textField("xlarge")?.secureHttpsImage()
            ?: providerIconUrl
        val title = item.textField("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: item.textField("shortTitle")?.trim()?.takeIf { it.isNotBlank() }
            ?: providerName.ifBlank { id }
        val statistics = item["statistics"] as? JsonObject
        LiveProgram(
            id = id,
            title = title,
            thumbnailUrl = thumbnailUrl,
            providerName = providerName,
            providerIconUrl = providerIconUrl,
            status = "ON_AIR",
            viewerCount = statistics?.longField("watchCount")?.coerceAtLeast(0L),
            commentCount = statistics?.longField("commentCount")?.coerceAtLeast(0L),
            isMemberOnly = item.boolField("isMemberOnly") == true,
            isPaid = item.boolField("isPayProgram") == true,
            creator = creator,
        )
    }.distinctBy { it.id }
}

internal fun parseCreatorOnAirLive(root: JsonObject, fallbackCreator: Creator): LiveProgram? {
    val meta = root["meta"] as? JsonObject ?: throw invalidFollowedLiveResponse()
    val status = meta.longField("status")?.takeIf { it in 100L..599L }?.toInt()
        ?: throw invalidFollowedLiveResponse()
    if (status !in 200..299) throw followedLiveError(status)
    val data = root["data"] as? JsonObject ?: return null
    val rawList = data["programsList"] ?: return null
    if (rawList is JsonNull) return null
    val programs = rawList as? JsonArray ?: throw invalidFollowedLiveResponse()
    return programs.firstNotNullOfOrNull { element ->
        val item = element as? JsonObject ?: return@firstNotNullOfOrNull null
        val id = (item["id"] as? JsonObject)?.textField("value")?.let(::parseLiveProgramId)
            ?: return@firstNotNullOfOrNull null
        val program = item["program"] as? JsonObject ?: return@firstNotNullOfOrNull null
        val schedule = program["schedule"] as? JsonObject ?: return@firstNotNullOfOrNull null
        val normalizedStatus = schedule.textField("status")?.trim()?.uppercase()
        if (normalizedStatus != "ON_AIR" && normalizedStatus != "ONAIR") {
            return@firstNotNullOfOrNull null
        }
        val provider = item["programProvider"] as? JsonObject
        val socialGroup = item["socialGroup"] as? JsonObject
        val icons = provider?.get("icons") as? JsonObject
        val isChannel = fallbackCreator.type == CreatorType.Channel ||
            program.textField("provider")?.equals("CHANNEL", ignoreCase = true) == true
        val providerName = when {
            isChannel -> socialGroup?.textField("name")?.trim().orEmpty()
                .ifBlank { provider?.textField("name")?.trim().orEmpty() }
                .ifBlank { fallbackCreator.name }
            else -> provider?.textField("name")?.trim().orEmpty()
                .ifBlank { fallbackCreator.name }
        }
        val providerIconUrl = when {
            isChannel -> socialGroup?.textField("thumbnail")?.secureHttpsImage()
                ?: socialGroup?.textField("thumbnailSmall")?.secureHttpsImage()
                ?: fallbackCreator.iconUrl.secureHttpsImage().orEmpty()
            else -> icons?.textField("uri150x150")?.secureHttpsImage()
                ?: icons?.textField("uri50x50")?.secureHttpsImage()
                ?: fallbackCreator.iconUrl.secureHttpsImage().orEmpty()
        }
        val thumbnail = item["thumbnail"] as? JsonObject
        val listing = thumbnail?.get("listing") as? JsonObject
        val screenshot = thumbnail?.get("screenshot") as? JsonObject
        val thumbnailUrl = listing?.textField("middle")?.secureHttpsImage()
            ?: (listing?.get("xlarge") as? JsonObject)?.textField("value")?.secureHttpsImage()
            ?: (listing?.get("large") as? JsonObject)?.textField("value")?.secureHttpsImage()
            ?: (thumbnail?.get("large") as? JsonObject)?.textField("value")?.secureHttpsImage()
            ?: screenshot?.textField("middle")?.secureHttpsImage()
            ?: providerIconUrl
        val creator = Creator(
            id = fallbackCreator.id,
            name = providerName,
            iconUrl = providerIconUrl,
            type = fallbackCreator.type,
        ).takeIf(Creator::isValid) ?: fallbackCreator
        val title = program.textField("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: providerName.ifBlank { id }
        val statistics = item["statistics"] as? JsonObject
        LiveProgram(
            id = id,
            title = title,
            thumbnailUrl = thumbnailUrl,
            providerName = providerName,
            providerIconUrl = providerIconUrl,
            status = "ON_AIR",
            viewerCount = (statistics?.get("viewers") as? JsonObject)?.longField("value")?.coerceAtLeast(0L),
            commentCount = (statistics?.get("comments") as? JsonObject)?.longField("value")?.coerceAtLeast(0L),
            creator = creator,
        )
    }
}

class FollowedLiveController(
    private val scope: CoroutineScope,
    private val source: FollowedLiveSource,
    private val sessionCookie: () -> String?,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class RecentlyFollowed(val creator: Creator, val expiresAt: Long)

    private val mutableState = MutableStateFlow(FollowedLiveState())
    val state: StateFlow<FollowedLiveState> = mutableState.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var accountRevision = 0L
    private var hasSession = false
    private val recentlyUnfollowedUntil = mutableMapOf<String, Long>()
    private val recentlyFollowed = LinkedHashMap<String, RecentlyFollowed>()
    private val recentlyEndedUntil = mutableMapOf<String, Long>()

    fun accountChanged(revision: Long, hasSession: Boolean) {
        val changed = revision != accountRevision || hasSession != this.hasSession
        accountRevision = revision
        this.hasSession = hasSession
        if (!changed) return
        cancel()
        recentlyUnfollowedUntil.clear()
        recentlyFollowed.clear()
        recentlyEndedUntil.clear()
        mutableState.value = FollowedLiveState(
            requiresLogin = !hasSession,
            accountRevision = revision,
        )
    }

    fun onFollowChanged(creator: Creator, following: Boolean) {
        if (!creator.isValid) return
        val key = creator.key
        if (!following) {
            cancel()
            recentlyFollowed.remove(key)
            recentlyUnfollowedUntil[key] = clock() + UNFOLLOW_GRACE_MS
            mutableState.update { current ->
                current.copy(programs = current.programs.filterNot { it.creator?.key == key })
            }
        } else {
            recentlyUnfollowedUntil.remove(key)
            recentlyFollowed.remove(key)
            recentlyFollowed[key] = RecentlyFollowed(creator, clock() + FOLLOW_SYNC_WINDOW_MS)
            while (recentlyFollowed.size > MAX_RECENTLY_FOLLOWED_PROBES) {
                val oldestKey = recentlyFollowed.entries.firstOrNull()?.key ?: break
                recentlyFollowed.remove(oldestKey)
            }
        }
    }

    fun onProgramEnded(programId: String) {
        val normalized = parseLiveProgramId(programId) ?: return
        recentlyEndedUntil[normalized] = clock() + ENDED_GRACE_MS
        mutableState.update { current ->
            current.copy(programs = current.programs.filterNot { it.id == normalized })
        }
    }

    fun refresh() {
        cancel()
        val revision = accountRevision
        if (!hasSession) {
            mutableState.value = FollowedLiveState(requiresLogin = true, accountRevision = revision)
            return
        }
        val cookie = sessionCookie()?.takeIf { it.isNotBlank() }
        if (cookie == null) {
            mutableState.value = FollowedLiveState(requiresLogin = true, accountRevision = revision)
            return
        }
        val current = generation
        val existing = mutableState.value.takeIf { it.accountRevision == revision }
        val pendingFollowed = activeRecentlyFollowed()
        mutableState.value = FollowedLiveState(
            programs = filterStaleEntries(existing?.programs.orEmpty()),
            loading = true,
            loaded = existing?.loaded == true,
            requiresLogin = false,
            accountRevision = revision,
        )
        job = scope.launch {
            try {
                val (serverPrograms, probedPrograms) = coroutineScope {
                    val serverDeferred = async { source.followedOnAir(cookie) }
                    val probeDeferreds = pendingFollowed.map { creator ->
                        async {
                            try {
                                source.creatorOnAir(creator)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                    serverDeferred.await() to probeDeferreds.awaitAll().filterNotNull()
                }
                if (generation != current || accountRevision != revision) return@launch
                val serverCreatorKeys = serverPrograms.mapNotNull { it.creator?.key }.toSet()
                serverCreatorKeys.forEach { recentlyFollowed.remove(it) }
                val activeFollowedKeys = activeRecentlyFollowed().mapTo(HashSet()) { it.key }
                val supplementary = probedPrograms.filter { program ->
                    val creatorKey = program.creator?.key
                    creatorKey != null && creatorKey in activeFollowedKeys && creatorKey !in serverCreatorKeys
                }
                val merged = filterStaleEntries((supplementary + serverPrograms).distinctBy { it.id })
                mutableState.value = FollowedLiveState(
                    programs = merged,
                    loading = false,
                    loaded = true,
                    requiresLogin = false,
                    accountRevision = revision,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation != current || accountRevision != revision) return@launch
                val requiresLogin = (error as? LiveDiscoveryException)?.requiresLogin == true
                if (requiresLogin) {
                    mutableState.value = FollowedLiveState(
                        programs = emptyList(),
                        loading = false,
                        loaded = true,
                        requiresLogin = true,
                        accountRevision = revision,
                    )
                } else {
                    mutableState.update {
                        it.copy(loading = false, accountRevision = revision)
                    }
                }
            }
        }
    }

    fun reset() {
        cancel()
        mutableState.value = FollowedLiveState(
            requiresLogin = !hasSession,
            accountRevision = accountRevision,
        )
    }

    fun cancel() {
        ++generation
        job?.cancel()
        job = null
        mutableState.update { it.copy(loading = false) }
    }

    private fun activeRecentlyFollowed(): List<Creator> {
        val now = clock()
        recentlyFollowed.entries.removeAll { it.value.expiresAt <= now }
        return recentlyFollowed.values.map { it.creator }
    }

    private fun filterStaleEntries(programs: List<LiveProgram>): List<LiveProgram> {
        val now = clock()
        recentlyUnfollowedUntil.entries.removeAll { it.value <= now }
        recentlyEndedUntil.entries.removeAll { it.value <= now }
        if (recentlyUnfollowedUntil.isEmpty() && recentlyEndedUntil.isEmpty()) return programs
        return programs.filterNot { program ->
            program.id in recentlyEndedUntil ||
                (program.creator?.key?.let { it in recentlyUnfollowedUntil } == true)
        }
    }

    private companion object {
        const val UNFOLLOW_GRACE_MS = 15_000L
        const val FOLLOW_SYNC_WINDOW_MS = 120_000L
        const val ENDED_GRACE_MS = 60_000L
        const val MAX_RECENTLY_FOLLOWED_PROBES = 5
    }
}

private suspend fun Call.awaitFollowedLiveJson(): JsonObject = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
                continuation.resumeWithException(LiveDiscoveryException("关注直播加载失败，请检查网络后重试。"))
            }
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                val root = response.use {
                    if (!it.isSuccessful) throw followedLiveError(it.code)
                    val body = it.body ?: throw invalidFollowedLiveResponse()
                    val source = body.source()
                    source.request(2 * 1024 * 1024L + 1)
                    val bytes = source.buffer.readByteArray()
                    if (bytes.size > 2 * 1024 * 1024) throw invalidFollowedLiveResponse()
                    runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }
                        .getOrNull() ?: throw invalidFollowedLiveResponse()
                }
                if (continuation.isActive) continuation.resume(root)
            } catch (error: Exception) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        error as? LiveDiscoveryException ?: invalidFollowedLiveResponse(),
                    )
                }
            }
        }
    })
}

private fun JsonObject.textField(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.longField(name: String): Long? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolField(name: String): Boolean? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun String.secureHttpsImage(): String? =
    replaceFirst("http://", "https://").toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()
private fun invalidFollowedLiveResponse() =
    LiveDiscoveryException("关注直播返回了无法读取的数据，请稍后重试。")
private fun followedLiveError(status: Int) = LiveDiscoveryException(
    when (status) {
        401 -> "登录已失效，请重新登录后重试。"
        403 -> "关注直播服务拒绝访问，请稍后重试。"
        429 -> "请求过于频繁，请稍后重试。"
        else -> "关注直播暂时无法加载（HTTP $status），请稍后重试。"
    },
    requiresLogin = status == 401,
)
