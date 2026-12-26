package io.ericlee.niconeko.data.player

import android.content.SharedPreferences
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPositionStoreTest {
    @Test
    fun evictsLeastRecentlyUsedEntriesBeyondLimit() {
        val prefs = InMemoryPrefs()
        var clock = 1_000L
        val store = PlaybackPositionStore(prefs, maxEntries = 3, now = { clock++ })

        store.put("sm1", 10_000L)
        store.put("sm2", 20_000L)
        store.put("sm3", 30_000L)
        // Touch sm1 so sm2 becomes the oldest entry.
        assertEquals(10_000L, store.get("sm1"))
        store.put("sm4", 40_000L)

        assertEquals(3, store.size())
        assertEquals(10_000L, store.get("sm1"))
        assertEquals(0L, store.get("sm2"))
        assertEquals(30_000L, store.get("sm3"))
        assertEquals(40_000L, store.get("sm4"))
    }

    @Test
    fun migratesLegacyBareKeysAndPreservesOtherPreferences() {
        val prefs = InMemoryPrefs()
        prefs.edit()
            .putLong("sm9", 45_000L)
            .putLong("so123", 12_000L)
            .putFloat("speed", 1.5f)
            .putInt("repeat_mode", 1)
            .apply()

        val store = PlaybackPositionStore(prefs, maxEntries = 10, now = { 5_000L })

        assertEquals(45_000L, store.get("sm9"))
        assertEquals(12_000L, store.get("so123"))
        assertFalse(prefs.contains("sm9"))
        assertFalse(prefs.contains("so123"))
        assertTrue(prefs.contains(PlaybackPositionStore.KEY_ENTRIES))
        assertEquals(1.5f, prefs.getFloat("speed", 1f), 0.001f)
        assertEquals(1, prefs.getInt("repeat_mode", 0))
    }

    @Test
    fun zeroPositionRemovesEntry() {
        val prefs = InMemoryPrefs()
        val store = PlaybackPositionStore(prefs, maxEntries = 5, now = { 100L })
        store.put("sm9", 15_000L)
        assertEquals(1, store.size())
        store.put("sm9", 0L)
        assertEquals(0, store.size())
        assertEquals(0L, store.get("sm9"))
    }

    @Test fun `pending writes coalesce and preserve the latest positions across recreation`() {
        val prefs = InMemoryPrefs()
        val pending = mutableListOf<() -> Unit>()
        val store = PlaybackPositionStore(prefs, writeInBackground = { pending += it })
        store.put("sm9", 1000)
        store.put("sm10", 2000)
        store.put("sm9", 3000)
        store.put("sm9", 3000)
        assertEquals(1, pending.size)
        assertNull(prefs.getString(PlaybackPositionStore.KEY_ENTRIES, null))
        pending.single().invoke()
        val restored = PlaybackPositionStore(prefs)
        assertEquals(3000L, restored.get("sm9"))
        assertEquals(2000L, restored.get("sm10"))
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
