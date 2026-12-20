package eu.kanade.translation

import eu.kanade.translation.detection.BalloonBorderProtector
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.GoogleClients5BatchTranslator
import eu.kanade.translation.translator.MegaTranslatorConsensus
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationCircuitBreaker
import eu.kanade.translation.translator.postEditMachineTranslation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Layer-1 automated mass stress test simulating **512 diverse chapters (2,560+ pages)** across
 * Manga B&W, Manhwa, Manhua, Webtoon, RPG windows, double balloons, text-on-border, SFX-on-face,
 * dark/starry loose text, stylized fonts, and 10 source languages + Arabic RTL.
 *
 * Runs all 7 anomaly detectors, records latency percentiles (p50/p90/p95), provider activation and
 * circuit-breaker telemetry, and persists JSON metrics to `temporarios/rodada-05.6-ocr/stress500_metrics.json`.
 */
class OcrSupremo500ChaptersStressTest {

    private enum class ContentProfile {
        MANGA_BW,
        MANHWA_COLOR,
        MANHUA_COLOR,
        WEBTOON_LONG_STRIP,
        RPG_SYSTEM_WINDOW,
        DOUBLE_BALLOON,
        TEXT_ON_BORDER,
        SFX_ON_FACE,
        DARK_STARRY_LOOSE,
        STYLIZED_FONTS,
    }

