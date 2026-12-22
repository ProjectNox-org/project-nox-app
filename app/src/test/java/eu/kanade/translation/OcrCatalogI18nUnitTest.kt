package eu.kanade.translation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.Constants
import java.io.File

class OcrCatalogI18nUnitTest {

    @Test
    fun all18LocalesContainNewOcrAndTranslatorCatalogKeys() {
        val requiredKeys = listOf(
            "ocr_category_local_offline",
            "ocr_category_online_api",
            "ocr_category_lan_pc",
            "translator_pricing_local_free",
            "translator_pricing_online_free",
            "translator_pricing_online_api_key",
            "translator_pricing_self_hosted",
        )
        val expectedLocales = listOf(
            "base", "ar", "de", "es", "fr", "in", "it", "ja", "ko",
            "pl", "pt", "pt-rBR", "ru", "tr", "uk", "vi", "zh-rCN", "zh-rTW",
        )
        val baseDir = listOf(
            File("../i18n-at/src/commonMain/moko-resources"),
            File("i18n-at/src/commonMain/moko-resources"),
        ).first { it.isDirectory }

        expectedLocales.forEach { locale ->
            val xmlFile = File(baseDir, "$locale/strings.xml")
            assertTrue(xmlFile.isFile, "Missing strings.xml for locale $locale")
            val content = xmlFile.readText(Charsets.UTF_8)
            requiredKeys.forEach { key ->
                assertTrue(
                    content.contains("name=\"$key\""),
                    "Missing key '$key' in i18n-at/$locale/strings.xml",
                )
            }
        }
    }

    @Test
    fun supportUsUsesExclusiveLivePixUrlAndAll18Locales() {
        assertEquals("https://livepix.gg/projectnox", Constants.URL_DONATE_LIVEPIX)

        val supportScreenFile = listOf(
            File("../app/src/main/java/mihon/feature/support/SupportUsScreen.kt"),
            File("app/src/main/java/mihon/feature/support/SupportUsScreen.kt"),
        ).first { it.isFile }
        val screenText = supportScreenFile.readText(Charsets.UTF_8)
        assertTrue(screenText.contains("URL_DONATE_LIVEPIX"))
        assertFalse(screenText.contains("Patreon", ignoreCase = true))
        assertFalse(screenText.contains("OpenCollective", ignoreCase = true))
        assertFalse(screenText.contains("discord.gg/mihon", ignoreCase = true))

        val requiredSupportKeys = listOf(
            "support_us_livepix_subtitle",
            "support_us_intro",
            "support_us_donation_platform_livepix",
            "support_us_livepix_card_subtitle",
            "support_us_free_forever_note",
        )
        val expectedLocales = listOf(
            "base", "ar", "de", "es", "fr", "in", "it", "ja", "ko",
            "pl", "pt", "pt-rBR", "ru", "tr", "uk", "vi", "zh-rCN", "zh-rTW",
        )
        val baseDir = listOf(
            File("../i18n/src/commonMain/moko-resources"),
            File("i18n/src/commonMain/moko-resources"),
        ).first { it.isDirectory }
        expectedLocales.forEach { locale ->
            val xmlFile = File(baseDir, "$locale/strings.xml")
            assertTrue(xmlFile.isFile, "Missing i18n strings.xml for locale $locale")
            val content = xmlFile.readText(Charsets.UTF_8)
            requiredSupportKeys.forEach { key ->
                assertTrue(
                    content.contains("name=\"$key\""),
                    "Missing key '$key' in i18n/$locale/strings.xml",
                )
            }
        }
    }
}
