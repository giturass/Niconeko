package io.ericlee.niconeko.data.player

import android.content.SharedPreferences
import java.util.concurrent.Executors
import androidx.core.content.edit
import io.ericlee.niconeko.data.videoIdPattern
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class SavedPlaybackPosition(
    val id: String,
    val positionMs: Long,
    val updatedAtMs: Long,
)

/**
 * Bounded LRU store for per-video resume positions.
 *
 * Migrates legacy bare `<videoId>` Long entries out of the shared `playback` preferences so the
 * backing XML file never grows without bound while preserving non-position preferences such as
 * `speed`, `repeat_mode`, and `max_video_height`.
 */
internal class PlaybackPositionStore(
    private val preferences: SharedPreferences,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val now: () -> Long = System::currentTimeMillis,
    private val writeInBackground: ((() -> Unit) -> Unit) = { it() },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val entries = LinkedHashMap<String, SavedPlaybackPosition>(32, 0.75f, true)
    private var loaded = false
    private var pendingWrite: List<SavedPlaybackPosition>? = null
    private var writeQueued = false

    fun get(videoId: String): Long = synchronized(lock) {
        ensureLoaded()
        entries[videoId]?.positionMs?.coerceAtLeast(0L) ?: 0L
    }

    fun put(videoId: String, positionMs: Long) {
        synchronized(lock) {
            if (!videoIdPattern.matches(videoId)) return@synchronized
            ensureLoaded()
            val normalized = positionMs.coerceAtLeast(0L)
            if (normalized == 0L) {
                if (entries.remove(videoId) != null) persistLocked()
                return@synchronized
            }
            if (entries[videoId]?.positionMs == normalized) return@synchronized
            entries[videoId] = SavedPlaybackPosition(videoId, normalized, now())
            evictLocked()
            persistLocked()
        }
    }

    fun size(): Int = synchronized(lock) {
        ensureLoaded()
        entries.size
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = preferences.getString(KEY_ENTRIES, null)
        if (!raw.isNullOrBlank()) {
            val decoded = runCatching { json.decodeFromString<List<SavedPlaybackPosition>>(raw) }
                .getOrDefault(emptyList())
            decoded.asSequence()
                .filter { videoIdPattern.matches(it.id) && it.positionMs > 0L }
                .sortedBy { it.updatedAtMs }
                .forEach { entries[it.id] = it }
        }
        // Migrate legacy bare videoId keys once and remove them from SharedPreferences.
        val legacyKeys = ArrayList<String>()
        val all = preferences.all
        for ((key, value) in all) {
            if (key == KEY_ENTRIES || !videoIdPattern.matches(key)) continue
            legacyKeys.add(key)
            val position = (value as? Long)?.coerceAtLeast(0L) ?: 0L
            if (position > 0L && key !in entries) {
                entries[key] = SavedPlaybackPosition(key, position, now())
            }
        }
        evictLocked()
        if (legacyKeys.isNotEmpty()) {
            preferences.edit {
                legacyKeys.forEach { remove(it) }
                putString(KEY_ENTRIES, encodeLocked())
            }
        }
    }

    private fun evictLocked() {
        val limit = maxEntries.coerceAtLeast(1)
        while (entries.size > limit) {
            val eldest = entries.entries.iterator().next().key
            entries.remove(eldest)
        }
    }

    private fun persistLocked() {
        pendingWrite = entries.values.toList()
        if (writeQueued) return
        writeQueued = true
        writeInBackground {
            while (true) {
                val snapshot = synchronized(lock) {
                    val latest = pendingWrite
                    pendingWrite = null
                    if (latest == null) writeQueued = false
                    latest
                } ?: break
                val encoded = json.encodeToString(snapshot)
                synchronized(lock) {
                    if (pendingWrite == null) runCatching { preferences.edit { putString(KEY_ENTRIES, encoded) } }
                }
            }
        }
    }

    private fun encodeLocked(): String = json.encodeToString(entries.values.toList())

    companion object {
        private val writer = Executors.newSingleThreadExecutor { task ->
            Thread(task, "playback-position-writer").apply { isDaemon = true }
        }
        private var sharedInstance: PlaybackPositionStore? = null

        @Synchronized
        fun shared(preferences: SharedPreferences): PlaybackPositionStore {
            sharedInstance?.takeIf { it.preferences === preferences }?.let { return it }
            return PlaybackPositionStore(preferences, writeInBackground = { writer.execute(it) })
                .also { sharedInstance = it }
        }

        internal const val KEY_ENTRIES = "playback_positions_v2"
        internal const val DEFAULT_MAX_ENTRIES = 300
    }
}
