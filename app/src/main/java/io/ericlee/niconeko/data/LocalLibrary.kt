package io.ericlee.niconeko.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Device-local library only. It does not imply a Niconico account or cloud sync. */
class LocalLibrary(private val preferences: SharedPreferences) {
    private val json = sharedJson
    private val mutableFavorites = MutableStateFlow(readVideos("favorites"))
    private val mutableHistory = MutableStateFlow(readVideos("history").take(HISTORY_LIMIT))
    private val mutableWatchLater = MutableStateFlow(readVideos("watch_later"))
    private val mutableSearchHistory = MutableStateFlow(readSearchHistory())
    private val mutableSettings = MutableStateFlow(
        AppSettings(
            themeMode = ThemeMode.entries.find { it.name == preferences.getString("theme", null) }
                ?: ThemeMode.System,
            dynamicColor = preferences.getBoolean("dynamic_color", true),
            autoTranslate = preferences.getBoolean("auto_translate", true),
            compactCards = preferences.getBoolean("compact_cards", true),
        ),
    )

    val favorites: StateFlow<List<Video>> = mutableFavorites.asStateFlow()
    val history: StateFlow<List<Video>> = mutableHistory.asStateFlow()
    val watchLater: StateFlow<List<Video>> = mutableWatchLater.asStateFlow()
    val searchHistory: StateFlow<List<String>> = mutableSearchHistory.asStateFlow()
    val settings: StateFlow<AppSettings> = mutableSettings.asStateFlow()

    fun toggleFavorite(video: Video) {
        if (!videoIdPattern.matches(video.id)) return
        val current = mutableFavorites.value
        val next = if (current.any { it.id == video.id }) current.filterNot { it.id == video.id }
            else listOf(video) + current
        saveVideos("favorites", next)
        mutableFavorites.value = next
    }

    fun recordWatch(video: Video) {
        if (!videoIdPattern.matches(video.id)) return
        val next = synchronized(historyLock) {
            val updated = (listOf(video) + mutableHistory.value.filterNot { it.id == video.id }).take(HISTORY_LIMIT)
            saveVideos("history", updated)
            updated
        }
        mutableHistory.value = next
    }

    fun clearHistory() {
        synchronized(historyLock) {
            preferences.edit().remove("history").apply()
        }
        mutableHistory.value = emptyList()
    }

    fun toggleWatchLater(video: Video) {
        if (!videoIdPattern.matches(video.id)) return
        val current = mutableWatchLater.value
        val next = if (current.any { it.id == video.id }) current.filterNot { it.id == video.id }
            else (listOf(video) + current).take(500)
        saveVideos("watch_later", next)
        mutableWatchLater.value = next
    }

    fun recordSearch(query: String) {
        val normalized = query.trim().take(200)
        if (normalized.isBlank()) return
        val next = (listOf(normalized) + mutableSearchHistory.value.filterNot { it == normalized }).take(20)
        preferences.edit().putString("search_history", json.encodeToString(next)).apply()
        mutableSearchHistory.value = next
    }

    fun clearSearchHistory() {
        preferences.edit().remove("search_history").apply()
        mutableSearchHistory.value = emptyList()
    }

    private fun readSearchHistory(): List<String> = runCatching {
        json.decodeFromString<List<String>>(preferences.getString("search_history", "[]") ?: "[]")
            .map { it.trim().take(200) }.filter { it.isNotEmpty() }.distinct().take(20)
    }.getOrDefault(emptyList())

    fun setAutoTranslate(enabled: Boolean) {
        preferences.edit().putBoolean("auto_translate", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(autoTranslate = enabled)
    }

    fun setCompactCards(enabled: Boolean) {
        preferences.edit().putBoolean("compact_cards", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(compactCards = enabled)
    }

    fun setThemeMode(mode: ThemeMode) {
        preferences.edit().putString("theme", mode.name).apply()
        mutableSettings.value = mutableSettings.value.copy(themeMode = mode)
    }

    fun setDynamicColor(enabled: Boolean) {
        preferences.edit().putBoolean("dynamic_color", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(dynamicColor = enabled)
    }

    private fun readVideos(key: String): List<Video> = decodeVideos(preferences.getString(key, "[]"))

    private fun saveVideos(key: String, videos: List<Video>) {
        preferences.edit().putString(key, json.encodeToString(videos)).apply()
    }

    companion object {
        const val HISTORY_LIMIT = 200
        private val sharedJson = Json { ignoreUnknownKeys = true }
        private val historyLock = Any()

        /** Lightweight history-only update safe to call on a background thread without loading other library lists. */
        fun recordWatchOnly(preferences: SharedPreferences, video: Video) {
            if (!videoIdPattern.matches(video.id)) return
            synchronized(historyLock) {
                val current = decodeVideos(preferences.getString("history", "[]"))
                val next = (listOf(video) + current.filterNot { it.id == video.id }).take(HISTORY_LIMIT)
                preferences.edit().putString("history", sharedJson.encodeToString(next)).apply()
            }
        }

        private fun decodeVideos(raw: String?): List<Video> = try {
            sharedJson.decodeFromString<List<Video>>(raw ?: "[]")
                .filter { videoIdPattern.matches(it.id) }
                .distinctBy { it.id }
        } catch (_: kotlinx.serialization.SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }
}
