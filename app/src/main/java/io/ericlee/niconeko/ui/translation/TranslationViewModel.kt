package io.ericlee.niconeko.ui.translation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ericlee.niconeko.data.translation.TranslationCoordinator
import io.ericlee.niconeko.data.translation.TranslationRepository
import io.ericlee.niconeko.data.translation.TranslationState
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Shared by feed and details; detail content is served before queued feed titles. */
class TranslationViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = TranslationRepository(File(application.cacheDir, "translations"))
    private val coordinator = TranslationCoordinator(
        scope = viewModelScope,
        translateText = repository::translate,
        peekMemory = repository::peekCached,
        clearBackingCache = repository::clearCache,
    )
    val clearingCache: StateFlow<Boolean> = coordinator.clearingCache

    fun stateFor(text: String): StateFlow<TranslationState?> = coordinator.stateFor(text)

    fun translate(text: String) = coordinator.translate(text, priority = false)

    fun translate(text: String, priority: Boolean) = coordinator.translate(text, priority)

    fun retry(text: String) = coordinator.retry(text)

    /** Used when opening details or disabling automatic translation; successful cache is retained. */
    fun cancelPending() = coordinator.cancelPending()

    fun clearCache() = coordinator.clearCache()
}
