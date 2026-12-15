package eu.kanade.tachiyomi.data.track.anilist

import eu.kanade.tachiyomi.data.track.model.TrackSearch
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class AnilistSearchProfile(
    val primaryTitle: String,
    val aliases: List<String>,
    val prioritizedQueries: List<String>,
    val anilistId: Long? = null,
) {
    val allLocalTitles: List<String>
        get() = (listOf(primaryTitle) + aliases).map { it.trim() }.filter { it.isNotBlank() }.distinct()
}

internal data class AnilistSmartSearchResult(
    val results: List<TrackSearch>,
    val preselected: TrackSearch?,
    val effectiveQuery: String,
)

/**
 * Smart AniList tracker search utility inspired by Project Nox web PR #366:
 * - Extracts alternative titles (EN/Romaji/Native) and explicit AniList IDs from description/notes/title
 * - Prioritizes English, Romaji, and native CJK queries over localized PT-BR/ES titles
 * - Stops early once a strong candidate match is found
 * - Ranks candidates across all extracted aliases without blocking on Manga/Manhwa/Manhua format differences
 * - Returns a pre-selected best candidate while leaving manual confirmation mandatory
 */
internal object AnilistSmartSearch {

    private const val MAX_AUTO_QUERIES = 3
    private const val STRONG_MATCH_SCORE = 0.82
    private const val PRESELECT_MIN_SCORE = 0.50

    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val ANILIST_URL_ID_REGEX = Regex("""anilist\.co/(?:manga|anime)/(\d+)""", RegexOption.IGNORE_CASE)
    private val ANILIST_META_ID_REGEX = Regex(
        """(?:anilist[_\s-]*id|id[_\s-]*anilist)\s*[:=#]\s*(\d+)""",
        RegexOption.IGNORE_CASE,
    )
    private val LANG_PREFIX_REGEX = Regex(
        """^(?:en|eng|english|jp|jpn|japanese|kr|kor|korean|cn|chi|chinese|romaji|native|original|pt|pt-br|portuguese|es|spa|spanish|alt|synonym|alias)\s*[:\-–]\s*""",
        RegexOption.IGNORE_CASE,
    )
    private val BULLET_PREFIX_REGEX = Regex("""^[\s*\-•·–—+>0-9.)\]]+\s*""")
    private val NOISE_PARENS_REGEX = Regex(
        """[\[(](?:official|colored?|full color|scan|raw|pt-?br|en|es|sub|dub|webtoon|manhwa|manhua|manga|novel|uncensored|remake)[\])]""",
        RegexOption.IGNORE_CASE,
    )
    private val ALIAS_HEADER_REGEX = Regex(
        """^(?:t[ií]tulos?\s+alternativos?|nomes?\s+alternativos?|outros?\s+t[ií]tulos?|outros?\s+nomes?|t[ií]tulo\s+original|t[ií]tulo\s+em\s+ingl[eê]s|sin[oô]nimos?|tamb[eé]m\s+conhecido\s+como|conhecido\s+como|alternative\s+titles?|alt\.?\s*titles?|alternative\s+names?|other\s+names?|other\s+titles?|original\s+titles?|native\s+titles?|english\s+titles?|romaji|synonyms?|also\s+known\s+as|aka)\s*[:：\-–]?\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val STOP_HEADER_REGEX = Regex(
        """^(?:sinopse|descri[cç][aã]o|g[eê]neros?|categorias?|autores?|artistas?|status|situa[cç][aã]o|cap[ií]tulos?|ano|lan[cç]amento|tipo|formato|synopsis|description|summary|genres?|tags?|authors?|artists?|chapters?|type|format|year|status)\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )
    private val PT_ES_DIACRITICS_REGEX = Regex("""[áàâãéêíóôõúüçñÁÀÂÃÉÊÍÓÔÕÚÜÇÑ]""")
    private val PT_ES_WORD_REGEX = Regex(
        """\b(?:o|a|os|as|um|uma|uns|umas|do|da|dos|das|de|na|nas|em|para|com|sem|meu|minha|seu|sua|reencarna[cç][aã]o|vil[aã]|cavaleiro|imperatriz|princesa|mago|deus|deusa|rei|rainha|mundo|espada|n[ií]vel|sistema|hist[oó]ria|el|la|los|las|del|con)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ROMAJI_CUES_REGEX = Regex(
        """\b(?:no|wa|ga|wo|ni|ka|to|mo|akuyaku|reijou|tensei|maou|isekai|ouji|koushaku|shingeki|kimetsu|kanojo|ore|watashi|sensei|san|sama|kun|chan)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val GENERIC_INVALID_TITLES = setOf("n/a", "na", "none", "unknown", "desconhecido", "sem titulo", "-")

    fun extractSearchProfile(
        title: String,
        description: String? = null,
        url: String? = null,
        notes: String? = null,
        maxQueries: Int = MAX_AUTO_QUERIES,
    ): AnilistSearchProfile {
        val cleanMain = cleanTitleCandidate(title).ifBlank { title.trim() }
        val explicitId = extractAnilistId(url, notes, description)
        val rawAliases = LinkedHashSet<String>()

        extractInlineTitleVariants(title).forEach { rawAliases += it }
        extractAliasesFromText(notes).forEach { rawAliases += it }
        extractAliasesFromText(description).forEach { rawAliases += it }

        val mainFolded = normalizeForComparison(cleanMain)
        val cleanedAliases = rawAliases
            .map(::cleanTitleCandidate)
            .filter { isValidCandidate(it) && normalizeForComparison(it) != mainFolded }
            .distinctBy(::normalizeForComparison)

        val prioritized = buildPrioritizedQueries(
            primaryTitle = cleanMain,
            aliases = cleanedAliases,
            maxQueries = maxQueries,
        )
        return AnilistSearchProfile(
            primaryTitle = cleanMain,
            aliases = cleanedAliases,
            prioritizedQueries = prioritized,
            anilistId = explicitId,
        )
    }

    internal fun buildPrioritizedQueries(
        primaryTitle: String,
        aliases: List<String>,
        maxQueries: Int = MAX_AUTO_QUERIES,
    ): List<String> {
        val candidates = (aliases + primaryTitle)
            .map(::cleanTitleCandidate)
            .filter(::isValidCandidate)
            .distinctBy(::normalizeForComparison)
        if (candidates.isEmpty()) {
            return primaryTitle.trim().takeIf { it.isNotBlank() }?.let(::listOf).orEmpty()
        }

        val sorted = candidates.sortedWith(
            compareBy<String> { queryPriorityTier(it) }
                .thenByDescending { if (it.equals(primaryTitle, ignoreCase = true)) 0 else 1 }
                .thenBy { abs(it.length - 22) },
        )
        return sorted.take(maxQueries.coerceAtLeast(1))
    }

    internal fun rankCandidates(
        candidates: List<TrackSearch>,
        localTitles: List<String>,
    ): List<TrackSearch> {
        if (candidates.isEmpty() || localTitles.isEmpty()) return candidates
        val normalizedLocals = localTitles.map(::normalizeForComparison).filter { it.isNotBlank() }.distinct()
        if (normalizedLocals.isEmpty()) return candidates
        return candidates
            .mapIndexed { idx, item -> item to scoreCandidateInternal(item, normalizedLocals) to idx }
            .sortedWith(compareByDescending<Pair<Pair<TrackSearch, Double>, Int>> { it.first.second }.thenBy { it.second })
            .map { it.first.first }
    }

    internal fun scoreCandidate(candidate: TrackSearch, localTitles: List<String>): Double {
        val normalizedLocals = localTitles.map(::normalizeForComparison).filter { it.isNotBlank() }.distinct()
        return scoreCandidateInternal(candidate, normalizedLocals)
    }

    suspend fun search(
        profile: AnilistSearchProfile,
        searchByIdFn: suspend (Long) -> TrackSearch?,
        searchByQueryFn: suspend (String) -> List<TrackSearch>,
    ): AnilistSmartSearchResult {
        if (profile.anilistId != null) {
            val direct = runCatching { searchByIdFn(profile.anilistId) }.getOrNull()
            if (direct != null) {
                return AnilistSmartSearchResult(
                    results = listOf(direct),
                    preselected = direct,
                    effectiveQuery = direct.title.ifBlank { profile.primaryTitle },
                )
            }
        }

        val queries = profile.prioritizedQueries.ifEmpty {
            listOfNotNull(profile.primaryTitle.takeIf { it.isNotBlank() })
        }
        if (queries.isEmpty()) {
            return AnilistSmartSearchResult(emptyList(), null, profile.primaryTitle)
        }

        val byId = LinkedHashMap<Long, TrackSearch>()
        var queryForTop = queries.first()
        var bestScore = -1.0
        var lastError: Throwable? = null
        var anySucceeded = false
        val localTitles = profile.allLocalTitles

        for (q in queries) {
            val pageResults = try {
                searchByQueryFn(q).also { anySucceeded = true }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = e
                continue
            }
            for (item in pageResults) {
                byId.putIfAbsent(item.remote_id, item)
                val s = scoreCandidate(item, localTitles)
                if (s > bestScore) {
                    bestScore = s
                    queryForTop = q
                }
            }
            if (bestScore >= STRONG_MATCH_SCORE) {
                break
            }
        }

        if (!anySucceeded && lastError != null) {
            throw lastError
        }

        val ranked = rankCandidates(byId.values.toList(), localTitles)
        val top = ranked.firstOrNull()
        val preselected = if (top != null && scoreCandidate(top, localTitles) >= PRESELECT_MIN_SCORE) top else null
        return AnilistSmartSearchResult(
            results = ranked,
            preselected = preselected,
            effectiveQuery = queryForTop,
        )
    }

    private fun extractAnilistId(vararg sources: String?): Long? {
        for (src in sources) {
            if (src.isNullOrBlank()) continue
            ANILIST_URL_ID_REGEX.find(src)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
            ANILIST_META_ID_REGEX.find(src)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
        }
        return null
    }

    private fun extractInlineTitleVariants(title: String): List<String> {
        val out = mutableListOf<String>()
        Regex("""[\[(]([^\[\]()]{3,100})[\])]""").findAll(title).forEach { m ->
            val inside = m.groupValues[1].trim()
            if (!NOISE_PARENS_REGEX.matches("($inside)")) {
                splitDelimited(inside).forEach { out += it }
            }
        }
        val stripped = title.replace(Regex("""[\[(][^\[\]()]*[\])]"""), " ").trim()
        if (stripped.contains(" / ") || stripped.contains(" | ")) {
            stripped.split(" / ", " | ").map { it.trim() }.filter { it.isNotBlank() }.forEach { out += it }
        }
        if (stripped != title.trim() && stripped.isNotBlank()) {
            out += stripped
        }
        return out
    }

    private fun extractAliasesFromText(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val text = raw.replace("<br\\s*/?>".toRegex(RegexOption.IGNORE_CASE), "\n")
            .replace(HTML_TAG_REGEX, " ")
        val lines = text.lines()
        val out = mutableListOf<String>()
        var inAliasSection = false

        for (rawLine in lines) {
            val line = rawLine.replace("**", "").replace("__", "").trim()
            if (line.isBlank()) {
                inAliasSection = false
                continue
            }
            val headerMatch = ALIAS_HEADER_REGEX.find(line)
            if (headerMatch != null) {
                inAliasSection = true
                val inlineRest = headerMatch.groupValues[1].trim()
                if (inlineRest.isNotBlank()) {
                    splitDelimited(inlineRest).forEach { out += it }
                }
                continue
            }
            if (inAliasSection) {
                if (STOP_HEADER_REGEX.containsMatchIn(line)) {
                    inAliasSection = false
                    continue
                }
                val item = line.replace(BULLET_PREFIX_REGEX, "").trim()
                if (item.isNotBlank()) {
                    splitDelimited(item).forEach { out += it }
                }
            }
        }
        return out
    }

    private val SEGMENT_SPLIT_REGEX = Regex("""[;|•\n]|(?<!\b\w)/(?!\w\b)""")

    private fun splitDelimited(segment: String): List<String> {
        val majorParts = segment.split(SEGMENT_SPLIT_REGEX)
        val out = mutableListOf<String>()
        for (part in majorParts) {
            val p = part.trim()
            if (p.isEmpty()) continue
            if (p.contains(',')) {
                val commaParts = p.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                // Split comma-separated lists when at least two chunks exist and aren't a tiny comma suffix.
                val hasTwoSubstantiveParts = commaParts.count { it.length >= 2 } >= 2
                val hasNoiseToken = commaParts.any { it.length < 2 || it.lowercase() in GENERIC_INVALID_TITLES }
                if (commaParts.size >= 2 && (hasTwoSubstantiveParts || hasNoiseToken)) {
                    out.addAll(commaParts)
                    continue
                }
            }
            out += p
        }
        return out
    }

    private fun cleanTitleCandidate(raw: String): String {
        return raw.replace(HTML_TAG_REGEX, " ")
            .replace(URL_REGEX, " ")
            .replace(NOISE_PARENS_REGEX, " ")
            .replace(BULLET_PREFIX_REGEX, "")
            .replace(LANG_PREFIX_REGEX, "")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '.', ',', ';', ':', '-', '–', '—', '"', '\'', '“', '”')
    }

