package eu.kanade.translation.translator

import eu.kanade.translation.memory.LearnedGlossaryStore
import eu.kanade.translation.memory.LearnedGlossaryTerm
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import org.json.JSONArray
import org.json.JSONObject

internal fun normalizeOcrText(text: String): String {
    return normalizeTranslationText(text)
}

private val hyphenLineBreakRegex = Regex("""(\p{L})-\s*\r?\n\s*(\p{L})""")
private val multiWhitespaceRegex = Regex("""\s+""")
private val splitCapSuffixRegex = Regex("""\b([A-Z]{2,}) ([SD])\b""")

/**
 * Flattens intra-balloon wrapped line breaks into natural complete sentences right before
 * invoking machine translation providers, avoiding chopped line-by-line word order errors
 * (e.g. `"NOW'S\nNOT THE\nTIME!"` -> `"NOW'S NOT THE TIME!"`).
 */
internal fun flattenBalloonLinesForMt(text: String, isLatin: Boolean): String {
    if (text.isBlank()) return text
    var cleaned = text
    cleaned = hyphenLineBreakRegex.replace(cleaned, "$1$2")
    cleaned = cleaned.replace('\r', ' ').replace('\n', ' ')
    cleaned = multiWhitespaceRegex.replace(cleaned, " ").trim()
    if (isLatin) {
        cleaned = splitCapSuffixRegex.replace(cleaned, "$1$2")
    }
    return cleaned
}

internal fun TextTranslatorLanguage.translationApiCode(): String = when (this) {
    TextTranslatorLanguage.PORTUGUESE -> "pt-BR"
    TextTranslatorLanguage.CHINESESIM -> "zh-CN"
    TextTranslatorLanguage.CHINESETRAD -> "zh-TW"
    TextTranslatorLanguage.HEBREW -> "he"
    TextTranslatorLanguage.TAGALOG -> "tl"
    TextTranslatorLanguage.NORWEGIAN -> "no"
    else -> googleTranslateCode()
}

internal fun buildComicInputJson(
    pages: Map<String, PageTranslation>,
    textForBlock: (TranslationBlock) -> String = { normalizeOcrText(it.text) },
): String {
    return buildJsonObject {
        pages.forEach { (fileName, page) ->
            putJsonArray(fileName) {
                page.blocks.forEach { block -> add(textForBlock(block)) }
            }
        }
    }.toString()
}

internal fun chunkPages(
    pages: Map<String, PageTranslation>,
    maxPages: Int = 8,
    maxBlocks: Int = 30,
): List<Map<String, PageTranslation>> {
    val chunks = mutableListOf<Map<String, PageTranslation>>()
    var currentChunk = mutableMapOf<String, PageTranslation>()
    var currentBlocks = 0

    for ((key, page) in pages) {
        val pageBlocks = page.blocks.size
        if (currentChunk.isNotEmpty() && (currentChunk.size >= maxPages || currentBlocks + pageBlocks > maxBlocks)) {
            chunks.add(currentChunk)
            currentChunk = mutableMapOf()
            currentBlocks = 0
        }
        currentChunk[key] = page
        currentBlocks += pageBlocks
    }
    if (currentChunk.isNotEmpty()) {
        chunks.add(currentChunk)
    }
    return chunks
}

