package eu.kanade.translation

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockSplitHelper
import eu.kanade.translation.model.TranslationPageEditor
import eu.kanade.translation.model.TranslationRegion
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManualEditorFlowParityTest {

    private fun sampleMergedBlock() = TranslationBlock(
        text = "Wait a second stop right there",
        translation = "Espere um segundo pare aí",
        width = 300f,
        height = 160f,
        x = 50f,
        y = 100f,
        symHeight = 16f,
        symWidth = 10f,
        angle = 0f,
        layoutRegion = TranslationRegion(40f, 90f, 320f, 180f),
        cleanupRegion = TranslationRegion(45f, 95f, 310f, 170f),
        aotPatchBase64 = "stalePatch==",
        contourLeftFractions = listOf(0.1f, 0.05f, 0.1f),
        contourRightFractions = listOf(0.9f, 0.95f, 0.9f),
        balloonCompartmentId = 2,
        linkedGroupId = 7,
    )

    @Test
    fun `horizontal balloon split creates two disjoint compartments preserving audit baseline`() {
        val original = sampleMergedBlock()
        val (left, right) = TranslationBlockSplitHelper.splitBlockGeometrically(original, horizontal = true)

        assertTrue(left.x + left.width <= right.x)
        val lrLeft = left.layoutRegion!!
        val lrRight = right.layoutRegion!!
        assertTrue(lrLeft.x + lrLeft.width <= lrRight.x)
        assertNull(left.aotPatchBase64)
        assertNull(right.aotPatchBase64)
        assertTrue(left.contourLeftFractions.isEmpty())
        assertTrue(right.contourRightFractions.isEmpty())
        assertNull(left.linkedGroupId)
        assertNull(right.linkedGroupId)
        assertEquals("Wait a second stop right there", left.originalOcrText)
        assertEquals("Espere um segundo pare aí", right.autoTranslation)
        assertTrue(left.manuallyEdited && right.manuallyEdited)
        assertEquals("Wait a second stop right there", "${left.text} ${right.text}")
    }

    @Test
    fun `vertical balloon split isolates top and bottom regions cleanly`() {
        val original = sampleMergedBlock()
        val (top, bottom) = TranslationBlockSplitHelper.splitBlockGeometrically(original, horizontal = false)

        assertTrue(top.y + top.height <= bottom.y)
        val lrTop = top.layoutRegion!!
        val lrBottom = bottom.layoutRegion!!
        assertTrue(lrTop.y + lrTop.height <= lrBottom.y)
        assertEquals("Wait a second stop right there", "${top.text} ${bottom.text}")
        assertTrue(top.manuallyEdited && bottom.manuallyEdited)
    }

    @Test
    fun `translation block audit fields roundtrip and remain backward compatible`() {
        val block = sampleMergedBlock().apply {
            originalOcrText = "RAW OCR"
            autoTranslation = "AUTO TR"
            manuallyEdited = true
            needsManualReview = false
        }
        val page = PageTranslation(blocks = mutableListOf(block), imgWidth = 900f, imgHeight = 1400f)
        val encoded = Json.encodeToString(page)
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString<PageTranslation>(encoded)

        val restored = decoded.blocks.single()
        assertEquals("RAW OCR", restored.originalOcrText)
        assertEquals("AUTO TR", restored.autoTranslation)
        assertTrue(restored.manuallyEdited)
        assertFalse(restored.needsManualReview)
    }

    @Test
    fun `editor defaults fall back safely when optional hooks are omitted`() {
        var retranslated = false
        val editor = TranslationPageEditor(
            saveTranslation = { _, _, _ -> },
            retranslate = { _, cb ->
                retranslated = true
                cb(Result.success("Retraduzido"))
            },
            addManualTranslation = { _, _, _, _ -> },
        )
        var callbackValue: String? = null
        editor.retranslateWithOcr(0, "Edited OCR") { res ->
            callbackValue = res.getOrNull()
        }
        assertTrue(retranslated)
        assertEquals("Retraduzido", callbackValue)
    }
}
