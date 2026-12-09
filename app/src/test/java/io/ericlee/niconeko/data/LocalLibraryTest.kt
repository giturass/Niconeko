package io.ericlee.niconeko.data

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test

class LocalLibraryTest {
    private val first = Video("sm9", "初音ミク", "https://example.org/9.jpg")
    private val second = Video("sm10", "Second", "")

    @Test fun `watch later is persistent and independent of favorites and history`() {
        val preferences = MemoryPreferences()
        val library = LocalLibrary(preferences)
        library.toggleWatchLater(first)
        library.toggleFavorite(second)
        library.recordWatch(first)
        library.clearHistory()
        val restored = LocalLibrary(preferences)
        assertEquals(listOf(first), restored.watchLater.value)
        assertEquals(listOf(second), restored.favorites.value)
        restored.toggleWatchLater(first)
        assertTrue(LocalLibrary(preferences).watchLater.value.isEmpty())
    }

    @Test fun `search history is trimmed deduplicated bounded and clearable`() {
        val preferences = MemoryPreferences()
        val library = LocalLibrary(preferences)
        repeat(30) { library.recordSearch("term $it") }
        library.recordSearch(" term 25 ")
        library.recordSearch("  ")
        assertEquals(20, library.searchHistory.value.size)
        assertEquals("term 25", LocalLibrary(preferences).searchHistory.value.first())
        assertEquals(1, library.searchHistory.value.count { it == "term 25" })
        library.clearSearchHistory()
        assertTrue(LocalLibrary(preferences).searchHistory.value.isEmpty())
    }

    @Test fun `translation and card preferences survive process recreation`() {
        val preferences = MemoryPreferences()
        LocalLibrary(preferences).apply { setAutoTranslate(false); setCompactCards(false) }
        assertFalse(LocalLibrary(preferences).settings.value.autoTranslate)
        assertFalse(LocalLibrary(preferences).settings.value.compactCards)
        assertEquals(ThemeMode.System, LocalLibrary(preferences).settings.value.themeMode)
    }

    @Test fun `favorites and appearance survive recreating the library`() {
        val preferences = MemoryPreferences()
        LocalLibrary(preferences).apply {
            toggleFavorite(first)
            setThemeMode(ThemeMode.Dark)
            setDynamicColor(false)
        }
        val restored = LocalLibrary(preferences)
        assertEquals(listOf(first), restored.favorites.value)
        assertEquals(AppSettings(ThemeMode.Dark, false), restored.settings.value)
        restored.toggleFavorite(first)
        assertTrue(LocalLibrary(preferences).favorites.value.isEmpty())
    }

    @Test fun `history moves repeated videos to front and is bounded`() {
        val preferences = MemoryPreferences()
        val library = LocalLibrary(preferences)
        repeat(205) { library.recordWatch(Video("sm${it + 1}", "Video $it", "")) }
        assertEquals(LocalLibrary.HISTORY_LIMIT, library.history.value.size)
        library.recordWatch(second)
        library.recordWatch(first)
        library.recordWatch(second)
        assertEquals(second, library.history.value.first())
        assertEquals(1, library.history.value.count { it.id == second.id })
        assertEquals(LocalLibrary.HISTORY_LIMIT, LocalLibrary(preferences).history.value.size)
        library.clearHistory()
        assertTrue(LocalLibrary(preferences).history.value.isEmpty())
    }

    @Test fun `damaged stored data does not prevent startup or remove settings`() {
        val preferences = MemoryPreferences()
        preferences.edit().putString("favorites", "invalid json").putString("theme", "future-theme").apply()
        val library = LocalLibrary(preferences)
        assertTrue(library.favorites.value.isEmpty())
        assertEquals(ThemeMode.System, library.settings.value.themeMode)
        library.toggleFavorite(first)
        assertEquals(listOf(first), LocalLibrary(preferences).favorites.value)
    }

    @Test fun `invalid video identifiers cannot enter persisted library`() {
        val library = LocalLibrary(MemoryPreferences())
        library.toggleFavorite(first.copy(id = "../login"))
        library.recordWatch(first.copy(id = "javascript:alert(1)"))
        assertTrue(library.favorites.value.isEmpty())
        assertTrue(library.history.value.isEmpty())
    }

    @Test fun `recordWatchOnly updates history independently deduplicates enforces limit and validates id`() {
        val preferences = MemoryPreferences()
        val library = LocalLibrary(preferences)
        library.toggleFavorite(first)
        library.toggleWatchLater(second)

        LocalLibrary.recordWatchOnly(preferences, first.copy(id = "../bad"))
        assertTrue(LocalLibrary(preferences).history.value.isEmpty())

        repeat(LocalLibrary.HISTORY_LIMIT + 5) { index ->
            LocalLibrary.recordWatchOnly(preferences, Video("sm${index + 1}", "Video $index", ""))
        }
        LocalLibrary.recordWatchOnly(preferences, first)
        val restored = LocalLibrary(preferences)
        assertEquals(LocalLibrary.HISTORY_LIMIT, restored.history.value.size)
        assertEquals(first, restored.history.value.first())
        assertEquals(1, restored.history.value.count { it.id == first.id })
        assertEquals(listOf(first), restored.favorites.value)
        assertEquals(listOf(second), restored.watchLater.value)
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
