package eu.kanade.translation

import eu.kanade.translation.recognizer.MegaOcrConsensus
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.PaddleWebtoonTiler
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MegaOcrConsensusTest {

    private fun ocrBlock(
        text: String,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        confidence: Float,
        engine: String? = null,
    ) = OcrTextBlock(
        text = text,
        width = w,
        height = h,
        x = x,
        y = y,
        symbolWidth = 12f,
        symbolHeight = 20f,
        angle = 0f,
        confidence = confidence,
        sourceEngine = engine,
    )

    @Test
    fun `confidence calibration rewards multi-script accuracy and penalizes garbled tokens`() {
        val cleanJp = ocrBlock("大丈夫ですか", 10f, 10f, 100f, 30f, 0.90f, "manga_ocr_jp")
        val asciiJunk = ocrBlock("l|1!||", 10f, 10f, 100f, 30f, 0.92f, "mlkit")

        val jpScore = MegaOcrConsensus.candidateQualityScore(cleanJp, "manga_ocr_jp", TextRecognizerLanguage.JAPANESE)
        val junkScore = MegaOcrConsensus.candidateQualityScore(asciiJunk, "mlkit", TextRecognizerLanguage.JAPANESE)
        assertTrue(jpScore > junkScore)
    }

    @Test
    fun `consensus deduplicates same-balloon overlapping reads while keeping distinct nearby balloons apart`() {
        val paddleWeak = ocrBlock("He1lo th3re", 100f, 100f, 180f, 40f, 0.52f, "paddle_v6")
        val mlkitSame = ocrBlock("Hello there", 102f, 101f, 176f, 39f, 0.96f, "mlkit")
        val distinctSecondBalloon = ocrBlock("Wait right now!", 100f, 240f, 190f, 42f, 0.92f, "mlkit")

        val merged = MegaOcrConsensus.mergeConsensusBlocks(
            primary = listOf(paddleWeak),
            secondary = listOf(mlkitSame, distinctSecondBalloon),
            language = TextRecognizerLanguage.ENGLISH,
        )

        assertEquals(2, merged.size)
        assertTrue(merged.any { it.text == "Hello there" })
        assertTrue(merged.any { it.text == "Wait right now!" })
        assertFalse(merged.any { it.text == "He1lo th3re" })
    }

    @Test
    fun `identical agreement boosts consensus confidence without creating duplicate blocks`() {
        val a = ocrBlock("Good morning!", 50f, 50f, 160f, 36f, 0.72f, "paddle_v6")
        val b = ocrBlock("Good morning!", 51f, 51f, 158f, 36f, 0.82f, "mlkit")

        val merged = MegaOcrConsensus.mergeConsensusBlocks(
            primary = listOf(a),
            secondary = listOf(b),
            language = TextRecognizerLanguage.ENGLISH,
        )

        assertEquals(1, merged.size)
        assertEquals("Good morning!", merged.single().text)
        assertTrue((merged.single().confidence ?: 0f) > 0.82f)
    }

    @Test
    fun `webtoon tiler snaps slice cuts to blank gutters when provided`() {
        val width = 800
        val height = 4200
        val blankRows = BooleanArray(height) { row -> row in 1820..1860 }

        val tiles = PaddleWebtoonTiler.planTiles(
            imageWidth = width,
            imageHeight = height,
            detLimitSideLen = 960,
            targetMinDetWidth = 384,
            blankRows = blankRows,
        )

        assertTrue(tiles.size >= 2)
        assertTrue(tiles.first().bottom in 1820..1860, "Expected first tile bottom to snap to gutter band 1820..1860, got ${tiles.first().bottom}")
        assertEquals(height, tiles.last().bottom)
    }
}
