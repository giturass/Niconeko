package io.ericlee.niconeko.data

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Owns one cancellable request chain; replaced searches cannot publish stale pages. */
class FeedController(
    private val source: VideoSource,
    private val scope: CoroutineScope,
    private val now: () -> Instant = { Instant.now() },
) {
    private val mutableState = MutableStateFlow(FeedState())
    val state: StateFlow<FeedState> = mutableState.asStateFlow()
    private var request: Job? = null
    private var generation = 0L
    private var activeQuery = FeedQuery()
    private var nextOffset: Int? = null

    fun search(query: String, resetCategory: Boolean = false) = replace(mutableState.value.copy(
        query = query.trim(), category = if (resetCategory) "全部" else mutableState.value.category,
    ))

    fun selectCategory(category: String) {
        if (category.isNotBlank() && category != mutableState.value.category) {
            replace(mutableState.value.copy(category = category))
        }
    }

    fun selectSort(sort: VideoSort) {
        if (sort != mutableState.value.sort) replace(mutableState.value.copy(sort = sort))
    }

    fun refresh() = replace(mutableState.value)

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        mutableState.update { it.copy(loading = false, loadingMore = false) }
    }

    private fun replace(selection: FeedState) {
        request?.cancel()
        val currentGeneration = ++generation
        nextOffset = null
        activeQuery = FeedQuery(
            query = selection.query,
            category = selection.category,
            sort = selection.sort,
            recentSince = if (selection.query.isBlank()) now().minus(7, ChronoUnit.DAYS).toString() else null,
        )
        mutableState.value = FeedState(
            loading = true,
            query = selection.query,
            category = selection.category,
            sort = selection.sort,
        )
        val query = activeQuery
        request = scope.launch { fetch(currentGeneration, query, 0, append = false) }
    }

    fun loadMore() {
        val current = mutableState.value
        val offset = nextOffset ?: return
        if (current.loading || current.loadingMore) return
        mutableState.update { it.copy(loadingMore = true, error = null) }
        val currentGeneration = generation
        val query = activeQuery
        request = scope.launch { fetch(currentGeneration, query, offset, append = true) }
    }

    private suspend fun fetch(generationAtStart: Long, query: FeedQuery, offset: Int, append: Boolean) {
        try {
            val page = source.search(query, offset)
            if (generationAtStart != generation) return
            nextOffset = page.nextOffset
            mutableState.update { previous ->
                previous.copy(
                    videos = (if (append) previous.videos + page.videos else page.videos).distinctBy { it.id },
                    loading = false,
                    loadingMore = false,
                    error = null,
                    totalCount = page.totalCount,
                    hasMore = nextOffset != null,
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
