package io.ericlee.niconeko.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Owns one cancellable search request chain; replaced searches cannot publish stale pages. */
class FeedController(
    private val source: VideoSource,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(FeedState())
    val state: StateFlow<FeedState> = mutableState.asStateFlow()
    private var request: Job? = null
    private var generation = 0L
    private var activeQuery = FeedQuery()
    private var activeSession: String? = null
    private var nextPage: Int? = null

    fun accountChanged(revision: Long) {
        if (mutableState.value.accountRevision == revision) return
        cancel()
        nextPage = null
        activeSession = null
        val current = mutableState.value
        mutableState.value = FeedState(
            accountRevision = revision,
            query = current.query,
            scope = current.scope,
            category = current.category,
            sort = current.sort,
        )
    }

    fun search(
        query: String,
        resetFilters: Boolean = false,
        scope: SearchScope? = null,
    ) {
        val current = mutableState.value
        val trimmed = query.trim()
        val nextScope = scope ?: current.scope
        val nextCategory = if (resetFilters) "全部" else current.category
        val nextSort = if (resetFilters) VideoSort.Hot else current.sort
        if (trimmed.isEmpty()) {
            cancel()
            nextPage = null
            mutableState.value = FeedState(
                accountRevision = current.accountRevision,
                query = "",
                scope = nextScope,
                category = nextCategory,
                sort = nextSort,
            )
            return
        }
        replace(
            current.copy(
                query = trimmed,
                scope = nextScope,
                category = nextCategory,
                sort = nextSort,
            ),
        )
    }

    fun selectScope(scope: SearchScope) {
        val current = mutableState.value
        if (scope == current.scope) return
        val updated = current.copy(scope = scope, category = "全部", sort = VideoSort.Hot)
        if (updated.query.isBlank()) {
            mutableState.value = updated
        } else {
            replace(updated)
        }
    }

    fun selectCategory(category: String) {
        val current = mutableState.value
        if (category.isBlank() || category == current.category) return
        val updated = current.copy(category = category)
        if (updated.query.isBlank()) {
            mutableState.value = updated
        } else {
            replace(updated)
        }
    }

    fun selectSort(sort: VideoSort) {
        val current = mutableState.value
        if (sort == current.sort) return
        val updated = current.copy(sort = sort)
        if (updated.query.isBlank()) {
            mutableState.value = updated
        } else {
            replace(updated)
        }
    }

    fun refresh() {
        val current = mutableState.value
        if (current.query.isBlank()) return
        replace(current)
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        mutableState.update { it.copy(loading = false, loadingMore = false) }
    }

    private fun replace(selection: FeedState) {
        request?.cancel()
        val currentGeneration = ++generation
        nextPage = null
        activeSession = source.captureSession()
        activeQuery = FeedQuery(
            query = selection.query,
            scope = selection.scope,
            category = selection.category,
            sort = selection.sort,
        )
        mutableState.value = FeedState(
            accountRevision = selection.accountRevision,
            loading = true,
            query = selection.query,
            scope = selection.scope,
            category = selection.category,
            sort = selection.sort,
        )
        val query = activeQuery
        val session = activeSession
        request = scope.launch { fetch(currentGeneration, query, session, page = 1, append = false) }
    }

    fun loadMore() {
        val current = mutableState.value
        val page = nextPage ?: return
        if (current.loading || current.loadingMore || current.query.isBlank()) return
        mutableState.update { it.copy(loadingMore = true, error = null) }
        val currentGeneration = generation
        val query = activeQuery
        val session = activeSession
        request = scope.launch { fetch(currentGeneration, query, session, page = page, append = true) }
    }

    private suspend fun fetch(generationAtStart: Long, query: FeedQuery, session: String?, page: Int, append: Boolean) {
        try {
            val result = source.search(query, page, sessionCookie = session)
            if (generationAtStart != generation) return
            nextPage = result.nextPage
            mutableState.update { previous ->
                previous.copy(
                    videos = (if (append) previous.videos + result.videos else result.videos).distinctBy { it.id },
                    loading = false,
                    loadingMore = false,
                    error = null,
                    totalCount = result.totalCount,
                    hasMore = nextPage != null,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (generationAtStart != generation) return
            mutableState.update {
                it.copy(
                    loading = false,
                    loadingMore = false,
                    error = if (error is VideoServiceException) error.message else "连接失败，请检查网络后重试。",
                )
            }
        }
    }
}
