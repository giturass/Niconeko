package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.comments.DanmakuComment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

data class CommentSendState(
    val open: Boolean = false,
    val body: String = "",
    val positionMs: Long = 0,
    val sending: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

/** Opening the composer captures its timestamp without changing playback or pause intent. */
internal class CommentSendController(
    private val scope: CoroutineScope,
    private val post: suspend (String, Long) -> DanmakuComment,
    private val onPosted: (DanmakuComment) -> Unit,
) {
    private val mutableState = MutableStateFlow(CommentSendState())
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var job: Job? = null

    fun open(positionMs: Long) {
        cancel()
        mutableState.value = state.value.copy(open = true, positionMs = positionMs.coerceAtLeast(0), error = null, notice = null)
    }

    fun edit(body: String) {
        if (!state.value.sending) mutableState.value = state.value.copy(body = body, error = null)
    }

    fun send() {
        val current = state.value
        if (!current.open || current.sending || current.body.isBlank()) return
        val operation = ++generation
        mutableState.value = current.copy(sending = true, error = null, notice = null)
        job = scope.launch {
            try {
                val comment = post(current.body, current.positionMs)
                if (operation == generation) {
                    onPosted(comment)
                    mutableState.value = state.value.copy(open = false, body = "", notice = "弹幕已发送")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) mutableState.value = state.value.copy(error =
                    (error as? IOException)?.message ?: "未能确认弹幕发送结果，请刷新弹幕后再试。")
            } finally {
                if (operation == generation) {
                    job = null
                    mutableState.value = state.value.copy(sending = false)
                }
            }
        }
    }

    fun cancel() {
        generation += 1
        job?.cancel()
        job = null
        mutableState.value = state.value.copy(open = false, sending = false,
            error = null, notice = null)
    }

    fun clearNotice() { mutableState.value = state.value.copy(notice = null) }
}
