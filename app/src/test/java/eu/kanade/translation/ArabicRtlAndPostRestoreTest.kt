package eu.kanade.translation

import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import eu.kanade.translation.data.RenderedPageEntry
import eu.kanade.translation.data.RenderedPageState
import eu.kanade.translation.data.TranslatedChapterManifest
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.presentation.TranslationScriptHelper
import eu.kanade.translation.presentation.TranslationTypeFonts
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArabicRtlAndPostRestoreTest {

    @Test
    fun `arabic script helper forces Arabic font regardless of font-per-balloon setting`() {
        val arabic = "لا يمكنك دخول هذه البوابة!"
        val latin = "Você não pode entrar neste portal!"

        assertTrue(TranslationScriptHelper.containsArabicOrRtl(arabic))
        assertFalse(TranslationScriptHelper.containsArabicOrRtl(latin))
        assertEquals("الأفغقينًٌٍّ", TranslationScriptHelper.lineHeightSampleFor(arabic))
        assertEquals("ÁÉÃÇÉÔÓgpqy|", TranslationScriptHelper.lineHeightSampleFor(latin))

        assertEquals(
            R.font.noto_sans_arabic_bold,
            TranslationTypeFonts.fontResIdFor(
                regionType = TranslationBlock.REGION_TYPE_SHOUT,
                dialogueFont = TranslationFont.ANIME_ACE,
                text = arabic,
                fontPerBalloonType = false,
            ),
        )
        assertEquals(
            R.font.manga_master_bb,
            TranslationTypeFonts.fontResIdFor(
                regionType = TranslationBlock.REGION_TYPE_SHOUT,
                dialogueFont = TranslationFont.ANIME_ACE,
                text = latin,
                fontPerBalloonType = true,
            ),
        )
    }

    @Test
    fun `manifest round-trips explicit render lifecycle states safely`() {
        val manifest = TranslatedChapterManifest(
            pipelineVersion = 2,
            ocrEngine = "MEGA_OCR",
            translatorEngine = "MEGA",
            sourceLanguage = "ENGLISH",
            targetLanguage = "ARABIC",
            updatedAtMs = 1_700_000_000_000L,
            pages = mapOf(
                "001.jpg" to RenderedPageEntry("001.jpg", 0, RenderedPageState.COMPLETED, "page_0000.webp", 960, 1440, 4, 4),
                "002.jpg" to RenderedPageEntry("002.jpg", 1, RenderedPageState.PARTIAL, "page_0001.webp", 960, 1440, 3, 2, "1 block skipped"),
                "003.jpg" to RenderedPageEntry("003.jpg", 2, RenderedPageState.FAILED, null, errorReason = "Disk low"),
            ),
        )
        val encoded = Json.encodeToString(manifest)
        val decoded = Json.decodeFromString<TranslatedChapterManifest>(encoded)
        assertEquals(manifest, decoded)
        assertEquals(RenderedPageState.COMPLETED, decoded.pages["001.jpg"]?.state)
        assertEquals(RenderedPageState.PARTIAL, decoded.pages["002.jpg"]?.state)
        assertEquals(RenderedPageState.FAILED, decoded.pages["003.jpg"]?.state)
    }

    @Test
    fun `post-restore sanitization quarantines foreign fork translation ordinals and preserves PC credentials`() {
        val foreignRaw = mapOf<String, Any?>(
            "ocr_engine" to "999",
            "translation_engine" to 999,
            "translation_font" to "custom_unknown_cronos_font",
            "ocr_pc_server_password" to "",
            "ocr_pc_server_key" to "",
            "auto_translate_font_scale" to 3.5f,
            "translation_live_online" to true,
            "translate_language_to" to "ARABIC",
        )
        val origin = BackupPreferenceSanitizer.detectOrigin(foreignRaw)
        assertEquals(BackupPreferenceSanitizer.Origin.FOREIGN_OR_LEGACY, origin)

        assertTrue(BackupPreferenceSanitizer.evaluate("ocr_engine", "999", origin, null) is BackupPreferenceSanitizer.Decision.Reject)
        assertTrue(BackupPreferenceSanitizer.evaluate("translation_engine", 999, origin, null) is BackupPreferenceSanitizer.Decision.Reject)
        assertTrue(BackupPreferenceSanitizer.evaluate("translation_font", "custom", origin, null) is BackupPreferenceSanitizer.Decision.Reject)
        assertTrue(BackupPreferenceSanitizer.evaluate("ocr_pc_server_password", "", origin, "secret123") is BackupPreferenceSanitizer.Decision.Reject)
        assertTrue(BackupPreferenceSanitizer.evaluate("ocr_pc_server_key", "", origin, "pair_token_xyz") is BackupPreferenceSanitizer.Decision.Reject)
        assertTrue(BackupPreferenceSanitizer.evaluate("translate_language_to", "ARABIC", origin, "PORTUGUESE") is BackupPreferenceSanitizer.Decision.Reject)

        val noxRaw = mapOf<String, Any?>(
            BackupPreferenceSanitizer.SCHEMA_ORIGIN_KEY to BackupPreferenceSanitizer.SCHEMA_ORIGIN_VALUE,
            BackupPreferenceSanitizer.SCHEMA_VERSION_KEY to BackupPreferenceSanitizer.CURRENT_SCHEMA_VERSION,
            "translate_language_to" to "ARABIC",
        )
        val noxOrigin = BackupPreferenceSanitizer.detectOrigin(noxRaw)
        assertEquals(BackupPreferenceSanitizer.Origin.PROJECT_NOX, noxOrigin)
        assertTrue(BackupPreferenceSanitizer.evaluate("translate_language_to", "ARABIC", noxOrigin, "PORTUGUESE") is BackupPreferenceSanitizer.Decision.Accept)
    }
}
