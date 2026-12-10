package io.ericlee.niconeko.data.translation

import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Single-concurrency translation queue with per-key [StateFlow] delivery.
 *
 * Scoped flows ensure that finishing one title or tag only invalidates the composable displaying
 * that exact text instead of recomposing every visible card on screen.
 */
class TranslationCoordinator(
    private val scope: CoroutineScope,
    private val translateText: suspend (String) -> String,
    private val peekMemory: (String) -> String? = { null },
    private val clearBackingCache: suspend () -> Unit = {},
    private val isCustomEndpoint: () -> Boolean = { false },
    private val maxEntries: Int = 256,
    private val maxPending: Int = 128,
) {
    private val states = LinkedHashMap<String, TranslationState>(32, 0.75f, true)
    private val flows = HashMap<String, MutableStateFlow<TranslationState?>>()
    private val mutableClearingCache = MutableStateFlow(false)
    val clearingCache: StateFlow<Boolean> = mutableClearingCache.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    private val pending = LinkedHashSet<String>()
    private val priorityPending = LinkedHashSet<String>()
    private var activeText: String? = null
    private var worker: Job? = null
    private var cacheClearJob: Job? = null
    private var generation = 0

    fun stateFor(text: String): StateFlow<TranslationState?> {
        if (text.isBlank()) return BLANK_STATE
        val existing = flows[text]
        if (existing != null) {
            if (existing.value == null) {
                val cached = states[text] ?: peekMemory(text)?.let {
                    TranslationState(translated = it).also { resolved -> putState(text, resolved) }
                }
                if (cached != null) existing.value = cached
            }
            return existing.asStateFlow()
        }
        val initial = states[text] ?: peekMemory(text)?.let {
            TranslationState(translated = it).also { resolved -> putState(text, resolved) }
        }
        val created = MutableStateFlow(initial)
        flows[text] = created
        if (flows.size > maxEntries * 2) pruneUnsubscribedFlows()
        return created.asStateFlow()
    }

    fun translate(text: String, priority: Boolean = false) {
        if (text.isBlank()) return
        val state = states[text]
        if (state != null) {
            if (priority && state.loading && pending.remove(text)) priorityPending.add(text)
            return
        }
        peekMemory(text)?.let { cached ->
            update(text, TranslationState(translated = cached))
            return
        }
        enqueue(text, priority)
    }

    fun retry(text: String) {
        if (text.isBlank() || states[text]?.loading == true) return
        enqueue(text, priority = true)
    }

    /** Used when opening details or disabling automatic translation; successful cache is retained. */
    fun cancelPending() {
        generation++
        worker?.cancel()
        worker = null
        activeText = null
        pending.clear()
        priorityPending.clear()
        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.loading) {
                iterator.remove()
                flows[entry.key]?.value = null
            }
        }
        pruneUnsubscribedFlows()
    }

    /** Cancel in-flight work and clear previous error states when API settings change. */
    fun onConfigChanged() {
        cancelPending()
        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.error != null) {
                iterator.remove()
                flows[entry.key]?.value = null
            }
        }
        pruneUnsubscribedFlows()
    }

    fun clearCache() {
        if (cacheClearJob?.isActive == true) return
        cancelPending()
        states.clear()
        flows.values.forEach { it.value = null }
        pruneUnsubscribedFlows()
        mutableRevision.value += 1
        mutableClearingCache.value = true
        val clearing = scope.launch(start = CoroutineStart.LAZY) {
            try {
                clearBackingCache()
            } finally {
                cacheClearJob = null
                mutableClearingCache.value = false
                // New screen requests may have arrived during disk IO; keep their states intact.
                startWorker()
            }
        }
        cacheClearJob = clearing
        clearing.start()
    }

    private fun enqueue(text: String, priority: Boolean) {
        if (pending.size + priorityPending.size >= maxPending) {
            val oldest = pending.firstOrNull()
            if (oldest != null) {
                pending.remove(oldest)
                states.remove(oldest)
                flows[oldest]?.value = null
            } else return
        }
        update(text, TranslationState(loading = true))
        if (priority) priorityPending.add(text) else pending.add(text)
        startWorker()
    }

    private fun startWorker() {
        if (cacheClearJob?.isActive == true) return
        if (worker?.isActive == true) return
        val startedGeneration = generation
        val newWorker = scope.launch(start = CoroutineStart.LAZY) {
            try {
                while (true) {
                    val queue = if (priorityPending.isNotEmpty()) priorityPending else pending
                    val text = queue.firstOrNull() ?: break
                    queue.remove(text)
                    activeText = text
                    try {
                        val translated = translateText(text)
                        if (generation == startedGeneration) {
                            update(text, TranslationState(translated = translated))
                            mutableRevision.value += 1
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (generation == startedGeneration) update(text, TranslationState(error = when (error) {
                            is TranslationException -> error.message
                            is SocketTimeoutException -> "翻译请求超时，请重试。"
                            else -> if (isCustomEndpoint()) "无法连接自定义翻译服务，暂时显示原文。" else "无法连接 Bilibili 翻译服务，暂时显示原文。"
                        }))
                    }
                    activeText = null
                }
            } finally {
                if (generation == startedGeneration) {
                    worker = null
                    activeText = null
                }
            }
        }
        worker = newWorker
        newWorker.start()
    }

    private fun update(text: String, state: TranslationState) {
        putState(text, state)
        flows[text]?.value = state
    }

    private fun putState(text: String, state: TranslationState) {
        states.remove(text)
        states[text] = state
        while (states.size > maxEntries) {
            val stale = states.entries.firstOrNull { it.key != text && !it.value.loading } ?: break
            states.remove(stale.key)
            flows[stale.key]?.let { flow ->
                if (flow.subscriptionCount.value == 0) flows.remove(stale.key)
            }
        }
    }

    private fun pruneUnsubscribedFlows() {
        val iterator = flows.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.subscriptionCount.value == 0 && entry.key !in states) {
                iterator.remove()
            }
        }
    }

    companion object {
        private val BLANK_STATE: StateFlow<TranslationState?> = MutableStateFlow<TranslationState?>(null).asStateFlow()
    }
}