internal fun buildComicTranslationPrompt(
    fromLang: TextRecognizerLanguage,
    toLang: TextTranslatorLanguage,
): String {
    val targetLanguage = if (toLang == TextTranslatorLanguage.PORTUGUESE) {
        "Brazilian Portuguese (pt-BR)"
    } else {
        toLang.label
    }
    val brazilianPortugueseRules = if (toLang == TextTranslatorLanguage.PORTUGUESE) {
        """
        Brazilian Portuguese requirements (CRITICAL FOR COMIC BUBBLE FIT):
        - Write exclusively in natural, modern, colloquial Brazilian Portuguese (pt-BR).
        - AVOID VERBOSE OR FORMAL PHRASING: Portuguese text naturally tends to be longer than English. You MUST actively condense sentences so the text fits comfortably inside small comic speech bubbles.
        - Use natural spoken Brazilian contractions and idioms (e.g., use 'tá', 'tô', 'pra', 'pro', 'ce', 'né', 'num', 'numa', 'dali', 'daqui' in casual dialogue).
        - NEVER use European Portuguese grammar, vocabulary, or syntax (no 'está a fazer', 'rapariga', 'miúdo', 'ecrã', etc.).
        - Use direct, expressive, informal Brazilian comic phrasing (gírias e expressões naturais de quadrinhos e mangás brasileiros, ex: 'beleza', 'cara', 'droga', 'valeu', 'bora').
        - Prefer shorter synonyms and punchy, direct sentence structures over literal, wordy translations.
        - Keep proper names unchanged and adapt kinship terms and honorifics naturally (ex: 'hyung/senpai' -> contexto natural ou nome, 'irmão', 'chefe', etc.).
        - Dialogue length constraint: Keep translated text length as close as possible to the visual weight of the source. If a phrase is too long, rephrase into a shorter, punchier Brazilian equivalent that fits inside the bubble.
        """.trimIndent()
    } else {
        ""
    }

    return """
        You are a professional translator and dialogue editor for manga, manhwa, and manhua.

        The source OCR language is ${fromLang.label}. Translate the chapter to $targetLanguage.
        The input is a JSON object. Keys are page filenames in reading order; each value is an array of text regions in visual reading order.

        Context and editing rules:
        - Read the entire sequential chapter before deciding ambiguous wording.
        - Use nearby regions and adjacent pages to infer speaker, gender, relationship, tone, pronouns, and implied subjects.
        - Treat line breaks inside an OCR region as visual wrapping, not separate sentences.
        - In webtoons/manhwa, when a single sentence is split vertically across consecutive strip images or bubbles, translate each region in flow so the sequence reads continuously without merging array items.
        - Keep RPG/system notifications, status windows, skills, and quests (e.g., [Status], [Skill], Level Up) in crisp, idiomatic game-UI style.
        - Silently repair only obvious OCR mistakes when the surrounding context makes the intended text clear.
        - A word split with a hyphen across OCR lines ("PROMIS- ING", "every- one") is one word.
        - Japanese OCR text may carry the printed furigana reading in parentheses right after kanji, e.g. 宇宙(そら) or 大丈夫(だいじょうぶ): use it to read names correctly, never output the reading itself.
        - Sighs, groans, gasps, yawns and drawn-out interjections ("Haaa...", "Ugh", "Yawn...") are dialogue too: translate with natural target-language interjections of similar length and punctuation.
        - Produce fluent comic dialogue that sounds written by a human editor, never a literal sequence of dictionary substitutions.
        - Preserve meaning, emotion, politeness level, jokes, names, honorifics, and recurring terminology consistently.
        - Do not invent information that is absent from the source.
        - Be highly concise. Prefer shorter words and direct phrasing so the translated text fits comfortably inside small comic speech bubbles on the first pass.

        $brazilianPortugueseRules

        Output rules:
        - Return only one valid JSON object, without Markdown or explanations.
        - Preserve every input key, array order, and array length exactly. The only optional extra key allowed is "$LEARNED_TERMS_KEY".
        - NEVER merge two adjacent array items into one string or skip an item; each input index i MUST map 1-to-1 to output index i.
        - Every output item must be a string containing only its final translation.
        - Preserve any placeholder token matching NOXTERM0000ZXQ verbatim in its translated position without altering, splitting, or removing it.
        - Never translate watermarks, credits, chapter notes, scanlation group names, or site links; keep that element's slot as "" inside the JSON array (e.g., {"001.jpg": [""]}). NEVER output bare "" or {} instead of a JSON object containing every input key.
        - Terminology memory (optional): you may add "$LEARNED_TERMS_KEY": [{"src": "...", "dst": "..."}] for new proper nouns or series-specific terms in this input not already listed in the glossary (at most 15 entries; omit if nothing new).
    """.trimIndent()
}

