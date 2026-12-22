package eu.kanade.translation.recognizer

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.os.Process
import eu.kanade.translation.detection.DbnetModelStore
import eu.kanade.translation.detection.createExperimentalDbnetOcrEngine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure, deterministic OCR ensemble consensus and deduplication engine used by [MegaOcrEngine].
 * Normalizes confidence scores across engines and scripts, merges complementary detections
 * without duplicating overlapping regions, and never merges adjacent distinct speech bubbles.
 */
internal object MegaOcrConsensus {

    internal const val IOU_DUPLICATE_THRESHOLD = 0.42f
    internal const val CONTAINMENT_DUPLICATE_THRESHOLD = 0.68f
    internal const val HIGH_CONTAINMENT_DEDUP = 0.72f
    internal const val SECONDARY_RESCUE_THRESHOLD = 0.72f
    internal const val HIGH_CONFIDENCE_KEEP = 0.78f

    private val validShortLatinWords = setOf(
        "i", "a", "e", "o", "u", "y",
        "in", "on", "to", "of", "is", "it", "at", "by", "or", "an", "as", "be", "do", "go",
        "he", "if", "me", "my", "no", "so", "up", "us", "we", "oh", "ah", "ha", "ok", "hi",
        "de", "da", "em", "os", "um", "se", "te", "na", "ou", "ao", "ja", "eu",
        "en", "el", "la", "un", "le", "du", "au", "et", "im", "am", "zu", "es", "er", "di", "il",
        "si", "ni", "ne", "ma", "ta", "sa", "ce", "tu", "je", "lo", "vi", "ci", "oi", "eh", "ya",
    )

    internal fun latinFragmentationRatio(text: String): Float {
        val tokens = text.trim().split(Regex("""\s+""")).mapNotNull { raw ->
            val t = raw.trim(',', '.', ';', ':', '!', '?', '"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']', '<', '>', '-')
            t.takeIf { tok -> tok.isNotEmpty() && tok.all { it.isLetter() } }
        }
        if (tokens.size < 3) return 0f
        val fragCount = tokens.count { tok ->
            tok.length <= 2 && tok.lowercase() !in validShortLatinWords
        }
        return if (fragCount >= 2) fragCount.toFloat() / tokens.size else 0f
    }

    fun calibrateConfidence(block: OcrTextBlock, engineTag: String?, language: TextRecognizerLanguage): Float {
        val clean = block.text.trim()
        val raw = block.confidence
        val base = when {
            raw != null && raw.isFinite() -> raw.coerceIn(0.05f, 1.0f)
            engineTag?.startsWith("manga_ocr") == true -> 0.90f
            engineTag?.startsWith("mlkit") == true -> when (language) {
                TextRecognizerLanguage.JAPANESE -> if (block.height > block.width * 1.4f) 0.68f else 0.76f
                TextRecognizerLanguage.KOREAN -> 0.77f
                TextRecognizerLanguage.CHINESE -> 0.74f
                else -> 0.82f
            }
            else -> 0.75f
        }
        val scriptFactor = scriptValidityFactor(clean, language)
        val fragRatio = if (language.isLatinScript) latinFragmentationRatio(clean) else 0f
        val fragPenalty = if (fragRatio >= 0.25f) 0.55f else 1.0f
        val noisePenalty = when {
            clean.none(Char::isLetterOrDigit) -> 0.35f
            clean.length <= 2 && base < 0.75f && !isCjkLanguage(language) -> 0.72f
            else -> 1.0f
        }
        return (base * scriptFactor * noisePenalty * fragPenalty).coerceIn(0.05f, 1.0f)
    }

    fun candidateQualityScore(block: OcrTextBlock, engineTag: String?, language: TextRecognizerLanguage): Float {
        val conf = calibrateConfidence(block, engineTag, language)
        val clean = block.text.trim()
        val nonWs = clean.count { !it.isWhitespace() }.coerceAtLeast(1)
        val lexCount = clean.count { it.isLetterOrDigit() }
        val lexRatio = (lexCount.toFloat() / nonWs).coerceIn(0.2f, 1.0f)
        val lengthBonus = when {
            lexCount >= 4 -> 1.08f
            lexCount in 2..3 -> 1.0f
            else -> 0.80f
        }
        return conf * (0.65f + 0.35f * lexRatio) * lengthBonus
    }

    fun needsSecondaryCrossCheck(
        blocks: List<OcrTextBlock>,
        language: TextRecognizerLanguage,
        fastLive: Boolean = false,
    ): Boolean {
        if (blocks.isEmpty()) return true
        val calibrated = blocks.map { calibrateConfidence(it, it.sourceEngine, language) }
        val lowCount = calibrated.count { it < SECONDARY_RESCUE_THRESHOLD }
        val mean = calibrated.average()
        if (lowCount >= 1 && (lowCount * 100 / blocks.size.coerceAtLeast(1) >= 20 || mean < 0.82)) return true
        if (language == TextRecognizerLanguage.JAPANESE || language == TextRecognizerLanguage.KOREAN) {
            return !fastLive || calibrated.any { it < 0.76f }
        }
        if (language.isLatinScript) {
            if (fastLive) {
                // Skip redundant ML Kit pass on clean, high-confidence, non-fragmented live pages.
                val hasWeakOrFrag = calibrated.any { it < 0.80f } ||
                    blocks.any { latinFragmentationRatio(it.text) >= 0.25f }
                return hasWeakOrFrag
            }
            if (blocks.size <= 1) return true
            if (calibrated.any { it < 0.84f }) return true
            if (blocks.any {
                    it.symbolHeight < 14f ||
                        kotlin.math.abs(it.angle) >= 12f ||
                        it.y < 36f ||
                        it.text.trim().length <= 4
                }
            ) {
                return true
            }
            return false
        }
        if (!isCjkLanguage(language) && blocks.count { it.text.trim().length <= 2 } >= 2) {
            return true
        }
        if (blocks.any { (it.symbolHeight < 15.5f || kotlin.math.abs(it.angle) >= 6f) && (it.confidence ?: 1f) < 0.86f }) {
            return true
        }
        return false
    }

