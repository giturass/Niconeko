package io.ericlee.niconeko.data.preferences

import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.data.translation.TranslationApiConfig

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Local appearance, browsing preferences and bounded search history. */
class AppPreferences(private val preferences: SharedPreferences) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutableSearchHistory = MutableStateFlow(readSearchHistory())
    private val mutableSettings = MutableStateFlow(
        AppSettings(
            themeMode = ThemeMode.entries.find { it.name == preferences.getString("theme", null) }
                ?: ThemeMode.System,
            dynamicColor = preferences.getBoolean("dynamic_color", true),
            autoTranslate = preferences.getBoolean("auto_translate", true),
            compactCards = preferences.getBoolean("compact_cards", true),
            translationApi = readTranslationApiConfig(preferences),
        ),
    )

    val searchHistory: StateFlow<List<String>> = mutableSearchHistory.asStateFlow()
    val settings: StateFlow<AppSettings> = mutableSettings.asStateFlow()

    init {
        // Retire the old device-only viewing list without reading or uploading it.
        if (preferences.contains("history")) preferences.edit().remove("history").apply()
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

    fun setTranslationApi(endpoint: String, apiKey: String) {
        val config = TranslationApiConfig(endpoint = endpoint.trim(), apiKey = apiKey.trim())
        val editor = preferences.edit()
        if (config.isCustomEndpoint) editor.putString(KEY_TRANSLATION_API_URL, config.normalizedEndpoint)
        else editor.remove(KEY_TRANSLATION_API_URL)
        if (config.hasApiKey) editor.putString(KEY_TRANSLATION_API_KEY, config.normalizedApiKey)
        else editor.remove(KEY_TRANSLATION_API_KEY)
        editor.apply()
        mutableSettings.value = mutableSettings.value.copy(translationApi = config)
    }

    companion object {
        private const val KEY_TRANSLATION_API_URL = "translation_api_url"
        private const val KEY_TRANSLATION_API_KEY = "translation_api_key"

        fun readTranslationApiConfig(preferences: SharedPreferences): TranslationApiConfig = TranslationApiConfig(
            endpoint = preferences.getString(KEY_TRANSLATION_API_URL, null).orEmpty().trim(),
            apiKey = preferences.getString(KEY_TRANSLATION_API_KEY, null).orEmpty().trim(),
        )
    }
}
