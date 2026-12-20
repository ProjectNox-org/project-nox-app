// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) SourceMedia.kt (AGPL-3.0).
package eu.kanade.domain.source.interactor

import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source

enum class SourceMedia {
    MANGA,
    ANIME,
    NOVEL;

    fun matches(source: Source): Boolean = when (this) {
        MANGA -> !source.isNovel && !source.isAnime
        ANIME -> source.isAnime
        NOVEL -> source.isNovel
    }
}

internal fun SourceMedia.visibleSources(
    sources: List<Source>,
    pinned: Set<String>,
    disabled: Set<String>,
    lastUsed: Long,
    include: (Source) -> Boolean = { true },
): List<Source> {
    val visible = sources.asSequence()
        .filter { matches(it) && it.id.toString() !in disabled && include(it) }
        .distinctBy { it.id }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { source: Source -> source.name }.thenBy { it.id })
    return buildList {
        for (item in visible) {
            val pins = if (item.id.toString() in pinned) Pins.pinned else Pins.unpinned
            val source = item.copy(pin = pins, isUsedLast = false)
            add(source)
            if (source.id == lastUsed) {
                add(source.copy(isUsedLast = true, pin = if (Pin.Actual in pins) pins - Pin.Actual else pins))
            }
        }
    }
}
