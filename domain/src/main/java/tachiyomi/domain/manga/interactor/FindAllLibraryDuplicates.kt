package tachiyomi.domain.manga.interactor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.service.MediaTypeResolver
import tachiyomi.domain.manga.service.TitleNormalizer
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.domain.track.interactor.GetTracksPerManga

enum class DuplicateMatchReason {
    NORMALIZED_TITLE,
    SHARED_TRACKER,
    BOTH,
}

data class DuplicateLibraryGroup(
    val key: String,
    val displayTitle: String,
    val mediaType: ContentType,
    val matchReason: DuplicateMatchReason,
    val entries: List<LibraryManga>,
)

/**
 * Scans the entire library and clusters duplicate entries strictly within each media family
 * ([ContentType.MANGA], [ContentType.ANIME], [ContentType.NOVEL]).
 */
class FindAllLibraryDuplicates(
    private val getLibraryManga: GetLibraryManga,
    private val getTracksPerManga: GetTracksPerManga,
    private val mediaTypeResolver: MediaTypeResolver,
) {

    suspend fun await(): List<DuplicateLibraryGroup> = withContext(Dispatchers.Default) {
        val library = getLibraryManga.await()
        if (library.size < 2) return@withContext emptyList()

        val tracksByManga = runCatching { getTracksPerManga.subscribe().first() }
            .getOrDefault(emptyMap())

        val buckets = LinkedHashMap<ContentType, MutableList<LibraryManga>>()
        for (item in library) {
            val type = mediaTypeResolver.contentTypeOf(item.manga.source, item.manga.id)
                ?: ContentType.MANGA
            buckets.getOrPut(type) { mutableListOf() }.add(item)
        }

        val groups = mutableListOf<DuplicateLibraryGroup>()
        for ((mediaType, items) in buckets) {
            if (items.size < 2) continue
            groups += clusterBucket(mediaType, items, tracksByManga)
        }

        groups.sortedWith(
            compareBy<DuplicateLibraryGroup> { it.mediaType.ordinal }
                .thenByDescending { it.entries.size }
                .thenBy { it.displayTitle.lowercase() },
        )
    }

    private fun clusterBucket(
        mediaType: ContentType,
        items: List<LibraryManga>,
        tracksByManga: Map<Long, List<tachiyomi.domain.track.model.Track>>,
    ): List<DuplicateLibraryGroup> {
        val parent = IntArray(items.size) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        val byNormTitle = LinkedHashMap<String, MutableList<Int>>()
        val byTracker = LinkedHashMap<Pair<Long, Long>, MutableList<Int>>()

        items.forEachIndexed { idx, entry ->
            val candidateTitles = linkedSetOf(entry.manga.title, entry.manga.ogTitle)
            candidateTitles
                .map { TitleNormalizer.normalizeForDuplicate(it) }
                .filter { it.length >= 2 }
                .distinct()
                .forEach { norm ->
                    byNormTitle.getOrPut(norm) { mutableListOf() }.add(idx)
                }
            tracksByManga[entry.manga.id].orEmpty().forEach { track ->
                if (track.remoteId > 0L) {
                    byTracker.getOrPut(track.trackerId to track.remoteId) { mutableListOf() }.add(idx)
                }
            }
        }

        val titleMatchedIndices = HashSet<Int>()
        byNormTitle.values.filter { it.size > 1 }.forEach { indices ->
            titleMatchedIndices.addAll(indices)
            val first = indices.first()
            for (i in 1 until indices.size) union(first, indices[i])
        }

        val trackerMatchedIndices = HashSet<Int>()
        byTracker.values.filter { it.size > 1 }.forEach { indices ->
            trackerMatchedIndices.addAll(indices)
            val first = indices.first()
            for (i in 1 until indices.size) union(first, indices[i])
        }

        val clusters = LinkedHashMap<Int, MutableList<Int>>()
        for (i in items.indices) {
            clusters.getOrPut(find(i)) { mutableListOf() }.add(i)
        }

        return clusters.values
            .filter { it.size > 1 }
            .map { idxList ->
                val entries = idxList.map { items[it] }
                    .sortedWith(
                        compareByDescending<LibraryManga> { it.totalChapters }
                            .thenByDescending { it.readCount }
                            .thenBy { it.manga.id },
                    )
                val hasTitle = idxList.any { it in titleMatchedIndices }
                val hasTracker = idxList.any { it in trackerMatchedIndices }
                val reason = when {
                    hasTitle && hasTracker -> DuplicateMatchReason.BOTH
                    hasTracker -> DuplicateMatchReason.SHARED_TRACKER
                    else -> DuplicateMatchReason.NORMALIZED_TITLE
                }
                val lead = entries.first()
                val key = "${mediaType.name}_${entries.minOf { it.manga.id }}"
                DuplicateLibraryGroup(
                    key = key,
                    displayTitle = lead.manga.title,
                    mediaType = mediaType,
                    matchReason = reason,
                    entries = entries,
                )
            }
    }
}
