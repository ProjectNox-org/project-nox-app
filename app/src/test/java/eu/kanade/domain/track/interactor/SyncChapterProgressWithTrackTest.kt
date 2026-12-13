package eu.kanade.domain.track.interactor

import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.database.models.Track as DbTrack
import eu.kanade.tachiyomi.data.track.Tracker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track

class SyncChapterProgressWithTrackTest {

    private fun ch(
        id: Long,
        num: Double,
        read: Boolean = false,
        sourceOrder: Long = 1000L - id,
    ): Chapter = Chapter.create().copy(
        id = id,
        mangaId = 42L,
        url = "/ch/$id",
        name = if (num < 0) "Extras" else "Cap. $num",
        chapterNumber = num,
        read = read,
        sourceOrder = sourceOrder,
    )

    private fun domainTrack(lastRead: Double, trackerId: Long = 2L): Track = Track(
        id = 10L,
        mangaId = 42L,
        trackerId = trackerId,
        remoteId = 999L,
        libraryId = 888L,
        title = "Tower of God",
        lastChapterRead = lastRead,
        totalChapters = 0L,
        status = 1L,
        score = 0.0,
        remoteUrl = "https://anilist.co/manga/999",
        startDate = 0L,
        finishDate = 0L,
        private = false,
    )

    @Test
    fun `AniList 600-chapter republished scenario marks 1 to 600 read and leaves 601 to 605 unread`() = runBlocking {
        // Republished chapters: total 605, oldest chapter 1 has highest sourceOrder (604) down to 605 (0)
        val chapters = (1..605).map { n ->
            ch(id = n.toLong(), num = n.toDouble(), read = false, sourceOrder = (605 - n).toLong())
        }
        val toMark = SyncChapterProgressWithTrack.computeChaptersToMarkRead(
            chapters = chapters,
            targetLastChapterRead = 600.0,
        )
        assertEquals(600, toMark.size)
        assertEquals((1L..600L).toList(), toMark.map { it.id })
        assertFalse(toMark.any { it.chapterNumber > 600.0 })
    }

    @Test
    fun `decimals and unrecognized specials and volume discontinuity behave safely`() {
        val chapters = listOf(
            ch(id = 1L, num = 1.0, sourceOrder = 9),
            ch(id = 2L, num = -1.0, sourceOrder = 8), // Unnumbered Extra -> must NOT be touched or break continuity
            ch(id = 3L, num = 599.5, sourceOrder = 7), // Decimal <= 600 -> read
            ch(id = 4L, num = 600.0, sourceOrder = 6),
            ch(id = 5L, num = 600.5, sourceOrder = 5), // Decimal > 600 -> stays unread
            ch(id = 6L, num = 1.0, sourceOrder = 4), // Volume 2 reset AFTER 600.5 -> stopped cleanly
        )
        val res1 = SyncChapterProgressWithTrack.computeChaptersToMarkRead(chapters, targetLastChapterRead = 600.0)
        assertEquals(listOf(1L, 3L, 4L), res1.map { it.id })

        // Discontinuity guard: after Vol 1 Ch 50, Vol 2 Ch 1 drops below 50 and target is 80 -> stops before Vol 2 Ch 1!
        val volResetChapters = listOf(
            ch(id = 10L, num = 49.0, sourceOrder = 5),
            ch(id = 11L, num = 50.0, sourceOrder = 4),
            ch(id = 12L, num = 1.0, sourceOrder = 3),
            ch(id = 13L, num = 2.0, sourceOrder = 2),
        )
        val resVol = SyncChapterProgressWithTrack.computeChaptersToMarkRead(volResetChapters, targetLastChapterRead = 80.0)
        assertEquals(listOf(10L, 11L), resVol.map { it.id })
    }

    @Test
    fun `offline syncFromLocalTracks pushes nothing on toggle OFF and preserves higher local progress when ON`() = runBlocking {
        val prefs = TrackPreferences(InMemoryPreferenceStore())
        val updatedSlots = mutableListOf<List<ChapterUpdate>>()
        val updateChapter = mockk<UpdateChapter> {
            coEvery { awaitAll(capture(updatedSlots)) } returns Unit
        }
        val insertTrack = mockk<InsertTrack> {
            coEvery { await(any()) } returns Unit
        }
        val chapters = listOf(
            ch(1L, 1.0, read = true, sourceOrder = 5),
            ch(2L, 2.0, read = true, sourceOrder = 4),
            ch(3L, 3.0, read = false, sourceOrder = 3),
            ch(4L, 4.0, read = false, sourceOrder = 2),
        )
        val getChapters = mockk<GetChaptersByMangaId> {
            coEvery { await(42L) } returns chapters
        }
        val getTracks = mockk<GetTracks> {
            coEvery { await(42L) } returns listOf(domainTrack(lastRead = 3.0))
        }

        val syncer = SyncChapterProgressWithTrack(updateChapter, insertTrack, getChapters, getTracks, prefs)

        // With toggle OFF, offline sync does nothing
        prefs.autoSyncChapterProgressFromTrackers.set(false)
        assertEquals(0, syncer.syncFromLocalTracks(42L))
        coVerify(exactly = 0) { updateChapter.awaitAll(any()) }

        // With toggle ON, offline sync marks chapter 3 read, keeps chapter 4 unread, preserves 1 & 2
        prefs.autoSyncChapterProgressFromTrackers.set(true)
        assertEquals(1, syncer.syncFromLocalTracks(42L))
        assertEquals(listOf(3L), updatedSlots.single().map { it.id })
        assertTrue(updatedSlots.single().single().read == true)
    }

