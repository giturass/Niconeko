package io.ericlee.niconeko.data.preferences

import android.content.SharedPreferences
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.ThemeMode
import io.ericlee.niconeko.data.translation.TranslationApiConfig
import org.junit.Assert.*
import org.junit.Test

class AppPreferencesTest {
    @Test fun `search history is trimmed deduplicated bounded and clearable`() {
        val storage = MemoryPreferences()
        val preferences = AppPreferences(storage)
        repeat(30) { preferences.recordSearch("term $it") }
        preferences.recordSearch(" term 25 ")
        preferences.recordSearch("  ")
        assertEquals(20, preferences.searchHistory.value.size)
        assertEquals("term 25", AppPreferences(storage).searchHistory.value.first())
        assertEquals(1, preferences.searchHistory.value.count { it == "term 25" })
        preferences.clearSearchHistory()
        assertTrue(AppPreferences(storage).searchHistory.value.isEmpty())
    }

    @Test fun `appearance and browsing preferences survive recreation`() {
        val storage = MemoryPreferences()
        AppPreferences(storage).apply {
            setAutoTranslate(false)
            setCompactCards(false)
            setThemeMode(ThemeMode.Dark)
            setDynamicColor(false)
        }
        assertEquals(AppSettings(ThemeMode.Dark, false, false, false), AppPreferences(storage).settings.value)
    }

    @Test fun `retired viewing history is discarded without decoding or migrating`() {
        val storage = MemoryPreferences()
        storage.edit().putString("history", "damaged retired data")
            .putString("search_history", "[\"初音ミク\"]")
            .putString("theme", ThemeMode.Dark.name).apply()
        val preferences = AppPreferences(storage)
        assertFalse(storage.contains("history"))
        assertEquals(listOf("初音ミク"), preferences.searchHistory.value)
        assertEquals(ThemeMode.Dark, preferences.settings.value.themeMode)
        preferences.recordSearch("猫")
        assertFalse(storage.contains("history"))
    }

    @Test fun `damaged search data and unknown theme use defaults`() {
        val storage = MemoryPreferences()
        storage.edit().putString("search_history", "invalid json").putString("theme", "future-theme").apply()
        val preferences = AppPreferences(storage)
        assertTrue(preferences.searchHistory.value.isEmpty())
        assertEquals(ThemeMode.System, preferences.settings.value.themeMode)
        preferences.recordSearch("猫")
        assertEquals(listOf("猫"), AppPreferences(storage).searchHistory.value)
    }

    @Test fun `custom translation api config is trimmed persisted and resettable`() {
        val storage = MemoryPreferences()
        val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val secretStore = EncryptedSecretStore(storage, "translation_api_key_enc", "test-aad".toByteArray(), keyProvider = { key })
        val preferences = AppPreferences(storage, secretStore)
        preferences.setTranslationApi("  https://translate.example.com/v1/chat/completions  ", "  sk-secret-123  ", "  gpt-4o-mini  ")
        val restored = AppPreferences(storage, secretStore).settings.value.translationApi
        assertEquals(
            TranslationApiConfig("https://translate.example.com/v1/chat/completions", "sk-secret-123", "gpt-4o-mini"),
            restored,
        )
        assertFalse(restored.toString().contains("sk-secret-123"))
        assertFalse(restored.toString().contains("translate.example.com"))
        assertFalse(storage.contains("translation_api_key"))

        preferences.setTranslationApi("   ", "", "  ")
        assertEquals(TranslationApiConfig(), AppPreferences(storage, secretStore).settings.value.translationApi)
        assertFalse(storage.contains("translation_api_url"))
        assertFalse(storage.contains("translation_api_model"))
        assertFalse(storage.contains("translation_api_key"))
        assertFalse(storage.contains("translation_api_key_enc"))
    }

    @Test fun `comment translation preferences default to false and survive recreation`() {
        val storage = MemoryPreferences()
        val preferences = AppPreferences(storage)
        assertFalse(preferences.settings.value.translateComments)
        assertFalse(preferences.settings.value.translateOutgoingToJapanese)

        preferences.setTranslateComments(true)
        preferences.setTranslateOutgoingToJapanese(true)
        val restored = AppPreferences(storage).settings.value
        assertTrue(restored.translateComments)
        assertTrue(restored.translateOutgoingToJapanese)

        preferences.setTranslateComments(false)
        preferences.setTranslateOutgoingToJapanese(false)
        val reset = AppPreferences(storage).settings.value
        assertFalse(reset.translateComments)
        assertFalse(reset.translateOutgoingToJapanese)
    }
}

private class MemoryPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()
        private var clearAll = false
        override fun putString(key: String?, value: String?) = apply { changes[key!!] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { changes[key!!] = values }
        override fun putInt(key: String?, value: Int) = apply { changes[key!!] = value }
        override fun putLong(key: String?, value: Long) = apply { changes[key!!] = value }
        override fun putFloat(key: String?, value: Float) = apply { changes[key!!] = value }
        override fun putBoolean(key: String?, value: Boolean) = apply { changes[key!!] = value }
        override fun remove(key: String?) = apply { changes[key!!] = null }
        override fun clear() = apply { clearAll = true }
        override fun commit(): Boolean {
            if (clearAll) values.clear()
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return true
        }
        override fun apply() { commit() }
    }
}
