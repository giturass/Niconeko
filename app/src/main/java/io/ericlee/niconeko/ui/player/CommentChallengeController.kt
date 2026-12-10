package io.ericlee.niconeko.ui.player

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal data class CommentChallengeRequest(val id: Long, val siteKey: String, val error: String? = null)

internal class CommentChallengeController(private val timeoutMillis: Long = 45_000L) {
    private data class Pending(val result: CompletableDeferred<String?> = CompletableDeferred())
    private data class Resource(val id: Long, val release: () -> Unit)
    private val lock = Any()
    private val mutableRequest = MutableStateFlow<CommentChallengeRequest?>(null)
    val request: StateFlow<CommentChallengeRequest?> = mutableRequest.asStateFlow()
    private var generation = 0L
    private var pending: Pending? = null
    private var resource: Resource? = null

    suspend fun solve(siteKey: String): String? {
        currentCoroutineContext().ensureActive()
        if (!SITE_KEY.matches(siteKey)) throw IOException("验证参数无效，请重试。")
        val created = Pending()
        val displaced = synchronized(lock) {
            val previous = pending to takeResource()
            pending = created
            mutableRequest.value = CommentChallengeRequest(++generation, siteKey)
            previous
        }
        release(displaced.second)
        displaced.first?.result?.complete(null)
        try {
            return coroutineScope {
                val timeout = launch {
                    request.collectLatest { current ->
                        if (current != null && current.error == null && synchronized(lock) { pending === created }) {
                            delay(timeoutMillis)
                            fail(current.id, "验证超时，请重试。")
                        }
                    }
                }
                try { created.result.await() } finally { timeout.cancel() }
            }
        } finally {
            val old = synchronized(lock) {
                if (pending !== created) null else {
                    pending = null
                    mutableRequest.value = null
                    takeResource()
                }
            }
            release(old)
            created.result.cancel()
        }
    }

    fun complete(id: Long, token: String): Boolean {
        if (token.isBlank() || token.length > 8192 || token.any { it.isWhitespace() || it.code < 32 }) {
            fail(id, "验证结果无效，请重试。")
            return false
        }
        val completed = synchronized(lock) {
            val current = mutableRequest.value
            val active = pending
            if (current?.id != id || current.error != null || active == null) null else {
                pending = null
                mutableRequest.value = null
                active to takeResource()
            }
        } ?: return false
        release(completed.second)
        completed.first.result.complete(token)
        return true
    }

    fun fail(id: Long, message: String) {
        val old = synchronized(lock) {
            val current = mutableRequest.value
            if (current?.id != id || pending == null || current.error != null) null else {
                mutableRequest.value = current.copy(error = message)
                takeResource()
            }
        }
        release(old)
    }

    fun retry() {
        val old = synchronized(lock) {
            val current = mutableRequest.value
            if (current == null || pending == null) null else {
                mutableRequest.value = CommentChallengeRequest(++generation, current.siteKey)
                takeResource()
            }
        }
        release(old)
    }

    fun cancel() {
        val canceled = synchronized(lock) {
            val active = pending
            pending = null
            mutableRequest.value = null
            active to takeResource()
        }
        release(canceled.second)
        canceled.first?.result?.complete(null)
    }

    fun attachResource(id: Long, cleanup: () -> Unit) {
        val replacement = Resource(id, cleanup)
        val old = synchronized(lock) {
            val current = mutableRequest.value
            if (current?.id != id || current.error != null || pending == null) replacement else {
                val previous = resource
                resource = replacement
                previous
            }
        }
        release(old)
    }

    fun detachResource(id: Long) {
        synchronized(lock) { if (resource?.id == id) resource = null }
    }

    private fun takeResource(): Resource? = resource.also { resource = null }
    private fun release(resource: Resource?) { runCatching { resource?.release?.invoke() } }

    private companion object { val SITE_KEY = Regex("[A-Za-z0-9_-]{1,128}") }
}
