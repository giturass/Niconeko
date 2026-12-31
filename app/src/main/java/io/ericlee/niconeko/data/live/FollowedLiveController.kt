package io.ericlee.niconeko.data.live

import android.os.SystemClock
import io.ericlee.niconeko.data.Creator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FollowedLiveState(
    val programs: List<LiveProgram> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val requiresLogin: Boolean = false,
    val error: String? = null,
    val accountRevision: Long = 0,
)

/** Owns account revisions, confirmed programs, and bounded follow propagation probes. */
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
                        error = (error as? LiveDiscoveryException)?.message ?: "登录已失效，请重新登录。",
                        accountRevision = revision,
                    )
                } else {
                    mutableState.update {
                        it.copy(loading = false, accountRevision = revision,
                            error = (error as? LiveDiscoveryException)?.message ?: "关注直播加载失败，请检查网络后重试。")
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
