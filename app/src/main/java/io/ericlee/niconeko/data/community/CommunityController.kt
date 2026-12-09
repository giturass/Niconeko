package io.ericlee.niconeko.data.community

import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RankingState(
    val videos: List<Video> = emptyList(), val loading: Boolean = false,
    val loadingMore: Boolean = false, val error: String? = null,
    val hasMore: Boolean = false, val term: RankingTerm = RankingTerm.Daily,
    val genres: List<RankingGenre> = emptyList(), val featuredKey: String = CommunityRepository.ALL_KEY,
    val label: String = "",
)

data class ActivityState(
    val activities: List<FollowActivity> = emptyList(), val loading: Boolean = false,
    val loadingMore: Boolean = false, val error: String? = null,
    val hasMore: Boolean = false, val requiresLogin: Boolean = false,
)

/** Call methods on the owning UI scope. Replacing or leaving a feed invalidates late completions. */
class RankingController(private val scope: CoroutineScope, private val source: CommunitySource) {
    private val mutableState = MutableStateFlow(RankingState())
    val state: StateFlow<RankingState> = mutableState.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var nextPage: Int? = null

    fun selectTerm(term: RankingTerm) {
        if (term != mutableState.value.term) refresh(term, mutableState.value.featuredKey)
    }

    fun selectGenre(key: String) {
        val state = mutableState.value
        if (key != state.featuredKey && state.genres.any { it.featuredKey == key }) refresh(state.term, key)
    }

    fun refresh() = refresh(mutableState.value.term, mutableState.value.featuredKey)

    private fun refresh(term: RankingTerm, key: String) {
        cancel()
        nextPage = null
        val genres = mutableState.value.genres
        mutableState.value = RankingState(loading = true, term = term, genres = genres, featuredKey = key,
            label = genres.firstOrNull { it.featuredKey == key }?.label.orEmpty())
        val current = generation
        job = scope.launch { fetch(current, term, key, 1, append = false) }
    }

    fun loadMore() {
        val state = mutableState.value
        val page = nextPage ?: return
        if (state.loading || state.loadingMore) return
        mutableState.update { it.copy(loadingMore = true, error = null) }
        val current = generation
        job = scope.launch { fetch(current, state.term, state.featuredKey, page, append = true) }
    }

    fun cancel() {
        ++generation
        job?.cancel()
        job = null
        mutableState.update { it.copy(loading = false, loadingMore = false) }
    }

    private suspend fun fetch(current: Long, term: RankingTerm, key: String, page: Int, append: Boolean) {
        try {
            val result = source.ranking(term, page, key)
            if (generation != current) return
            nextPage = result.nextPage?.takeIf { it > page }
            mutableState.update {
                it.copy(videos = (if (append) it.videos + result.videos else result.videos).distinctBy { video -> video.id },
                    loading = false, loadingMore = false, error = null, hasMore = nextPage != null,
                    genres = result.genres.ifEmpty { it.genres }, label = result.label)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (generation == current) mutableState.update {
                it.copy(loading = false, loadingMore = false, error = error.readableMessage())
            }
        }
    }
}

class ActivityController(private val scope: CoroutineScope, private val source: CommunitySource) {
    private val mutableState = MutableStateFlow(ActivityState())
    val state: StateFlow<ActivityState> = mutableState.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var nextCursor: String? = null
    private val consumedCursors = mutableSetOf<String>()

    fun refresh() {
        reset()
        mutableState.value = ActivityState(loading = true)
        val current = generation
        job = scope.launch { fetch(current, null, append = false) }
    }

    fun loadMore() {
        val state = mutableState.value
        val cursor = nextCursor ?: return
        if (state.loading || state.loadingMore || state.requiresLogin) return
        mutableState.update { it.copy(loadingMore = true, error = null) }
        val current = generation
        job = scope.launch { fetch(current, cursor, append = true) }
    }

    /** Required on logout/account replacement, so private activity cannot remain from the previous account. */
    fun reset() {
        cancel()
        nextCursor = null
        consumedCursors.clear()
        mutableState.value = ActivityState()
    }

    fun cancel() {
        ++generation
        job?.cancel()
        job = null
        mutableState.update { it.copy(loading = false, loadingMore = false) }
    }

    private suspend fun fetch(current: Long, cursor: String?, append: Boolean) {
        try {
            val result = source.activities(cursor)
            if (generation != current) return
            cursor?.let { consumedCursors.add(it) }
            nextCursor = result.nextCursor?.takeIf { it.isNotBlank() && it !in consumedCursors }
            mutableState.update {
                it.copy(activities = (if (append) it.activities + result.activities else result.activities)
                    .distinctBy { activity -> activity.id },
                    loading = false, loadingMore = false, error = null, hasMore = nextCursor != null, requiresLogin = false)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (generation == current) {
                val requiresLogin = (error as? CommunityException)?.requiresLogin == true
                if (requiresLogin) {
                    nextCursor = null
                    mutableState.value = ActivityState(error = error.readableMessage(), requiresLogin = true)
                } else mutableState.update {
                    it.copy(loading = false, loadingMore = false, error = error.readableMessage())
                }
            }
        }
    }
}

private fun Exception.readableMessage() =
    if (this is CommunityException) message.orEmpty() else "连接失败，请检查网络后重试。"
