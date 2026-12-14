/*
 * Ported and adapted from Tadami (https://github.com/andarcanum/Tadami-Aniyomi-fork),
 * commit b62d33a47f9a3865450bf44dc52c58aeeba78791, licensed under the Apache License, Version 2.0.
 */
package eu.kanade.tachiyomi.extension.novel.translation

import kotlinx.serialization.Serializable
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.nio.ByteBuffer
import java.security.MessageDigest

@Serializable
data class NovelTranslationFragment(
    val id: Int,
    val sourceIndex: Int,
    val partIndex: Int,
    val partCount: Int,
    val sourceText: String,
    val separatorAfter: String = "",
    val translatedText: String? = null,
    val attempts: Int = 0,
    val firstFailureAt: Long? = null,
    val nextAttemptAt: Long = 0L,
    val failure: NovelTranslationFailure? = null,
) {
    val isComplete: Boolean get() = !translatedText.isNullOrBlank()
}

data class ProtectedStructuralText(
    val preparedText: String,
    val tokens: List<Pair<String, String>>,
)

data class HtmlNovelTranslationPlan(
    val document: Document,
    val textNodes: List<TextNode>,
    val segments: List<String>,
) {
    fun render(translatedByIndex: Map<Int, String>): String {
        textNodes.forEachIndexed { idx, node ->
            val translated = translatedByIndex[idx] ?: return@forEachIndexed
            val original = node.wholeText
            val leadingWs = original.takeWhile(Char::isWhitespace)
            val trailingWs = original.drop(leadingWs.length).takeLastWhile(Char::isWhitespace)
            node.text("$leadingWs${translated.trim()}$trailingWs")
        }
        return document.body().html()
    }
}

data class InlineTagSlot(
    val markerId: Int,
    val tagName: String,
    val attributesHtml: String,
    val selfClosing: Boolean,
)

data class ContextualHtmlBlock(
    val element: Element?,
    val textNode: TextNode?,
    val serializedText: String,
    val inlineSlots: List<InlineTagSlot>,
)

data class ContextualHtmlPlan(
    val document: Document,
    val blocks: List<ContextualHtmlBlock>,
    val segments: List<String>,
) {
    fun render(translatedByIndex: Map<Int, String>): String {
        blocks.forEachIndexed { idx, block ->
            val translated = translatedByIndex[idx] ?: return@forEachIndexed
            if (block.element != null) {
                val restoredHtml = NovelTranslationFragmentPlanner.restoreInlineTagsToHtml(
                    translatedText = translated,
                    slots = block.inlineSlots,
                )
                block.element.html(restoredHtml)
            } else if (block.textNode != null) {
                val orig = block.textNode.wholeText
                val lead = orig.takeWhile(Char::isWhitespace)
                val trail = orig.drop(lead.length).takeLastWhile(Char::isWhitespace)
                block.textNode.text("$lead${translated.trim()}$trail")
            }
        }
        return document.body().html()
    }
}

object NovelTranslationFragmentPlanner {

