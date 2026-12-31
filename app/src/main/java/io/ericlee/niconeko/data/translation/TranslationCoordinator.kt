package io.ericlee.niconeko.data.translation

import java.net.SocketTimeoutException
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private val translateBatch: (suspend (List<String>) -> Map<String, String>)? = null,
    private val peekMemory: (String) -> String? = { null },
    private val clearBackingCache: suspend () -> Unit = {},
    private val maxEntries: Int = 1024,
    private val maxPending: Int = 128,
    private val maxBatchSize: Int = TranslationRepository.MAX_BATCH_ITEMS,
    private val batchCoalesceDelayMs: Long = 150L,
    private val danmakuFailureCooldownMs: Long = 15_000L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val states = LinkedHashMap<String, TranslationState>(32, 0.75f, true)
    private val flows = HashMap<String, MutableStateFlow<TranslationState?>>()
    private val retainedFlows = HashMap<String, WeakReference<MutableStateFlow<TranslationState?>>>()
    private fun flowFor(text: String): MutableStateFlow<TranslationState?>? = flows[text] ?: retainedFlows[text]?.get()
    private val mutableClearingCache = MutableStateFlow(false)
    val clearingCache: StateFlow<Boolean> = mutableClearingCache.asStateFlow()
    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()
    private val mutableCacheRevision = MutableStateFlow(0L)
    val cacheRevision: StateFlow<Long> = mutableCacheRevision.asStateFlow()

    private fun cached(text: String): String? = if (mutableClearingCache.value) null else peekMemory(text)

    private val pending = LinkedHashSet<String>()
    private val priorityPending = LinkedHashSet<String>()
    private val danmakuPending = LinkedHashSet<String>()
    private val commentListPending = LinkedHashSet<String>()
    private val danmakuCooldownUntil = LinkedHashMap<String, Long>()
    private val activeTexts = HashSet<String>()
    private var worker: Job? = null
    private var cacheClearJob: Job? = null
    private var generation = 0
    private var foreground = true
    private val pausedRequests = LinkedHashMap<String, Boolean>()

    private fun rememberPaused(text: String, priority: Boolean) {
        if (text.isNotBlank() && (text in pausedRequests || pausedRequests.size < maxPending)) {
            pausedRequests[text] = priority || pausedRequests[text] == true
        }
    }

    fun setForeground(active: Boolean) {
        if (foreground == active) return
        foreground = active
        if (!active) {
            priorityPending.forEach { rememberPaused(it, true) }
            pending.forEach { rememberPaused(it, false) }
            commentListPending.forEach { rememberPaused(it, false) }
            activeTexts.forEach { rememberPaused(it, true) }
            cancelWork()
        } else {
            val interrupted = pausedRequests.toMap()
            pausedRequests.clear()
            interrupted.forEach { (text, priority) -> translate(text, priority) }
        }
    }

    fun cancelPending() { pausedRequests.clear(); cancelWork() }

    fun stateFor(text: String): StateFlow<TranslationState?> {
        if (text.isBlank()) return BLANK_STATE
        val existing = flowFor(text)
        if (existing != null) {
            flows[text] = existing
            val cached = states[text] ?: cached(text)?.let {
                TranslationState(translated = it).also { resolved -> putState(text, resolved) }
            }
            existing.value = cached
            if (flows.size > maxEntries * 2 || retainedFlows.size > maxEntries * 2) pruneUnsubscribedFlows(protectedText = text)
            return existing.asStateFlow()
        }
        val initial = states[text] ?: cached(text)?.let {
            TranslationState(translated = it).also { resolved -> putState(text, resolved) }
        }
        val created = MutableStateFlow(initial)
        flows[text] = created
        retainedFlows[text] = WeakReference(created)
        if (flows.size > maxEntries * 2 || retainedFlows.size > maxEntries * 2) pruneUnsubscribedFlows(protectedText = text)
        return created.asStateFlow()
    }

    fun translate(text: String, priority: Boolean = false) {
        if (!foreground) { rememberPaused(text, priority); return }
        if (text.isBlank()) return
        val state = states[text]
        if (state != null) {
            if (priority && state.loading && (pending.remove(text) || commentListPending.remove(text))) {
                priorityPending.add(text)
            }
            return
        }
        cached(text)?.let { cached ->
            update(text, TranslationState(translated = cached))
            return
        }
        enqueue(text, priority)
    }

    /** Enqueue a visible comment list item to be translated together in a single batch request. */
    fun translateComment(text: String) {
        if (!foreground) { rememberPaused(text, false); return }
        if (text.isBlank()) return
        if (states[text] != null || text in activeTexts) return
        cached(text)?.let { cached ->
            update(text, TranslationState(translated = cached))
            return
        }
        if (commentListPending.size >= maxPending) {
            val oldest = commentListPending.firstOrNull()
            if (oldest != null) {
                commentListPending.remove(oldest)
                if (states[oldest]?.loading == true) {
                    states.remove(oldest)
                    flows[oldest]?.value = null
                }
            }
        }
        update(text, TranslationState(loading = true))
        commentListPending.add(text)
        startWorker()
    }

    /**
     * Replace the pending danmaku batch with the latest playback window so stale comments that
     * already scrolled past are dropped immediately instead of wasting network requests.
     */
    fun updateDanmakuBatch(texts: List<String>) {
        if (!foreground) return
        danmakuPending.clear()
        if (texts.isEmpty()) return
        val now = nowMs()
        for (text in texts) {
            if (danmakuPending.size >= maxBatchSize) break
            if (text.isBlank() || text in activeTexts) continue
            val cooldownUntil = danmakuCooldownUntil[text]
            if (cooldownUntil != null) {
                if (now < cooldownUntil) continue
                danmakuCooldownUntil.remove(text)
            }
            val existing = states[text]
            if (existing?.translated != null || existing?.loading == true) continue
            val cached = cached(text)
            if (cached != null) {
                update(text, TranslationState(translated = cached))
                continue
            }
            danmakuPending.add(text)
        }
        if (danmakuPending.isNotEmpty()) startWorker()
    }

    fun retry(text: String) {
        if (!foreground) { rememberPaused(text, true); return }
        if (text.isBlank() || states[text]?.loading == true) return
        enqueue(text, priority = true)
    }

    /** Used when opening details or disabling automatic translation; successful cache is retained. */
    private fun cancelWork() {
        generation++
        worker?.cancel()
        worker = null
        activeTexts.clear()
        pending.clear()
        priorityPending.clear()
        danmakuPending.clear()
        commentListPending.clear()
        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.loading) {
                iterator.remove()
                flowFor(entry.key)?.value = null
            }
        }
        pruneUnsubscribedFlows()
    }

    fun clearCache() {
        if (cacheClearJob?.isActive == true) return
        cancelPending()
        danmakuCooldownUntil.clear()
        states.clear()
        retainedFlows.values.forEach { it.get()?.value = null }
        pruneUnsubscribedFlows()
        mutableClearingCache.value = true
        mutableRevision.value += 1
        mutableCacheRevision.value += 1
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
                    val priorityItem = priorityPending.firstOrNull()
                    if (priorityItem != null) {
                        priorityPending.remove(priorityItem)
                        runSingle(priorityItem, startedGeneration)
                        continue
                    }
                    if (danmakuPending.isNotEmpty()) {
                        if (danmakuPending.size < maxBatchSize && batchCoalesceDelayMs > 0L) {
                            delay(batchCoalesceDelayMs)
                            if (generation != startedGeneration) break
                            if (priorityPending.isNotEmpty()) continue
                        }
                        if (danmakuPending.isEmpty()) continue
                        val batch = drainBatch(danmakuPending)
                        runBatch(batch, startedGeneration, reportErrors = false)
                        continue
                    }
                    if (commentListPending.isNotEmpty()) {
                        if (commentListPending.size < maxBatchSize && batchCoalesceDelayMs > 0L) {
                            delay(batchCoalesceDelayMs)
                            if (generation != startedGeneration) break
                            if (priorityPending.isNotEmpty() || danmakuPending.isNotEmpty()) continue
                        }
                        if (commentListPending.isEmpty()) continue
                        val batch = drainNewestBatch(commentListPending)
                        runBatch(batch, startedGeneration, reportErrors = true)
                        continue
                    }
                    val normalItem = pending.firstOrNull() ?: break
                    pending.remove(normalItem)
                    runSingle(normalItem, startedGeneration)
                }
            } finally {
                if (generation == startedGeneration) {
                    worker = null
                    activeTexts.clear()
                }
            }
        }
        worker = newWorker
        newWorker.start()
    }

    private fun drainBatch(queue: LinkedHashSet<String>): List<String> {
        val batch = ArrayList<String>(minOf(queue.size, maxBatchSize))
        val iterator = queue.iterator()
        while (iterator.hasNext() && batch.size < maxBatchSize) {
            batch.add(iterator.next())
            iterator.remove()
        }
        return batch
    }

    private fun drainNewestBatch(queue: LinkedHashSet<String>): List<String> {
        val size = minOf(queue.size, maxBatchSize)
        if (size == 0) return emptyList()
        if (queue.size <= maxBatchSize) {
            val batch = ArrayList<String>(queue)
            queue.clear()
            return batch
        }
        val items = queue.toList()
        val batch = items.subList(items.size - size, items.size).toList()
        for (item in batch) queue.remove(item)
        return batch
    }

    private fun markDanmakuCooldown(text: String) {
        if (danmakuFailureCooldownMs <= 0L) return
        danmakuCooldownUntil.remove(text)
        danmakuCooldownUntil[text] = nowMs() + danmakuFailureCooldownMs
        while (danmakuCooldownUntil.size > maxEntries) {
            val oldest = danmakuCooldownUntil.keys.firstOrNull() ?: break
            danmakuCooldownUntil.remove(oldest)
        }
    }

    private suspend fun runSingle(text: String, startedGeneration: Int) {
        activeTexts.add(text)
        try {
            val translated = translateText(text)
            if (generation == startedGeneration) {
                update(text, TranslationState(translated = translated))
                mutableRevision.value += 1
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (generation == startedGeneration) update(text, TranslationState(error = errorMessage(error)))
        } finally {
            activeTexts.remove(text)
        }
    }

    private suspend fun runBatch(batch: List<String>, startedGeneration: Int, reportErrors: Boolean) {
        if (batch.isEmpty()) return
        val batchExecutor = translateBatch
        if (batchExecutor == null || batch.size == 1) {
            for (item in batch) {
                if (generation != startedGeneration) return
                if (reportErrors) {
                    runSingle(item, startedGeneration)
                } else {
                    activeTexts.add(item)
                    try {
                        val translated = translateText(item)
                        if (generation == startedGeneration) {
                            update(item, TranslationState(translated = translated))
                            mutableRevision.value += 1
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Danmaku overlay stays on original text without sticking an error state.
                        if (generation == startedGeneration) markDanmakuCooldown(item)
                    } finally {
                        activeTexts.remove(item)
                    }
                }
            }
            return
        }
        activeTexts.addAll(batch)
        try {
            val translatedMap = batchExecutor(batch)
            if (generation == startedGeneration) {
                var resolvedAny = false
                for (item in batch) {
                    val translated = translatedMap[item]
                    if (translated != null) {
                        update(item, TranslationState(translated = translated))
                        resolvedAny = true
                    } else if (reportErrors && states[item]?.loading == true) {
                        states.remove(item)
                        flowFor(item)?.value = null
                    } else if (!reportErrors) {
                        markDanmakuCooldown(item)
                    }
                }
                if (resolvedAny) mutableRevision.value += 1
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (generation == startedGeneration) {
                if (reportErrors) {
                    val message = errorMessage(error)
                    for (item in batch) update(item, TranslationState(error = message))
                } else {
                    for (item in batch) markDanmakuCooldown(item)
                }
            }
        } finally {
            activeTexts.removeAll(batch.toSet())
        }
    }

    private fun errorMessage(error: Exception): String = when (error) {
        is TranslationException -> error.message ?: "翻译失败，请重试。"
        is SocketTimeoutException -> "翻译请求超时，请重试。"
        else -> "无法连接 Bilibili 翻译服务，暂时显示原文。"
    }

    private fun update(text: String, state: TranslationState) {
        putState(text, state)
        flowFor(text)?.value = state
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

    private fun pruneUnsubscribedFlows(protectedText: String? = null) {
        val iterator = flows.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != protectedText && entry.value.subscriptionCount.value == 0 && entry.key !in states) {
                iterator.remove()
            }
        }
        val retained = retainedFlows.entries.iterator()
        while (retained.hasNext()) {
            if (retained.next().value.get() == null) retained.remove()
        }
    }

    companion object {
        private val BLANK_STATE: StateFlow<TranslationState?> = MutableStateFlow<TranslationState?>(null).asStateFlow()
    }
}