    fun mergeConsensusBlocks(
        primary: List<OcrTextBlock>,
        secondary: List<OcrTextBlock>,
        language: TextRecognizerLanguage,
    ): List<OcrTextBlock> {
        if (primary.isEmpty()) return deduplicateRegionBlocks(secondary, language)
        if (secondary.isEmpty()) return deduplicateRegionBlocks(primary, language)

        val out = ArrayList<OcrTextBlock>(primary.size + secondary.size)
        val consumedSecondary = BooleanArray(secondary.size)
        val skipPrimary = BooleanArray(primary.size)

        // Pass 1: Evaluate secondary multi-line blocks against union of overlapping primary lines.
        // Only replace primary lines atomically if secondary rescues missing characters; otherwise
        // keep all constituent primary lines (preserving line-level geometry and preventing orphan drops).
        for (sIdx in secondary.indices) {
            if (consumedSecondary[sIdx]) continue
            val s = secondary[sIdx]
            val sTrim = s.text.trim()
            val sLex = sTrim.count { it.isLetterOrDigit() }
            val sNonWs = sTrim.count { !it.isWhitespace() }.coerceAtLeast(1)
            val sCal = calibrateConfidence(s, s.sourceEngine ?: "mlkit", language)

            val overlappingPrimary = primary.indices.filter { pIdx ->
                !skipPrimary[pIdx] && isSameLineRegion(primary[pIdx], s)
            }
            if (overlappingPrimary.size >= 2) {
                val unionLex = overlappingPrimary.sumOf { pIdx ->
                    primary[pIdx].text.count { it.isLetterOrDigit() }
                }
                val maxPrimaryWidth = overlappingPrimary.maxOf { primary[it].width }
                val primaryCombined = overlappingPrimary.joinToString(" ") { primary[it].text.trim() }
                val pFrag = if (language.isLatinScript) latinFragmentationRatio(primaryCombined) else 0f
                val sFrag = if (language.isLatinScript) latinFragmentationRatio(sTrim) else 0f
                val isDefragRescue = language.isLatinScript && pFrag >= 0.25f && sFrag <= pFrag - 0.12f &&
                    sCal >= 0.68f && isLexicalCandidate(sTrim, language) && sLex >= (unionLex * 0.70f).toInt()
                if (isDefragRescue || (isLexicalCandidate(sTrim, language) &&
                    sLex > unionLex + 4 &&
                    (sLex.toFloat() / sNonWs) >= 0.72f &&
                    sCal >= 0.70f)
                ) {
                    overlappingPrimary.forEach { skipPrimary[it] = true }
                    consumedSecondary[sIdx] = true
                    val sTag = s.sourceEngine ?: "mlkit"
                    out += s.copy(
                        confidence = sCal,
                        sourceEngine = if (isDefragRescue) "${sTag}_defrag_rescue" else "${sTag}_multiline_rescue",
                        dbnetCleanupMask = overlappingPrimary.firstNotNullOfOrNull { primary[it].dbnetCleanupMask },
                    )
                } else if (s.width >= maxPrimaryWidth * 0.72f) {
                    consumedSecondary[sIdx] = true
                }
            }
        }

        // Pass 2: Evaluate remaining primary blocks cleanly.
        for (pIdx in primary.indices) {
            if (skipPrimary[pIdx]) continue
            val p = primary[pIdx]
            val pTag = p.sourceEngine ?: "paddle_v6"
            val pCal = calibrateConfidence(p, pTag, language)
            val pScore = candidateQualityScore(p, pTag, language)
            val pArea = (p.width * p.height).coerceAtLeast(1f)
            val pLex = p.text.count { it.isLetterOrDigit() }

            val overlapping = secondary.indices.filter { sIdx ->
                if (consumedSecondary[sIdx]) return@filter false
                isSameLineRegion(p, secondary[sIdx])
            }
            if (overlapping.isEmpty()) {
                out += p.copy(confidence = pCal, sourceEngine = pTag)
                continue
            }

            // If primary merged two side-by-side double-balloon columns into one wide line while
            // secondary isolated horizontally separated blocks, prefer the split secondary blocks.
            val splitHorizontalPair = if (overlapping.size >= 2 && p.width >= p.height * 1.35f) {
                val lexicalSecs = overlapping
                    .map { it to secondary[it] }
                    .filter { (_, s) -> isLexicalCandidate(s.text.trim(), language) && calibrateConfidence(s, s.sourceEngine ?: "mlkit", language) >= 0.72f }
                    .sortedBy { it.second.x }
                if (lexicalSecs.size >= 2) {
                    val leftEnd = lexicalSecs.first().second.let { it.x + it.width }
                    val rightStart = lexicalSecs.last().second.x
                    if (rightStart - leftEnd >= -4f && lexicalSecs.last().second.width + lexicalSecs.first().second.width <= p.width * 1.15f) {
                        lexicalSecs
                    } else null
                } else null
            } else null

            if (splitHorizontalPair != null) {
                overlapping.forEach { consumedSecondary[it] = true }
                splitHorizontalPair.forEach { (_, s) ->
                    val sTag = s.sourceEngine ?: "mlkit"
                    out += s.copy(
                        confidence = calibrateConfidence(s, sTag, language),
                        sourceEngine = "${sTag}_hsplit_rescue",
                    )
                }
                continue
            }

            val richerMultiLineCandidate = overlapping.firstOrNull { sIdx ->
                val s = secondary[sIdx]
                val sTrim = s.text.trim()
                val sLex = sTrim.count { it.isLetterOrDigit() }
                val sNonWs = sTrim.count { !it.isWhitespace() }.coerceAtLeast(1)
                val sCal = calibrateConfidence(s, s.sourceEngine ?: "mlkit", language)
                val extTop = (p.y - s.y).coerceAtLeast(0f)
                val extBot = ((s.y + s.height) - (p.y + p.height)).coerceAtLeast(0f)
                val hasExtraVerticalLine = sTrim.contains('\n') &&
                    max(extTop, extBot) >= max(8f, p.height * 0.28f)
                isLexicalCandidate(sTrim, language) &&
                    ((sLex >= pLex * 2 + 4) ||
                        (sLex >= pLex + 6 && s.height >= p.height * 1.45f) ||
                        (hasExtraVerticalLine && sLex >= pLex + 4)) &&
                    (sLex.toFloat() / sNonWs) >= 0.65f &&
                    sCal >= 0.68f
            }

            if (pCal >= HIGH_CONFIDENCE_KEEP && richerMultiLineCandidate == null) {
                overlapping.forEach { consumedSecondary[it] = true }
                out += p.copy(confidence = pCal, sourceEngine = pTag)
                continue
            }

            if (richerMultiLineCandidate != null) {
                val chosen = secondary[richerMultiLineCandidate]
                val sTag = chosen.sourceEngine ?: "mlkit"
                overlapping.forEach { consumedSecondary[it] = true }
                // Mark every subsequent primary line overlapping or contained within the richer multiline
                // block so partial trailing lines (e.g. "END?!") are never appended alongside the full block.
                for (p2 in (pIdx + 1) until primary.size) {
                    if (skipPrimary[p2]) continue
                    val nextP = primary[p2]
                    val ovW = (min(nextP.x + nextP.width, chosen.x + chosen.width) - max(nextP.x, chosen.x)).coerceAtLeast(0f)
                    val ovH = (min(nextP.y + nextP.height, chosen.y + chosen.height) - max(nextP.y, chosen.y)).coerceAtLeast(0f)
                    val nextArea = (nextP.width * nextP.height).coerceAtLeast(1f)
                    val p2Cx = nextP.x + nextP.width * 0.5f
                    val p2Cy = nextP.y + nextP.height * 0.5f
                    val centerInChosen = p2Cx in chosen.x..(chosen.x + chosen.width) && p2Cy in chosen.y..(chosen.y + chosen.height)
                    if (centerInChosen || (ovW * ovH) / nextArea >= 0.35f || isSameLineRegion(nextP, chosen)) {
                        skipPrimary[p2] = true
                    }
                }
                val mergedText = mergeCleanPrimaryLine(p.text, chosen.text)
                out += chosen.copy(
                    text = mergedText,
                    confidence = calibrateConfidence(chosen, sTag, language),
                    sourceEngine = "${sTag}_multiline_rescue",
                    dbnetCleanupMask = chosen.dbnetCleanupMask ?: p.dbnetCleanupMask,
                )
                continue
            }

            // Only let a secondary block replace primary when it covers comparable or greater text & area;
            // never let a partial fragment crop out existing lines from primary.
            val compatible = overlapping.filter { sIdx ->
                val s = secondary[sIdx]
                val sArea = (s.width * s.height).coerceAtLeast(1f)
                val sLex = s.text.count { it.isLetterOrDigit() }
                (sArea / pArea) in 0.72f..3.2f && sLex >= (pLex * 0.85f).toInt()
            }
            val bestIdx = compatible.maxByOrNull { sIdx ->
                val s = secondary[sIdx]
                candidateQualityScore(s, s.sourceEngine ?: "mlkit", language)
            }
            overlapping.forEach { consumedSecondary[it] = true }

            if (bestIdx != null) {
                val best = secondary[bestIdx]
                val sTag = best.sourceEngine ?: "mlkit"
                val sScore = candidateQualityScore(best, sTag, language)
                val sCal = calibrateConfidence(best, sTag, language)
                val sameText = normalizeComparableText(p.text) == normalizeComparableText(best.text)
                val pFrag = if (language.isLatinScript) latinFragmentationRatio(p.text) else 0f
                val sFrag = if (language.isLatinScript) latinFragmentationRatio(best.text) else 0f
                val isDefragBetter = language.isLatinScript && pFrag >= 0.25f && sFrag <= pFrag - 0.12f && sCal >= 0.68f
                if (sameText) {
                    val boosted = min(0.98f, max(pCal, sCal) + 0.06f)
                    out += p.copy(confidence = boosted, sourceEngine = "$pTag+consensus")
                } else if (isDefragBetter) {
                    out += best.copy(
                        confidence = sCal,
                        sourceEngine = "${sTag}_defrag_rescue",
                        dbnetCleanupMask = best.dbnetCleanupMask ?: p.dbnetCleanupMask,
                    )
                } else if (sScore > pScore * 1.06f) {
                    out += best.copy(
                        confidence = sCal,
                        sourceEngine = "${sTag}_rescue",
                        dbnetCleanupMask = best.dbnetCleanupMask ?: p.dbnetCleanupMask,
                    )
                } else {
                    out += p.copy(confidence = pCal, sourceEngine = pTag)
                }
            } else {
                out += p.copy(confidence = pCal, sourceEngine = pTag)
            }
        }

        for (sIdx in secondary.indices) {
            if (consumedSecondary[sIdx]) continue
            val candidate = secondary[sIdx]
            if (!isLexicalCandidate(candidate.text, language)) continue
            val overlapsAnyOut = out.any { kept -> isSameLineRegion(kept, candidate) }
            if (!overlapsAnyOut) {
                val sTag = candidate.sourceEngine ?: "mlkit_recovery"
                val sCal = calibrateConfidence(candidate, sTag, language)
                out += candidate.copy(confidence = sCal, sourceEngine = sTag)
            }
        }

        return deduplicateRegionBlocks(out, language)
    }

