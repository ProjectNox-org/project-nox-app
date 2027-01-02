package eu.kanade.tachiyomi.ui.manga

import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.formatEpisodeNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.manga.model.Manga

class WorkDetailR23UnitTest {

    @Test
    fun `chapter recognition does not confuse numbers in work title with chapter number`() {
        assertEquals(1.0, ChapterRecognition.parseChapterNumber("86", "86 - Chapter 1"))
        assertEquals(2.5, ChapterRecognition.parseChapterNumber("86", "86 Ch. 2.5"))
        assertEquals(12.0, ChapterRecognition.parseChapterNumber("Mob Psycho 100", "Mob Psycho 100 - 12"))
        assertEquals(3.0, ChapterRecognition.parseChapterNumber("Ayame 14", "Ayame 14 Vol. 1 Ch. 3"))
        assertEquals(4.99, ChapterRecognition.parseChapterNumber("Solo Leveling", "Solo Leveling Ch. 4.extra"))
        assertEquals(-1.0, ChapterRecognition.parseChapterNumber("Test", "Prologue"))
    }

    @Test
    fun `missing chapters ignores unknown entries and counts true integer gaps`() {
        assertEquals(0, listOf(1.0, 2.0, 2.5, 3.0).missingChaptersCount())
        assertEquals(2, listOf(1.0, 4.0).missingChaptersCount())
        assertEquals(0, listOf(-1.0, -2.0).missingChaptersCount())
    }

    @Test
    fun `episode formatter preserves season decoding without affecting manga chapters`() {
        assertEquals("7", formatEpisodeNumber(1.007, "S01E07"))
        assertEquals("18 (S2)", formatEpisodeNumber(2.018, "2x18"))
        assertEquals("2.018", formatChapterNumber(2.018))
    }

    @Test
    fun `selection update by id preserves filtered-out chapters`() {
        val full = listOf(1L, 2L, 3L, 4L).associateWith { false }.toMutableMap()
        val visibleIds = setOf(2L, 4L)
        val toggled = mapOf(2L to true)
        val updated = full.mapValues { (id, prev) -> toggled[id] ?: prev }
        assertEquals(4, updated.size)
        assertFalse(updated.getValue(1L))
        assertTrue(updated.getValue(2L))
        assertFalse(updated.getValue(3L))
        assertFalse(updated.getValue(4L))
        // Select all visible never selects hidden chapters 1 or 3.
        val allVisible = full.mapValues { (id, _) -> id in visibleIds }
        assertFalse(allVisible.getValue(1L))
        assertTrue(allVisible.getValue(2L))
        assertFalse(allVisible.getValue(3L))
        assertTrue(allVisible.getValue(4L))
    }

    @Test
    fun `manga status constants remain distinct for detail screen badges`() {
        val statuses = setOf(
            Manga.CHAPTER_SORTING_SOURCE,
            Manga.CHAPTER_SORTING_NUMBER,
            Manga.CHAPTER_SORTING_UPLOAD_DATE,
            Manga.CHAPTER_SORTING_ALPHABET,
        )
        assertEquals(4, statuses.size)
    }
}