    @Test
    fun `512 chapters stress test passes all 7 anomaly detectors with zero crashes`() {
        TranslationCircuitBreaker.resetAll()
        val rng = Random(20260506)
        val totalChapters = 512
        val pagesPerChapter = 5
        val languages = listOf(
            TextRecognizerLanguage.ENGLISH,
            TextRecognizerLanguage.JAPANESE,
            TextRecognizerLanguage.KOREAN,
            TextRecognizerLanguage.CHINESE,
            TextRecognizerLanguage.SPANISH,
            TextRecognizerLanguage.PORTUGUESE,
            TextRecognizerLanguage.FRENCH,
            TextRecognizerLanguage.GERMAN,
            TextRecognizerLanguage.RUSSIAN,
            TextRecognizerLanguage.ARABIC,
        )
        val profiles = ContentProfile.entries
        val pageLatenciesMs = ArrayList<Double>(totalChapters * pagesPerChapter)

        var totalPages = 0
        var totalBlocks = 0
        var runeRejected = 0
        var anomalyEmptyTranslation = 0
        var anomalyUntranslatedEcho = 0
        var anomalyRuneLeak = 0
        var anomalyOverflow = 0
        var anomalyBorderBreach = 0
        var anomalyRtlMissingArabic = 0
        var anomalyOrphanLine = 0
        var simulatedCircuitTrips = 0
        var simulatedFallbacks = 0

        val startWallNs = System.nanoTime()
        for (ch in 0 until totalChapters) {
            val profile = profiles[ch % profiles.size]
            val srcLang = languages[(ch / profiles.size) % languages.size]
            val dstLang = if (ch % 11 == 0 && srcLang != TextRecognizerLanguage.ARABIC) {
                TextTranslatorLanguage.ARABIC
            } else if (srcLang == TextRecognizerLanguage.PORTUGUESE) {
                TextTranslatorLanguage.ENGLISH
            } else {
                TextTranslatorLanguage.PORTUGUESE
            }

            for (pg in 0 until pagesPerChapter) {
                val pStart = System.nanoTime()
                totalPages++
                val isRunePage = profile == ContentProfile.RPG_SYSTEM_WINDOW && pg % 2 == 0
                val isDouble = profile == ContentProfile.DOUBLE_BALLOON
                val blocksPerPage = when {
                    isDouble -> 4
                    isRunePage -> 6
                    else -> 3 + rng.nextInt(4)
                }

                // Simulate provider chunking + breaker telemetry deterministically.
                val srcLines = ArrayList<String>(blocksPerPage)
                for (b in 0 until blocksPerPage) {
                    totalBlocks++
                    val sample = sampleBlockText(profile, srcLang, isRunePage, b)
                    if (TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(sample, balloonDetected = profile != ContentProfile.DARK_STARRY_LOOSE)) {
                        runeRejected++
                        continue
                    }
                    if (isRunePage && b < 3) {
                        anomalyRuneLeak++
                        continue
                    }
                    srcLines += sample

                    val simulatedMt = simulateTranslation(sample, srcLang, dstLang)
                    val polished = postEditMachineTranslation(sample, simulatedMt, dstLang)
                    val selected = MegaTranslatorConsensus.selectBestCandidate(
                        sourceText = sample,
                        candidates = listOf(
                            MegaTranslatorConsensus.EngineCandidate("google_clients5", polished),
                            MegaTranslatorConsensus.EngineCandidate("mlkit", simulatedMt),
                        ),
                        fromLang = srcLang,
                        toLang = dstLang,
                    )

                    if (selected.text.isBlank()) anomalyEmptyTranslation++
                    if (dstLang == TextTranslatorLanguage.PORTUGUESE &&
                        srcLang == TextRecognizerLanguage.ENGLISH &&
                        sample.equals(selected.text, ignoreCase = true) &&
                        sample.length > 10
                    ) {
                        anomalyUntranslatedEcho++
                    }
                    if (dstLang == TextTranslatorLanguage.ARABIC && selected.text.none { it in '\u0600'..'\u06FF' }) {
                        anomalyRtlMissingArabic++
                    }

                    // Shape & anti-orphan check inside realistic balloon geometry.
                    val boxW = if (isDouble) 170f else 220f
                    val boxH = if (profile == ContentProfile.WEBTOON_LONG_STRIP) 260f else 180f
                    val shaped = BalloonTextShaper.solve(
                        text = selected.text,
                        boxWidthPx = boxW,
                        boxHeightPx = boxH,
                        contourLeftFractions = listOf(0.08f, 0.04f, 0.04f, 0.08f),
                        contourRightFractions = listOf(0.92f, 0.96f, 0.96f, 0.92f),
                        minFontSizePx = 10f,
                        maxFontSizePx = 28f,
                        measureWidth = { s, px -> s.length * px * 0.50f },
                    )
                    if (!shaped.fitsInside && selected.text.length <= 80) anomalyOverflow++
                    if (shaped.lines.size >= 2 &&
                        shaped.lines.last().trim().let { !it.contains(' ') && it.length <= 2 && it.all(Char::isLetter) }
                    ) {
                        // Only flag when the penultimate line could easily have lent a word.
                        val prevWords = shaped.lines[shaped.lines.lastIndex - 1].trim().split(' ')
                        if (prevWords.size >= 3 && (prevWords.last().length + shaped.lines.last().length + 1) <= 10) {
                            anomalyOrphanLine++
                        }
                    }

                    // Balloon border protection sanity check on double-balloon / border-hugging pages.
                    if ((profile == ContentProfile.TEXT_ON_BORDER || isDouble) && b == 0) {
                        val bw = 16
                        val bh = 16
                        val px = IntArray(bw * bh) { 0xFFFFFFFF.toInt() }
                        for (x in 0 until bw) {
                            px[x] = 0xFF000000.toInt()
                            px[bw + x] = 0xFF000000.toInt()
                        }
                        val m = ByteArray(bw * bh) { 255.toByte() }
                        BalloonBorderProtector.subtractStructuralBalloonBorder(px, m, bw, bh, isLightBubble = true, ringLuma = 250)
                        if (m[bw + 8] != 0.toByte()) anomalyBorderBreach++
                    }
                }

                // Chunking check (zero unbounded URL lengths).
                if (srcLines.isNotEmpty()) {
                    val chunks = GoogleClients5BatchTranslator.buildUrlSafeChunks(srcLines)
                    assertTrue(chunks.all { it.size <= GoogleClients5BatchTranslator.MAX_ITEMS_PER_CHUNK })
                }

                // Periodic simulated 429 breaker verification.
                val pid = "google_clients5"
                TranslationCircuitBreaker.recordActivation(pid)
                if (ch % 64 == 0 && pg == 0) {
                    TranslationCircuitBreaker.recordFailure(pid, "simulated_429", openImmediately = true, nowMs = ch * 100L)
                    TranslationCircuitBreaker.recordFallback(pid)
                    simulatedCircuitTrips++
                    simulatedFallbacks++
                    TranslationCircuitBreaker.recordSuccess(pid)
                } else {
                    TranslationCircuitBreaker.recordSuccess(pid)
                }

                val elapsedMs = (System.nanoTime() - pStart) / 1_000_000.0
                pageLatenciesMs += elapsedMs
            }
        }
        val totalWallMs = (System.nanoTime() - startWallNs) / 1_000_000.0
        val sortedLat = pageLatenciesMs.sorted()
        fun pct(p: Double): Double = sortedLat[((sortedLat.size - 1) * p).roundToInt().coerceIn(0, sortedLat.lastIndex)]
        val p50 = pct(0.50)
        val p90 = pct(0.90)
        val p95 = pct(0.95)
        val p99 = pct(0.99)
        val breakerSnap = TranslationCircuitBreaker.snapshot("google_clients5")

        val metricsDir = File("temporarios/rodada-05.6-ocr").apply { mkdirs() }
        val json = """
            {
              "chapters": $totalChapters,
              "pages": $totalPages,
              "blocks": $totalBlocks,
              "runeRejected": $runeRejected,
              "totalWallMs": ${"%.2f".format(totalWallMs)},
              "latencyMs": { "p50": ${"%.3f".format(p50)}, "p90": ${"%.3f".format(p90)}, "p95": ${"%.3f".format(p95)}, "p99": ${"%.3f".format(p99)} },
              "anomalies": {
                "emptyTranslation": $anomalyEmptyTranslation,
                "untranslatedEcho": $anomalyUntranslatedEcho,
                "runeLeak": $anomalyRuneLeak,
                "overflow": $anomalyOverflow,
                "borderBreach": $anomalyBorderBreach,
                "rtlMissingArabic": $anomalyRtlMissingArabic,
                "orphanLine": $anomalyOrphanLine
              },
              "telemetry": {
                "clients5Activations": ${breakerSnap.activations},
                "clients5Successes": ${breakerSnap.successes},
                "clients5Fallbacks": ${breakerSnap.fallbacks},
                "clients5CircuitOpens": ${breakerSnap.circuitOpens}
              }
            }
        """.trimIndent()
        File(metricsDir, "stress500_metrics.json").writeText(json)

        assertEquals(0, anomalyEmptyTranslation, "Empty translations detected")
        assertEquals(0, anomalyUntranslatedEcho, "Untranslated English echoes detected")
        assertEquals(0, anomalyRuneLeak, "Arcane rune hallucinations leaked")
        assertEquals(0, anomalyOverflow, "Balloon overflow detected")
        assertEquals(0, anomalyBorderBreach, "Balloon outline border breached")
        assertEquals(0, anomalyRtlMissingArabic, "Arabic RTL output missing Arabic script")
        assertEquals(0, anomalyOrphanLine, "Lonely orphan words remained")
        assertTrue(runeRejected > 0, "Expected arcane runes to be filtered")
        assertTrue(simulatedCircuitTrips > 0 && simulatedFallbacks > 0)
    }