    fun deduplicateRegionBlocks(
        blocks: List<OcrTextBlock>,
        language: TextRecognizerLanguage,
    ): List<OcrTextBlock> {
        if (blocks.size <= 1) return blocks
        // Cycle B (Rodada 05.8): suppress giant duplicate parent boxes spanning >= 2 smaller
        // mutually distinct OCR blocks (e.g. cross-panel "STOP! CREAK, AXEL." or multi-SFX
        // "SHAKE SHAKE STOP... HELP ME..." covering already-detected bubbles).
        val filteredBlocks = suppressGiantCompositeParentBoxes(blocks)
        val ranked = filteredBlocks.sortedByDescending { blk ->
            val completenessBonus = 1f + min(0.28f, blk.text.count { it.isLetterOrDigit() } * 0.008f)
            candidateQualityScore(blk, blk.sourceEngine, language) * completenessBonus
        }
        val tokenRegex = Regex("[^\\p{L}\\p{N}]+")
        val kept = ArrayList<OcrTextBlock>(blocks.size)
        for (candidate in ranked) {
            val normCand = normalizeComparableText(candidate.text)
            val candArea = (candidate.width * candidate.height).coerceAtLeast(1f)
            val candTokens = candidate.text.lowercase().replace(tokenRegex, " ").trim().split(' ').filter { it.length >= 2 }.toSet()
            val dup = kept.any { existing ->
                val overlapW = (min(existing.x + existing.width, candidate.x + candidate.width) - max(existing.x, candidate.x)).coerceAtLeast(0f)
                val overlapH = (min(existing.y + existing.height, candidate.y + candidate.height) - max(existing.y, candidate.y)).coerceAtLeast(0f)
                val minArea = min(existing.width * existing.height, candArea).coerceAtLeast(1f)
                val containment = (overlapW * overlapH) / minArea
                val sameRegion = isSameLineRegion(existing, candidate)
                val partialRegion = containment >= 0.22f ||
                    intersectionOverUnion(existing, candidate) >= 0.14f ||
                    (overlapW >= min(existing.width, candidate.width) * 0.38f &&
                        overlapH >= min(existing.height, candidate.height) * 0.35f)
                if (!sameRegion && !partialRegion) {
                    false
                } else {
                    val normExist = normalizeComparableText(existing.text)
                    val sameOrContainedText = normExist == normCand ||
                        (normCand.length >= 4 && (normExist.contains(normCand) || normExist.endsWith(normCand) || normExist.startsWith(normCand)))
                    val existTokens = existing.text.lowercase().replace(tokenRegex, " ").trim().split(' ').filter { it.length >= 2 }.toSet()
                    val tokenOverlap = if (candTokens.isNotEmpty() && existTokens.isNotEmpty()) {
                        candTokens.count { it in existTokens }.toFloat() / candTokens.size.toFloat()
                    } else 0f
                    sameOrContainedText ||
                        tokenOverlap >= 0.72f ||
                        (sameRegion && (intersectionOverUnion(existing, candidate) >= IOU_DUPLICATE_THRESHOLD ||
                            containment >= HIGH_CONTAINMENT_DEDUP ||
                            (normCand.length >= 2 && normExist.contains(normCand))))
                }
            }
            if (!dup) kept += candidate
        }
        val useVerticalRtl = language == TextRecognizerLanguage.JAPANESE ||
            kept.count { it.height > it.width * 1.45f } * 2 >= kept.size
        return sortInReadingOrder(kept, useVerticalRtl)
    }

    internal fun suppressGiantCompositeParentBoxes(blocks: List<OcrTextBlock>): List<OcrTextBlock> {
        if (blocks.size < 3) return blocks
        val tokenRegex = Regex("[^\\p{L}\\p{N}]+")
        val tokenSets = blocks.map {
            it.text.lowercase().replace(tokenRegex, " ").trim().split(' ').filter { t -> t.length >= 2 }.toSet()
        }
        val areas = blocks.map { (it.width * it.height).coerceAtLeast(1f) }
        val drop = BooleanArray(blocks.size)
        for (i in blocks.indices) {
            val parent = blocks[i]
            val pArea = areas[i]
            val pTokens = tokenSets[i]
            if (pTokens.size < 2) continue
            val children = mutableListOf<Int>()
            for (j in blocks.indices) {
                if (i == j) continue
                val child = blocks[j]
                val cArea = areas[j]
                if (cArea >= pArea * 0.55f) continue
                val ovW = (min(parent.x + parent.width, child.x + child.width) - max(parent.x, child.x)).coerceAtLeast(0f)
                val ovH = (min(parent.y + parent.height, child.y + child.height) - max(parent.y, child.y)).coerceAtLeast(0f)
                if ((ovW * ovH) / cArea >= 0.55f) {
                    children += j
                }
            }
            if (children.size < 2) continue
            // Keep only mutually distinct (non-overlapping) smaller children
            val distinct = mutableListOf<Int>()
            for (cj in children.sortedByDescending { areas[it] }) {
                val c = blocks[cj]
                val clashes = distinct.any { dj -> intersectionOverUnion(c, blocks[dj]) >= 0.20f }
                if (!clashes) distinct += cj
            }
            if (distinct.size < 2) continue
            val childAreaSum = distinct.sumOf { areas[it].toDouble() }.toFloat()
            if (childAreaSum > pArea * 0.72f) continue
            val coveredTokens = distinct.flatMapTo(HashSet()) { tokenSets[it] }
            val tokenCoverage = pTokens.count { it in coveredTokens }.toFloat() / pTokens.size.toFloat()
            if (tokenCoverage >= 0.35f) {
                drop[i] = true
            }
        }
        return if (drop.any { it }) blocks.filterIndexed { idx, _ -> !drop[idx] } else blocks
    }

