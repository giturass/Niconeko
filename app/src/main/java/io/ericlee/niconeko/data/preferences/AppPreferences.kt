package io.ericlee.niconeko.data.preferences

import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.data.translation.TranslationApiConfig

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Local appearance, browsing preferences and bounded search history. */
class AppPreferences internal constructor(
    private val preferences: SharedPreferences,
    private val apiKeyStore: SecretStore,
) {
    constructor(preferences: SharedPreferences) : this(
        preferences = preferences,
        apiKeyStore = defaultTranslationKeyStore(preferences),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val mutableSearchHistory = MutableStateFlow(readSearchHistory())
    private val mutableSettings = MutableStateFlow(
        AppSettings(
            themeMode = ThemeMode.entries.find { it.name == preferences.getString("theme", null) }
                ?: ThemeMode.System,
            dynamicColor = preferences.getBoolean("dynamic_color", true),
            autoTranslate = preferences.getBoolean("auto_translate", true),
            compactCards = preferences.getBoolean("compact_cards", true),
            translationApi = readTranslationApiConfig(preferences, apiKeyStore),
            translateComments = preferences.getBoolean(KEY_TRANSLATE_COMMENTS, false),
            translateOutgoingToJapanese = preferences.getBoolean(KEY_TRANSLATE_OUTGOING_TO_JAPANESE, false),
        ),
    )

    val searchHistory: StateFlow<List<String>> = mutableSearchHistory.asStateFlow()
    val settings: StateFlow<AppSettings> = mutableSettings.asStateFlow()

    init {
        // Retire the old device-only viewing list without reading or uploading it.
        if (preferences.contains("history")) preferences.edit { remove("history") }
    }

    fun recordSearch(query: String) {
        val normalized = query.trim().take(200)
        if (normalized.isBlank()) return
        val next = (listOf(normalized) + mutableSearchHistory.value.filterNot { it == normalized }).take(20)
        preferences.edit { putString("search_history", json.encodeToString(next)) }
        mutableSearchHistory.value = next
    }

    fun clearSearchHistory() {
        preferences.edit { remove("search_history") }
        mutableSearchHistory.value = emptyList()
    }

    private fun readSearchHistory(): List<String> = runCatching {
        json.decodeFromString<List<String>>(preferences.getString("search_history", "[]") ?: "[]")
            .map { it.trim().take(200) }.filter { it.isNotEmpty() }.distinct().take(20)
    }.getOrDefault(emptyList())

    fun setAutoTranslate(enabled: Boolean) {
        preferences.edit { putBoolean("auto_translate", enabled) }
        mutableSettings.value = mutableSettings.value.copy(autoTranslate = enabled)
    }

    fun setTranslateComments(enabled: Boolean) {
        preferences.edit { putBoolean(KEY_TRANSLATE_COMMENTS, enabled) }
        mutableSettings.value = mutableSettings.value.copy(translateComments = enabled)
    }

    fun setTranslateOutgoingToJapanese(enabled: Boolean) {
        preferences.edit { putBoolean(KEY_TRANSLATE_OUTGOING_TO_JAPANESE, enabled) }
        mutableSettings.value = mutableSettings.value.copy(translateOutgoingToJapanese = enabled)
    }

    fun setCompactCards(enabled: Boolean) {
        preferences.edit { putBoolean("compact_cards", enabled) }
        mutableSettings.value = mutableSettings.value.copy(compactCards = enabled)
    }

    fun setThemeMode(mode: ThemeMode) {
        preferences.edit { putString("theme", mode.name) }
        mutableSettings.value = mutableSettings.value.copy(themeMode = mode)
    }

    fun setDynamicColor(enabled: Boolean) {
        preferences.edit { putBoolean("dynamic_color", enabled) }
        mutableSettings.value = mutableSettings.value.copy(dynamicColor = enabled)
    }

    fun setTranslationApi(endpoint: String, apiKey: String, model: String = "") {
        val config = TranslationApiConfig(
            endpoint = endpoint.trim(),
            apiKey = apiKey.trim(),
            model = model.trim(),
        )
        preferences.edit {
            if (config.isCustomEndpoint) putString(KEY_TRANSLATION_API_URL, config.normalizedEndpoint)
            else remove(KEY_TRANSLATION_API_URL)
            if (config.hasCustomModel) putString(KEY_TRANSLATION_API_MODEL, config.normalizedModel)
            else remove(KEY_TRANSLATION_API_MODEL)
            remove(KEY_LEGACY_TRANSLATION_API_KEY)
        }
        runCatching { apiKeyStore.write(config.normalizedApiKey.ifEmpty { null }) }
        mutableSettings.value = mutableSettings.value.copy(translationApi = config)
    }

    companion object {
        private const val KEY_TRANSLATION_API_URL = "translation_api_url"
        private const val KEY_TRANSLATION_API_MODEL = "translation_api_model"
        private const val KEY_LEGACY_TRANSLATION_API_KEY = "translation_api_key"
        private const val KEY_ENCRYPTED_TRANSLATION_API_KEY = "translation_api_key_enc"
        private val TRANSLATION_KEY_AAD = "io.ericlee.niconeko.translation_api_key.v1".toByteArray(Charsets.UTF_8)
        private const val KEY_TRANSLATE_COMMENTS = "translate_comments"
        private const val KEY_TRANSLATE_OUTGOING_TO_JAPANESE = "translate_outgoing_to_japanese"

        internal fun defaultTranslationKeyStore(preferences: SharedPreferences): SecretStore =
            EncryptedSecretStore(preferences, KEY_ENCRYPTED_TRANSLATION_API_KEY, TRANSLATION_KEY_AAD)

        fun readTranslationApiConfig(preferences: SharedPreferences): TranslationApiConfig =
            readTranslationApiConfig(preferences, defaultTranslationKeyStore(preferences))

        internal fun readTranslationApiConfig(
            preferences: SharedPreferences,
            apiKeyStore: SecretStore,
        ): TranslationApiConfig {
            val legacyPlain = preferences.getString(KEY_LEGACY_TRANSLATION_API_KEY, null)?.trim().orEmpty()
            val apiKey = if (legacyPlain.isNotEmpty()) {
                val migrated = runCatching { apiKeyStore.write(legacyPlain); true }.getOrDefault(false)
                if (migrated) preferences.edit { remove(KEY_LEGACY_TRANSLATION_API_KEY) }
                legacyPlain
            } else {
                runCatching { apiKeyStore.read() }.getOrNull().orEmpty().trim()
            }
            return TranslationApiConfig(
                endpoint = preferences.getString(KEY_TRANSLATION_API_URL, null).orEmpty().trim(),
                apiKey = apiKey,
                model = preferences.getString(KEY_TRANSLATION_API_MODEL, null).orEmpty().trim(),
            )
        }
    }
}