internal const val LEARNED_TERMS_KEY = "__terms__"

internal fun buildComicTranslationRequest(
    context: ComicTranslationContext,
    inputJson: String,
    relevantText: String? = inputJson,
    fromLang: TextRecognizerLanguage? = null,
    toLang: TextTranslatorLanguage? = null,
): String {
    val learnedTerms = if (fromLang != null && toLang != null) {
        LearnedGlossaryStore.terms(context.mangaTitle, fromLang, toLang)
    } else {
        emptyList()
    }
    val glossary = TranslationGlossary.instructions(context, relevantText, learnedTerms)
    return formatComicTranslationRequest(
        context = context,
        inputJson = inputJson,
        glossary = glossary,
    )
}

internal fun formatComicTranslationRequest(
    context: ComicTranslationContext,
    inputJson: String,
    glossary: String = "",
): String {
    // Omit series title & chapter name from LLM prompt payloads so +18/gore titles never trigger
    // unnecessary content-moderation refusals; title context stays strictly local (glossary & cache).
    val workContext = ""

    return buildString {
        if (workContext.isNotBlank()) {
            appendLine(workContext)
        }
        if (glossary.isNotBlank()) {
            appendLine()
            appendLine(glossary)
            appendLine()
        }
        if (context.previousLines.isNotEmpty()) {
            appendLine("Previous lines of this chapter, already translated (context only; do NOT output these):")
            context.previousLines.forEach { (original, translated) ->
                append("- ").append(JSONObject.quote(original)).append(" => ").appendLine(JSONObject.quote(translated))
            }
            appendLine()
        }
        appendLine("Translate the following sequential chapter JSON:")
        append(inputJson)
    }
}

internal data class ComicTranslationResponse(
    val pages: JSONObject,
    val terms: List<LearnedGlossaryTerm>,
)

internal fun parseComicTranslationResponse(response: String): JSONObject =
    parseComicTranslationResponseWithTerms(response).pages

internal fun parseComicTranslationResponseWithTerms(response: String): ComicTranslationResponse {
    val pages = parseComicTranslationJson(response)
    val terms = if (pages.has(LEARNED_TERMS_KEY)) {
        extractLearnedTerms(pages.opt(LEARNED_TERMS_KEY))
    } else {
        extractLearnedTermsFromRaw(response)
    }
    pages.remove(LEARNED_TERMS_KEY)
    return ComicTranslationResponse(pages, terms)
}

internal fun extractLearnedTerms(value: Any?): List<LearnedGlossaryTerm> {
    val result = mutableListOf<LearnedGlossaryTerm>()
    when (value) {
        is JSONArray -> {
            for (index in 0 until value.length()) {
                val item = value.optJSONObject(index) ?: continue
                val src = item.optString("src", "").trim()
                val dst = item.optString("dst", "").trim()
                if (src.isNotEmpty() && dst.isNotEmpty()) result += LearnedGlossaryTerm(src, dst)
            }
        }
        is JSONObject -> {
            value.keys().forEach { key ->
                val dst = value.optString(key, "").trim()
                if (key.isNotBlank() && dst.isNotEmpty()) result += LearnedGlossaryTerm(key.trim(), dst)
            }
        }
    }
    return result
}

private val LEARNED_TERM_OBJECT_REGEX = Regex(
    """\{\s*"src"\s*:\s*"((?:[^"\\]|\\.)*)"\s*,\s*"dst"\s*:\s*"((?:[^"\\]|\\.)*)"\s*\}""",
)

internal fun extractLearnedTermsFromRaw(raw: String): List<LearnedGlossaryTerm> {
    val keyIndex = raw.indexOf("\"$LEARNED_TERMS_KEY\"")
    if (keyIndex < 0) return emptyList()
    return LEARNED_TERM_OBJECT_REGEX.findAll(raw, keyIndex).mapNotNull { match ->
        val src = decodeJsonStringOrNull(match.groupValues[1])?.trim().orEmpty()
        val dst = decodeJsonStringOrNull(match.groupValues[2])?.trim().orEmpty()
        if (src.isEmpty() || dst.isEmpty()) null else LearnedGlossaryTerm(src, dst)
    }.toList()
}

