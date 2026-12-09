package io.ericlee.niconeko.data.live

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LiveFeedState(
    val programs: List<LiveProgram> = emptyList(),
    val query: String = "",
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = false,
    val totalCount: Int = 0,
    val accountRevision: Long = Long.MIN_VALUE,
)

/** Account-aware live discovery with cancellation and one in-flight page per visible feed. */
class LiveFeedController(
    private val scope: CoroutineScope,
    private val source: LiveSource,
    private val sessionCookie: () -> String? = { null },
) {
    private val mutableState = MutableStateFlow(LiveFeedState())
    val state = mutableState.asStateFlow()
    private var active = false
    private var initialized = false
    private var generation = 0L
    private var nextPage: Int? = null
    private var job: Job? = null
    private var accountRevision = Long.MIN_VALUE
    private var hasSession = false

    fun accountChanged(revision: Long, hasSession: Boolean) {
        if (accountRevision == revision && this.hasSession == hasSession) return
        accountRevision = revision
        this.hasSession = hasSession
        invalidate()
        initialized = false
        nextPage = null
        mutableState.value = LiveFeedState(query = state.value.query, accountRevision = accountRevision)
        if (active) refresh()
    }

    fun activate() {
        active = true
        if (!initialized || state.value.loading) refresh()
    }

    fun submit(query: String) {
        active = true
        invalidate()
        initialized = false
        mutableState.value = LiveFeedState(query = query.trim(), accountRevision = accountRevision)
        refresh()
    }

    fun refresh() {
        if (!active) return
        invalidate()
        initialized = true
        nextPage = null
        val operation = ++generation
        val query = state.value.query
        val signedIn = hasSession
        val session = if (signedIn) sessionCookie() else null
        mutableState.value = state.value.copy(programs = emptyList(), loading = true, loadingMore = false,
            error = null, hasMore = false, totalCount = 0)
        job = scope.launch {
            try {
                if (signedIn && session == null) throw LiveDiscoveryException("登录状态已变化，请刷新账号后重试。", requiresLogin = true)
                val result = source.feed(query, 1, session)
                if (operation != generation) return@launch
                validateNextPage(result.nextPage, 1)
                nextPage = result.nextPage
                mutableState.value = state.value.copy(programs = result.programs.distinctBy { it.id },
                    hasMore = result.nextPage != null, totalCount = result.totalCount)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(operation, error) }
            finally { finish(operation) }
        }
    }

    fun loadMore() {
        if (!active || job?.isActive == true || !state.value.hasMore) return
        val page = nextPage ?: return
        val operation = ++generation
        val query = state.value.query
        val signedIn = hasSession
        val session = if (signedIn) sessionCookie() else null
        mutableState.value = state.value.copy(loadingMore = true, error = null)
        job = scope.launch {
            try {
                if (signedIn && session == null) throw LiveDiscoveryException("登录状态已变化，请刷新账号后重试。", requiresLogin = true)
                val result = source.feed(query, page, session)
                if (operation != generation) return@launch
                validateNextPage(result.nextPage, page)
                val previous = state.value.programs
                val fresh = result.programs.filter { candidate -> previous.none { it.id == candidate.id } }
                if (result.programs.isNotEmpty() && fresh.isEmpty()) {
                    throw LiveDiscoveryException("直播列表已变化，请刷新后重试。")
                }
                nextPage = result.nextPage
                mutableState.value = state.value.copy(programs = (previous + fresh).distinctBy { it.id },
                    hasMore = result.nextPage != null, totalCount = result.totalCount)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(operation, error) }
            finally { finish(operation) }
        }
    }

    fun cancel() {
        active = false
        // Interrupted first load must be retried on re-entry; confirmed pages may remain cached.
        if (state.value.loading) initialized = false
        invalidate()
    }

    private fun validateNextPage(next: Int?, page: Int) {
        if (next != null && (next != page + 1 || next > 100)) throw LiveDiscoveryException("直播分页数据已变化，请刷新后重试。")
    }

    private fun fail(operation: Long, error: Exception) {
        if (operation == generation) mutableState.value = state.value.copy(error =
            (error as? LiveDiscoveryException)?.message ?: "直播列表加载失败，请稍后重试。")
    }

    private fun finish(operation: Long) {
        if (operation == generation) {
            job = null
            mutableState.value = state.value.copy(loading = false, loadingMore = false)
        }
    }

    private fun invalidate() {
        generation += 1
        job?.cancel()
        job = null
        mutableState.value = state.value.copy(loading = false, loadingMore = false)
    }
}