    @Test
    fun `watermark prevents overwriting manual user unread on routine refresh while higher remote sync still advances`() = runBlocking {
        val prefs = TrackPreferences(InMemoryPreferenceStore())
        val updatedSlots = mutableListOf<List<ChapterUpdate>>()
        val updateChapter = mockk<UpdateChapter> {
            coEvery { awaitAll(capture(updatedSlots)) } returns Unit
        }
        val insertTrack = mockk<InsertTrack> {
            coEvery { await(any()) } returns Unit
        }
        val tracker = mockk<Tracker>(relaxed = true) {
            every { id } returns 2L
        }
        coEvery { tracker.update(any(), any()) } answers { firstArg<DbTrack>() }

        // User previously synced up to Ch 10, then manually marked Ch 8 unread to re-read it.
        var chaptersState = listOf(
            ch(1L, 8.0, read = false, sourceOrder = 10),
            ch(2L, 9.0, read = true, sourceOrder = 9),
            ch(3L, 10.0, read = true, sourceOrder = 8),
            ch(4L, 11.0, read = false, sourceOrder = 7),
        )
        val getChapters = mockk<GetChaptersByMangaId> {
            coEvery { await(42L) } answers { chaptersState }
        }
        val syncer = SyncChapterProgressWithTrack(updateChapter, insertTrack, getChapters, mockk(relaxed = true), prefs)

        // First sync at 10.0 sets watermark=10.0 -> marks 8 read initially
        syncer.await(42L, domainTrack(lastRead = 10.0), tracker)
        assertEquals(listOf(1L), updatedSlots.last().map { it.id })

        // Now user intentionally unreads chapter 8 again; routine refresh at 10.0 must NOT force it back to read
        chaptersState = listOf(
            ch(1L, 8.0, read = false, sourceOrder = 10),
            ch(2L, 9.0, read = true, sourceOrder = 9),
            ch(3L, 10.0, read = true, sourceOrder = 8),
            ch(4L, 11.0, read = false, sourceOrder = 7),
        )
        updatedSlots.clear()
        syncer.await(42L, domainTrack(lastRead = 10.0), tracker)
        assertTrue(updatedSlots.isEmpty(), "Manual unread below watermark 10.0 must not be overwritten")

        // When tracker later advances to 11.0, chapter 11 IS marked read cleanly
        syncer.await(42L, domainTrack(lastRead = 11.0), tracker)
        assertEquals(listOf(4L), updatedSlots.single().map { it.id })
    }

    @Test
    fun `local continuous progress higher than tracker updates tracker instead of losing local progress`() = runBlocking {
        val prefs = TrackPreferences(InMemoryPreferenceStore())
        val pushedTrack = slot<DbTrack>()
        val tracker = mockk<Tracker>(relaxed = true) {
            every { id } returns 2L
        }
        coEvery { tracker.update(capture(pushedTrack), any()) } answers { firstArg<DbTrack>() }

        val chapters = listOf(
            ch(1L, 1.0, read = true, sourceOrder = 5),
            ch(2L, 2.0, read = true, sourceOrder = 4),
            ch(3L, 3.0, read = true, sourceOrder = 3),
            ch(4L, 4.0, read = true, sourceOrder = 2),
            ch(5L, 5.0, read = false, sourceOrder = 1),
        )
        val syncer = SyncChapterProgressWithTrack(
            updateChapter = mockk { coEvery { awaitAll(any()) } returns Unit },
            insertTrack = mockk { coEvery { await(any()) } returns Unit },
            getChaptersByMangaId = mockk { coEvery { await(42L) } returns chapters },
            getTracks = mockk(relaxed = true),
            trackPreferences = prefs,
        )

        // Tracker only knows Ch 2, but local user read through Ch 4
        syncer.await(42L, domainTrack(lastRead = 2.0), tracker)
        assertEquals(4.0, pushedTrack.captured.last_chapter_read)
    }

    @Test
    fun `leading unread prologue does not block continuous local progress while isolated late chapter still does not jump`() {
        val withPrologueSkipped = listOf(
            ch(1L, 0.0, read = false),
            ch(2L, 0.5, read = false),
            ch(3L, 1.0, read = false),
            ch(4L, 2.0, read = true),
            ch(5L, 3.0, read = true),
            ch(6L, 4.0, read = true),
            ch(7L, 5.0, read = false),
        )
        assertEquals(4.0, SyncChapterProgressWithTrack.computeContinuousLocalLastRead(withPrologueSkipped))

        val isolatedJump = listOf(
            ch(1L, 1.0, read = false),
            ch(2L, 2.0, read = false),
            ch(3L, 500.0, read = true),
        )
        assertEquals(0.0, SyncChapterProgressWithTrack.computeContinuousLocalLastRead(isolatedJump))
    }
}