    private val HTML_TAG_REGEX = Regex(
        "(?i)<\\s*/?\\s*(p|div|br|span|img|a|b|strong|i|em|u|s|hr|h[1-6]|ul|ol|li|blockquote|" +
            "table|thead|tbody|tr|td|th|section|article|main|figure|figcaption|ruby|rt|rp|sup|sub|pre)\\b[^>]*>",
    )
    private val IMAGE_TOKEN_REGEX = Regex("""\[\[IMG:[^\]]+\]\]""")
    private val NON_TRANSLATABLE_PARENTS = setOf("script", "style", "noscript", "svg", "pre", "code", "rt", "rp")
    private val INLINE_TAGS = setOf(
        "em", "i", "strong", "b", "u", "s", "del", "ins", "span", "a",
        "sup", "sub", "small", "mark", "cite", "q", "abbr", "br",
    )
    private val BLOCK_CONTAINER_TAGS = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote",
        "figcaption", "dt", "dd", "td", "th", "div",
    )

    fun containsHtmlMarkup(text: String): Boolean = HTML_TAG_REGEX.containsMatchIn(text)

    /** Protects structural `[[IMG:...]]` markers verbatim from machine/LLM mutation. */
    fun protectStructuralTokens(text: String): ProtectedStructuralText {
        val tokens = mutableListOf<Pair<String, String>>()
        var counter = 0
        val replaced = IMAGE_TOKEN_REGEX.replace(text) { match ->
            val placeholder = "NOXIMG${counter.toString().padStart(4, '0')}END"
            counter++
            tokens += placeholder to match.value
            placeholder
        }
        return ProtectedStructuralText(preparedText = replaced, tokens = tokens)
    }

    fun restoreStructuralTokens(text: String, tokens: List<Pair<String, String>>): String {
        var out = text
        for ((placeholder, original) in tokens) {
            val idxSuffix = placeholder.removePrefix("NOXIMG").removeSuffix("END")
            val pattern = Regex("""NOXIMG\s*${Regex.escape(idxSuffix)}\s*END""", RegexOption.IGNORE_CASE)
            out = pattern.replace(out) { original }
        }
        return out
    }

    /**
     * Parses HTML safely and collects translatable [TextNode] segments while preserving every
     * DOM element, attribute, link, emphasis, and image in place.
     */
    fun extractHtmlPlan(html: String): HtmlNovelTranslationPlan {
        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings().prettyPrint(false)
        val nodes = mutableListOf<TextNode>()
        val segments = mutableListOf<String>()

        NodeTraversor.traverse(
            object : NodeVisitor {
                override fun head(node: Node, depth: Int) {
                    if (node is TextNode) {
                        val trimmed = node.wholeText.trim()
                        if (trimmed.isNotEmpty() && !hasIgnoredAncestor(node)) {
                            nodes += node
                            segments += trimmed
                        }
                    }
                }

                override fun tail(node: Node, depth: Int) = Unit
            },
            doc.body(),
        )
        return HtmlNovelTranslationPlan(document = doc, textNodes = nodes, segments = segments)
    }

    /**
     * Block-level contextual HTML extractor: keeps whole sentences spanning inline emphasis/link
     * tags (`<em>`, `<strong>`, `<a>`, `<sup>`, etc.) together as a single translatable unit using
     * resilient `NOXT0001S ... NOXT0001E` sentinels, preventing fragmented grammar on inline markup.
     * Falls back cleanly if the document contains unsupported nested block structures.
     */
    fun extractContextualHtmlPlan(html: String): ContextualHtmlPlan? {
        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings().prettyPrint(false)
        val body = doc.body()
        val blocks = mutableListOf<ContextualHtmlBlock>()

        fun containsChildBlockOrForbidden(el: Element): Boolean {
            for (child in el.children()) {
                val t = child.normalName()
                if (t in NON_TRANSLATABLE_PARENTS || t == "img" || t == "hr" || t == "table") return true
                if (t !in INLINE_TAGS) return true
                if (containsChildBlockOrForbidden(child)) return true
            }
            return false
        }

        fun visitNode(node: Node) {
            when (node) {
                is TextNode -> {
                    val text = node.wholeText.trim()
                    if (text.isNotEmpty() && !hasIgnoredAncestor(node)) {
                        blocks += ContextualHtmlBlock(
                            element = null,
                            textNode = node,
                            serializedText = text,
                            inlineSlots = emptyList(),
                        )
                    }
                }
                is Element -> {
                    val tag = node.normalName()
                    if (tag in NON_TRANSLATABLE_PARENTS) return
                    if (tag in BLOCK_CONTAINER_TAGS && !containsChildBlockOrForbidden(node)) {
                        val slots = mutableListOf<InlineTagSlot>()
                        val sb = StringBuilder()
                        fun appendInline(child: Node) {
                            when (child) {
                                is TextNode -> sb.append(child.wholeText)
                                is Element -> {
                                    val inlineTag = child.normalName()
                                    val markerId = slots.size
                                    val attrs = child.attributes().html()
                                    if (inlineTag == "br") {
                                        slots += InlineTagSlot(markerId, inlineTag, attrs, selfClosing = true)
                                        sb.append(" NOXT").append(markerId.toString().padStart(4, '0')).append("B ")
                                    } else {
                                        slots += InlineTagSlot(markerId, inlineTag, attrs, selfClosing = false)
                                        val idPad = markerId.toString().padStart(4, '0')
                                        sb.append("NOXT").append(idPad).append("S ")
                                        child.childNodes().forEach(::appendInline)
                                        sb.append(" NOXT").append(idPad).append("E")
                                    }
                                }
                            }
                        }
                        node.childNodes().forEach(::appendInline)
                        val serialized = sb.toString().trim()
                        if (serialized.isNotEmpty()) {
                            blocks += ContextualHtmlBlock(
                                element = node,
                                textNode = null,
                                serializedText = serialized,
                                inlineSlots = slots,
                            )
                        }
                        return
                    }
                    node.childNodes().forEach(::visitNode)
                }
            }
        }

        body.childNodes().forEach(::visitNode)
        if (blocks.isEmpty()) return null

        return ContextualHtmlPlan(
            document = doc,
            blocks = blocks,
            segments = blocks.map { it.serializedText },
        )
    }

    fun restoreInlineTagsToHtml(translatedText: String, slots: List<InlineTagSlot>): String {
        val escaped = escapeSafeTextPreservingQuotes(translatedText)
        if (slots.isEmpty()) return escaped
        var out = escaped
        for (slot in slots) {
            val idPad = slot.markerId.toString().padStart(4, '0')
            val attrsPart = if (slot.attributesHtml.isBlank()) "" else slot.attributesHtml
            if (slot.selfClosing) {
                val brRegex = Regex("""\s*NOXT\s*${Regex.escape(idPad)}\s*B\s*""", RegexOption.IGNORE_CASE)
                out = brRegex.replace(out) { "<${slot.tagName}$attrsPart>" }
            } else {
                val openRegex = Regex("""NOXT\s*${Regex.escape(idPad)}\s*S\s*""", RegexOption.IGNORE_CASE)
                val closeRegex = Regex("""\s*NOXT\s*${Regex.escape(idPad)}\s*E""", RegexOption.IGNORE_CASE)
                val hasOpen = openRegex.containsMatchIn(out)
                val hasClose = closeRegex.containsMatchIn(out)
                if (hasOpen && hasClose) {
                    out = openRegex.replace(out) { "<${slot.tagName}$attrsPart>" }
                    out = closeRegex.replace(out) { "</${slot.tagName}>" }
                } else {
                    out = openRegex.replace(out, "")
                    out = closeRegex.replace(out, "")
                }
            }
        }
        // Hoist clause punctuation erroneously pushed inside an opening emphasis/span tag ("<em>, não</em>" -> ", <em>não</em>").
        val punctInOpenRegex = Regex("""<(em|strong|i|b|u|span)\b([^>]*)>\s*([,;:])\s*""", RegexOption.IGNORE_CASE)
        out = punctInOpenRegex.replace(out) { m ->
            val tag = m.groupValues[1]
            val attrs = m.groupValues[2]
            val punct = m.groupValues[3]
            "$punct <$tag$attrs>"
        }
        out = out.replace(Regex("""\s+([,;:.!?])"""), "$1")
        out = out.replace(Regex(""" {2,}"""), " ")
        return out.trim()
    }

    private fun escapeSafeTextPreservingQuotes(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Groups consecutive single-part fragments into multi-paragraph contextual batches joined by
     * unambiguous `NOXP0001SEP` markers so translators share pronoun/tense/dialogue context across
     * adjacent paragraphs without extra requests.
     */
    fun contextualGroups(
        fragments: List<NovelTranslationFragment>,
        now: Long,
        maxGroupSize: Int = 4,
        maxGroupChars: Int = 1_800,
    ): List<List<NovelTranslationFragment>> {
        val eligible = fragments.asSequence()
            .filter { !it.isComplete && it.nextAttemptAt <= now }
            .sortedBy { it.id }
            .toList()
        if (eligible.isEmpty()) return emptyList()

        val groups = mutableListOf<List<NovelTranslationFragment>>()
        var cur = mutableListOf<NovelTranslationFragment>()
        var curChars = 0
        fun flush() {
            if (cur.isNotEmpty()) {
                groups += cur
                cur = mutableListOf()
                curChars = 0
            }
        }
        for (frag in eligible) {
            val singleOnly = frag.partCount > 1 ||
                frag.failure?.kind == NovelTranslationFailureKind.TRUNCATED ||
                frag.failure?.kind == NovelTranslationFailureKind.INVALID_RESPONSE ||
                frag.sourceText.contains('\n')
            if (singleOnly) {
                flush()
                groups += listOf(frag)
                continue
            }
            if (cur.size >= maxGroupSize || (cur.isNotEmpty() && curChars + frag.sourceText.length + 24 > maxGroupChars)) {
                flush()
            }
            cur += frag
            curChars += frag.sourceText.length + 16
        }
        flush()
        return groups
    }

    fun formatContextualBatch(items: List<String>): String {
        if (items.size <= 1) return items.firstOrNull().orEmpty()
        return buildString {
            items.forEachIndexed { idx, text ->
                if (idx > 0) {
                    append("\nNOXP").append(idx.toString().padStart(4, '0')).append("SEP\n")
                }
                append(text)
            }
        }
    }

    fun parseContextualBatch(output: String, expectedCount: Int): List<String>? {
        if (expectedCount <= 1) return listOf(output.trim())
        val parts = ArrayList<String>(expectedCount)
        var cursor = 0
        for (idx in 1 until expectedCount) {
            val idPad = idx.toString().padStart(4, '0')
            val sepRegex = Regex("""(?:\r?\n|\s)*NOXP\s*${Regex.escape(idPad)}\s*SEP(?:\r?\n|\s)*""", RegexOption.IGNORE_CASE)
            val match = sepRegex.find(output, startIndex = cursor) ?: return null
            val piece = output.substring(cursor, match.range.first).trim()
            if (piece.isEmpty()) return null
            parts += piece
            cursor = match.range.last + 1
        }
        val tail = output.substring(cursor).trim()
        if (tail.isEmpty()) return null
        parts += tail
        return if (parts.size == expectedCount) parts else null
    }

    private fun hasIgnoredAncestor(node: Node): Boolean {
        var cur: Node? = node.parent()
        while (cur != null) {
            if (cur is Element && cur.tagName().lowercase() in NON_TRANSLATABLE_PARENTS) {
                return true
            }
            cur = cur.parent()
        }
        return false
    }

    fun plan(segments: List<String>, maxFragmentChars: Int = 2_000): List<NovelTranslationFragment> {
        require(maxFragmentChars in 32..16_384)
        val result = mutableListOf<NovelTranslationFragment>()
        segments.forEachIndexed { sourceIndex, text ->
            require(text.isNotBlank()) { "Source block is empty" }
            val parts = split(text, maxFragmentChars)
            parts.forEachIndexed { partIndex, part ->
                result += NovelTranslationFragment(
                    id = result.size,
                    sourceIndex = sourceIndex,
                    partIndex = partIndex,
                    partCount = parts.size,
                    sourceText = part,
                    separatorAfter = if (partIndex < parts.lastIndex) part.takeLastWhile(Char::isWhitespace) else "",
                )
            }
        }
        return result
    }

    fun batches(
        fragments: List<NovelTranslationFragment>,
        now: Long,
        maxFragments: Int,
        maxRequestChars: Int,
    ): List<List<NovelTranslationFragment>> {
        require(maxFragments > 0 && maxRequestChars > 0)
        val result = mutableListOf<List<NovelTranslationFragment>>()
        var current = mutableListOf<NovelTranslationFragment>()
        var chars = 0
        fun flush() {
            if (current.isNotEmpty()) result += current
            current = mutableListOf()
            chars = 0
        }
        fragments.asSequence()
            .filter { !it.isComplete && it.nextAttemptAt <= now }
            .sortedBy { it.id }
            .forEach { fragment ->
                val granular = fragment.failure?.kind == NovelTranslationFailureKind.TRUNCATED ||
                    fragment.failure?.kind == NovelTranslationFailureKind.INVALID_RESPONSE
                if (granular) flush()
                if (current.size >= maxFragments ||
                    (current.isNotEmpty() && chars + fragment.sourceText.length > maxRequestChars)
                ) {
                    flush()
                }
                current += fragment
                chars += fragment.sourceText.length
                if (granular) flush()
            }
        flush()
        return result
    }

    /** Only whole, validated source blocks can be assembled; partial blocks remain untranslated. */
    fun assemble(fragments: List<NovelTranslationFragment>): Map<Int, String> =
        fragments.groupBy { it.sourceIndex }.mapNotNull { (index, parts) ->
            val ordered = parts.sortedBy { it.partIndex }
            val count = ordered.first().partCount
            if (ordered.size != count ||
                ordered.map { it.partIndex } != (0 until count).toList() ||
                ordered.any { !it.isComplete || it.partCount != count }
            ) {
                null
            } else {
                index to ordered.joinToString("") { it.translatedText!!.trim() + it.separatorAfter }
            }
        }.toMap()

    fun progress(fragments: List<NovelTranslationFragment>): Int {
        val total = fragments.sumOf { it.sourceText.length.toLong() }
        if (total <= 0L) return 0
        val complete = fragments.filter { it.isComplete }.sumOf { it.sourceText.length.toLong() }
        return ((complete * 100L) / total).toInt().coerceIn(0, 99)
    }

    fun sourceFingerprint(segments: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteBuffer.allocate(4).putInt(segments.size).array())
        segments.forEach { text ->
            val bytes = text.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sourceSegments(fragments: List<NovelTranslationFragment>): List<String> =
        fragments.groupBy { it.sourceIndex }.toSortedMap().map { (_, parts) ->
            parts.sortedBy { it.partIndex }.joinToString("") { it.sourceText }
        }

    private fun split(text: String, limit: Int): List<String> {
        val parts = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + limit, text.length)
            if (end < text.length) {
                if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
                var boundary = end
                while (boundary > start + limit / 2 && !text[boundary - 1].isWhitespace()) boundary--
                if (boundary > start + limit / 2) end = boundary
            }
            parts += text.substring(start, end)
            start = end
        }
        return parts
    }
}
