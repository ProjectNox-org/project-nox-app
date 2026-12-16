package eu.kanade.presentation.browse

import eu.kanade.tachiyomi.util.system.LocaleHelper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

class ExtensionFilterLabelsTest {
    private val brazil = Locale.forLanguageTag("pt-BR")

    @Test
    fun brazilianNamesPreserveKeysAndSpecialLabels() {
        val keys = listOf("ja", "ko", "en", "zh-Hans", "zh-Hant", "zh-CN", "zh-TW", "all", "other")
        val labels = extensionFilterLabels(keys, brazil, false) { "original-$it" }
        assertEquals(keys, labels.keys.toList())
        assertEquals("Japonês", labels["ja"])
        assertEquals("Coreano", labels["ko"])
        assertEquals("Inglês", labels["en"])
        assertEquals("original-all", labels["all"])
        assertEquals("original-other", labels["other"])
        assertEquals(keys.size, labels.values.toSet().size)
    }

    @Test
    fun otherLocalesKeepOriginalNames() {
        for (locale in listOf(Locale.US, Locale.forLanguageTag("pt-PT"), null)) {
            val labels = extensionFilterLabels(listOf("ja"), locale, false) { "日本語" }
            assertEquals("日本語", labels["ja"])
        }
    }

    @Test
    fun combinedNovelFilterAndAliasesRemainSelectable() {
        val labels = extensionFilterLabels(listOf("zh-Hans", "pt_BR", "pt-BR"), brazil, true) { it }
        assertEquals("Chinês", labels["zh-Hans"])
        assertEquals(3, labels.values.toSet().size)
    }

    @Test
    fun sourceSectionKeysSurviveCanonicalization() {
        assertEquals("last_used", LocaleHelper.canonicalizeLanguageCode("last_used"))
        assertEquals("pinned", LocaleHelper.canonicalizeLanguageCode("pinned"))
    }
}
