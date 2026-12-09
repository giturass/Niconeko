package io.ericlee.niconeko.data.player

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test

class PlaybackQualityPreferencesTest {
    @Test fun `existing installations default to unrestricted automatic quality`() {
        val quality = PlaybackQualityPreferences(MemoryQualityPreferences())
        assertEquals(0, quality.height)
        assertEquals(Int.MAX_VALUE, quality.maxVideoHeight)
    }

    @Test fun `resolution ceiling persists across player and process recreation`() {
        val preferences = MemoryQualityPreferences()
        preferences.edit().putLong("sm9", 12_000L).putFloat("speed", 1.5f).apply()
        PlaybackQualityPreferences(preferences).height = 720

        repeat(3) {
            val nextPlayer = PlaybackQualityPreferences(preferences)
            assertEquals(720, nextPlayer.height)
            assertEquals(720, nextPlayer.maxVideoHeight)
        }
        assertEquals(12_000L, preferences.getLong("sm9", 0L))
        assertEquals(1.5f, preferences.getFloat("speed", 1f), 0f)
    }

    @Test fun `new selections replace the previous ceiling and automatic mode persists`() {
        val preferences = MemoryQualityPreferences()
        val quality = PlaybackQualityPreferences(preferences)
        quality.height = 360
        quality.height = 1080
        assertEquals(1080, PlaybackQualityPreferences(preferences).height)

        quality.height = 0
        val restored = PlaybackQualityPreferences(preferences)
        assertEquals(0, restored.height)
        assertEquals(Int.MAX_VALUE, restored.maxVideoHeight)
        assertTrue(preferences.contains(PlaybackQualityPreferences.KEY))
    }

    @Test fun `corrupt saved values recover to automatic quality and allow a new selection`() {
        val preferences = MemoryQualityPreferences()
        val quality = PlaybackQualityPreferences(preferences)
        preferences.edit().putString(PlaybackQualityPreferences.KEY, "720").apply()
        assertEquals(0, quality.height)
        assertEquals(Int.MAX_VALUE, quality.maxVideoHeight)
        for (invalid in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            preferences.edit().putInt(PlaybackQualityPreferences.KEY, invalid).apply()
            assertEquals(0, quality.height)
            assertEquals(Int.MAX_VALUE, quality.maxVideoHeight)
        }
        quality.height = 720
        assertEquals(720, PlaybackQualityPreferences(preferences).height)
    }

    @Test fun `invalid selections preserve the previous saved ceiling`() {
        val preferences = MemoryQualityPreferences()
        val quality = PlaybackQualityPreferences(preferences)
        quality.height = 720
        for (invalid in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { quality.height = invalid }
            assertEquals(720, PlaybackQualityPreferences(preferences).height)
        }
    }
}

private class MemoryQualityPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = (values[key] ?: defValue) as String?
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (values[key] ?: defValue) as Int
    override fun getLong(key: String?, defValue: Long): Long = (values[key] ?: defValue) as Long
    override fun getFloat(key: String?, defValue: Float): Float = (values[key] ?: defValue) as Float
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (values[key] ?: defValue) as Boolean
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