    private fun isValidCandidate(s: String): Boolean {
        if (s.length < 2) return false
        if (s.lowercase() in GENERIC_INVALID_TITLES) return false
        if (s.all { it.isDigit() || !it.isLetterOrDigit() }) return false
        val hasCjk = containsCjkOrKanaOrHangul(s)
        if (!hasCjk && s.count { it.isLetter() } < 3) return false
        return true
    }

    private fun queryPriorityTier(query: String): Int {
        if (containsCjkOrKanaOrHangul(query)) return 1
        if (PT_ES_DIACRITICS_REGEX.containsMatchIn(query)) return 2
        val hasPtEsWords = PT_ES_WORD_REGEX.containsMatchIn(query)
        val hasRomajiCue = ROMAJI_CUES_REGEX.containsMatchIn(query)
        if (hasPtEsWords && !hasRomajiCue) return 2
        return 0
    }

    private fun containsCjkOrKanaOrHangul(text: String): Boolean = text.any { ch ->
        ch in '\u3040'..'\u30FF' || ch in '\u4E00'..'\u9FFF' || ch in '\uAC00'..'\uD7AF'
    }

    private fun scoreCandidateInternal(candidate: TrackSearch, normalizedLocals: List<String>): Double {
        val candidateTitles = (listOf(candidate.title) + candidate.alternativeTitles)
            .map(::normalizeForComparison)
            .filter { it.isNotBlank() }
            .distinct()
        if (candidateTitles.isEmpty()) return 0.0

        var best = 0.0
        for (local in normalizedLocals) {
            for ((idx, remote) in candidateTitles.withIndex()) {
                val sim = titleSimilarity(local, remote)
                val primaryBonus = if (idx == 0) 0.01 else 0.0
                val score = (sim + primaryBonus).coerceAtMost(1.0)
                if (score > best) best = score
            }
        }
        return best
    }

    private fun normalizeForComparison(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
        val stripped = decomposed.replace(Regex("""\p{M}"""), "")
        return stripped.lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun titleSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a.contains(b) || b.contains(a)) {
            val minLen = min(a.length, b.length).toDouble()
            val maxLen = max(a.length, b.length).toDouble()
            return (0.82 + 0.12 * (minLen / maxLen)).coerceAtMost(0.95)
        }
        val tokensA = a.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokensB = b.split(' ').filter { it.isNotEmpty() }.toSet()
        val intersection = tokensA.intersect(tokensB).size.toDouble()
        val union = tokensA.union(tokensB).size.coerceAtLeast(1).toDouble()
        val jaccard = intersection / union
        val editSim = 1.0 - (levenshtein(a, b).toDouble() / max(a.length, b.length).coerceAtLeast(1))
        return max(jaccard * 0.85, editSim * 0.80)
    }

    private fun levenshtein(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[m]
    }
}
