package eu.kanade.translation.memory

import android.app.Application
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
 * One name or recurring term learned automatically for a manga (from LLM `__terms__` or AniList).
 * Kept strictly separated per manga + language pair so terms never bleed across series.
 */
@Serializable
data class LearnedGlossaryTerm(
    val src: String,
    val dst: String,
    val origin: String = ORIGIN_LLM,
) {
    companion object {
        const val ORIGIN_LLM = "llm"
        const val ORIGIN_ANILIST = "anilist"
    }
}

@Serializable
internal data class LearnedGlossaryFile(
    val mangaTitle: String = "",
    val sourceLanguage: String = "",
    val targetLanguage: String = "",
    val terms: List<LearnedGlossaryTerm> = emptyList(),
    val aniListAttemptAtMs: Long = 0L,
    val aniListSucceeded: Boolean = false,
    val aniListNetworkFailure: Boolean = false,
)

/** Pure rules of the learned glossary (sanitizing, first-seen-wins merge, cap, prompt relevance). */
internal object LearnedGlossary {
    const val MAX_TERMS_PER_MANGA = 300
    const val MAX_NEW_TERMS_PER_RESPONSE = 20
    const val MAX_PROMPT_TERMS = 60
    private const val MAX_SRC_LENGTH = 40
    private const val MAX_DST_LENGTH = 60

    private val FURIGANA_REGEX = Regex("""[(（][\u3040-\u30FF]+[)）]""")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val WORD_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val SRC_HONORIFIC_SUFFIXES = listOf("さん", "くん", "ちゃん", "さま", "様", "先輩", "殿", "せんぱい")
    private val DST_HONORIFIC_REGEX = Regex("""(?i)-(san|kun|chan|sama|senpai|sensei|dono|shi)$""")
    private val QUOTES = charArrayOf('"', '\'', '“', '”', '「', '」', '『', '』', '«', '»')

    fun sanitize(term: LearnedGlossaryTerm): LearnedGlossaryTerm? {
        var src = cleanText(term.src.replace(FURIGANA_REGEX, ""))
        var dst = cleanText(term.dst)
        if (src.isEmpty() || dst.isEmpty()) return null

        SRC_HONORIFIC_SUFFIXES.firstOrNull { src.endsWith(it) && src.length - it.length >= 2 }?.let {
            src = src.removeSuffix(it).trim()
        }
        dst = dst.replace(DST_HONORIFIC_REGEX, "").trim()

        if (src.isEmpty() || dst.isEmpty()) return null
        if (src.length > MAX_SRC_LENGTH || dst.length > MAX_DST_LENGTH) return null
        if (src.contains('\n') || dst.contains('\n')) return null
        if (src.contains("NOXTERM", ignoreCase = true) || dst.contains("NOXTERM", ignoreCase = true)) return null
        if (src.none(Char::isLetter) || dst.none(Char::isLetter)) return null
        if (src.all { !it.isLetter() || it.code < 0x0250 } && src.none(Char::isUpperCase)) return null
        if (term.origin == "chapter_name" && isPollutedEnglishCommonPhrase(src)) return null
        return term.copy(src = src, dst = dst)
    }

    internal fun isPollutedEnglishCommonPhrase(raw: String): Boolean {
        val tokens = WORD_SPLIT_REGEX.split(cleanText(raw).lowercase()).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        val commonEnglishTokens = setOf(
            "he", "she", "it", "you", "we", "they", "me", "him", "her", "us", "them", "i",
            "my", "your", "his", "its", "our", "their", "this", "that", "these", "those",
            "get", "gets", "got", "getting", "seem", "seems", "seemed", "die", "dies", "died",
            "go", "goes", "going", "gone", "due", "have", "has", "had", "do", "does", "did",
            "be", "is", "are", "was", "were", "been", "being", "will", "would", "can", "could",
            "miss", "mr", "mrs", "ms", "hunter", "association", "support", "general", "affairs",
            "division", "department", "team", "staff", "member", "male", "female", "injury",
        )
        return tokens.all { it in commonEnglishTokens } ||
            (tokens.size >= 2 && tokens.first() in setOf("he", "she", "it", "you", "we", "they") &&
                tokens.any { it in commonEnglishTokens })
    }

