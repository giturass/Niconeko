package io.ericlee.niconeko.data.recommendations

import io.ericlee.niconeko.data.FeedState
import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class RecommendationsState(
    val accountRevision: Long = Long.MIN_VALUE,
    val feed: FeedState = FeedState(),
)

/** The official UI reveals 25 more cards from one recommendation response on each more action. */
class RecommendationsController(
    private val scope: CoroutineScope,
    private val source: RecommendationsSource,
) {
    private val mutableState = MutableStateFlow(RecommendationsState())
    val state = mutableState.asStateFlow()
    private var request: Job? = null
    private var generation = 0L
    private var revision = Long.MIN_VALUE
    private var signedIn = false
    private var cached: List<Video> = emptyList()
    private var loaded = false

    fun accountChanged(revision: Long, hasSession: Boolean) {
        if (this.revision == revision && signedIn == hasSession) return
        cancel()
        this.revision = revision
        signedIn = hasSession
        cached = emptyList()
        loaded = false
        publish(FeedState())
    }

    fun activate() {
        if (signedIn && !loaded && !mutableState.value.feed.loading) refresh()
    }

    fun refresh() {
        cancel()
        cached = emptyList()
        loaded = false
        if (!signedIn) {
            publish(FeedState())
            return
        }
        val currentGeneration = generation
        val requestRevision = revision
        val session = source.captureSession()
        publish(FeedState(loading = true), requestRevision)
        request = scope.launch {
            try {
                val videos = source.load(session)
                if (currentGeneration != generation) return@launch
                if (videos.size > RecommendationsRepository.MAX_ITEMS) {
                    throw RecommendationsException("推荐列表超出可读取范围，请刷新后重试。")
                }
                cached = videos.distinctBy { it.id }
                loaded = true
                publish(FeedState(videos = cached.take(PAGE_SIZE), totalCount = cached.size,
                    hasMore = cached.size > PAGE_SIZE), requestRevision)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (currentGeneration != generation) return@launch
                publish(FeedState(error = if (error is RecommendationsException) error.message
                    else "推荐加载失败，请检查网络后重试。"), requestRevision)
            }
        }
    }

    fun loadMore() {
        val current = mutableState.value.feed
        if (!signedIn || current.loading || !current.hasMore) return
        val shown = (current.videos.size + PAGE_SIZE).coerceAtMost(cached.size)
        publish(current.copy(videos = cached.take(shown), hasMore = shown < cached.size))
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        publish(mutableState.value.feed.copy(loading = false, loadingMore = false))
    }

    private fun publish(feed: FeedState, accountRevision: Long = revision) {
        mutableState.value = RecommendationsState(accountRevision, feed)
    }

    companion object { const val PAGE_SIZE = 25 }
}
