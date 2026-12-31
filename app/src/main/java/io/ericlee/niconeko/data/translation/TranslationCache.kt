package io.ericlee.niconeko.data.translation

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class CacheEntry(val source: String, val translated: String)

private const val HEX_CHARS = "0123456789abcdef"
private const val MAX_DISK_CACHE_BYTES = 4L * 1024L * 1024L

/** A recoverable disk cache; translation remains usable when storage is unavailable. */
internal class TranslationCache(private val directory: File, private val maxEntries: Int = 1024) {
    private val memoryLock = Any()
    private val diskLock = Any()
    private val memory = LinkedHashMap<String, String>(32, 0.75f, true)
    private var diskIndex: LinkedHashMap<String, Long>? = null
    private var diskTotalBytes = 0L
    private val json = Json { ignoreUnknownKeys = true }

    private fun memoryKey(source: String, target: TranslationTarget): String =
        "index-translate-v1\n${target.cachePrefix}\n$source"

    private fun key(source: String, target: TranslationTarget): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(memoryKey(source, target).toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (index in digest.indices) {
            val value = digest[index].toInt() and 0xFF
            chars[index * 2] = HEX_CHARS[value ushr 4]
            chars[index * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }

    /** Non-blocking O(1) memory lookup; never contends with disk I/O so UI/danmaku stay stutter-free. */
    fun peekMemory(source: String, target: TranslationTarget = TranslationTarget.Chinese): String? =
        synchronized(memoryLock) { memory[memoryKey(source, target)] }

    fun get(source: String, target: TranslationTarget = TranslationTarget.Chinese): String? {
        val mKey = memoryKey(source, target)
        synchronized(memoryLock) { memory[mKey] }?.let { return it }
        val fileName = key(source, target) + ".json"
        val translated = synchronized(diskLock) {
            // Fast negative check when the disk index is already loaded to avoid stat syscalls.
            val knownIndex = diskIndex
            if (knownIndex != null && fileName !in knownIndex) return@synchronized null
            val file = File(directory, fileName)
            val entry = runCatching {
                if (!file.isFile || file.length() > 256_000) return@synchronized null
                json.decodeFromString<CacheEntry>(file.readText())
            }.getOrNull() ?: return@synchronized null
            if (entry.source != source || entry.translated.isBlank()) return@synchronized null
            knownIndex?.get(fileName)
            entry.translated
        } ?: return null
        synchronized(memoryLock) {
            memory[mKey] = translated
            trimMemoryLocked()
        }
        return translated
    }

    fun put(source: String, translated: String, target: TranslationTarget = TranslationTarget.Chinese) {
        val mKey = memoryKey(source, target)
        synchronized(memoryLock) {
            memory[mKey] = translated
            trimMemoryLocked()
        }
        synchronized(diskLock) {
            runCatching {
                directory.mkdirs()
                val digest = key(source, target)
                val fileName = "$digest.json"
                val file = File(directory, fileName)
                val temporary = File(directory, "$digest.tmp")
                val encoded = json.encodeToString(CacheEntry(source, translated))
                temporary.writeText(encoded)
                if (!temporary.renameTo(file)) {
                    temporary.delete()
                    return
                }
                val size = file.length()
                val index = ensureDiskIndexLocked()
                index.remove(fileName)?.let { previous -> diskTotalBytes = (diskTotalBytes - previous).coerceAtLeast(0L) }
                index[fileName] = size
                diskTotalBytes += size
                while (index.size > maxEntries || diskTotalBytes > MAX_DISK_CACHE_BYTES) {
                    val oldest = index.keys.firstOrNull() ?: break
                    val oldestSize = index.remove(oldest) ?: 0L
                    diskTotalBytes = (diskTotalBytes - oldestSize).coerceAtLeast(0L)
                    File(directory, oldest).delete()
                }
            }
        }
    }

    fun clear() {
        synchronized(memoryLock) {
            memory.clear()
        }
        synchronized(diskLock) {
            diskIndex = null
            diskTotalBytes = 0L
            directory.listFiles()?.forEach { it.delete() }
        }
    }

    private fun ensureDiskIndexLocked(): LinkedHashMap<String, Long> {
        diskIndex?.let { return it }
        val loaded = LinkedHashMap<String, Long>(32, 0.75f, true)
        var total = 0L
        directory.listFiles()
            ?.filter { it.isFile && it.extension == "json" }
            ?.sortedBy { it.lastModified() }
            ?.forEach { file ->
                val size = file.length()
                loaded[file.name] = size
                total += size
            }
        diskIndex = loaded
        diskTotalBytes = total
        return loaded
    }

    private fun trimMemoryLocked() {
        while (memory.size > maxEntries) memory.remove(memory.keys.first())
    }
}
