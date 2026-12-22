package eu.kanade.domain.chapter.interactor

import eu.kanade.domain.download.interactor.DeleteDownload
import eu.kanade.domain.sync.SyncScheduler
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.merge.MergeGroupRepository
import tachiyomi.domain.merge.MergedChapterUnitRepository
import tachiyomi.domain.merge.model.ContentType
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SetReadStatus(
    private val downloadPreferences: DownloadPreferences,
    private val deleteDownload: DeleteDownload,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val syncScheduler: SyncScheduler = Injekt.get(),
    private val mergeGroupRepository: MergeGroupRepository = Injekt.get(),
    private val mergedChapterUnitRepository: MergedChapterUnitRepository = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
) {

    private val mapper = { chapter: Chapter, read: Boolean ->
        ChapterUpdate(
            read = read,
            lastPageRead = if (!read) 0 else null,
            id = chapter.id,
        )
    }

    suspend fun await(read: Boolean, vararg chapters: Chapter): Result = withNonCancellableContext {
        val chaptersToUpdate = chapters.filter {
            when (read) {
                true -> !it.read
                false -> it.read || it.lastPageRead > 0
            }
        }
        if (chaptersToUpdate.isEmpty()) {
            return@withNonCancellableContext Result.NoChapters
        }

        try {
            chapterRepository.updateAll(
                chaptersToUpdate.map { mapper(it, read) },
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            return@withNonCancellableContext Result.InternalError(e)
        }

        if (read) {
            // Auto-mark duplicate scanlator chapters of the same recognized chapterNumber as read.
            runCatching {
                val markDupes = libraryPreferences.markDuplicateReadChapterAsRead.get()
                    .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
                if (markDupes) {
                    propagateReadToDuplicateChapters(chaptersToUpdate)
                }
            }.onFailure { logcat(LogPriority.WARN, it) { "Duplicate read propagation failed" } }
            // Every read path funnels through here; the scheduler debounces and only syncs when the
            // user enabled it.
            syncScheduler.onChapterRead()
            runCatching { propagateReadToGroupCopies(chaptersToUpdate) }
                .onFailure { logcat(LogPriority.WARN, it) { "Merged read propagation failed" } }
            runCatching {
                Injekt.get<eu.kanade.domain.gamification.NoxGamificationManager>().onChaptersMarkedRead(
                    chaptersToUpdate.map { it.copy(read = true) },
                )
            }
        }

        // Manual read/unread state syncs reading progress with projectschicksal.org ONLY — NEVER grants XP.
        runCatching {
            val officialIds = chaptersToUpdate
                .map { it.mangaId }
                .distinct()
                .filter { mangaId ->
                    mangaRepository.getMangaById(mangaId)?.source ==
                        eu.kanade.domain.nox.ProjectNoxConstants.OFFICIAL_SOURCE_ID
                }
                .toSet()
            val officialChapters = if (officialIds.isEmpty()) {
                emptyList()
            } else {
                chaptersToUpdate.filter { it.mangaId in officialIds }
            }
            if (officialChapters.isNotEmpty()) {
                Injekt.get<eu.kanade.domain.nox.NoxSiteAccountManager>().onChaptersManualReadStatus(
                    read = read,
                    chapters = officialChapters,
                )
            }
        }

        if (read && downloadPreferences.removeAfterMarkedAsRead.get()) {
            chaptersToUpdate
                .groupBy { it.mangaId }
                .forEach { (mangaId, chapters) ->
                    deleteDownload.awaitAll(
                        manga = mangaRepository.getMangaById(mangaId),
                        chapters = chapters.toTypedArray(),
                    )
                }
        }

        Result.Success
    }

    /**
     * A merged entry keeps one chapter per source for the same unit. Reading the copy of source A
     * must mark the copies in the other sources, otherwise switching source shows them as unread.
     */
    private suspend fun propagateReadToGroupCopies(chapters: List<Chapter>) {
        if (chapters.isEmpty()) return

        // Resolve the group of each affected entry only. Loading every membership of every media
        // type made marking a chapter read scale with the whole library.
        chapters.groupBy { it.mangaId }.forEach { (entryId, copies) ->
            val groupId = mergeGroupRepository.getGroupId(entryId) ?: return@forEach
            val type = mergeGroupRepository.getGroup(groupId)?.contentType ?: return@forEach
            val chapterIds = copies.mapTo(HashSet()) { it.id }
            val stitch = mergedChapterUnitRepository.getStitch(type, groupId)
            val units = stitch.filter { it.chapterId in chapterIds }.mapNotNull { it.unit }.toSet()
            if (units.isEmpty()) return@forEach

            val siblings = stitch.filter { it.unit in units && it.chapterId !in chapterIds }
            if (siblings.isEmpty()) return@forEach
            chapterRepository.updateAll(
                siblings.map { ChapterUpdate(read = true, lastPageRead = null, id = it.chapterId) },
            )
        }
    }

    private suspend fun propagateReadToDuplicateChapters(chapters: List<Chapter>) {
        if (chapters.isEmpty()) return
        chapters.groupBy { it.mangaId }.forEach { (mangaId, marked) ->
            val recognizedNumbers = marked
                .asSequence()
                .filter { it.isRecognizedNumber && it.chapterNumber >= 0.0 }
                .map { it.chapterNumber }
                .toSet()
            if (recognizedNumbers.isEmpty()) return@forEach
            val markedIds = marked.mapTo(HashSet()) { it.id }
            val duplicates = chapterRepository.getChapterByMangaId(mangaId)
                .filter { ch ->
                    !ch.read &&
                        ch.id !in markedIds &&
                        ch.isRecognizedNumber &&
                        ch.chapterNumber >= 0.0 &&
                        ch.chapterNumber in recognizedNumbers
                }
            if (duplicates.isNotEmpty()) {
                chapterRepository.updateAll(
                    duplicates.map { ChapterUpdate(id = it.id, read = true, lastPageRead = null) },
                )
            }
        }
    }

    suspend fun await(mangaId: Long, read: Boolean): Result = withNonCancellableContext {
        await(
            read = read,
            chapters = chapterRepository
                .getChapterByMangaId(mangaId)
                .toTypedArray(),
        )
    }

    suspend fun await(manga: Manga, read: Boolean) =
        await(manga.id, read)

    sealed interface Result {
        data object Success : Result
        data object NoChapters : Result
        data class InternalError(val error: Throwable) : Result
    }
}
