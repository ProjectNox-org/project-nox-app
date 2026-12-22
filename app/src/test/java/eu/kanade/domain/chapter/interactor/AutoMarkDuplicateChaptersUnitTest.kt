package eu.kanade.domain.chapter.interactor

import eu.kanade.domain.download.interactor.DeleteDownload
import eu.kanade.domain.sync.SyncScheduler
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.merge.MergeGroupRepository
import tachiyomi.domain.merge.MergedChapterUnitRepository

class AutoMarkDuplicateChaptersUnitTest {

    private fun chapter(
        id: Long,
        mangaId: Long = 10L,
        number: Double,
        read: Boolean = false,
        url: String = "/ch/$id",
        scanlator: String? = "ScanA",
        name: String = "Chapter $number",
    ) = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        url = url,
        name = name,
        scanlator = scanlator,
        chapterNumber = number,
        read = read,
    )

    private fun buildSetReadStatus(
        chaptersByManga: Map<Long, List<Chapter>>,
        dupPrefValues: Set<String>,
        updatesLog: MutableList<List<ChapterUpdate>>,
    ): SetReadStatus {
        val downloadPrefs = mockk<DownloadPreferences>(relaxed = true) {
            every { removeAfterMarkedAsRead.get() } returns false
        }
        val deleteDownload = mockk<DeleteDownload>(relaxed = true)
        val mangaRepo = mockk<MangaRepository>(relaxed = true) {
            coEvery { getMangaById(any()) } returns Manga.create().copy(id = 10L, source = 999L, title = "Test Manga")
        }
        val chapterRepo = mockk<ChapterRepository>(relaxed = true) {
            coEvery { getChapterByMangaId(any()) } answers {
                chaptersByManga[firstArg<Long>()].orEmpty()
            }
            coEvery { updateAll(any()) } answers {
                updatesLog += firstArg<List<ChapterUpdate>>()
            }
        }
        val syncScheduler = mockk<SyncScheduler>(relaxed = true)
        val mergeGroupRepo = mockk<MergeGroupRepository>(relaxed = true) {
            coEvery { getGroupId(any()) } returns null
        }
        val mergedUnitRepo = mockk<MergedChapterUnitRepository>(relaxed = true)
        val libPref = mockk<Preference<Set<String>>> {
            every { get() } returns dupPrefValues
        }
        val libraryPrefs = mockk<LibraryPreferences>(relaxed = true) {
            every { markDuplicateReadChapterAsRead } returns libPref
        }
        return SetReadStatus(
            downloadPreferences = downloadPrefs,
            deleteDownload = deleteDownload,
            mangaRepository = mangaRepo,
            chapterRepository = chapterRepo,
            syncScheduler = syncScheduler,
            mergeGroupRepository = mergeGroupRepo,
            mergedChapterUnitRepository = mergedUnitRepo,
            libraryPreferences = libraryPrefs,
        )
    }

    @Test
    fun scenario1_readerFinishAndDuplicatesShareExactNumberOnly() = runTest {
        val ch115 = chapter(id = 1, number = 115.0)
        val ch116a = chapter(id = 2, number = 116.0, scanlator = "ScanA")
        val ch116b = chapter(id = 3, number = 116.0, scanlator = "ScanB")
        val ch116c = chapter(id = 4, number = 116.0, scanlator = "ScanC")
        val ch117 = chapter(id = 5, number = 117.0)
        val otherWork116 = chapter(id = 6, mangaId = 99L, number = 116.0)
        val all = mapOf(10L to listOf(ch115, ch116a, ch116b, ch116c, ch117), 99L to listOf(otherWork116))
        val updates = mutableListOf<List<ChapterUpdate>>()
        val interactor = buildSetReadStatus(
            all,
            setOf(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING, LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW),
            updates,
        )

        interactor.await(read = true, ch116a)

        val allUpdatedIds = updates.flatten().filter { it.read == true }.map { it.id }.toSet()
        assertEquals(setOf(2L, 3L, 4L), allUpdatedIds)
        assertFalse(1L in allUpdatedIds)
        assertFalse(5L in allUpdatedIds)
        assertFalse(6L in allUpdatedIds)
    }

    @Test
    fun scenario2_manualMarkReadPropagatesToDuplicateScan() = runTest {
        val ch17a = chapter(id = 10, number = 17.0, scanlator = "ScanA")
        val ch17b = chapter(id = 11, number = 17.0, scanlator = "ScanB")
        val updates = mutableListOf<List<ChapterUpdate>>()
        val interactor = buildSetReadStatus(
            mapOf(10L to listOf(ch17a, ch17b)),
            setOf(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING),
            updates,
        )

        interactor.await(read = true, ch17a)
        assertEquals(setOf(10L, 11L), updates.flatten().filter { it.read == true }.map { it.id }.toSet())
    }

    @Test
    fun scenario3_syncNewDuplicateMarksReadImmediatelyAndExcludesFromReturnedNew() = runTest {
        val existing17 = chapter(id = 1, number = 17.0, read = true, url = "/scanA/17", scanlator = "ScanA")
        val incomingNew17 = SChapter.create().apply {
            url = "/scanB/17"
            name = "Chapter 17"
            chapter_number = 17f
            scanlator = "ScanB"
        }
        val incomingNew18 = SChapter.create().apply {
            url = "/scanB/18"
            name = "Chapter 18"
            chapter_number = 18f
            scanlator = "ScanB"
        }
        val addedSlot = slot<List<Chapter>>()
        val chapterRepo = mockk<ChapterRepository>(relaxed = true) {
            coEvery { addAll(capture(addedSlot)) } answers { firstArg<List<Chapter>>() }
        }
        val dupPref = mockk<Preference<Set<String>>> {
            every { get() } returns setOf(
                LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING,
                LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW,
            )
        }
        val sync = SyncChaptersWithSource(
            downloadManager = mockk<DownloadManager>(relaxed = true),
            downloadProvider = mockk<DownloadProvider>(relaxed = true),
            chapterRepository = chapterRepo,
            shouldUpdateDbChapter = mockk<ShouldUpdateDbChapter>(relaxed = true) {
                coEvery { await(any(), any()) } returns false
            },
            updateManga = mockk<UpdateManga>(relaxed = true),
            updateChapter = mockk<UpdateChapter>(relaxed = true),
            getChaptersByMangaId = mockk<GetChaptersByMangaId>(relaxed = true) {
                coEvery { await(10L) } returns listOf(existing17)
            },
            getExcludedScanlators = mockk<GetExcludedScanlators>(relaxed = true) {
                coEvery { await(10L) } returns emptySet()
            },
            libraryPreferences = mockk<LibraryPreferences>(relaxed = true) {
                every { markDuplicateReadChapterAsRead } returns dupPref
            },
        )

        val returnedNew = sync.await(
            rawSourceChapters = listOf(incomingNew17, incomingNew18),
            manga = Manga.create().copy(id = 10L, title = "Manga Test", source = 1L),
            source = mockk<Source>(relaxed = true),
        )

        val saved17 = addedSlot.captured.first { it.url == "/scanB/17" }
        val saved18 = addedSlot.captured.first { it.url == "/scanB/18" }
        assertTrue(saved17.read, "New duplicate chapter 17 must be persisted already read=true")
        assertFalse(saved18.read, "New unread chapter 18 must stay read=false")
        assertEquals(listOf("/scanB/18"), returnedNew.map { it.url })
    }

    @Test
    fun scenario4_decimalChaptersAreDistinct() = runTest {
        val ch17 = chapter(id = 1, number = 17.0)
        val ch17_5 = chapter(id = 2, number = 17.5)
        val ch17_5b = chapter(id = 3, number = 17.5, scanlator = "ScanB")
        val updates = mutableListOf<List<ChapterUpdate>>()
        val interactor = buildSetReadStatus(
            mapOf(10L to listOf(ch17, ch17_5, ch17_5b)),
            setOf(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING),
            updates,
        )

        interactor.await(read = true, ch17_5)
        val ids = updates.flatten().filter { it.read == true }.map { it.id }.toSet()
        assertEquals(setOf(2L, 3L), ids)
        assertFalse(1L in ids)
    }

    @Test
    fun scenario5_unrecognizedChaptersNeverMarkEachOtherAsDuplicates() = runTest {
        val specialA = chapter(id = 1, number = -1.0, name = "Special A")
        val specialB = chapter(id = 2, number = -1.0, name = "Special B")
        val updates = mutableListOf<List<ChapterUpdate>>()
        val interactor = buildSetReadStatus(
            mapOf(10L to listOf(specialA, specialB)),
            setOf(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING, LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW),
            updates,
        )

        interactor.await(read = true, specialA)
        val ids = updates.flatten().filter { it.read == true }.map { it.id }.toSet()
        assertEquals(setOf(1L), ids)
        assertFalse(2L in ids)
    }

    @Test
    fun scenario6_toggleOffDisablesDuplicatePropagation() = runTest {
        val ch17a = chapter(id = 1, number = 17.0, scanlator = "ScanA")
        val ch17b = chapter(id = 2, number = 17.0, scanlator = "ScanB")
        val updates = mutableListOf<List<ChapterUpdate>>()
        val interactor = buildSetReadStatus(
            mapOf(10L to listOf(ch17a, ch17b)),
            emptySet(),
            updates,
        )

        interactor.await(read = true, ch17a)
        assertEquals(setOf(1L), updates.flatten().filter { it.read == true }.map { it.id }.toSet())
    }

    @Test
    fun scenario7_exactDoubleComparisonAndSkipDuplicateOrder() {
        val ch116a = chapter(id = 1, number = 116.0, scanlator = "ScanA")
        val ch116b = chapter(id = 2, number = 116.0, scanlator = "ScanB")
        val ch117 = chapter(id = 3, number = 117.0, scanlator = "ScanA")
        val extra1 = chapter(id = 4, number = -1.0, name = "Extra 1")
        val extra2 = chapter(id = 5, number = -1.0, name = "Extra 2")
        val ordered = listOf(ch116a, ch116b, ch117, extra1, extra2)
        // Mirror ReaderViewModel removeDuplicates contract: keep selected ch116a, skip dup ch116b, keep ch117 & both -1.0 extras
        val deduped = ordered
            .groupBy { if (it.isRecognizedNumber && it.chapterNumber >= 0.0) it.chapterNumber else it.id.toDouble() + 1_000_000.0 }
            .values
            .map { group -> group.firstOrNull { it.id == ch116a.id } ?: group.first() }
        assertEquals(listOf(1L, 3L, 4L, 5L), deduped.map { it.id })
    }
}