private fun decodeJsonStringOrNull(escaped: String): String? =
    runCatching { JSONObject("""{"v":"$escaped"}""").getString("v") }.getOrNull()

internal fun learnComicTerms(
    context: ComicTranslationContext,
    fromLang: TextRecognizerLanguage,
    toLang: TextTranslatorLanguage,
    terms: List<LearnedGlossaryTerm>,
) {
    if (terms.isEmpty() || context.mangaTitle.isBlank()) return
    runCatching { LearnedGlossaryStore.learn(context, fromLang, toLang, terms) }
}

private fun parseComicTranslationJson(response: String): JSONObject {
    val clean = response.trim()
        .removePrefix("```json")
        .removePrefix("```JSON")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()

    val firstBrace = clean.indexOf('{')
    val lastBrace = clean.lastIndexOf('}')

    if (firstBrace >= 0 && lastBrace > firstBrace) {
        val candidate = clean.substring(firstBrace, lastBrace + 1)
        val directResult = runCatching { JSONObject(candidate) }.getOrNull()
        if (directResult != null) return directResult
    }

    // Fallback: Salvage valid pages from truncated or malformed LLM JSON stream
    return repairTruncatedComicTranslationJson(clean)
}

internal fun repairTruncatedComicTranslationJson(raw: String): JSONObject {
    val recovered = JSONObject()
    val pageEntryRegex = Regex(""""([^"\\]*(?:\\.[^"\\]*)*)"\s*:\s*\[([^\]]*)(\]|\z)""", RegexOption.DOT_MATCHES_ALL)
    val stringElementRegex = Regex(""""([^"\\]*(?:\\.[^"\\]*)*)"""")

    for (match in pageEntryRegex.findAll(raw)) {
        val rawPageKey = match.groupValues[1]
        if (rawPageKey == LEARNED_TERMS_KEY) continue
        val arrayContent = match.groupValues[2]

        val elements = stringElementRegex.findAll(arrayContent).map { strMatch ->
            try {
                // Decode JSON string escaping safely
                JSONObject("""{"v":"${strMatch.groupValues[1]}"}""").getString("v")
            } catch (_: Exception) {
                strMatch.groupValues[1]
            }
        }.toList()

        if (elements.isNotEmpty()) {
            val jsonArray = org.json.JSONArray()
            elements.forEach { jsonArray.put(it) }
            recovered.put(rawPageKey, jsonArray)
        }
    }

    require(recovered.length() > 0) { "Translation response does not contain recoverable JSON: ${raw.take(120)}" }
    return recovered
}

/**
 * Prevents silent dialogue index-shifting when an LLM merges two items of a page array into one.
 * Truncation at the very end of a stream still salvages its prefix; mid-response count mismatches
 * are left empty so [ReliableTextTranslator] cleanly retries that page without poisoning [eu.kanade.translation.memory.TranslationCache].
 */
internal fun extractAlignedPageTranslations(
    resJson: JSONObject,
    pageKey: String,
    expectedCount: Int,
    hasSubsequentReturnedPages: Boolean,
): List<String> {
    if (expectedCount <= 0) return emptyList()
    val arr = resJson.optJSONArray(pageKey) ?: return List(expectedCount) { "" }
    val actual = arr.length()
    if (actual == expectedCount) {
        return List(expectedCount) { idx ->
            val raw = arr.optString(idx, "")
            if (raw == "NULL") "" else raw
        }
    }
    if (!hasSubsequentReturnedPages && actual in 1 until expectedCount) {
        return List(expectedCount) { idx ->
            if (idx < actual) {
                val raw = arr.optString(idx, "")
                if (raw == "NULL") "" else raw
            } else {
                ""
            }
        }
    }
    return List(expectedCount) { "" }
}
