// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) NovelMemoryCache.kt (AGPL-3.0).
package eu.kanade.tachiyomi.extension.novel.translation

/** Bound retained text as well as chapter count. Larger chapters still use the disk cache. */
internal class NovelMemoryCache(
    private val maxChars: Int = 2_000_000,
    private val maxEntries: Int = 64,
) {
    private val entries = LinkedHashMap<String, String>(16, 0.75f, true)
    private var chars = 0

    @Synchronized
    operator fun get(key: String): String? = entries[key]

    @Synchronized
    operator fun set(key: String, value: String) {
        remove(key)
        if (value.length > maxChars) return
        entries[key] = value
        chars += value.length
        val iterator = entries.values.iterator()
        while (entries.size > maxEntries || chars > maxChars) {
            chars -= iterator.next().length
            iterator.remove()
        }
    }

    @Synchronized
    fun remove(key: String) {
        chars -= entries.remove(key)?.length ?: 0
    }

    @Synchronized
    fun clear() {
        entries.clear()
        chars = 0
    }

    @Synchronized
    fun clearChapter(id: Long) {
        entries.keys.filter { it == id.toString() || it.startsWith("${id}_") }.forEach(::remove)
    }
}
