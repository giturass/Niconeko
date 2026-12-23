package io.ericlee.niconeko.ui.translation

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ericlee.niconeko.data.preferences.AppPreferences
import io.ericlee.niconeko.data.translation.TranslationApiConfig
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
        initialApiConfig = AppPreferences.readTranslationApiConfig(
            application.getSharedPreferences("niconeko", Context.MODE_PRIVATE),
        ),
    )
    private val coordinator = TranslationCoordinator(
        scope = viewModelScope,
        translateText = repository::translate,
        translateBatch = repository::translateBatch,
        peekMemory = repository::peekCached,
        clearBackingCache = repository::clearCache,
        isCustomEndpoint = repository::isCustomEndpoint,
    )
    val clearingCache: StateFlow<Boolean> = coordinator.clearingCache
    val revision: StateFlow<Long> = coordinator.revision

    fun stateFor(text: String): StateFlow<TranslationState?> = coordinator.stateFor(text)

    fun peekCached(text: String): String? =
        if (clearingCache.value) null else repository.peekCached(text)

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
                if (repository.isCustomEndpoint()) "无法连接自定义翻译服务，请检查网络或设置。"
                else "无法连接 Bilibili 翻译服务，请稍后重试。",
            )
        }
    }

    /** Used when opening details or disabling automatic translation; successful cache is retained. */
    fun cancelPending() = coordinator.cancelPending()

    fun updateApiConfig(config: TranslationApiConfig) {
        if (repository.updateApiConfig(config)) {
            coordinator.onConfigChanged()
        }
    }

    suspend fun testApiConnection(config: TranslationApiConfig): Result<String> = try {
        Result.success(repository.testConnection(config))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: TranslationException) {
        Result.failure(error)
    } catch (_: SocketTimeoutException) {
        Result.failure(TranslationException("连接测试超时，请检查网络或接口地址。"))
    } catch (_: Exception) {
        Result.failure(TranslationException("无法连接到目标翻译服务，请检查地址与网络。"))
    }

    fun clearCache() = coordinator.clearCache()
}
