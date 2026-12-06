package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergeGroup
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import kotlinx.serialization.Serializable

@Serializable
data class SyncData(
    val deviceId: String = "",
    val backup: Backup? = null,
)

/**
 * Base for the sync backends. The merge is deliberately local-first: everything that is not a
 * conflict keeps the local value, read/bookmark flags are unioned so no progress is ever lost, and
 * the remaining fields come from whichever entry changed last.
 */
abstract class SyncService(
    protected val syncPreferences: SyncPreferences,
) {
    abstract suspend fun doSync(local: Backup): Backup?

    /**
     * Puts every list in a stable order.
     *
     * Several backup lists are built from database maps, whose iteration order is not guaranteed.
     * Without this the serialized payload differs run to run, so the content hash never matches
     * and every sync uploads the same data again.
     */
    protected fun normalize(backup: Backup): Backup = Backup(
        backupManga = backup.backupManga
            .sortedWith(compareBy({ it.source }, { it.url }))
            .onEach { manga ->
                manga.chapters = manga.chapters.sortedBy { it.url }
                manga.history = manga.history.sortedBy { it.url }
                manga.tracking = manga.tracking.sortedBy { it.syncId }
                manga.excludedScanlators = manga.excludedScanlators.sorted()
                manga.categories = manga.categories.sorted()
            },
        backupCategories = backup.backupCategories.sortedBy { it.order },
        backupSources = backup.backupSources.sortedBy { it.sourceId },
        backupPreferences = backup.backupPreferences.sortedBy { it.key },
        backupSourcePreferences = backup.backupSourcePreferences.sortedBy { it.sourceKey },
        backupExtensionStores = backup.backupExtensionStores.sortedBy { it.indexUrl },
        backupPrivateExtensions = backup.backupPrivateExtensions.sortedBy { it.name },
        backupNovelPlugins = backup.backupNovelPlugins.sortedBy { it.id },
        backupMergeGroups = backup.backupMergeGroups
            .onEach { group -> group.members = group.members.sortedWith(compareBy({ it.source }, { it.url })) }
            .sortedWith(
                compareBy({ it.contentType }, { it.members.joinToString(",") { member -> member.source.toString() } }),
            ),
        backupEntryMediaTypes = backup.backupEntryMediaTypes
            .sortedWith(compareBy({ it.source }, { it.url })),
    )

    /** Merges [remote] into [local] and returns the backup to keep on both sides. */
    protected fun mergeSyncData(local: Backup, remote: Backup): Backup {
        val (categories, categoryRemap) = mergeCategoriesWithRemap(
            local.backupCategories,
            remote.backupCategories,
        )
        // Remote mangas still point at the remote category order; translate before merging.
        val remoteMangas = remote.backupManga.map { manga ->
            manga.categories = manga.categories.mapNotNull { categoryRemap[it] }
            manga
        }

        return Backup(
            backupManga = mergeMangas(local.backupManga, remoteMangas),
            backupCategories = categories,
            backupSources = (local.backupSources + remote.backupSources).distinctBy { it.sourceId },
            backupPreferences = (local.backupPreferences + remote.backupPreferences).distinctBy { it.key },
            backupSourcePreferences = (local.backupSourcePreferences + remote.backupSourcePreferences)
                .distinctBy { it.sourceKey },
            backupExtensionStores = (local.backupExtensionStores + remote.backupExtensionStores)
                .distinctBy { it.indexUrl },
            backupPrivateExtensions = (local.backupPrivateExtensions + remote.backupPrivateExtensions)
                .distinctBy { it.name },
            backupNovelPlugins = (local.backupNovelPlugins + remote.backupNovelPlugins)
                .distinctBy { it.id },
            backupMergeGroups = mergeMergeGroups(local.backupMergeGroups, remote.backupMergeGroups),
            backupEntryMediaTypes = (local.backupEntryMediaTypes + remote.backupEntryMediaTypes)
                .distinctBy { it.source to it.url },
        )
    }

    private fun mergeCategories(local: Backup, remote: Backup) =
        mergeCategoriesWithRemap(local.backupCategories, remote.backupCategories).first

    /**
     * Merges categories by name and media flags, keeping the local order when both sides have the
     * same category and remapping the remote order otherwise. Deduplicating by `order` used to drop
     * a real category whenever two devices created one at the same position.
     */
    private fun mergeCategoriesWithRemap(
        local: List<BackupCategory>,
        remote: List<BackupCategory>,
    ): Pair<List<BackupCategory>, Map<Long, Long>> {
        val merged = local.toMutableList()
        var nextOrder = (local.maxOfOrNull { it.order } ?: -1L) + 1L
        val remap = HashMap<Long, Long>()

        remote.forEach { candidate ->
            val existing = merged.firstOrNull { it.name == candidate.name && it.flags == candidate.flags }
            if (existing != null) {
                remap[candidate.order] = existing.order
            } else {
                remap[candidate.order] = nextOrder
                merged.add(BackupCategory(candidate.name, nextOrder, candidate.id, candidate.flags))
                nextOrder++
            }
        }
        return merged to remap
    }

    /** Tracker progress is unioned: the furthest chapter read wins, other fields follow the newer side. */
    private fun mergeTracking(
        local: List<BackupTracking>,
        remote: List<BackupTracking>,
    ): List<BackupTracking> = (local + remote)
        .groupBy { it.syncId }
        .map { (_, copies) ->
            copies.maxByOrNull { it.lastChapterRead }!!.apply {
                lastChapterRead = copies.maxOf { it.lastChapterRead }
            }
        }
        .sortedBy { it.syncId }

    /**
     * Groups are the same when they share a content type and member set. A group that only exists
     * on one side is kept as-is, so restoring on a device that has not merged yet still works.
     */
    private fun mergeMergeGroups(
        local: List<BackupMergeGroup>,
        remote: List<BackupMergeGroup>,
    ): List<BackupMergeGroup> = (local + remote)
        .groupBy { group ->
            group.contentType to group.members.map { it.source to it.url }.sortedBy { "${it.first}|${it.second}" }
        }
        .map { (_, copies) ->
            copies.first().copy(overrideSourceRanking = copies.any { it.overrideSourceRanking })
        }

    private fun mergeMangas(local: List<BackupManga>, remote: List<BackupManga>): List<BackupManga> {
        val merged = LinkedHashMap<String, BackupManga>()
        local.forEach { merged[it.key()] = it }
        remote.forEach { candidate ->
            val current = merged[candidate.key()]
            merged[candidate.key()] = if (current == null) candidate else mergeManga(current, candidate)
        }
        return merged.values.toList()
    }

    private fun mergeManga(local: BackupManga, remote: BackupManga): BackupManga {
        val newer = if (remote.lastModifiedAt > local.lastModifiedAt) remote else local
        val older = if (newer === remote) local else remote

        // Union the chapter state by URL: a chapter read on either device stays read, and the
        // furthest page read wins. Everything else follows the newer entry.
        val chapters = (newer.chapters + older.chapters)
            .groupBy { it.url }
            .map { (_, copies) ->
                val base = copies.first()
                BackupChapter(
                    url = base.url,
                    name = base.name,
                    scanlator = base.scanlator,
                    read = copies.any { it.read },
                    bookmark = copies.any { it.bookmark },
                    lastPageRead = copies.maxOf { it.lastPageRead },
                    dateFetch = base.dateFetch,
                    dateUpload = base.dateUpload,
                    chapterNumber = base.chapterNumber,
                    sourceOrder = base.sourceOrder,
                    lastModifiedAt = copies.maxOf { it.lastModifiedAt },
                    version = base.version,
                    memo = base.memo,
                )
            }

        return newer.apply {
            this.chapters = chapters
            favorite = local.favorite || remote.favorite
            categories = (local.categories + remote.categories).distinct()
            excludedScanlators = (local.excludedScanlators + remote.excludedScanlators).distinct()
            history = mergeHistory(local.history, remote.history)
            tracking = mergeTracking(local.tracking, remote.tracking)
            lastModifiedAt = maxOf(local.lastModifiedAt, remote.lastModifiedAt)
            favoriteModifiedAt = listOfNotNull(local.favoriteModifiedAt, remote.favoriteModifiedAt).maxOrNull()
        }
    }

    /** One entry per chapter URL; the most recent read wins, no progress is lost. */
    private fun mergeHistory(
        local: List<BackupHistory>,
        remote: List<BackupHistory>,
    ): List<BackupHistory> = (local + remote)
        .groupBy { it.url }
        .map { (_, copies) -> copies.maxBy { it.lastRead } }

    private fun BackupManga.key(): String = "$source|$url"
}