    /**
     * Groups blocks into overlap-connected horizontal/row reading bands (>= 30% vertical overlap of
     * the shorter block height) so staggered panels or adjacent bubbles straddling a fixed pixel grid
     * are never sorted out of reading order.
     */
    internal fun sortInReadingOrder(
        blocks: List<OcrTextBlock>,
        verticalRtl: Boolean,
    ): List<OcrTextBlock> {
        if (blocks.size <= 1) return blocks
        val orderedByTop = blocks.sortedWith(compareBy<OcrTextBlock> { it.y }.thenBy { it.x })
        val bands = ArrayList<MutableList<OcrTextBlock>>()
        var bandTop = orderedByTop.first().y
        var bandBottom = orderedByTop.first().y + orderedByTop.first().height
        var currentBand = mutableListOf(orderedByTop.first())
        for (idx in 1 until orderedByTop.size) {
            val b = orderedByTop[idx]
            val bTop = b.y
            val bBottom = b.y + b.height
            val overlap = (min(bandBottom, bBottom) - max(bandTop, bTop)).coerceAtLeast(0f)
            val minH = min(bandBottom - bandTop, b.height).coerceAtLeast(1f)
            if (overlap >= minH * 0.30f) {
                currentBand += b
                bandBottom = max(bandBottom, bBottom)
            } else {
                bands += currentBand
                currentBand = mutableListOf(b)
                bandTop = bTop
                bandBottom = bBottom
            }
        }
        bands += currentBand
        val result = ArrayList<OcrTextBlock>(blocks.size)
        for (band in bands) {
            val sortedBand = if (verticalRtl) {
                band.sortedWith(compareBy<OcrTextBlock> { -(it.x + it.width) }.thenBy { it.y })
            } else {
                band.sortedWith(compareBy<OcrTextBlock> { it.x }.thenBy { it.y })
            }
            result += sortedBand
        }
        return result
    }

    internal fun isSameLineRegion(a: OcrTextBlock, b: OcrTextBlock): Boolean {
        val overlapW = (min(a.x + a.width, b.x + b.width) - max(a.x, b.x)).coerceAtLeast(0f)
        val overlapH = (min(a.y + a.height, b.y + b.height) - max(a.y, b.y)).coerceAtLeast(0f)
        if (overlapW <= 0f || overlapH <= 0f) return false
        val interArea = overlapW * overlapH
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
        val containment = interArea / minArea
        val iou = intersectionOverUnion(a, b)
        return iou >= IOU_DUPLICATE_THRESHOLD || containment >= CONTAINMENT_DUPLICATE_THRESHOLD
    }

    internal fun intersectionOverUnion(a: OcrTextBlock, b: OcrTextBlock): Float {
        val overlapW = (min(a.x + a.width, b.x + b.width) - max(a.x, b.x)).coerceAtLeast(0f)
        val overlapH = (min(a.y + a.height, b.y + b.height) - max(a.y, b.y)).coerceAtLeast(0f)
        if (overlapW <= 0f || overlapH <= 0f) return 0f
        val inter = overlapW * overlapH
        val union = (a.width * a.height) + (b.width * b.height) - inter
        return if (union > 0f) inter / union else 0f
    }

    internal fun normalizeComparableText(text: String): String =
        text.trim().lowercase().replace(Regex("[\\s\\p{Punct}]+"), "")

    internal fun containsJapaneseScript(text: String): Boolean = text.any { ch ->
        ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\u4E00'..'\u9FFF'
    }

    private fun mergeCleanPrimaryLine(primaryText: String, secondaryText: String): String {
        val pTrim = primaryText.trim()
        val sLines = secondaryText.split('\n').toMutableList()
        if (pTrim.contains('\n') || sLines.size < 2 || pTrim.length < 3) return secondaryText
        val pNorm = normalizeComparableText(pTrim)
        if (pNorm.length < 3) return secondaryText
        val bestIdx = sLines.indices.maxByOrNull { idx ->
            val sNorm = normalizeComparableText(sLines[idx])
            if (sNorm.isEmpty()) 0f
            else {
                val common = pNorm.count { ch -> ch in sNorm }
                common.toFloat() / max(pNorm.length, sNorm.length).toFloat()
            }
        } ?: return secondaryText
        val sNorm = normalizeComparableText(sLines[bestIdx])
        val overlap = if (sNorm.isEmpty()) 0f else pNorm.count { ch -> ch in sNorm }.toFloat() / max(pNorm.length, sNorm.length)
        if (overlap >= 0.65f && pTrim.all { it.code < 0x0250 }) {
            sLines[bestIdx] = pTrim
            return sLines.joinToString("\n")
        }
        return secondaryText
    }

    private fun isCjkLanguage(language: TextRecognizerLanguage): Boolean =
        !language.isLatinScript

    private fun isLexicalCandidate(text: String, language: TextRecognizerLanguage): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        return if (isCjkLanguage(language)) {
            clean.any { it.isLetterOrDigit() }
        } else {
            clean.count { it.isLetterOrDigit() } >= 2
        }
    }

    private fun scriptValidityFactor(text: String, language: TextRecognizerLanguage): Float {
        if (text.isEmpty()) return 0.1f
        return when (language) {
            TextRecognizerLanguage.JAPANESE -> {
                val jaChars = text.count {
                    it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF' || it in '\uFF00'..'\uFFEF'
                }
                if (jaChars > 0) 1.0f else 0.78f
            }
            TextRecognizerLanguage.KOREAN -> {
                val koChars = text.count { it in '\uAC00'..'\uD7AF' || it in '\u1100'..'\u11FF' }
                if (koChars > 0) 1.0f else 0.75f
            }
            TextRecognizerLanguage.CHINESE -> {
                val zhChars = text.count { it in '\u4E00'..'\u9FFF' || it in '\u3400'..'\u4DBF' }
                if (zhChars > 0) 1.0f else 0.75f
            }
            else -> {
                // Accepts extended Latin diacritics (PT/ES/FR/DE/IT/TR/VI/PL/NL/ID) cleanly.
                val latinOrDigit = text.count {
                    it.isLetterOrDigit() &&
                        it !in '\u3040'..'\u30FF' &&
                        it !in '\u4E00'..'\u9FFF' &&
                        it !in '\uAC00'..'\uD7AF'
                }
                if (latinOrDigit > 0) 1.0f else 0.72f
            }
        }
    }
}

/**
 * Mega OCR: unified, 100% local and free OCR orchestrator combining the best local detectors
 * and recognizers without keeping all weights loaded simultaneously:
 * - Adaptive RAM tiers (low / standard / high) scaling detection resolution and rescue passes.
 * - Gutter-snapped webtoon tiling (`BlankRowCuts` + `PaddleWebtoonTiler`) with overlap dedup.
 * - Primary PP-OCRv6 (or PP-OCRv5 Korean when installed / ML Kit fallback) optionally augmented
 *   by already-installed native DBNet detection when device & profile support it.
 * - Targeted secondary consensus cross-check via ML Kit + Japanese vertical/stylized crop rescue
 *   via Apache-2.0 `MangaOcrMobileEngine` (never merging distinct balloons).
 */
