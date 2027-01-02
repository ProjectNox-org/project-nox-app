package eu.kanade.tachiyomi.ui.r25

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class R25InternalScreensParityTest {

    private fun resolveRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").exists() && File(cur, "i18n").exists()) return cur
            cur = cur.parentFile
        }
        error("Could not locate repo root")
    }

    private fun migrationProgress(index: Int, totalCount: Int): Float {
        val safeTotal = totalCount.coerceAtLeast(1)
        return ((index + 1).toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
    }

    private fun firstGraphemeInitial(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "N"
        val end = trimmed.offsetByCodePoints(0, 1)
        return trimmed.substring(0, end).uppercase()
    }

    private fun takeCodePoints(raw: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        if (raw.codePointCount(0, raw.length) <= maxCodePoints) return raw
        return raw.substring(0, raw.offsetByCodePoints(0, maxCodePoints))
    }

    private fun storageUsedRatio(available: Long, total: Long): Float {
        if (total <= 0L) return 0f
        return (1f - (available.coerceIn(0L, total).toFloat() / total.toFloat())).coerceIn(0f, 1f)
    }

    private val explicitChapterRegex =
        Regex("(?i)(?:ch(?:ap(?:ter)?)?|cap(?:[ií]tulo)?|ep(?:is[oó]dio)?)\\.?\\s*(\\d+(?:\\.\\d+)?)")
    private val anyNumberRegex = Regex("\\d+(?:\\.\\d+)?")

    private fun extractSortChapterNumber(name: String): Double? {
        return explicitChapterRegex.find(name)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            ?: anyNumberRegex.findAll(name).lastOrNull()?.value?.toDoubleOrNull()
    }

    @Test
    fun `migration progress handles zero, single, and multi-item queues without NaN`() {
        val pZero = migrationProgress(0, 0)
        assertTrue(pZero.isFinite() && pZero in 0f..1f)
        assertEquals(1f, migrationProgress(0, 1))
        assertEquals(0.25f, migrationProgress(0, 4))
        assertEquals(0.5f, migrationProgress(1, 4))
        assertEquals(1f, migrationProgress(3, 4))
        assertEquals(1f, migrationProgress(10, 4))
    }

    @Test
    fun `unicode emoji and RTL truncation never splits surrogate pairs`() {
        val emojiName = "🦊NoxUser"
        assertEquals("🦊", firstGraphemeInitial(emojiName))
        assertEquals("🦊N", takeCodePoints(emojiName, 2))
        assertEquals("N", firstGraphemeInitial("   "))
        val rtl = "مرحبا بالعالم"
        assertEquals("م", firstGraphemeInitial(rtl))
        assertEquals(5, takeCodePoints(rtl, 5).codePointCount(0, takeCodePoints(rtl, 5).length))
        val cjk = "日本語テスト"
        assertEquals("日", firstGraphemeInitial(cjk))
    }

    @Test
    fun `storage ratio guard prevents division by zero NaN`() {
        assertEquals(0f, storageUsedRatio(0L, 0L))
        assertEquals(0f, storageUsedRatio(500L, -1L))
        assertEquals(0.5f, storageUsedRatio(50L, 100L))
        assertEquals(0f, storageUsedRatio(200L, 100L))
        assertEquals(1f, storageUsedRatio(-10L, 100L))
    }

    @Test
    fun `category duplicate check is trimmed and case-insensitive`() {
        val existing = listOf("Favorites", "Action")
        val isDup: (String) -> Boolean = { candidate ->
            val trimmed = candidate.trim()
            trimmed.isNotEmpty() && existing.any { it.trim().equals(trimmed, ignoreCase = true) }
        }
        assertTrue(isDup("  favorites "))
        assertTrue(isDup("ACTION"))
        assertFalse(isDup("Sci-Fi"))
        assertFalse(isDup("   "))
    }

    @Test
    fun `chapter sort orders Vol 2 Ch 1 before Vol 1 Ch 10`() {
        val sorted = listOf("Vol. 1 Ch. 10", "Vol. 2 Ch. 1", "Ep. 5.5")
            .sortedBy { extractSortChapterNumber(it) ?: Double.MAX_VALUE }
        assertEquals(listOf("Vol. 2 Ch. 1", "Ep. 5.5", "Vol. 1 Ch. 10"), sorted)
    }

    @Test
    fun `profile and statistics completed entry predicate stays coherent`() {
        val isEntryCompleted: (Long, Long) -> Boolean = { totalChapters, unreadCount ->
            totalChapters > 0L && unreadCount == 0L
        }
        assertFalse(isEntryCompleted(0L, 0L))
        assertTrue(isEntryCompleted(12L, 0L))
        assertFalse(isEntryCompleted(12L, 3L))
        assertFalse(isEntryCompleted(1L, 1L))
        assertTrue(isEntryCompleted(1L, 0L))
    }

    @Test
    fun `R25 i18n keys exist and are non-blank across base and 7 priority locales`() {
        val root = resolveRepoRoot()
        val locales = listOf("base", "pt-rBR", "es", "ko", "ja", "zh-rCN", "ar")
        val requiredStrings = listOf(
            "label_new",
            "media_type_streaming",
            "storage_overview_title",
            "storage_total_managed",
            "storage_scanning",
            "storage_library_safe_note",
            "storage_clear_confirm_title",
            "storage_clear_confirm_body",
            "translation_history_title",
            "translation_history_empty",
            "translation_queue_empty",
            "translation_queue_pause_all",
            "translation_queue_resume_all",
            "translation_queue_cancel_all_title",
            "translation_queue_cancel_all_body",
            "translation_queue_pending",
            "translation_queue_failed",
            "ach_cat_novel",
        )
        val requiredPlurals = listOf(
            "updates_summary_chapters_plural",
            "updates_summary_series_plural",
            "updates_group_chapters_plural",
            "updates_group_episodes_plural",
        )
        val dbf = DocumentBuilderFactory.newInstance()
        for (loc in locales) {
            val sDoc = dbf.newDocumentBuilder().parse(File(root, "i18n/src/commonMain/moko-resources/$loc/strings.xml"))
            val sNodes = sDoc.documentElement.getElementsByTagName("string")
            val sMap = HashMap<String, String>()
            for (i in 0 until sNodes.length) {
                val el = sNodes.item(i) as Element
                sMap[el.getAttribute("name")] = el.textContent
            }
            for (k in requiredStrings) {
                val v = sMap[k]
                assertTrue(!v.isNullOrBlank(), "Missing or blank $k in $loc/strings.xml")
            }
            if (loc in listOf("ko", "ja", "zh-rCN")) {
                assertFalse(sMap["ach_cat_novel"].equals("Novel", ignoreCase = true), "ach_cat_novel still untranslated in $loc")
            }

            val pDoc = dbf.newDocumentBuilder().parse(File(root, "i18n/src/commonMain/moko-resources/$loc/plurals.xml"))
            val pNodes = pDoc.documentElement.getElementsByTagName("plurals")
            val pNames = HashSet<String>()
            for (i in 0 until pNodes.length) {
                val el = pNodes.item(i) as Element
                pNames.add(el.getAttribute("name"))
            }
            for (k in requiredPlurals) {
                assertTrue(k in pNames, "Missing plural $k in $loc/plurals.xml")
            }
        }
    }
}
