package io.ericlee.niconeko.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SearchSuggestionState(
    val query: String = "",
    val candidates: List<String> = emptyList(),
    val error: String? = null,
)

class SearchSuggestionController(
    private val source: SearchSuggestionSource,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(SearchSuggestionState())
    val state = mutableState.asStateFlow()
    private val cache = LinkedHashMap<String, List<String>>()
    private var request: Job? = null
    private var generation = 0L

    fun submit(query: String) {
        cancel()
        if (query.isBlank() || query.length > SearchSuggestionRepository.MAX_QUERY_LENGTH) return
        cache[query]?.let { candidates ->
            cache.remove(query)
            cache[query] = candidates
            mutableState.value = SearchSuggestionState(query, candidates)
            return
        }
        mutableState.value = SearchSuggestionState(query)
        val currentGeneration = generation
        request = scope.launch {
            try {
                delay(200)
                val candidates = source.suggest(query).distinct().take(10)
                if (currentGeneration != generation) return@launch
                cache[query] = candidates
                while (cache.size > 5) cache.remove(cache.keys.first())
                mutableState.value = SearchSuggestionState(query, candidates)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (currentGeneration == generation) {
                    mutableState.value = SearchSuggestionState(query, error = "联想词加载失败")
                }
            }
        }
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        mutableState.value = SearchSuggestionState()
    }
}
