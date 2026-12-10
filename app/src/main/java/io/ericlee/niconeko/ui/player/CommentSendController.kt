package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.CommentPostRepository
import io.ericlee.niconeko.data.comments.parseCommentCommands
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
    val commands: String = "184",
    val positionMs: Long = 0,
    val sending: Boolean = false,
    val translating: Boolean = false,
    val originalBody: String? = null,
    val translatedSource: String? = null,
    val error: String? = null,
    val notice: String? = null,
) {
    val busy: Boolean get() = sending || translating
}

/** Owns drafts and request cancellation; the video-only pause is managed separately. */
internal class CommentSendController(
    private val scope: CoroutineScope,
    private val post: suspend (String, Long, List<String>) -> DanmakuComment?,
    private val onPosted: (DanmakuComment) -> Unit,
    private val translateToJapanese: (suspend (String) -> String)? = null,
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
        if (!state.value.busy) {
            val current = state.value
            val clearTranslated = body != current.translatedSource
            mutableState.value = current.copy(
                body = body,
                originalBody = if (body.isBlank()) null else current.originalBody,
                translatedSource = if (clearTranslated) null else current.translatedSource,
                error = null,
            )
        }
    }

    fun editCommands(commands: String) {
        if (!state.value.busy) mutableState.value = state.value.copy(commands = commands, error = null)
    }

    fun showError(message: String) {
        if (!state.value.busy) mutableState.value = state.value.copy(error = message)
    }

    fun restoreOriginalBody() {
        val current = state.value
        val original = current.originalBody ?: return
        if (current.busy) return
        mutableState.value = current.copy(
            body = original,
            originalBody = null,
            translatedSource = null,
            error = null,
        )
    }

    fun translateDraftToJapanese() {
        val translator = translateToJapanese ?: return
        val current = state.value
        if (!current.open || current.busy || current.body.isBlank()) return
        val sourceBody = current.body
        val operation = ++generation
        mutableState.value = current.copy(translating = true, error = null, notice = null)
        job = scope.launch {
            try {
                val translated = translator(sourceBody).trim()
                if (translated.isBlank()) throw IOException("翻译服务未返回有效日语译文，请重试。")
                if (operation == generation) {
                    mutableState.value = state.value.copy(
                        body = translated,
                        originalBody = current.originalBody ?: sourceBody,
                        translatedSource = translated,
                        error = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (operation == generation) {
                    mutableState.value = state.value.copy(
                        error = (error as? IOException)?.message ?: "转为日语失败，请稍后重试。",
                    )
                }
            } finally {
                if (operation == generation) {
                    job = null
                    mutableState.value = state.value.copy(translating = false)
                }
            }
        }
    }

    fun send(translateBeforeSend: Boolean = false) {
        val current = state.value
        if (!current.open || current.busy || current.body.isBlank()) return
        val shouldTranslate = translateBeforeSend &&
            translateToJapanese != null &&
            current.body != current.translatedSource
        if (!shouldTranslate && current.body.codePointCount(0, current.body.length) > CommentPostRepository.MAX_BODY_CODE_POINTS) {
            showError("弹幕最多可输入 ${CommentPostRepository.MAX_BODY_CODE_POINTS} 个字符。")
            return
        }
        val commands = try { parseCommentCommands(current.commands) }
        catch (error: IOException) { showError(error.message ?: "弹幕命令无效。"); return }
        val operation = ++generation
        mutableState.value = current.copy(
            translating = shouldTranslate,
            sending = !shouldTranslate,
            error = null,
            notice = null,
        )
        job = scope.launch {
            try {
                val payloadBody = if (shouldTranslate) {
                    val translator = translateToJapanese ?: return@launch
                    val translated = translator(current.body).trim()
                    if (operation != generation) return@launch
                    if (translated.isBlank()) throw IOException("翻译服务未返回有效日语译文，请重试。")
                    if (translated.codePointCount(0, translated.length) > CommentPostRepository.MAX_BODY_CODE_POINTS) {
                        mutableState.value = state.value.copy(
                            body = translated,
                            originalBody = current.originalBody ?: current.body,
                            translatedSource = translated,
                            error = "转为日语后超出 ${CommentPostRepository.MAX_BODY_CODE_POINTS} 个字符限制，请精简内容。",
                        )
                        return@launch
                    }
                    mutableState.value = state.value.copy(translating = false, sending = true)
                    translated
                } else {
                    current.body
                }
                if (operation != generation) return@launch
                val comment = post(payloadBody, current.positionMs, commands)
                if (operation == generation) {
                    comment?.let(onPosted)
                    mutableState.value = state.value.copy(
                        open = false,
                        body = "",
                        originalBody = null,
                        translatedSource = null,
                        notice = "弹幕已发送",
                    )
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (operation == generation) {
                    val fallback = if (state.value.translating) "转为日语失败，请稍后重试。" else "未能确认弹幕发送结果，请刷新弹幕后再试。"
                    mutableState.value = state.value.copy(error = (error as? IOException)?.message ?: fallback)
                }
            } finally {
                if (operation == generation) {
                    job = null
                    mutableState.value = state.value.copy(sending = false, translating = false)
                }
            }
        }
    }

    fun cancel() {
        generation += 1
        job?.cancel()
        job = null
        mutableState.value = state.value.copy(
            open = false,
            sending = false,
            translating = false,
            error = null,
            notice = null,
        )
    }

    fun clearNotice() { mutableState.value = state.value.copy(notice = null) }
}