    fun key(source: String): String = cleanText(source).lowercase()

    fun merge(
        existing: List<LearnedGlossaryTerm>,
        incoming: List<LearnedGlossaryTerm>,
        userSourceKeys: Set<String> = emptySet(),
        cap: Int = MAX_TERMS_PER_MANGA,
        maxNew: Int = Int.MAX_VALUE,
    ): List<LearnedGlossaryTerm> {
        if (incoming.isEmpty() || existing.size >= cap) return existing
        val seen = existing.mapTo(HashSet()) { key(it.src) }
        val result = existing.toMutableList()
        var added = 0
        for (raw in incoming) {
            if (result.size >= cap || added >= maxNew) break
            val term = sanitize(raw) ?: continue
            val termKey = key(term.src)
            if (termKey in userSourceKeys || !seen.add(termKey)) continue
            result += term
            added++
        }
        return result
    }

    fun relevant(
        terms: List<LearnedGlossaryTerm>,
        text: String?,
        userSourceKeys: Set<String> = emptySet(),
        limit: Int = MAX_PROMPT_TERMS,
    ): List<LearnedGlossaryTerm> {
        val candidates = terms.asSequence().filter { key(it.src) !in userSourceKeys }
        if (text == null) return candidates.take(limit).toList()
        if (text.isBlank()) return emptyList()
        val compactText = text.replace(WHITESPACE_REGEX, "")
        return candidates.filter { isRelevant(it.src, text, compactText) }.take(limit).toList()
    }

    private fun isRelevant(source: String, text: String, compactText: String): Boolean {
        val clean = source.trim()
        if (clean.isEmpty()) return false
        if (text.contains(clean, ignoreCase = true)) return true
        val compact = clean.replace(WHITESPACE_REGEX, "")
        if (compact.length >= 2 && compactText.contains(compact, ignoreCase = true)) return true
        return WORD_SPLIT_REGEX.split(clean).any { token ->
            val minLength = if (token.any(::isCjkOrKana)) 2 else 3
            token.length >= minLength && text.contains(token, ignoreCase = true)
        }
    }

    internal fun isCjkOrKana(ch: Char): Boolean = ch in '\u3040'..'\u30FF' || ch in '\u3400'..'\u4DBF' ||
        ch in '\u4E00'..'\u9FFF' || ch in '\uF900'..'\uFAFF' || ch in '\uAC00'..'\uD7AF' ||
        ch in '\u1100'..'\u11FF'

    private fun cleanText(text: String): String = text
        .replace(WHITESPACE_REGEX, " ")
        .trim()
        .trim(*QUOTES)
        .trim()
}

/**
 * Per-manga and per-language-pair store of [LearnedGlossaryTerm]s under `files/translation_learned_glossary/`.
 * Supports review, per-entry deletion/invalidation, and clearing so bad learned terms never pollute a library.
 */
internal object LearnedGlossaryStore {
    private const val DIRECTORY_NAME = "translation_learned_glossary"
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val cache = ConcurrentHashMap<String, LearnedGlossaryFile>()
    private val lock = Any()

    @Volatile
    internal var directoryOverride: File? = null

    private fun directory(): File? = directoryOverride ?: runCatching {
        File(Injekt.get<Application>().filesDir, DIRECTORY_NAME)
    }.getOrNull()

    internal fun scopeKey(mangaTitle: String, sourceLanguage: String, targetLanguage: String): String? {
        val mangaKey = TranslationMemory.normalizeMangaKey(mangaTitle)
        if (mangaKey.isEmpty()) return null
        return sha256("$mangaKey|$sourceLanguage|$targetLanguage")
    }

    fun terms(
        mangaTitle: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): List<LearnedGlossaryTerm> = runCatching {
        load(mangaTitle, fromLang.code, toLang.code)?.terms.orEmpty()
    }.getOrDefault(emptyList())

    fun learn(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        incoming: List<LearnedGlossaryTerm>,
        maxNew: Int = LearnedGlossary.MAX_NEW_TERMS_PER_RESPONSE,
    ) {
        if (incoming.isEmpty()) return
        runCatching {
            val userKeys = userSourceKeys(context)
            update(context.mangaTitle, fromLang.code, toLang.code) { file ->
                val merged = LearnedGlossary.merge(file.terms, incoming, userKeys, maxNew = maxNew)
                if (merged.size == file.terms.size) file else file.copy(terms = merged)
            }
        }
    }

