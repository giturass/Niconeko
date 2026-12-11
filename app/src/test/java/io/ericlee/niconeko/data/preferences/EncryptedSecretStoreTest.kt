package io.ericlee.niconeko.data.preferences

import android.content.SharedPreferences
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedSecretStoreTest {
    private fun aesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun encryptsDecryptsAndClearsCorruptSecret() {
        val prefs = InMemoryPrefs()
        val key = aesKey()
        val store = EncryptedSecretStore(prefs, "enc_key", "aad-test".toByteArray(), keyProvider = { key })

        store.write("sk-secret-12345")
        val rawStored = prefs.getString("enc_key", null)
        assertTrue(rawStored != null && !rawStored.contains("sk-secret-12345"))
        assertEquals("sk-secret-12345", store.read())

        // Corrupt ciphertext is cleared safely instead of throwing.
        prefs.edit().putString("enc_key", "1.bad.blob").apply()
        assertNull(store.read())
        assertFalse(prefs.contains("enc_key"))
    }

    @Test
    fun appPreferencesMigratesLegacyPlaintextApiKeyToEncryptedStore() {
        val prefs = InMemoryPrefs()
        prefs.edit()
            .putString("translation_api_url", "https://api.example.com/v1/chat/completions")
            .putString("translation_api_key", "sk-legacy-plain")
            .apply()

        val key = aesKey()
        val secretStore = EncryptedSecretStore(prefs, "translation_api_key_enc", "test-aad".toByteArray(), keyProvider = { key })
        val appPrefs = AppPreferences(prefs, secretStore)

        val loaded = appPrefs.settings.value.translationApi
        assertEquals("https://api.example.com/v1/chat/completions", loaded.endpoint)
        assertEquals("sk-legacy-plain", loaded.apiKey)
        assertFalse(prefs.contains("translation_api_key"))
        assertTrue(prefs.contains("translation_api_key_enc"))

        appPrefs.setTranslationApi("https://api.example.com/v1/chat/completions", "sk-new-key", "gpt-4o-mini")
        val reloaded = AppPreferences.readTranslationApiConfig(prefs, secretStore)
        assertEquals("sk-new-key", reloaded.apiKey)
        assertEquals("gpt-4o-mini", reloaded.model)
        assertFalse(prefs.contains("translation_api_key"))
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                updates.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
