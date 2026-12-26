package io.ericlee.niconeko.data.actions

import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class RemoteLibraryState(
    val kind: String = "Favorites",
    val lists: List<FavoriteList> = emptyList(),
    val selectedListId: String? = null,
    val videos: List<Video> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val requiresLogin: Boolean = false,
    val hasMore: Boolean = false,
    val hasUnavailableItems: Boolean = false,
    val updating: Boolean = false,
)

/** Account-specific pages; failed pages keep their page number available for explicit retry. */
class RemoteLibraryController(private val scope: CoroutineScope, private val source: VideoLibrarySource,
    private val onChanged: () -> Unit = {}) {
    private val mutableState = MutableStateFlow(RemoteLibraryState())
    val state = mutableState.asStateFlow()
    private var selectedKind: String? = null
    private var revision = -1L
    private var authenticated = false
    private var generation = 0L
    private var nextPage = 1
    private var job: Job? = null
    private var catalogUnknown = false
    private var loadedKind: String? = null
    private var dirty = false
    private var suspendedRefresh = false
    private var suspendedMore = false

    fun accountChanged(revision: Long, authenticated: Boolean) {
        if (this.revision == revision && this.authenticated == authenticated) return
        invalidate()
        this.revision = revision
        this.authenticated = authenticated
        catalogUnknown = false
        loadedKind = null; dirty = false; suspendedRefresh = false; suspendedMore = false
        mutableState.value = RemoteLibraryState(kind = selectedKind ?: "Favorites", requiresLogin = !authenticated)
        if (selectedKind != null) refresh()
    }

    fun select(kind: String?) {
        val actual = kind?.takeIf { it == "Favorites" || it == "WatchLater" }
        if (selectedKind == actual) return
        cancel()
        selectedKind = actual
        if (actual == null) return
        if (state.value.kind == actual && loadedKind == actual) {
            resume()
            return
        }
        catalogUnknown = false
        loadedKind = null
        suspendedRefresh = false; suspendedMore = false
        mutableState.value = RemoteLibraryState(kind = actual, requiresLogin = !authenticated)
        refresh()
    }

    fun resume() {
        val kind = selectedKind ?: return
        val more = suspendedMore
        val refresh = suspendedRefresh || dirty || catalogUnknown || loadedKind != kind
        suspendedMore = false; suspendedRefresh = false
        if (refresh) refresh() else if (more) loadMore()
    }

    fun selectList(id: String) {
        if (selectedKind != "Favorites" || state.value.updating || catalogUnknown || state.value.lists.none { it.id == id } || state.value.selectedListId == id) return
        invalidate()
        nextPage = 1
        mutableState.value = state.value.copy(selectedListId = id, videos = emptyList(), loading = true, error = null,
            hasMore = false, hasUnavailableItems = false)
        page(reset = true)
    }

    fun refresh() {
        suspendedRefresh = false; suspendedMore = false
        val kind = selectedKind ?: return
        invalidate()
        val recoveringDeletion = catalogUnknown
        nextPage = 1
        if (!authenticated) {
            mutableState.value = RemoteLibraryState(kind = kind, requiresLogin = true)
            return
        }
        val operation = ++generation
        val previousList = state.value.selectedListId
        mutableState.value = state.value.copy(videos = emptyList(), loading = true, loadingMore = false,
            error = null, requiresLogin = false, hasMore = false, hasUnavailableItems = false)
        job = scope.launch {
            try {
                readFirstPage(operation, kind, previousList)
                if (operation == generation && recoveringDeletion) onChanged()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation && recoveringDeletion) catalogUnknown = true
                fail(operation, error)
            }
            finally { finish(operation) }
        }
    }

    fun loadMore() {
        suspendedMore = false
        if (selectedKind == null || !authenticated || catalogUnknown || state.value.updating || job?.isActive == true || !state.value.hasMore) return
        page(reset = false)
    }

    fun deleteFavoriteList(listId: String) {
        val current = state.value
        if (selectedKind != "Favorites" || !authenticated || current.loading || current.loadingMore || current.updating ||
            current.error != null || catalogUnknown || job?.isActive == true || current.selectedListId != listId ||
            current.lists.none { it.id == listId }) return
        val operation = ++generation
        catalogUnknown = true
        mutableState.value = current.copy(updating = true, error = null, hasMore = false)
        job = scope.launch {
            try {
                source.deleteFavoriteList(listId)
                currentCoroutineContext().ensureActive()
                readFirstPage(operation, "Favorites", null, deletedListId = listId)
                if (operation == generation) onChanged()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) {
                    catalogUnknown = true
                    fail(operation, error)
                    onChanged()
                }
            } finally { finish(operation) }
        }
    }

    private suspend fun readFirstPage(operation: Long, kind: String, previousList: String?, deletedListId: String? = null) {
        val lists = if (kind == "Favorites") source.libraryLists() else emptyList()
        currentCoroutineContext().ensureActive()
        if (operation != generation) return
        if (deletedListId != null && lists.any { it.id == deletedListId }) {
            throw VideoActionException("收藏夹删除结果尚未确认，请刷新后重试。")
        }
        val list = if (kind == "Favorites") lists.firstOrNull { it.id == previousList } ?: lists.firstOrNull() else null
        catalogUnknown = false
        nextPage = 1
        mutableState.value = state.value.copy(lists = lists, selectedListId = list?.id, videos = emptyList(),
            hasMore = false, hasUnavailableItems = false)
        if (kind == "WatchLater" || list != null) {
            val result = source.libraryPage(list?.id, 1)
            if (operation == generation) {
                nextPage = 2
                mutableState.value = state.value.copy(videos = result.videos.distinctBy { it.id }, hasMore = result.hasMore,
                    hasUnavailableItems = result.hasUnavailableItems)
            }
        }
        if (operation == generation) { loadedKind = kind; dirty = false }
    }

    private fun page(reset: Boolean) {
        val listId = state.value.selectedListId
        if (selectedKind == "Favorites" && listId == null) return
        val page = nextPage
        if (page > 100) {
            mutableState.value = state.value.copy(loading = false, loadingMore = false, hasMore = false, error = "已达到账号列表的分页上限。")
            return
        }
        val operation = ++generation
        mutableState.value = state.value.copy(loading = reset, loadingMore = !reset, error = null)
        job = scope.launch {
            try {
                val result = source.libraryPage(listId, page)
                if (operation == generation) {
                    nextPage = page + 1
                    mutableState.value = state.value.copy(videos =
                        (if (reset) result.videos else state.value.videos + result.videos).distinctBy { it.id }, hasMore = result.hasMore,
                        hasUnavailableItems = result.hasUnavailableItems || (!reset && state.value.hasUnavailableItems), requiresLogin = false)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(operation, error) }
            finally { finish(operation) }
        }
    }

    fun cancel() {
        suspendedRefresh = suspendedRefresh || state.value.loading
        suspendedMore = suspendedMore || state.value.loadingMore
        invalidate()
    }
    fun changed() { dirty = true; if (selectedKind != null) refresh() }
    private fun fail(operation: Long, error: Exception) {
        if (operation != generation) return
        mutableState.value = state.value.copy(error = (error as? VideoActionException)?.message ?: "账号列表加载失败，请稍后重试。",
            requiresLogin = (error as? VideoActionException)?.requiresLogin == true)
    }
    private fun finish(operation: Long) {
        if (operation == generation) { job = null; mutableState.value = state.value.copy(loading = false, loadingMore = false, updating = false) }
    }
    private fun invalidate() {
        generation += 1
        if (state.value.updating) {
            catalogUnknown = true
            mutableState.value = state.value.copy(error = "收藏夹删除结果未确认，请刷新后重试。")
            onChanged()
        }
        job?.cancel()
        job = null
        mutableState.value = state.value.copy(loading = false, loadingMore = false, updating = false)
    }
}
