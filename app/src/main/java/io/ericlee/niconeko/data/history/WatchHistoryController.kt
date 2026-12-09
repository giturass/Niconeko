package io.ericlee.niconeko.data.history

import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class WatchHistoryState(
    val items: List<WatchHistoryItem> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val requiresLogin: Boolean = false,
    val hasMore: Boolean = false,
    val hasUnavailableItems: Boolean = false,
    val accountRevision: Long = Long.MIN_VALUE,
) {
    val videos: List<Video> get() = items.map { it.video }
}

class WatchHistoryController(private val scope: CoroutineScope, private val source: WatchHistorySource) {
    private val mutableState = MutableStateFlow(WatchHistoryState())
    val state = mutableState.asStateFlow()
    private var selected = false
    private var revision = Long.MIN_VALUE
    private var authenticated = false
    private var generation = 0L
    private var nextCursor: String? = null
    private var pagesRead = 0
    private val consumedCursors = mutableSetOf<String>()
    private var job: Job? = null

    fun accountChanged(revision: Long, authenticated: Boolean) {
        if (this.revision == revision && this.authenticated == authenticated) return
        invalidate()
        this.revision = revision
        this.authenticated = authenticated
        resetPagination()
        mutableState.value = WatchHistoryState(requiresLogin = !authenticated, accountRevision = revision)
        if (selected) refresh()
    }

    fun select(active: Boolean) {
        if (selected == active) return
        invalidate()
        selected = active
        if (active) refresh()
    }

    fun refresh() {
        if (!selected) return
        invalidate()
        resetPagination()
        mutableState.value = WatchHistoryState(requiresLogin = !authenticated, accountRevision = revision)
        if (authenticated) readPage(reset = true)
    }

    fun loadMore() {
        if (!selected || !authenticated || state.value.requiresLogin || job?.isActive == true || !state.value.hasMore) return
        if (pagesRead >= MAX_PAGES) {
            mutableState.value = state.value.copy(hasMore = false, error = "已达到观看记录的分页上限。")
            return
        }
        readPage(reset = false)
    }

    fun cancel() { invalidate() }

    private fun readPage(reset: Boolean) {
        val cursor = if (reset) null else nextCursor ?: return
        val session = source.captureSession()
        val accountRevision = revision
        val operation = ++generation
        mutableState.value = state.value.copy(loading = reset, loadingMore = !reset, error = null)
        job = scope.launch {
            try {
                val result = source.page(cursor, sessionCookie = session)
                if (operation != generation || accountRevision != revision) return@launch
                val next = result.nextCursor
                if (next != null && (next == cursor || next in consumedCursors || next.isBlank() ||
                        next.length > WatchHistoryRepository.MAX_CURSOR_LENGTH)) {
                    throw WatchHistoryException("观看记录分页数据异常，请刷新后重试。")
                }
                cursor?.let { consumedCursors += it }
                pagesRead += 1
                nextCursor = next
                mutableState.value = state.value.copy(
                    items = (if (reset) result.items else state.value.items + result.items).distinctBy { it.video.id },
                    hasMore = next != null, requiresLogin = false,
                    hasUnavailableItems = result.hasUnavailableItems || (!reset && state.value.hasUnavailableItems),
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) mutableState.value = state.value.copy(
                    error = (error as? WatchHistoryException)?.message ?: "观看记录加载失败，请稍后重试。",
                    requiresLogin = (error as? WatchHistoryException)?.requiresLogin == true,
                )
            } finally {
                if (operation == generation) {
                    job = null
                    mutableState.value = state.value.copy(loading = false, loadingMore = false)
                }
            }
        }
    }

    private fun resetPagination() {
        nextCursor = null
        pagesRead = 0
        consumedCursors.clear()
    }

    private fun invalidate() {
        generation += 1
        job?.cancel()
        job = null
        mutableState.value = state.value.copy(loading = false, loadingMore = false)
    }

    companion object { private const val MAX_PAGES = 100 }
}