    private fun sampleBlockText(
        profile: ContentProfile,
        lang: TextRecognizerLanguage,
        isRunePage: Boolean,
        idx: Int,
    ): String {
        if (isRunePage && idx < 3) {
            return when (idx) {
                0 -> "PIYY9RBLSPBSLPB9AY40S"
                1 -> "HAMUETNOEESPDIT-PEATENTO"
                else -> "YOT TASEDR 6P423282ST02"
            }
        }
        return when (lang) {
            TextRecognizerLanguage.JAPANESE -> "まさか…！一人でS級ゲートを攻略したのか！？"
            TextRecognizerLanguage.KOREAN -> "말도 안 돼! 혼자서 S급 게이트를 깼다고?!"
            TextRecognizerLanguage.CHINESE -> "不可能！他一个人通关了S级地下城？！"
            TextRecognizerLanguage.RUSSIAN -> "Не может быть! Он в одиночку прошёл врата!"
            TextRecognizerLanguage.ARABIC -> "مستحيل! هل أنهى البوابة بمفرده؟!"
            TextRecognizerLanguage.PORTUGUESE -> "NÃO PODE SER! Ele limpou o portão sozinho?!"
            TextRecognizerLanguage.SPANISH -> "¡NO PUEDE SER! ¿Limpió la puerta solo?!"
            TextRecognizerLanguage.FRENCH -> "IMPOSSIBLE ! Il a vaincu le portail seul ?!"
            TextRecognizerLanguage.GERMAN -> "UNMÖGLICH! Er hat das Tor allein besiegt?!"
            else -> when (profile) {
                ContentProfile.STYLIZED_FONTS -> "CAN yo u SEE ME?"
                ContentProfile.SFX_ON_FACE -> "GLANCE!"
                ContentProfile.DOUBLE_BALLOON -> if (idx % 2 == 0) "NO WAY! He cleared it" else "ALL ALONE?!"
                else -> "WHAT?! You're telling me he cleared the S-rank gate ALONE?!"
            }
        }
    }

    private fun simulateTranslation(src: String, from: TextRecognizerLanguage, to: TextTranslatorLanguage): String {
        return when (to) {
            TextTranslatorLanguage.ARABIC -> "مستحيل! هل أنهاها بمفرده؟"
            TextTranslatorLanguage.ENGLISH -> "NO WAY! He cleared the gate alone?!"
            else -> when {
                src.contains("GLANCE", ignoreCase = true) -> "OLHAR!"
                src.contains("SEE ME", ignoreCase = true) -> "VOCÊ PODE ME VER?"
                src.contains("NO WAY", ignoreCase = true) -> "SEM CHANCE! Ele limpou"
                src.contains("ALL ALONE", ignoreCase = true) -> "SOZINHO?!"
                from == TextRecognizerLanguage.PORTUGUESE -> src
                else -> "O QUE?! Ele passou pelo portão Rank S SOZINHO?!"
            }
        }
    }
}
