package io.ericlee.niconeko.data.creator

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CreatorProfileState(
    val profile: CreatorProfile? = null,
    val profileLoading: Boolean = false,
    val profileError: String? = null,
    val videos: List<Video> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val totalCount: Int? = null,
    val hasMore: Boolean = false,
)

class CreatorProfileController(
    private val creator: Creator,
    private val scope: CoroutineScope,
    private val source: CreatorProfileSource,
) {
    private val mutableState = MutableStateFlow(CreatorProfileState())
    val state = mutableState.asStateFlow()
    private var profileJob: Job? = null
    private var videosJob: Job? = null
    private var generation = 0L
    private var profileGeneration = 0L
    private var nextPage: Int? = null
    private var initialized = false
    private var resumeProfile = false
    private var resumeVideos = false
    private var resumeMore = false

    fun pause() {
        resumeProfile = mutableState.value.profileLoading
        resumeVideos = mutableState.value.loading
        resumeMore = mutableState.value.loadingMore
        cancel()
    }

    fun resume() {
        val profile = resumeProfile
        val videos = resumeVideos
        val more = resumeMore
        resumeProfile = false; resumeVideos = false; resumeMore = false
        if (!initialized || videos) refresh()
        else {
            if (profile) retryProfile()
            if (more) loadMore()
        }
    }

    fun refresh() {
        initialized = true
        cancel()
        nextPage = null
        mutableState.update { it.copy(loading = true, loadingMore = false, error = null, hasMore = false) }
        retryProfile()
        val current = generation
        videosJob = scope.launch { fetch(current, 1, append = false) }
    }

    fun retryProfile() {
        profileJob?.cancel()
        val profileRequest = ++profileGeneration
        mutableState.update { it.copy(profileLoading = true, profileError = null) }
        val current = generation
        profileJob = scope.launch {
            try {
                val profile = source.profile(creator)
                if (generation == current && profileGeneration == profileRequest) mutableState.update {
                    it.copy(profile = profile, profileLoading = false, profileError = null)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (generation == current && profileGeneration == profileRequest) mutableState.update {
                    it.copy(profileLoading = false, profileError = error.readableMessage())
                }
            }
        }
    }

    fun loadMore() {
        val page = nextPage ?: return
        val state = mutableState.value
        if (state.loading || state.loadingMore) return
        mutableState.update { it.copy(loadingMore = true, error = null) }
        val current = generation
        videosJob = scope.launch { fetch(current, page, append = true) }
    }

    fun cancel() {
        ++generation
        ++profileGeneration
        profileJob?.cancel()
        videosJob?.cancel()
        mutableState.update { it.copy(profileLoading = false, loading = false, loadingMore = false) }
    }

    private suspend fun fetch(current: Long, page: Int, append: Boolean) {
        try {
            val result = source.videos(creator, page)
            if (generation != current) return
            val existingIds = mutableState.value.videos.map { it.id }.toSet()
            val repeatsPage = append && result.videos.isNotEmpty() && result.videos.all { it.id in existingIds }
            nextPage = result.nextPage?.takeIf { it > page && !repeatsPage }
            mutableState.update {
                it.copy(videos = (if (append) it.videos + result.videos else result.videos).distinctBy { video -> video.id },
                    loading = false, loadingMore = false, error = null, totalCount = result.totalCount, hasMore = nextPage != null)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (generation == current) mutableState.update {
                it.copy(loading = false, loadingMore = false, error = error.readableMessage())
            }
        }
    }
}

private fun Exception.readableMessage() =
    if (this is CreatorException) message.orEmpty() else "UP 主主页连接失败，请检查网络后重试。"
