// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) PageRange.kt (AGPL-3.0).
package eu.kanade.tachiyomi.data.download

private val pageRange = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

/** Return the expected final size only when this response continues the local page. */
internal fun parsePageRange(header: String?, offset: Long): Long? {
    val match = pageRange.matchEntire(header?.trim() ?: return null) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    return total.takeIf { start == offset && end >= start && end < total }
}
