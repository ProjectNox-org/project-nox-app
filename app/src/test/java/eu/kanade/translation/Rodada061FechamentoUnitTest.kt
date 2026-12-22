package eu.kanade.translation

import com.paddle.ocr.model.ModelConfig
import com.paddle.ocr.postprocess.CTCDecoder
import eu.kanade.translation.recognizer.OcrEngineCatalog
import eu.kanade.translation.translator.TranslatorEngineCatalog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class Rodada061FechamentoUnitTest {

    @Test
    fun arabicCtcPredReverseConvertsVisualLtrToLogicalRtl() {
        // Visual LTR emitted by arabic_PP-OCRv5_mobile_rec for logical "مرحبا" ("ابحرم")
        assertEquals("مرحبا", CTCDecoder.predReverse("ابحرم"))
        // Two Arabic words: "مرحبا بكم" emitted visually as "مكب ابحرم"
        assertEquals("مرحبا بكم", CTCDecoder.predReverse("مكب ابحرم"))
        // Persian characters (پ چ ژ گ ک ی) preserved properly
        assertEquals("چراغ", CTCDecoder.predReverse("غارچ"))
        assertEquals("پژوهش", CTCDecoder.predReverse("شهوژپ"))
    }

    @Test
    fun arabicCtcPredReversePreservesLtrDigitsAndLatinRuns() {
        assertEquals("مرحبا 123", CTCDecoder.predReverse("123 ابحرم"))
        assertEquals("فصل 2025", CTCDecoder.predReverse("2025 لصـف".replace("ـ", "")))
        assertEquals("مرحبا Hello", CTCDecoder.predReverse("Hello ابحرم"))
        assertEquals("مرحبا Hello World", CTCDecoder.predReverse("Hello World ابحرم"))
        assertEquals("سعر 50%", CTCDecoder.predReverse("50% رعس"))
        // Arabic-Indic and Persian digits stay LTR
        assertEquals("رقم ١٢٣", CTCDecoder.predReverse("١٢٣ مقر"))
    }

    @Test
    fun ctcDecodeAppliesRtlReversalWhenEnabled() {
        // Dict: index 1='ا', 2='ب', 3='ح', 4='ر', 5='م' (0 = CTC blank)
        val dict = listOf("ا", "ب", "ح", "ر", "م", " ")
        val numClasses = dict.size + 1
        val seq = intArrayOf(0, 1, 2, 0, 3, 4, 5) // visual: "ابحرم"
        val logits = FloatArray(seq.size * numClasses)
        seq.forEachIndexed { t, cls ->
            logits[t * numClasses + cls] = 10f
        }
        val shape = longArrayOf(1L, seq.size.toLong(), numClasses.toLong())

        val raw = CTCDecoder.decode(logits, shape, dict, reverseRtl = false)
        assertEquals("ابحرم", raw.single().first)

        val reversed = CTCDecoder.decode(logits, shape, dict, reverseRtl = true)
        assertEquals("مرحبا", reversed.single().first)
    }

    @Test
    fun modelConfigDetectsArabicAndPersianRtlConfigs() {
        assertTrue(ModelConfig.isArabicRtlConfig("models/paddle/arabic/inference.yml", ""))
        assertTrue(ModelConfig.isArabicRtlConfig("models/paddle/persian/inference.yml", ""))
        assertTrue(ModelConfig.isArabicRtlConfig("models/paddle/custom/inference.yml", "model_name: arabic_PP-OCRv5_mobile_rec"))
        assertFalse(ModelConfig.isArabicRtlConfig("models/paddle/english/inference.yml", "model_name: en_PP-OCRv5_mobile_rec"))
        assertFalse(ModelConfig.isArabicRtlConfig("models/paddle/thai/inference.yml", "model_name: th_PP-OCRv5_mobile_rec"))
    }

    @Test
    fun catalogsLocalizeNotValidatedForArabicPortugueseAndSpanish() {
        val original = Locale.getDefault()
        try {
            val unvalidatedTr = TranslatorEngineCatalog.all.first { it.overallScore == null }
            val unvalidatedOcr = OcrEngineCatalog.all.first { it.overallScore == null }

            Locale.setDefault(Locale.forLanguageTag("ar"))
            assertEquals("غير متحقق منه", unvalidatedTr.formattedScore)
            assertEquals("غير متحقق منه", unvalidatedOcr.formattedScore)

            Locale.setDefault(Locale.forLanguageTag("pt-BR"))
            assertEquals("Não validado", unvalidatedTr.formattedScore)
            assertEquals("Não validado", unvalidatedOcr.formattedScore)

            Locale.setDefault(Locale.forLanguageTag("es"))
            assertEquals("No validado", unvalidatedTr.formattedScore)
            assertEquals("No validado", unvalidatedOcr.formattedScore)
        } finally {
            Locale.setDefault(original)
        }
    }
}