class MegaOcrEngine(
    context: Context,
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences = Injekt.get(),
) : OcrEngine {
    override val type = OcrEngineType.MEGA_OCR

    private val appContext = context.applicationContext

    private enum class MemoryTier {
        LOW,
        STANDARD,
        HIGH,
    }

    private var primaryDelegate: OcrEngine? = null
    private var primaryDelegateTag: String = "paddle_v6"
    private var primaryDelegateKey: String? = null
    private var mlKitRescue: MlKitOcrEngine? = null
    private var mangaOcrRescue: MangaOcrMobileEngine? = null
    private var comicTextDetector: ComicTextBubbleDetector? = null
    private var pagesSinceMlRescue = 0
    private var pagesSinceMangaRescue = 0
    private var pagesSinceDetectorUse = 0

    private fun memoryTier(): MemoryTier {
        val profile = runCatching { preferences.ocrPerformanceProfile().get() }.getOrDefault(0)
        if (profile == 1) return MemoryTier.LOW
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return MemoryTier.STANDARD
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val totalMb = info.totalMem / (1024L * 1024L)
        if (am.isLowRamDevice || totalMb in 1..1536) return MemoryTier.LOW
        if (profile == 2 || totalMb >= 6144L) return MemoryTier.HIGH
        return MemoryTier.STANDARD
    }

    private fun isMemoryTightNow(): Boolean {
        val nativeHeapMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        if (nativeHeapMb >= 340L) return true
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        val totalMb = info.totalMem / (1024L * 1024L)
        return info.lowMemory || availMb < 420L || (totalMb in 1..2048L && availMb < 650L)
    }

    private fun isLocalDbnetReady(): Boolean {
        if (!Process.is64Bit() || "arm64-v8a" !in Build.SUPPORTED_ABIS) return false
        val modelDir = File(appContext.filesDir, "models/dbnet-v3")
        return DbnetModelStore.ASSETS.all { asset ->
            val f = File(modelDir, asset.name)
            f.isFile && f.length() == asset.size
        }
    }

    private fun createPrimaryEngine(tier: MemoryTier, fastLive: Boolean = false): Pair<OcrEngine, String> {
        if (tier == MemoryTier.LOW) {
            return MlKitOcrEngine(appContext, language) to "mlkit"
        }
        val canUsePaddle = when {
            language == TextRecognizerLanguage.KOREAN -> OcrModelManager.isKoreanPaddlePackInstalled(appContext)
            language.isCyrillicScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "cyrillic")
            language.isArabicScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "arabic")
            language.isDevanagariScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "hindi")
            language.isThaiScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "thai")
            language.isGreekScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "greek")
            language.isTamilScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "tamil")
            language.isTeluguScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "telugu")
            else -> true
        }
        if (!canUsePaddle) {
            return MlKitOcrEngine(appContext, language) to "mlkit"
        }
        val detLimit = when {
            fastLive -> 832
            tier == MemoryTier.HIGH -> 1280
            else -> 960
        }
        val minDetWidth = if (tier == MemoryTier.LOW) {
            PaddleWebtoonTiler.LOW_RAM_MIN_DET_WIDTH
        } else {
            PaddleWebtoonTiler.TARGET_MIN_DET_WIDTH
        }
        val paddle = PaddleOcrEngine(appContext, language, detLimitSideLen = detLimit, targetMinDetWidth = minDetWidth)
        val tag = when {
            language == TextRecognizerLanguage.KOREAN -> "paddle_ko_v5"
            language == TextRecognizerLanguage.ENGLISH -> if (OcrModelManager.isPaddleLangPackInstalled(appContext, "english")) "paddle_en_v5" else "paddle_v6"
            language.isCyrillicScript -> "paddle_cyrillic_v5"
            language.isArabicScript -> "paddle_arabic_v5"
            language.isDevanagariScript -> "paddle_hindi_v5"
            language.isThaiScript -> "paddle_thai_v5"
            language.isGreekScript -> "paddle_greek_v5"
            language.isTamilScript -> "paddle_tamil_v5"
            language.isTeluguScript -> "paddle_telugu_v5"
            else -> if (language.isLatinScript && OcrModelManager.isPaddleLangPackInstalled(appContext, "latin")) "paddle_latin_v5" else "paddle_v6"
        }
        val canUseDbnet = !isMemoryTightNow() &&
            runCatching { isLocalDbnetReady() }.getOrDefault(false)
        if (canUseDbnet) {
            val wrapped = createExperimentalDbnetOcrEngine(
                context = appContext,
                existing = paddle,
                enabled = { true },
            )
            return wrapped to "dbnet_hybrid+$tag"
        }
        return paddle to tag
    }

    override suspend fun recognize(image: OcrImage): OcrPage = recognizeInternal(image, fastLive = false)

    override suspend fun recognizeFast(image: OcrImage): OcrPage = recognizeInternal(image, fastLive = true)

    private suspend fun recognizeInternal(image: OcrImage, fastLive: Boolean): OcrPage {
        val tier = memoryTier()
        val canUsePaddle = when {
            language == TextRecognizerLanguage.KOREAN -> OcrModelManager.isKoreanPaddlePackInstalled(appContext)
            language.isCyrillicScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "cyrillic")
            language.isArabicScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "arabic")
            language.isDevanagariScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "hindi")
            language.isThaiScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "thai")
            language.isGreekScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "greek")
            language.isTamilScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "tamil")
            language.isTeluguScript -> OcrModelManager.isPaddleLangPackInstalled(appContext, "telugu")
            else -> true
        }
        val canUseDbnet = !fastLive && tier != MemoryTier.LOW && canUsePaddle && !isMemoryTightNow() &&
            runCatching { isLocalDbnetReady() }.getOrDefault(false)
        val desiredKey = "${tier.name}:${language.name}:$canUsePaddle:$canUseDbnet:$fastLive"
        val (desiredEngine, primaryTag) = if (primaryDelegate != null && primaryDelegateKey == desiredKey) {
            primaryDelegate!! to primaryDelegateTag
        } else {
            runCatching { primaryDelegate?.release() }
            createPrimaryEngine(tier, fastLive).also {
                primaryDelegate = it.first
                primaryDelegateTag = it.second
                primaryDelegateKey = desiredKey
            }
        }

        // Overlap ML Kit Latin recognition concurrently with PaddleOCR on offline/full passes so cross-check
        // adds ~0ms wall latency; keep fastLive single-engine unless cross-check is triggered to avoid CPU contention.
        val parallelMlKitAllowed = !fastLive &&
            tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            desiredEngine.type != OcrEngineType.ML_KIT &&
            language.isLatinScript

        val (primaryResult, prefetchedMlPage) = if (parallelMlKitAllowed) {
            val mlKit = mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it }
            coroutineScope {
                val mlDeferred = async { runCatching { mlKit.recognize(image) }.getOrNull() }
                val primaryRes = runCatching { desiredEngine.recognize(image) }
                primaryRes to mlDeferred.await()
            }
        } else {
            runCatching { desiredEngine.recognize(image) } to null
        }

        val primaryRaw = primaryResult.getOrElse { error ->
            if (desiredEngine.type == OcrEngineType.ML_KIT) throw error
            logcat(LogPriority.WARN, error) {
                "[MegaOCR] Primary ${desiredEngine.type} failed (${error::class.simpleName}); switching to ML Kit"
            }
            desiredEngine.release()
            primaryDelegate = null
            val fallbackPage = prefetchedMlPage ?: run {
                val mlKit = mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it }
                mlKit.recognize(image)
            }
            return fallbackPage.copy(
                blocks = fallbackPage.blocks.map {
                    it.copy(
                        confidence = MegaOcrConsensus.calibrateConfidence(it, "mlkit", language),
                        sourceEngine = "mlkit_fallback",
                    )
                },
            )
        }

        var workingPage = primaryRaw.copy(
            blocks = primaryRaw.blocks.map { b ->
                val tag = b.sourceEngine ?: primaryTag
                b.copy(
                    confidence = MegaOcrConsensus.calibrateConfidence(b, tag, language),
                    sourceEngine = tag,
                )
            },
        )

        val canRunSecondary = tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            desiredEngine.type != OcrEngineType.ML_KIT &&
            (prefetchedMlPage != null || MegaOcrConsensus.needsSecondaryCrossCheck(workingPage.blocks, language, fastLive = fastLive))

        if (canRunSecondary) {
            pagesSinceMlRescue = 0
            val mlPage = prefetchedMlPage ?: run {
                val mlKit = mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it }
                runCatching { mlKit.recognize(image) }.getOrNull()
            }
            if (mlPage != null) {
                val mlBlocks = mlPage.blocks.map { it.copy(sourceEngine = "mlkit") }
                val merged = MegaOcrConsensus.mergeConsensusBlocks(
                    primary = workingPage.blocks,
                    secondary = mlBlocks,
                    language = language,
                )
                workingPage = workingPage.copy(
                    blocks = merged,
                    metrics = workingPage.metrics?.let { m ->
                        m.copy(
                            ocrTimeMs = m.ocrTimeMs + (mlPage.metrics?.ocrTimeMs ?: 0L),
                            totalTimeMs = m.totalTimeMs + (mlPage.metrics?.totalTimeMs ?: 0L),
                        )
                    } ?: mlPage.metrics,
                )
            }
            if (isMemoryTightNow()) {
                mlKitRescue?.release()
                mlKitRescue = null
            }
        } else if (mlKitRescue != null) {
            pagesSinceMlRescue++
            if (pagesSinceMlRescue >= RESCUE_IDLE_PAGES || isMemoryTightNow()) {
                mlKitRescue?.release()
                mlKitRescue = null
                pagesSinceMlRescue = 0
            }
        }

        val canRunMangaOcr = !fastLive && language == TextRecognizerLanguage.JAPANESE &&
            tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            OcrModelManager.isMangaOcrPackInstalled(appContext) &&
            workingPage.blocks.any { block ->
                (block.confidence ?: 1f) < MegaOcrConsensus.HIGH_CONFIDENCE_KEEP ||
                    block.height > block.width * 1.45f
            }

        if (canRunMangaOcr) {
            pagesSinceMangaRescue = 0
            workingPage = rescueJapaneseWithMangaOcr(image, workingPage)
            if (isMemoryTightNow()) {
                mangaOcrRescue?.release()
                mangaOcrRescue = null
            }
        } else if (mangaOcrRescue != null) {
            pagesSinceMangaRescue++
            if (pagesSinceMangaRescue >= RESCUE_IDLE_PAGES || isMemoryTightNow()) {
                mangaOcrRescue?.release()
                mangaOcrRescue = null
                pagesSinceMangaRescue = 0
            }
        }

        val needsUncoveredDarkProbe = !fastLive && tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            workingPage.width >= 300 &&
            workingPage.height >= 300 &&
            workingPage.blocks.size in 1..8
        val needsContrastRescue = tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            (workingPage.blocks.any { b ->
                val c = b.confidence ?: 1f
                if (fastLive) {
                    c < 0.72f ||
                        (b.symbolHeight in 1f..15.5f && c < 0.88f) ||
                        (kotlin.math.abs(b.angle) in 5f..38f && c < 0.86f)
                } else {
                    c < MegaOcrConsensus.SECONDARY_RESCUE_THRESHOLD ||
                        (b.symbolHeight in 1f..15.5f && c < MegaOcrConsensus.HIGH_CONFIDENCE_KEEP) ||
                        (kotlin.math.abs(b.angle) in 5f..38f && c < 0.86f)
                }
            } || (workingPage.blocks.isEmpty() && workingPage.width >= 300 && workingPage.height >= 300))
        val needsEmptyLiveRescue = workingPage.blocks.isEmpty() &&
            tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            workingPage.width >= 300 &&
            workingPage.height >= 300
        if (needsContrastRescue || needsUncoveredDarkProbe || needsEmptyLiveRescue) {
            workingPage = rescueDarkOrLowContrastCrops(
                image = image,
                page = workingPage,
                primary = desiredEngine,
                allowHeavyProbes = tier == MemoryTier.HIGH && !fastLive,
                maxCrops = if (fastLive) 3 else if (tier == MemoryTier.HIGH) MAX_CONTRAST_RESCUE_CROPS_HIGH else MAX_CONTRAST_RESCUE_CROPS,
                probeUncoveredDark = needsUncoveredDarkProbe,
            )
        }

        // Optional on-demand RT-DETR-v2 comic text & bubble detector rescues missed connected/stylized boxes.
        // Enabled in fastLive too (authorized +1–2s quality budget) while keeping CPU arena off & heap guard.
        val canUseComicDetector = tier != MemoryTier.LOW &&
            !isMemoryTightNow() &&
            OcrModelManager.isComicTextDetectorInstalled(appContext) &&
            workingPage.width >= 200 &&
            workingPage.height >= 200
        if (canUseComicDetector) {
            pagesSinceDetectorUse = 0
            workingPage = rescueWithComicTextDetector(image, workingPage, desiredEngine)
            val postNativeHeapMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
            if (isMemoryTightNow() || postNativeHeapMb >= 240L) {
                comicTextDetector?.close()
                comicTextDetector = null
            }
        } else if (comicTextDetector != null) {
            pagesSinceDetectorUse++
            if (pagesSinceDetectorUse >= RESCUE_IDLE_PAGES || isMemoryTightNow()) {
                comicTextDetector?.close()
                comicTextDetector = null
                pagesSinceDetectorUse = 0
            }
        }

        return workingPage.copy(
            metrics = workingPage.metrics?.copy(engineTag = primaryTag)
                ?: OcrPerformanceMetrics(
                    initializationTimeMs = 0L,
                    ocrTimeMs = 0L,
                    totalTimeMs = 0L,
                    engineTag = primaryTag,
                ),
        )
    }

    private fun canUseMlKitDirectly(lang: TextRecognizerLanguage): Boolean =
        lang.isLatinScript ||
            lang == TextRecognizerLanguage.JAPANESE ||
            lang == TextRecognizerLanguage.KOREAN ||
            lang == TextRecognizerLanguage.CHINESE

    private suspend fun rescueDarkOrLowContrastCrops(
        image: OcrImage,
        page: OcrPage,
        primary: OcrEngine,
        allowHeavyProbes: Boolean = false,
        maxCrops: Int = MAX_CONTRAST_RESCUE_CROPS,
        probeUncoveredDark: Boolean = false,
    ): OcrPage {
        val pageW = page.width
        val pageH = page.height
        if (pageW < 32 || pageH < 32) return page

        // Case 1: Empty page — probe vertical bands lightly; apply local tile contrast / invert / upscale rescue
        if (page.blocks.isEmpty()) {
            val bandCount = if (pageH > pageW * 2) 3 else 2
            val recovered = ArrayList<OcrTextBlock>()
            for (bandIdx in 0 until bandCount) {
                val top = (pageH * bandIdx) / bandCount
                val bottom = ((pageH * (bandIdx + 1)) / bandCount).coerceAtLeast(top + 16)
                val crop = OcrContrastRescuer.decodeBoundedCrop(image, 0, top, pageW, bottom) ?: continue
                try {
                    val variants = OcrContrastRescuer.generateAdaptiveRescueVariants(
                        crop = crop,
                        symbolHeight = if (pageW < 720) 13f else 20f,
                        angleDeg = 0f,
                        allowHeavyProbes = allowHeavyProbes,
                        forceEmptyPageRescue = true,
                    )
                    try {
                        for (variant in variants) {
                            val invScale = 1f / variant.scaleFactor.coerceAtLeast(1f)
                            val candidates = recognizeEnhancedCrop(variant.bitmap, primary)
                                .map {
                                    it.copy(
                                        x = it.x * invScale,
                                        y = it.y * invScale + top,
                                        width = it.width * invScale,
                                        height = it.height * invScale,
                                        sourceEngine = variant.tag,
                                    )
                                }
                                .filter { it.text.isNotBlank() && it.text.any(Char::isLetterOrDigit) }
                            recovered += candidates
                        }
                    } finally {
                        variants.forEach { it.bitmap.recycle() }
                    }
                } finally {
                    crop.recycle()
                }
            }
            if (recovered.isEmpty()) return page
            val calibrated = recovered.map {
                it.copy(confidence = MegaOcrConsensus.calibrateConfidence(it, it.sourceEngine, language))
            }
            return page.copy(blocks = MegaOcrConsensus.deduplicateRegionBlocks(calibrated, language))
        }

        // Case 2: Weak, tiny, or skewed blocks — decode bounded crop & evaluate adaptive variants
        val weakIndices = page.blocks.withIndex()
            .filter { (_, b) ->
                val c = b.confidence ?: 1f
                c < MegaOcrConsensus.SECONDARY_RESCUE_THRESHOLD ||
                    (b.symbolHeight in 1f..15.5f && c < MegaOcrConsensus.HIGH_CONFIDENCE_KEEP) ||
                    (kotlin.math.abs(b.angle) in 5f..38f && c < 0.86f)
            }
            .sortedBy { it.value.confidence ?: 1f }
            .take(maxCrops)
            .map { it.index }

        val nextBlocks = page.blocks.toMutableList()
        var changed = false

        if (probeUncoveredDark) {
            val uncoveredRects = OcrContrastRescuer.findUncoveredBrightOnDarkRegions(
                image = image,
                pageWidth = pageW,
                pageHeight = pageH,
                coveredBlocks = page.blocks,
                maxRegions = 2,
            )
            for (rect in uncoveredRects) {
                val crop = OcrContrastRescuer.decodeBoundedCrop(
                    image,
                    rect.left,
                    rect.top,
                    rect.right,
                    rect.bottom,
                ) ?: continue
                try {
                    val inverted = OcrContrastRescuer.invertBrightInkBitmap(crop) ?: continue
                    try {
                        val mlKit = mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it }
                        val invCandidates = runCatching { mlKit.recognizeCropBitmap(inverted) }.getOrDefault(emptyList())
                            .map {
                                it.copy(
                                    x = it.x + rect.left,
                                    y = it.y + rect.top,
                                    sourceEngine = "mega_dark_uncovered_invert",
                                )
                            }
                            .filter { it.text.isNotBlank() && it.text.any(Char::isLetterOrDigit) }
                        for (cand in invCandidates) {
                            val candArea = (cand.width * cand.height).coerceAtLeast(1f)
                            val overlapsExisting = nextBlocks.any { existing ->
                                val iw = (min(cand.x + cand.width, existing.x + existing.width) - max(cand.x, existing.x)).coerceAtLeast(0f)
                                val ih = (min(cand.y + cand.height, existing.y + existing.height) - max(cand.y, existing.y)).coerceAtLeast(0f)
                                val inter = iw * ih
                                val existArea = (existing.width * existing.height).coerceAtLeast(1f)
                                val union = (candArea + existArea - inter).coerceAtLeast(1f)
                                (inter / union) >= 0.35f || (inter / min(candArea, existArea)) >= 0.55f
                            }
                            if (!overlapsExisting) {
                                nextBlocks += cand.copy(
                                    confidence = MegaOcrConsensus.calibrateConfidence(cand, "mega_dark_uncovered_invert", language),
                                )
                                changed = true
                            }
                        }
                    } finally {
                        inverted.recycle()
                    }
                } finally {
                    crop.recycle()
                }
            }
        }

        if (weakIndices.isEmpty()) {
            return if (changed) {
                page.copy(blocks = MegaOcrConsensus.deduplicateRegionBlocks(nextBlocks, language))
            } else {
                page
            }
        }
        for (idx in weakIndices) {
            val b = nextBlocks[idx]
            val pad = maxOf(10, (maxOf(b.symbolWidth, b.symbolHeight) * 0.72f).toInt())
            val left = (b.x.toInt() - pad).coerceIn(0, (pageW - 2).coerceAtLeast(0))
            val top = (b.y.toInt() - pad).coerceIn(0, (pageH - 2).coerceAtLeast(0))
            val right = ((b.x + b.width).toInt() + pad).coerceIn(left + 1, pageW)
            val bottom = ((b.y + b.height).toInt() + pad).coerceIn(top + 1, pageH)
            val crop = OcrContrastRescuer.decodeBoundedCrop(image, left, top, right, bottom) ?: continue
            try {
                val variants = OcrContrastRescuer.generateAdaptiveRescueVariants(
                    crop = crop,
                    symbolHeight = b.symbolHeight,
                    angleDeg = b.angle,
                    allowHeavyProbes = allowHeavyProbes,
                )
                try {
                    var bestCandidate: OcrTextBlock? = null
                    var bestScore = MegaOcrConsensus.candidateQualityScore(b, b.sourceEngine, language)
                    for (variant in variants) {
                        val invScale = 1f / variant.scaleFactor.coerceAtLeast(1f)
                        val cropRes = recognizeEnhancedCrop(variant.bitmap, primary)
                            .map {
                                it.copy(
                                    x = it.x * invScale + left,
                                    y = it.y * invScale + top,
                                    width = it.width * invScale,
                                    height = it.height * invScale,
                                    sourceEngine = variant.tag,
                                )
                            }
                            .filter { it.text.isNotBlank() && it.text.any(Char::isLetterOrDigit) }
                        if (cropRes.isEmpty()) continue
                        val mergedText = cropRes.joinToString(if (language.isLatinScript) " " else "") {
                            it.text.trim()
                        }.trim()
                        if (mergedText.isEmpty()) continue
                        val bestSubConf = cropRes.map { it.confidence ?: 0.80f }.average().toFloat()
                        val candidateBlock = b.copy(
                            text = mergedText,
                            confidence = bestSubConf,
                            sourceEngine = variant.tag,
                        )
                        val newScore = MegaOcrConsensus.candidateQualityScore(candidateBlock, variant.tag, language)
                        if (newScore > bestScore * 1.03f) {
                            bestScore = newScore
                            bestCandidate = candidateBlock.copy(
                                confidence = MegaOcrConsensus.calibrateConfidence(candidateBlock, variant.tag, language),
                            )
                        }
                    }
                    if (bestCandidate != null) {
                        nextBlocks[idx] = bestCandidate
                        changed = true
                    }
                } finally {
                    variants.forEach { it.bitmap.recycle() }
                }
            } finally {
                crop.recycle()
            }
        }
        return if (changed) {
            page.copy(blocks = MegaOcrConsensus.deduplicateRegionBlocks(nextBlocks, language))
        } else {
            page
        }
    }

    private suspend fun recognizeEnhancedCrop(enhanced: Bitmap, primary: OcrEngine): List<OcrTextBlock> {
        val primaryBlocks = when (primary) {
            is PaddleOcrEngine -> runCatching { primary.recognizeCropBitmap(enhanced) }.getOrNull().orEmpty()
            is MlKitOcrEngine -> runCatching { primary.recognizeCropBitmap(enhanced) }.getOrNull().orEmpty()
            else -> emptyList()
        }
        if (primaryBlocks.isNotEmpty() &&
            primaryBlocks.all { (it.confidence ?: 0.78f) >= MegaOcrConsensus.SECONDARY_RESCUE_THRESHOLD }
        ) {
            return primaryBlocks
        }
        val mlKit = mlKitRescue ?: MlKitOcrEngine(appContext, language).also { mlKitRescue = it }
        val mlBlocks = runCatching { mlKit.recognizeCropBitmap(enhanced) }.getOrNull().orEmpty()
        return if (primaryBlocks.isEmpty()) {
            mlBlocks
        } else if (mlBlocks.isEmpty()) {
            primaryBlocks
        } else {
            MegaOcrConsensus.mergeConsensusBlocks(primaryBlocks, mlBlocks, language)
        }
    }

    private suspend fun rescueJapaneseWithMangaOcr(image: OcrImage, page: OcrPage): OcrPage {
        val candidateIndices = page.blocks.withIndex()
            .filter { (_, b) ->
                (b.confidence ?: 1f) < MegaOcrConsensus.HIGH_CONFIDENCE_KEEP ||
                    b.height > b.width * 1.45f
            }
            .sortedBy { it.value.confidence ?: 1f }
            .take(MAX_MANGA_OCR_CROPS_PER_PAGE)
            .map { it.index }
            .toSet()
        if (candidateIndices.isEmpty()) return page

        val regionDecoder = runCatching {
            image.openInputStream().use { input ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(input)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(input, false)
                }
            }
        }.getOrNull()
        val fullBitmap = if (regionDecoder == null) {
            runCatching { image.openInputStream().use { BitmapFactory.decodeStream(it) } }.getOrNull() ?: return page
        } else {
            null
        }
        val imgWidth = regionDecoder?.width ?: fullBitmap!!.width
        val imgHeight = regionDecoder?.height ?: fullBitmap!!.height

        return try {
            val specialist = mangaOcrRescue ?: MangaOcrMobileEngine(appContext).also { mangaOcrRescue = it }
            val nextBlocks = page.blocks.toMutableList()
            var changed = false
            for (idx in candidateIndices) {
                val b = nextBlocks[idx]
                val pad = maxOf(6, (maxOf(b.symbolWidth, b.symbolHeight) * 0.45f).toInt())
                val left = (b.x.toInt() - pad).coerceIn(0, (imgWidth - 2).coerceAtLeast(0))
                val top = (b.y.toInt() - pad).coerceIn(0, (imgHeight - 2).coerceAtLeast(0))
                val right = ((b.x + b.width).toInt() + pad).coerceIn(left + 1, imgWidth)
                val bottom = ((b.y + b.height).toInt() + pad).coerceIn(top + 1, imgHeight)
                if (right - left < 8 || bottom - top < 8) continue
                val crop = if (regionDecoder != null) {
                    runCatching { regionDecoder.decodeRegion(Rect(left, top, right, bottom), null) }.getOrNull() ?: continue
                } else {
                    Bitmap.createBitmap(fullBitmap!!, left, top, right - left, bottom - top)
                }
                try {
                    val rescued = specialist.recognizeCrop(crop)?.trim().orEmpty()
                    if (rescued.isNotEmpty() && MegaOcrConsensus.containsJapaneseScript(rescued)) {
                        val currentScore = MegaOcrConsensus.candidateQualityScore(b, b.sourceEngine, language)
                        val candidateBlock = b.copy(text = rescued, confidence = 0.90f, sourceEngine = "manga_ocr_mobile")
                        val rescuedScore = MegaOcrConsensus.candidateQualityScore(candidateBlock, "manga_ocr_mobile", language)
                        if (rescuedScore >= currentScore) {
                            nextBlocks[idx] = candidateBlock
                            changed = true
                        }
                    }
                } finally {
                    if (crop !== fullBitmap) crop.recycle()
                }
            }
            if (changed) page.copy(blocks = nextBlocks) else page
        } finally {
            regionDecoder?.recycle()
            fullBitmap?.recycle()
        }
    }

    private suspend fun rescueWithComicTextDetector(
        image: OcrImage,
        page: OcrPage,
        primary: OcrEngine,
    ): OcrPage {
        val pageW = page.width
        val pageH = page.height
        val fullBitmap = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            image.openInputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > 12_000_000L &&
                bounds.outWidth / (sample * 2) >= 480
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            image.openInputStream().use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull() ?: return page
        val detections = try {
            val detector = comicTextDetector ?: ComicTextBubbleDetector(appContext).also { comicTextDetector = it }
            detector.detect(fullBitmap, pageW, pageH)
        } finally {
            fullBitmap.recycle()
        }
        if (detections.isEmpty()) return page

        val uncovered = detections.filter { det ->
            val r = det.box
            val detArea = (r.width() * r.height()).coerceAtLeast(1f)
            if (detArea < 400f || detArea > pageW * pageH * 0.45f) return@filter false
            page.blocks.none { b ->
                val iw = (min(r.right, b.x + b.width) - max(r.left, b.x)).coerceAtLeast(0f)
                val ih = (min(r.bottom, b.y + b.height) - max(r.top, b.y)).coerceAtLeast(0f)
                val inter = iw * ih
                val bArea = (b.width * b.height).coerceAtLeast(1f)
                inter / min(detArea, bArea) >= 0.40f
            }
        }.take(4)

        if (uncovered.isEmpty()) return page
        val nextBlocks = page.blocks.toMutableList()
        var added = false
        for (det in uncovered) {
            val r = det.box
            val pad = 8
            val left = (r.left.toInt() - pad).coerceIn(0, (pageW - 2).coerceAtLeast(0))
            val top = (r.top.toInt() - pad).coerceIn(0, (pageH - 2).coerceAtLeast(0))
            val right = (r.right.toInt() + pad).coerceIn(left + 2, pageW)
            val bottom = (r.bottom.toInt() + pad).coerceIn(top + 2, pageH)
            val crop = OcrContrastRescuer.decodeBoundedCrop(image, left, top, right, bottom) ?: continue
            try {
                val variants = OcrContrastRescuer.generateAdaptiveRescueVariants(
                    crop = crop,
                    symbolHeight = 14f,
                    angleDeg = 0f,
                    allowHeavyProbes = false,
                    forceEmptyPageRescue = true,
                )
                try {
                    var bestGroup: List<OcrTextBlock> = emptyList()
                    var bestScore = 0f
                    for (variant in variants) {
                        val invScale = 1f / variant.scaleFactor.coerceAtLeast(1f)
                        val found = recognizeEnhancedCrop(variant.bitmap, primary)
                            .map {
                                it.copy(
                                    x = it.x * invScale + left,
                                    y = it.y * invScale + top,
                                    width = it.width * invScale,
                                    height = it.height * invScale,
                                    sourceEngine = "rtdetr_rescue+${variant.tag}",
                                )
                            }
                            .filter { it.text.isNotBlank() && it.text.any(Char::isLetterOrDigit) }
                        if (found.isNotEmpty()) {
                            val score = found.sumOf {
                                MegaOcrConsensus.candidateQualityScore(it, it.sourceEngine, language).toDouble()
                            }.toFloat()
                            if (score > bestScore) {
                                bestScore = score
                                bestGroup = found
                            }
                        }
                    }
                    if (bestGroup.isNotEmpty()) {
                        bestGroup.forEach { cand ->
                            nextBlocks += cand.copy(
                                confidence = MegaOcrConsensus.calibrateConfidence(cand, cand.sourceEngine, language),
                            )
                        }
                        added = true
                    }
                } finally {
                    variants.forEach { it.bitmap.recycle() }
                }
            } finally {
                crop.recycle()
            }
        }
        return if (added) {
            page.copy(blocks = MegaOcrConsensus.deduplicateRegionBlocks(nextBlocks, language))
        } else {
            page
        }
    }

    override suspend fun releaseRescueCaches() {
        mangaOcrRescue?.release()
        mangaOcrRescue = null
        mlKitRescue?.release()
        mlKitRescue = null
        comicTextDetector?.close()
        comicTextDetector = null
        pagesSinceMangaRescue = 0
        pagesSinceMlRescue = 0
        pagesSinceDetectorUse = 0
        primaryDelegate?.releaseRescueCaches()
    }

    override suspend fun release() {
        releaseRescueCaches()
        primaryDelegate?.release()
        primaryDelegate = null
        primaryDelegateKey = null
    }

    companion object {
        private const val MAX_MANGA_OCR_CROPS_PER_PAGE = 6
        private const val MAX_CONTRAST_RESCUE_CROPS = 4
        private const val MAX_CONTRAST_RESCUE_CROPS_HIGH = 6
        private const val RESCUE_IDLE_PAGES = 4
        internal const val FREE_ONLINE_OCR_TIMEOUT_MS = 4_000L
    }
}
