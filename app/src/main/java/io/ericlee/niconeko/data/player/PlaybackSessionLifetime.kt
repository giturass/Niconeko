package io.ericlee.niconeko.data.player

import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel

/** Invalidates the session immediately; socket shutdown must never run on the UI thread. */
internal class PlaybackSessionLifetime(
    private val closeLocal: () -> Unit,
    private val closeNetwork: () -> Unit,
    private val cleanupDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Closeable {
    private val lock = Any()
    private var closed = false
    private var cleanup: Deferred<Unit>? = null

    fun <T> whileOpen(action: () -> T): T = synchronized(lock) {
        if (closed) throw CancellationException("播放会话已关闭")
        action()
    }

    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        try {
            closeLocal()
        } finally {
            // This task outlives the removed player composition. Its failure remains observable
            // through awaitClosed, and the scope releases itself when the task has finished.
            val scope = CoroutineScope(SupervisorJob() + cleanupDispatcher)
            cleanup = scope.async { closeNetwork() }.also { task ->
                task.invokeOnCompletion { scope.cancel() }
            }
        }
    }

    internal suspend fun awaitClosed() {
        val task = synchronized(lock) { checkNotNull(cleanup) { "播放会话尚未关闭" } }
        task.await()
    }
}
