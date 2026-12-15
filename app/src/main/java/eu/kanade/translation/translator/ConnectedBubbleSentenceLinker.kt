package eu.kanade.translation.translator

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.sourceRegion
import eu.kanade.translation.presentation.TranslationScriptHelper
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Keeps connected / double-bubble geometric regions strictly separate while still
 * allowing split sentences spanning adjacent bubbles to translate with full semantic
 * context and redistribute naturally across each independent compartment.
 */
internal object ConnectedBubbleSentenceLinker {

    private val terminalChars = setOf('.', '!', '?', '…', ':', ';', '。', '！', '？', '；', '：')
    private val closingWrapperChars = setOf('"', '\'', '”', '’', ')', ']', '}', '」', '』', '】', '》')

    data class LinkedPairPlan(
        val groupId: Int,
        val blocks: List<TranslationBlock>,
        val combinedSource: String,
    )

    fun linkAdjacentSplitSentences(
        blocks: List<TranslationBlock>,
        orderComparator: Comparator<TranslationBlock>,
        panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)?,
    ) {
        if (blocks.size < 2 || panelBarrier == null) return
        val ordered = blocks.sortedWith(orderComparator)
        var nextGroupId = 1
        var i = 0
        while (i < ordered.size - 1) {
            val first = ordered[i]
            val second = ordered[i + 1]
            if (shouldLinkPair(first, second, panelBarrier)) {
                val gid = nextGroupId++
                first.linkedGroupId = gid
                first.linkedGroupOrder = 0
                second.linkedGroupId = gid
                second.linkedGroupOrder = 1
                var j = i + 1
                while (j < ordered.size - 1 && shouldLinkPair(ordered[j], ordered[j + 1], panelBarrier)) {
                    ordered[j + 1].linkedGroupId = gid
                    ordered[j + 1].linkedGroupOrder = (j - i) + 1
                    j++
                }
                i = j + 1
            } else {
                i++
            }
        }
    }

    private fun shouldLinkPair(
        a: TranslationBlock,
        b: TranslationBlock,
        panelBarrier: (TranslationBlock, TranslationBlock) -> Boolean,
    ): Boolean {
        if (!a.balloonDetected || !b.balloonDetected) return false
        if (a.regionType != b.regionType) return false
        if (a.regionType == TranslationBlock.REGION_TYPE_LABEL) return false
        if (a.text.isBlank() || b.text.isBlank()) return false
        if (abs(a.angle - b.angle) > 6f) return false

        val symA = a.symHeight.coerceAtLeast(8f)
        val symB = b.symHeight.coerceAtLeast(8f)
        if (max(symA, symB) / min(symA, symB) > 1.35f) return false

        // Never bridge mixed-case UI labels/cards to ALL-CAPS dialogue balloons.
        val lettersA = a.text.filter(Char::isLetter)
        val lettersB = b.text.filter(Char::isLetter)
        val aAllCaps = lettersA.length >= 2 && lettersA.all(Char::isUpperCase)
        val bAllCaps = lettersB.length >= 2 && lettersB.all(Char::isUpperCase)
        if (aAllCaps != bAllCaps) return false

        val trimmedFirst = a.text.trimEnd().dropLastWhile { it in closingWrapperChars }
        if (trimmedFirst.isEmpty() || trimmedFirst.last() in terminalChars) return false
        val firstWords = trimmedFirst.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (firstWords.size <= 2 && !trimmedFirst.endsWith(',')) return false

        // Only link bubbles physically touching/pinched in close proximity, never across distant panels or table cells.
        val ra = a.layoutRegion ?: a.sourceRegion()
        val rb = b.layoutRegion ?: b.sourceRegion()
        val hGap = max(0f, max(ra.x, rb.x) - min(ra.x + ra.width, rb.x + rb.width))
        val vGap = max(0f, max(ra.y, rb.y) - min(ra.y + ra.height, rb.y + rb.height))
        val gly = max(a.symHeight, b.symHeight).coerceAtLeast(12f)
        if (max(hGap, vGap) > gly * 2.2f) return false
        val bgA = a.backgroundColor
        val bgB = b.backgroundColor
        if (bgA != null && bgB != null && !colorsNear(bgA, bgB)) return false
        return panelBarrier(a, b)
    }

    /**
     * When [blocks] contains linked connected-bubble pairs that were NOT merged geometrically,
     * runs context-joined translation for each linked group and splits the natural translation
     * cleanly back into each bubble compartment proportional to its source share/capacity.
     */
    suspend fun translateWithLinkedContext(
        pages: MutableMap<String, PageTranslation>,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        context: ComicTranslationContext,
        translateDelegate: suspend (MutableMap<String, PageTranslation>, ComicTranslationContext) -> Unit,
    ) {
        val linkedGroups = LinkedHashMap<Pair<String, Int>, MutableList<TranslationBlock>>()
        val unlinkedPages = LinkedHashMap<String, PageTranslation>()

        for ((pageKey, page) in pages) {
            val solo = mutableListOf<TranslationBlock>()
            for (b in page.blocks) {
                val gid = b.linkedGroupId
                if (gid != null) {
                    linkedGroups.getOrPut(pageKey to gid) { mutableListOf() }.add(b)
                } else {
                    solo += b
                }
            }
            if (solo.isNotEmpty()) {
                unlinkedPages[pageKey] = PageTranslation(solo, page.imgWidth, page.imgHeight)
            }
        }

        if (linkedGroups.isEmpty()) {
            translateDelegate(pages, context)
            return
        }

        // Build temporary joined blocks (one per linked group scoped by pageKey) so the translator translates the full sentence
        val tempJoinedBlocks = LinkedHashMap<Pair<String, Int>, TranslationBlock>()
        val syntheticMap = LinkedHashMap<String, PageTranslation>(unlinkedPages)
        val joinedPageKey = "__NOX_LINKED_PAIRS__"
        val joinedList = mutableListOf<TranslationBlock>()
        for ((groupKey, items) in linkedGroups) {
            val (pk, _) = groupKey
            val sortedItems = items.sortedBy { it.linkedGroupOrder }
            if (sortedItems.size < 2) {
                // Single leftover -> translate normally
                val blk = sortedItems.first()
                syntheticMap.getOrPut(pk) { PageTranslation(mutableListOf(), pages[pk]?.imgWidth ?: 1000f, pages[pk]?.imgHeight ?: 1000f) }
                    .blocks.add(blk)
                continue
            }
            val joinedSource = joinSegmentsNaturally(sortedItems.map { it.text.trim() })
            val template = sortedItems.first().copy(text = joinedSource, translation = "")
            tempJoinedBlocks[groupKey] = template
            joinedList += template
        }
        if (joinedList.isNotEmpty()) {
            syntheticMap[joinedPageKey] = PageTranslation(joinedList, 1000f, 1000f)
        }

        translateDelegate(syntheticMap, context)

        // Distribute translated sentences back across the individual geometric blocks
        for ((groupKey, items) in linkedGroups) {
            val joined = tempJoinedBlocks[groupKey] ?: continue
            val sortedBlocks = items.sortedBy { it.linkedGroupOrder }
            val translatedFull = joined.translation.trim()
            if (translatedFull.isBlank() || sortedBlocks.size < 2) continue
            val parts = splitTranslatedSentenceAcrossBubbles(translatedFull, sortedBlocks)
            val anchorStyle = sortedBlocks.firstOrNull()?.fontStyle
            val anchorType = sortedBlocks.firstOrNull()?.regionType
            val wantAllCaps = parts.firstOrNull()?.let { first ->
                val lets = first.filter(Char::isLetter)
                lets.length >= 3 && lets.all(Char::isUpperCase)
            } ?: false
            sortedBlocks.forEachIndexed { idx, blk ->
                var part = parts.getOrElse(idx) { "" }.trim()
                if (wantAllCaps && part.any(Char::isLowerCase)) {
                    part = part.uppercase()
                }
                blk.translation = part
                if (anchorStyle != null && blk.fontStyle == null) blk.fontStyle = anchorStyle
                if (anchorType != null && idx > 0) blk.regionType = anchorType
            }
        }
    }

    internal fun splitTranslatedSentenceAcrossBubbles(
        fullTranslation: String,
        compartments: List<TranslationBlock>,
    ): List<String> {
        val k = compartments.size
        if (k <= 1) return listOf(fullTranslation)
        val clean = fullTranslation.trim()
        if (clean.isEmpty()) return List(k) { "" }

        // Weight target split positions by each compartment's source text share + bubble capacity
        val weights = compartments.map { b ->
            val srcWeight = b.text.trim().count { !it.isWhitespace() }.coerceAtLeast(1).toFloat()
            val areaWeight = ((b.layoutRegion?.width ?: b.width) * (b.layoutRegion?.height ?: b.height)).coerceAtLeast(100f)
            srcWeight * 0.75f + kotlin.math.sqrt(areaWeight) * 0.25f
        }
        val totalWeight = weights.sum().coerceAtLeast(1f)
        val isCjkTarget = TranslationScriptHelper.containsCjk(clean) && !clean.contains(' ')

        val out = ArrayList<String>(k)
        var startIdx = 0
        var accumWeight = 0f
        for (i in 0 until k - 1) {
            accumWeight += weights[i]
            val remainingWeight = weights.subList(i + 1, k).sum().coerceAtLeast(1f)
            val minSegLen = if (clean.length >= k * 8) max(5, ((weights[i] / totalWeight) * clean.length * 0.45f).roundToInt()) else 1
            val minRemainingLen = if (clean.length >= k * 8) max(5, ((remainingWeight / totalWeight) * clean.length * 0.45f).roundToInt()) else (k - 1 - i)
            val minBound = (startIdx + minSegLen).coerceAtMost(clean.length - (k - 1 - i)).coerceAtLeast(startIdx + 1)
            val maxBound = (clean.length - minRemainingLen).coerceAtLeast(minBound)
            val targetIdx = ((accumWeight / totalWeight) * clean.length).roundToInt().coerceIn(minBound, maxBound)
            val splitAt = findBestSplitIndex(clean, targetIdx, minBound, maxBound, isCjkTarget)
            var segment = clean.substring(startIdx, splitAt).trim()
            if (segment.isEmpty() && targetIdx > startIdx) {
                segment = clean.substring(startIdx, targetIdx).trim()
                startIdx = targetIdx
            } else {
                startIdx = splitAt
            }
            out += segment
        }
        val tail = clean.substring(startIdx).trim()
        if (tail.isNotEmpty()) {
            out += tail
        } else {
            // Rebalance last non-empty slice if boundary aligned flush with end
            val prevIdx = out.lastIndex
            if (prevIdx >= 0) {
                val prev = out[prevIdx]
                val words = prev.split(' ').filter { it.isNotEmpty() }
                if (words.size >= 2) {
                    val splitWord = (words.size + 1) / 2
                    out[prevIdx] = words.subList(0, splitWord).joinToString(" ")
                    out += words.subList(splitWord, words.size).joinToString(" ")
                } else if (prev.length >= 2) {
                    val mid = prev.length / 2
                    out[prevIdx] = prev.substring(0, mid)
                    out += prev.substring(mid)
                } else {
                    out += prev
                }
            } else {
                out += clean
            }
        }
        return out
    }

    private fun findBestSplitIndex(
        text: String,
        targetIdx: Int,
        minIdx: Int,
        maxIdx: Int,
        isCjkTarget: Boolean,
    ): Int {
        if (minIdx >= maxIdx) return minIdx
        val window = max(8, text.length / 3)
        val lo = max(minIdx, targetIdx - window)
        val hi = min(maxIdx, targetIdx + window)

        var bestIdx = -1
        var bestScore = Float.NEGATIVE_INFINITY
        for (idx in lo..hi) {
            val prevChar = text.getOrNull(idx - 1) ?: continue
            val curChar = text.getOrNull(idx) ?: continue
            var bonus = when {
                prevChar in setOf(',', '،', '、', ';', '；', '—') && curChar.isWhitespace() -> 55f
                prevChar in setOf(',', '،', '、') && isCjkTarget -> 45f
                prevChar.isWhitespace() && !curChar.isWhitespace() -> 20f
                !prevChar.isWhitespace() && curChar.isWhitespace() -> 12f
                isCjkTarget -> 4f
                else -> -100f
            }
            if (bonus <= -50f) continue

            // Clause-aware boundary analysis for spaced languages
            if (!isCjkTarget && (prevChar.isWhitespace() || curChar.isWhitespace())) {
                val wordBefore = text.substring(0, idx).trimEnd()
                    .substringAfterLast(' ')
                    .trim { !it.isLetter() }
                    .lowercase()
                val wordAfter = text.substring(idx).trimStart()
                    .substringBefore(' ')
                    .trim { !it.isLetter() }
                    .lowercase()
                if (wordBefore in danglingWords) {
                    bonus -= 42f
                }
                if (wordAfter in clauseStarters) {
                    bonus += 28f
                }
                if (prevChar in setOf('.', '!', '?', '…')) {
                    bonus += 34f
                }
            }

            val distPenalty = abs(idx - targetIdx) * 0.65f
            val score = bonus - distPenalty
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        return if (bestIdx in minIdx..maxIdx) bestIdx else targetIdx
    }

    private val danglingWords = setOf(
        "o", "a", "os", "as", "um", "uma", "uns", "umas",
        "de", "do", "da", "dos", "das", "em", "no", "na", "nos", "nas",
        "ao", "à", "aos", "às", "com", "para", "por", "pelo", "pela", "sem", "sob", "até",
        "que", "não", "nem", "e", "ou",
        "the", "a", "an", "to", "of", "in", "on", "at", "by", "with", "for", "from", "not", "and", "or",
        "ال", "في", "من", "على", "إلى", "عن", "مع", "لا", "لن", "لم", "و",
    )

    private val clauseStarters = setOf(
        "mas", "porém", "contudo", "entretanto", "porque", "pois", "então", "enquanto", "quando", "se", "embora",
        "but", "however", "because", "so", "while", "when", "if", "although", "yet",
        "لكن", "لأن", "بينما", "عندما", "إذا",
    )

    private fun joinSegmentsNaturally(segments: List<String>): String {
        if (segments.isEmpty()) return ""
        val sb = StringBuilder(segments.first())
        for (i in 1 until segments.size) {
            val prev = sb.lastOrNull()
            val next = segments[i].firstOrNull()
            val bothCjk = prev != null && next != null && isCjk(prev) && isCjk(next)
            if (!bothCjk) sb.append(' ')
            sb.append(segments[i])
        }
        return sb.toString()
    }

    private fun isCjk(ch: Char) = ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF'

    private fun colorsNear(a: Int, b: Int): Boolean {
        val dr = ((a ushr 16) and 0xff) - ((b ushr 16) and 0xff)
        val dg = ((a ushr 8) and 0xff) - ((b ushr 8) and 0xff)
        val db = (a and 0xff) - (b and 0xff)
        return dr * dr + dg * dg + db * db <= 4_900
    }
}
