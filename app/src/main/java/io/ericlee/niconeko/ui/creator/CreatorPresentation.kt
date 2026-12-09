package io.ericlee.niconeko.ui.creator

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.creator.CreatorRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The repository's bounded public metadata cache is shared by visible cards and details. */
class CreatorViewModel : ViewModel() {
    private val repository = CreatorRepository()
    fun peekCached(video: Video): Creator? = repository.peekCached(video)
    suspend fun resolve(video: Video): Creator? = repository.resolve(video)
}

data class CreatorPresentation(
    val creator: Creator? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val retry: () -> Unit = {},
)

/** Leaving a card/page cancels its request; metadata never owns the playback session. */
@Composable
fun rememberCreator(video: Video, waitMillis: Long = 0, enabled: Boolean = true,
    model: CreatorViewModel = viewModel()): CreatorPresentation {
    var attempt by remember(video.id) { mutableIntStateOf(0) }
    val retry: () -> Unit = remember(video.id) { { attempt++ } }
    val known = remember(video.id, video.creator, model) {
        video.creator?.takeIf { it.isValid && it.name.isNotBlank() } ?: model.peekCached(video)
    }
    var result by remember(video.id, video.creator, known) {
        mutableStateOf(CreatorPresentation(creator = known, loading = known == null, retry = retry))
    }
    LaunchedEffect(video.id, video.creator, attempt, enabled) {
        if (!enabled) return@LaunchedEffect
        if (known != null) {
            result = CreatorPresentation(creator = known, retry = retry)
            return@LaunchedEffect
        }
        result = CreatorPresentation(loading = true, retry = retry)
        try {
            delay(waitMillis)
            result = CreatorPresentation(creator = model.resolve(video), retry = retry)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result = CreatorPresentation(error = "UP 主信息加载失败，请重试。", retry = retry)
        }
    }
    return result
}

fun Video.creatorName(creator: Creator? = this.creator): String =
    creator?.name?.takeIf { it.isNotBlank() }
        ?: author.takeUnless { it.startsWith("UP主 #") || it.startsWith("频道 #") }.orEmpty()