    fun removeTerm(
        mangaTitle: String,
        sourceLanguage: String,
        targetLanguage: String,
        termSource: String,
    ): Boolean {
        val targetKey = LearnedGlossary.key(termSource)
        if (targetKey.isEmpty()) return false
        var removed = false
        update(mangaTitle, sourceLanguage, targetLanguage) { file ->
            val filtered = file.terms.filterNot { LearnedGlossary.key(it.src) == targetKey }
            if (filtered.size != file.terms.size) {
                removed = true
                file.copy(terms = filtered)
            } else {
                file
            }
        }
        return removed
    }

    fun clearManga(mangaTitle: String, sourceLanguage: String, targetLanguage: String): Boolean {
        val key = scopeKey(mangaTitle, sourceLanguage, targetLanguage) ?: return false
        val dir = directory() ?: return false
        return synchronized(lock) {
            cache.remove(key)
            File(dir, "$key.json").let { !it.exists() || it.delete() }
        }
    }

    fun clearAll(): Int {
        val dir = directory() ?: return 0
        return synchronized(lock) {
            cache.clear()
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            files.count { it.delete() }
        }
    }

    fun listAllFiles(): List<LearnedGlossaryFile> {
        val dir = directory() ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        return synchronized(lock) {
            dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                .orEmpty()
                .mapNotNull { file ->
                    val key = file.name.removeSuffix(".json")
                    loadLocked(key, dir)
                }
                .filter { it.terms.isNotEmpty() }
                .sortedBy { it.mangaTitle.lowercase() }
        }
    }

    internal fun state(mangaTitle: String, sourceLanguage: String, targetLanguage: String): LearnedGlossaryFile? =
        runCatching { load(mangaTitle, sourceLanguage, targetLanguage) }.getOrNull()

    internal fun update(
        mangaTitle: String,
        sourceLanguage: String,
        targetLanguage: String,
        mutation: (LearnedGlossaryFile) -> LearnedGlossaryFile,
    ) {
        val key = scopeKey(mangaTitle, sourceLanguage, targetLanguage) ?: return
        val dir = directory() ?: return
        synchronized(lock) {
            val current = loadLocked(key, dir) ?: LearnedGlossaryFile(
                mangaTitle = mangaTitle.trim(),
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
            )
            val next = mutation(current)
            if (next == current) return
            cache[key] = next
            write(File(dir, "$key.json"), next)
        }
    }

    private fun load(mangaTitle: String, sourceLanguage: String, targetLanguage: String): LearnedGlossaryFile? {
        val key = scopeKey(mangaTitle, sourceLanguage, targetLanguage) ?: return null
        cache[key]?.let { return it }
        val dir = directory() ?: return null
        return synchronized(lock) { loadLocked(key, dir) }
    }

    private fun loadLocked(key: String, dir: File): LearnedGlossaryFile? {
        cache[key]?.let { return it }
        val file = File(dir, "$key.json")
        if (!file.isFile) return null
        val decoded = runCatching { json.decodeFromString(LearnedGlossaryFile.serializer(), file.readText()) }
            .getOrNull() ?: return null
        val filteredTerms = decoded.terms.filterNot {
            it.origin == "chapter_name" && LearnedGlossary.isPollutedEnglishCommonPhrase(it.src)
        }
        val cleaned = if (filteredTerms.size != decoded.terms.size) {
            decoded.copy(terms = filteredTerms).also { write(file, it) }
        } else {
            decoded
        }
        cache[key] = cleaned
        return cleaned
    }

    private fun write(file: File, content: LearnedGlossaryFile) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(LearnedGlossaryFile.serializer(), content))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
    }

    fun userSourceKeys(context: ComicTranslationContext): Set<String> = runCatching {
        TranslationMemory.glossaryEntries(context).mapTo(HashSet()) { LearnedGlossary.key(it.source) }
    }.getOrDefault(emptySet())

    internal fun clearCacheForTests() = cache.clear()

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { byte -> "%02x".format(byte) }
}
