package io.ericlee.niconeko.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ericlee.niconeko.data.comments.DanmakuComment

internal data class PlayerCommentsState(
    val comments: List<DanmakuComment> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val nicoruBusyIds: Set<String> = emptySet(),
)

internal data class PlayerCommentActions(
    val openComposer: () -> Unit,
    val refresh: () -> Unit,
    val seek: ((Long) -> Unit)?,
    val nicoru: ((DanmakuComment) -> Unit)? = null,
)

/** A detail-owned bridge; replacing the video or account creates a separate binding. */
internal class PlayerCommentBridge {
    var state by mutableStateOf(PlayerCommentsState())
    var actions by mutableStateOf<PlayerCommentActions?>(null)
}
