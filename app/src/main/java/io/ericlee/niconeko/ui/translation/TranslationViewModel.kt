package io.ericlee.niconeko.ui.translation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ericlee.niconeko.data.translation.TranslationCoordinator
import io.ericlee.niconeko.data.translation.TranslationException
import io.ericlee.niconeko.data.translation.TranslationRepository
import io.ericlee.niconeko.data.translation.TranslationState
import io.ericlee.niconeko.data.translation.isNonTranslatableComment
import java.io.File
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** Shared by feed and details; detail content is served before queued feed titles. */
class TranslationViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = TranslationRepository(
        cacheDirectory = File(application.cacheDir, "translations"),
    )
    private val coordinator = TranslationCoordinator(
        scope = viewModelScope,
        translateText = repository::translate,
        translateBatch = repository::translateBatch,
        peekMemory = repository::peekCached,
        clearBackingCache = repository::clearCache,
    )
    val clearingCache: StateFlow<Boolean> = coordinator.clearingCache
    val revision: StateFlow<Long> = coordinator.revision
    val cacheRevision: StateFlow<Long> = coordinator.cacheRevision

    fun stateFor(text: String): StateFlow<TranslationState?> = coordinator.stateFor(text)

    fun peekCached(text: String): String? = if (clearingCache.value) null else repository.peekCached(text)

    fun translate(text: String) = coordinator.translate(text, priority = false)

    fun translate(text: String, priority: Boolean) = coordinator.translate(text, priority)

    fun translateComment(text: String) = coordinator.translateComment(text)

    fun updateDanmakuBatch(texts: List<String>) = coordinator.updateDanmakuBatch(texts)

    fun retry(text: String) = coordinator.retry(text)

    suspend fun translateToJapanese(text: String): String {
        if (isNonTranslatableComment(text)) return text
        return try {
            repository.translateToJapanese(text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: TranslationException) {
            throw error
        } catch (_: SocketTimeoutException) {
            throw TranslationException("翻译请求超时，请重试。")
        } catch (_: Exception) {
            throw TranslationException(
                "无法连接 Bilibili 翻译服务，请稍后重试。",
            )
        }
    }

    /** Used when opening details or disabling automatic translation; successful cache is retained. */
    fun cancelPending() = coordinator.cancelPending()

    fun setForeground(active: Boolean) = coordinator.setForeground(active)

    fun clearCache() = coordinator.clearCache()
}
