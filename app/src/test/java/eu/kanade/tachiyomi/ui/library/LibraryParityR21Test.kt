package eu.kanade.tachiyomi.ui.library

import eu.kanade.presentation.library.components.calculateYokaiGridColumns
import eu.kanade.presentation.library.components.resolveEffectivePortraitGridColumns
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryDisplayMode
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class LibraryParityR21Test {

    private val requiredLocales = listOf(
        "base", "pt-rBR", "pt", "es", "ar", "ja", "ko", "ru",
        "zh-rCN", "zh-rTW", "fr", "de", "it", "in", "pl", "tr", "uk", "vi",
    )

    private fun resolveRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").exists() && File(cur, "i18n").exists()) {
                return cur
            }
            cur = cur.parentFile
        }
        error("Could not locate project root")
    }

    @Test
    fun `display mode serialization roundtrips all 5 modes`() {
        assertEquals(5, LibraryDisplayMode.values.size)
        for (mode in LibraryDisplayMode.values) {
            val serialized = LibraryDisplayMode.Serializer.serialize(mode)
            assertEquals(mode, LibraryDisplayMode.Serializer.deserialize(serialized))
        }
        assertEquals(LibraryDisplayMode.default, LibraryDisplayMode.deserialize("UNKNOWN_MODE"))
    }

    @Test
    fun `yokai grid columns scale cleanly across phones and tablets`() {
        assertEquals(3, calculateYokaiGridColumns(360))
        assertEquals(3, calculateYokaiGridColumns(412))
        assertEquals(5, calculateYokaiGridColumns(600))
        assertEquals(6, calculateYokaiGridColumns(800))
        assertEquals(8, calculateYokaiGridColumns(1280))
        assertEquals(8, calculateYokaiGridColumns(1920))
    }

    @Test
    fun `source icon badge string exists in all 18 locales`() {
        val root = resolveRepoRoot()
        for (loc in requiredLocales) {
            val file = File(root, "i18n/src/commonMain/moko-resources/$loc/strings.xml")
            assertTrue(file.exists(), "Missing strings.xml for $loc")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.documentElement.getElementsByTagName("string")
            var found = ""
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                if (el.getAttribute("name") == "action_display_source_icon_badge") {
                    found = el.textContent.trim()
                    break
                }
            }
            assertTrue(found.isNotEmpty(), "Missing action_display_source_icon_badge in $loc")
        }
    }

    @Test
    fun `portrait grid columns keep phone default and adapt on wide tablets`() {
        assertEquals(2, resolveEffectivePortraitGridColumns(2, 360))
        assertEquals(2, resolveEffectivePortraitGridColumns(2, 411))
        assertEquals(0, resolveEffectivePortraitGridColumns(2, 600))
        assertEquals(0, resolveEffectivePortraitGridColumns(2, 800))
        assertEquals(4, resolveEffectivePortraitGridColumns(4, 800))
        assertEquals(0, resolveEffectivePortraitGridColumns(0, 411))
    }
}
