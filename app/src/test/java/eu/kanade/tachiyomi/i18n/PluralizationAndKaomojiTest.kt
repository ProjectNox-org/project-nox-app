package eu.kanade.tachiyomi.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.i18n.resolvePluralQuantityCount
import java.io.File

class PluralizationAndKaomojiTest {

    private fun resolveRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").exists() && File(cur, "presentation-core").exists()) {
                return cur
            }
            cur = cur.parentFile
        }
        error("Could not locate project root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `resolvePluralQuantityCount uses plural form for zero only in Portuguese`() {
        for (lang in listOf("pt", "PT", "pt-BR")) {
            assertEquals(2, resolvePluralQuantityCount(0, lang))
            assertEquals(1, resolvePluralQuantityCount(1, lang))
            assertEquals(2, resolvePluralQuantityCount(2, lang))
            assertEquals(10, resolvePluralQuantityCount(10, lang))
        }

        for (lang in listOf("en", "es", "fr", "ru", "ar", "ja", "ko")) {
            assertEquals(0, resolvePluralQuantityCount(0, lang))
            assertEquals(1, resolvePluralQuantityCount(1, lang))
            assertEquals(2, resolvePluralQuantityCount(2, lang))
            assertEquals(10, resolvePluralQuantityCount(10, lang))
        }
    }

    @Test
    fun `EmptyScreen kaomoji list is balanced, trimmed and deduplicated`() {
        val file = File(
            resolveRepoRoot(),
            "presentation-core/src/main/java/tachiyomi/presentation/core/screens/EmptyScreen.kt",
        )
        val content = file.readText()
        val block = Regex("""private val ErrorFaces = listOf\(([\s\S]*?)\n\)""").find(content)
            ?: error("Could not locate ErrorFaces in EmptyScreen.kt")
        val faces = Regex(""""([^"]+)"""").findAll(block.groupValues[1]).map { it.groupValues[1] }.toList()

        assertEquals(12, faces.size)
        assertEquals(faces.size, faces.toSet().size)
        assertTrue("(˙ᯅ˙)" in faces)
        assertTrue("(･Д･。)" in faces)
        assertFalse(" ˙ᯅ˙)" in faces)

        for (face in faces) {
            assertEquals(face.trim(), face, "Unexpected whitespace in kaomoji: '$face'")
            assertEquals(
                face.count { it == '(' },
                face.count { it == ')' },
                "Unbalanced parens in kaomoji: '$face'",
            )
        }
    }
}
