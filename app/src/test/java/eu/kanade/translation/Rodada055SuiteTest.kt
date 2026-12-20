package eu.kanade.translation

import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.tachiyomi.data.recommendations.RecommendationTitleMatcher
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.postEditMachineTranslation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.domain.translation.TranslationPreferences

class Rodada055SuiteTest {

    @Test
    fun `arcane rune gibberish is rejected even when balloonDetected is true`() {
        val runeSamples = listOf(
            "HAMUETNOEESPDIT-PEATENTO",
            "6P423282ST02",
            "8R2DT2YR",
            "→1h↑BHY+",
            "BrEarirtarab PrePIN TEhB Ane",
            "ID + DICA ↑* +",
            "R* INI B4BBI 小*",
            "PIYY9RBLSPBSLPB9",
            "HAMUETNOEESPDIT-PEATENTO IPe PIYY9RBLSPBSLPB9AY40S AY DOTTRRSEY AP PIAY TOPO FAR NEPABBBELN",
            "YOT TASEDR 6P423282ST02",
            "veah ests4 T6701887",
        )
        for (sample in runeSamples) {
            assertTrue(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(sample, balloonDetected = true),
                "Expected rune noise rejected (balloonDetected=true): $sample",
            )
            assertTrue(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(sample, balloonDetected = false),
                "Expected rune noise rejected (balloonDetected=false): $sample",
            )
        }
    }

    @Test
    fun `clean RPG stats and normal dialogue are preserved`() {
        val validSamples = listOf(
            "HP +150",
            "STR 32",
            "Lv. 99",
            "NOT BAD, REBORN KING.",
            "SO RIN AND I FELL OUT OF SYNC.",
            "YEAAAH!",
        )
        for (sample in validSamples) {
            assertFalse(
                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(sample, balloonDetected = true),
                "Expected valid text preserved: $sample",
            )
        }
    }

    @Test
    fun `legal disclaimers are filtered as non-translatable credits`() {
        assertTrue(
            TranslationRecoveryPolicy.isWatermarkOrCredit(
                "\"THIS STORY IS A WORK OF FICTION AND HAS NO RELATION TO ANY REAL PEOPLE, ORGANIZATIONS, OR EVENTS.",
            ),
        )
        assertTrue(TranslationRecoveryPolicy.isWatermarkOrCredit("PALSCANS.ORG"))
    }

    @Test
    fun `dehyphenation and ellipsis restoration and glued quote spacing`() {
        assertEquals("AND OBLITERATE IT!!!", normalizeTranslationText("AND OBLITER- ATE-IT!!!"))
        assertEquals(
            "...Mas vou ignorar...",
            postEditMachineTranslation(".But I'll ignore it...", ".Mas vou ignorar...", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "...Mas vou ignorar...",
            postEditMachineTranslation("...But I'll ignore it...", ":Mas vou ignorar...", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "O 'REI",
            postEditMachineTranslation("THE 'KING", "O'REI", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "A \"JOGO\" DE BAROU!!",
            postEditMachineTranslation("BAROU'S \"GAMBLE\"!!", "A\"JOGO\" DE BAROU!!", TextTranslatorLanguage.PORTUGUESE),
        )
    }

    @Test
    fun `pt and en auto-translate explicit source override prevents silent skip`() {
        val ptToEn = AutoTranslateDownloadPolicy.evaluate(
            origin = TranslationRequestOrigin.DOWNLOAD_COMPLETION,
            sourceLangRaw = "pt-BR",
            targetLangRaw = "en",
            globalEnabled = true,
            allowedSourceLanguages = setOf("en", "ja", "ko", "zh", "pt", "es"),
            perSourceRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            perMangaRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            legacyPerMangaEnabled = false,
            onlyWifi = false,
            onlyCharging = false,
            isWifiConnected = true,
            isCharging = true,
            explicitSourceLangRaw = "pt",
        )
        assertTrue(ptToEn.shouldTranslate)

        val enOnPtExtension = AutoTranslateDownloadPolicy.evaluate(
            origin = TranslationRequestOrigin.DOWNLOAD_COMPLETION,
            sourceLangRaw = "pt-BR",
            targetLangRaw = "pt-BR",
            globalEnabled = true,
            allowedSourceLanguages = setOf("en", "ja", "ko", "zh", "pt", "es"),
            perSourceRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            perMangaRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            legacyPerMangaEnabled = false,
            onlyWifi = false,
            onlyCharging = false,
            isWifiConnected = true,
            isCharging = true,
            explicitSourceLangRaw = "en",
        )
        assertTrue(enOnPtExtension.shouldTranslate)

        val realSameLangAuto = AutoTranslateDownloadPolicy.evaluate(
            origin = TranslationRequestOrigin.DOWNLOAD_COMPLETION,
            sourceLangRaw = "pt-BR",
            targetLangRaw = "pt",
            globalEnabled = true,
            allowedSourceLanguages = setOf("en", "ja", "ko", "zh", "pt", "es"),
            perSourceRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            perMangaRule = AutoTranslateDownloadPolicy.RULE_GLOBAL,
            legacyPerMangaEnabled = false,
            onlyWifi = false,
            onlyCharging = false,
            isWifiConnected = true,
            isCharging = true,
            explicitSourceLangRaw = "AUTO",
        )
        assertFalse(realSameLangAuto.shouldTranslate)
        assertEquals(AutoTranslateDecisionReason.SAME_LANGUAGE_SKIPPED, realSameLangAuto.reason)

        assertTrue(TextRecognizerLanguage.PORTUGUESE.isLatinScript)
        assertTrue(TextRecognizerLanguage.SPANISH.isLatinScript)
        assertEquals(TextRecognizerLanguage.PORTUGUESE, TextRecognizerLanguage.forSourceLangCode("pt-BR"))
        assertEquals(TextRecognizerLanguage.SPANISH, TextRecognizerLanguage.forSourceLangCode("es"))
    }

    @Test
    fun `recommendation matcher strips localized pt-br noise suffixes`() {
        val manga = Manga.create().copy(
            title = "Solo Leveling - PT-BR",
            description = "Alternative titles: Ore dake Level Up na Ken / Na Honjaman Level Up",
        )
        val queries = RecommendationTitleMatcher.extractCandidateQueries(manga)
        assertTrue(queries.contains("Solo Leveling"))
        assertTrue(queries.contains("Ore dake Level Up na Ken"))
        assertTrue(RecommendationTitleMatcher.isConfidentTitleMatch(queries, listOf("Solo Leveling")))
    }

    @Test
    fun `factory defaults match Rodada 05 5 requirements`() {
        val store = InMemoryPreferenceStore()
        val ui = UiPreferences(store)
        val tr = TranslationPreferences(store)
        val tg = TelegramPreferences(store)
        val dl = DownloadPreferences(store)

        assertEquals(ThemeMode.DARK, ui.themeMode.get())
        assertTrue(ui.themeDarkAmoled.get())
        assertTrue(tr.autoTranslateAfterDownload().get())
        assertTrue(tr.liveTranslateOnline().get())
        assertTrue(tr.autoTranslateNovels().get())
        assertFalse(tr.saveTranslationDirectlyInCbz().get())
        assertFalse(tg.enableTelegramCloud.get())
        assertEquals(8, dl.parallelPageLimit.get())

        ui.themeMode.set(ThemeMode.LIGHT)
        ui.themeDarkAmoled.set(false)
        ui.restoreNoxDefaults()
        assertEquals(ThemeMode.DARK, ui.themeMode.get())
        assertTrue(ui.themeDarkAmoled.get())
    }
}
