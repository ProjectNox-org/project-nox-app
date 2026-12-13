// Adapted from Komikku (https://github.com/komikku-app/komikku) eu.kanade.domain.track.interactor.SyncChapterProgressWithTrack (Apache-2.0).
package eu.kanade.domain.track.interactor

import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import logcat.LogPriority
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.max

class SyncChapterProgressWithTrack(
    private val updateChapter: UpdateChapter,
    private val insertTrack: InsertTrack,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getTracks: GetTracks? = null,
    private val trackPreferences: TrackPreferences? = null,
) {

    private fun resolveTrackPreferences(): TrackPreferences? =
        trackPreferences ?: runCatching { Injekt.get<TrackPreferences>() }.getOrNull()

    private fun resolveGetTracks(): GetTracks? =
        getTracks ?: runCatching { Injekt.get<GetTracks>() }.getOrNull()

    /**
     * Syncs chapter progress with [tracker] (either [EnhancedTracker] or any logged-in tracker
     * when `autoSyncChapterProgressFromTrackers` is enabled).
     */
    suspend fun await(
        mangaId: Long,
        remoteTrack: Track,
        tracker: Tracker,
    ): Int? {
        val enabled = tracker is EnhancedTracker ||
            (resolveTrackPreferences()?.autoSyncChapterProgressFromTrackers?.get() ?: true)
        if (!enabled) return null
        return sync(mangaId, remoteTrack, tracker)
    }

    /**
     * Ported from Komikku: safely syncs continuous chapters up to [remoteTrack.lastChapterRead]
     * without regressing higher local reading progress or overwriting intentional manual gaps.
     */
    suspend fun sync(
        mangaId: Long,
        remoteTrack: Track,
        tracker: Tracker,
        ignoreWatermark: Boolean = false,
    ): Int? {
        val allChapters = getChaptersByMangaId.await(mangaId)
        val existingWatermark = if (ignoreWatermark) null else getWatermark(mangaId)

        val toMarkRead = computeChaptersToMarkRead(
            chapters = allChapters,
            targetLastChapterRead = remoteTrack.lastChapterRead,
            onlyAboveWatermark = existingWatermark,
        )
        val chapterUpdates = toMarkRead.map { it.copy(read = true).toChapterUpdate() }

        val localLastRead = computeContinuousLocalLastRead(allChapters)
        val lastRead = max(remoteTrack.lastChapterRead, localLastRead)
        val updatedTrack = remoteTrack.copy(lastChapterRead = lastRead)

        return try {
            if (lastRead > remoteTrack.lastChapterRead) {
                val synced = tracker.update(updatedTrack.toDbTrack()).toDomainTrack() ?: updatedTrack
                insertTrack.await(synced)
            }
            if (chapterUpdates.isNotEmpty() && remoteTrack.lastChapterRead > 0.0) {
                updateChapter.awaitAll(chapterUpdates)
            }
            updateWatermarkIfHigher(mangaId, lastRead)
            if (chapterUpdates.isNotEmpty()) lastRead.toInt() else null
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e)
            null
        }
    }

    /**
     * Offline-capable sync using already stored database tracks for [mangaId] (after backup restore,
     * source migration, library re-add, or offline source updates).
     */
    suspend fun syncFromLocalTracks(
        mangaId: Long,
        onlyChapterIds: Set<Long>? = null,
        ignoreWatermark: Boolean = false,
    ): Int {
        val prefs = resolveTrackPreferences()
        if (prefs != null && !prefs.autoSyncChapterProgressFromTrackers.get()) return 0

        val tracks = resolveGetTracks()?.await(mangaId).orEmpty()
        val maxTrackRead = tracks.maxOfOrNull { it.lastChapterRead } ?: 0.0
        if (maxTrackRead <= 0.0) return 0

        val allChapters = getChaptersByMangaId.await(mangaId)
        val existingWatermark = if (ignoreWatermark) null else getWatermark(mangaId)
        val toMark = computeChaptersToMarkRead(
            chapters = allChapters,
            targetLastChapterRead = maxTrackRead,
            onlyChapterIds = onlyChapterIds,
            onlyAboveWatermark = existingWatermark,
        )
        if (toMark.isEmpty()) {
            updateWatermarkIfHigher(mangaId, maxTrackRead)
            return 0
        }

        val updates = toMark.map { it.copy(read = true).toChapterUpdate() }
        updateChapter.awaitAll(updates)
        updateWatermarkIfHigher(mangaId, maxTrackRead)
        return updates.size
    }

    private fun getWatermark(mangaId: Long): Double? {
        val raw = resolveTrackPreferences()?.trackerChapterSyncWatermarks?.get()?.trim().orEmpty()
        if (raw.isEmpty() || raw == "{}") return null
        return runCatching {
            val obj = JSONObject(raw)
            val key = mangaId.toString()
            if (obj.has(key)) obj.optDouble(key, -1.0).takeIf { it >= 0.0 } else null
        }.getOrNull()
    }

    private fun updateWatermarkIfHigher(mangaId: Long, value: Double) {
        if (mangaId <= 0L || value <= 0.0) return
        val pref = resolveTrackPreferences()?.trackerChapterSyncWatermarks ?: return
        runCatching {
            val raw = pref.get().trim()
            val obj = if (raw.isNotEmpty() && raw != "{}") JSONObject(raw) else JSONObject()
            val key = mangaId.toString()
            val prev = if (obj.has(key)) obj.optDouble(key, 0.0) else 0.0
            if (value > prev) {
                obj.put(key, value)
                pref.set(obj.toString())
            }
        }
    }

    companion object {
        /**
         * Canonical chronological chapter selection (Komikku continuity guard):
         * - Ignores unrecognized chapters (`chapterNumber < 0`, e.g. unnumbered specials/extras).
         * - Scans from oldest to newest (`sourceOrder` descending, ties broken by `chapterNumber` ascending).
         * - Halts immediately if chapter numbers drop (`Vol. 2 Ch. 1` after `Ch. 50`) to prevent
         *   mis-marking unrelated volume resets or mismatched numbering schemes.
         * - Respects decimals (`599.5 <= 600.0`, `600.5 > 600.0`).
         * - Honors [onlyChapterIds] and [onlyAboveWatermark] so manual user unread toggles below a
         *   previously synced watermark are not overwritten.
         */
        fun computeChaptersToMarkRead(
            chapters: List<Chapter>,
            targetLastChapterRead: Double,
            onlyChapterIds: Set<Long>? = null,
            onlyAboveWatermark: Double? = null,
        ): List<Chapter> {
            if (targetLastChapterRead <= 0.0 || chapters.isEmpty()) return emptyList()

            val recognizedOrdered = chapters
                .filter { it.isRecognizedNumber }
                .sortedWith(
                    compareByDescending<Chapter> { it.sourceOrder }
                        .thenBy { it.chapterNumber },
                )

            var previousNumber = Double.NEGATIVE_INFINITY
            return recognizedOrdered
                .takeWhile { chapter ->
                    val current = chapter.chapterNumber
                    val isContinuousAndWithinTarget = current >= previousNumber && current <= targetLastChapterRead
                    if (isContinuousAndWithinTarget) {
                        previousNumber = current
                    }
                    isContinuousAndWithinTarget
                }
                .filter { chapter ->
                    if (chapter.read) return@filter false
                    if (onlyChapterIds != null) {
                        return@filter chapter.id in onlyChapterIds
                    }
                    if (onlyAboveWatermark != null && chapter.chapterNumber <= onlyAboveWatermark) {
                        return@filter false
                    }
                    true
                }
        }

        fun computeContinuousLocalLastRead(chapters: List<Chapter>): Double {
            val recognizedSorted = chapters
                .filter { it.isRecognizedNumber }
                .sortedBy { it.chapterNumber }
            if (recognizedSorted.isEmpty()) return 0.0
            val firstReadIdx = recognizedSorted.indexOfFirst { it.read }
            if (firstReadIdx < 0) return 0.0
            val continuousBlock = recognizedSorted.drop(firstReadIdx).takeWhile { it.read }
            if (firstReadIdx > 0) {
                val firstReadNumber = recognizedSorted[firstReadIdx].chapterNumber
                // Allow leading unread prologue / Ch. 0 / Ch. 0.5 / Ch. 1 before a real multi-chapter
                // reading run, while rejecting isolated late-chapter marks (e.g. Ch. 500 only).
                if (firstReadNumber > 2.0 || continuousBlock.size < 2) {
                    return 0.0
                }
            }
            return continuousBlock.lastOrNull()?.chapterNumber ?: 0.0
        }
    }
}
