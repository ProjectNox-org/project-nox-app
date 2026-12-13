package eu.kanade.tachiyomi.data.discord

import org.json.JSONObject
import tachiyomi.domain.discord.DiscordPreferences
import java.text.Normalizer
import java.util.Locale

data class DiscordContentMetadata(
    val workId: Long? = null,
    val title: String = "",
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val sourceName: String? = null,
    val sourceIsNsfw: Boolean = false,
    val categoryNames: List<String> = emptyList(),
    val explicitFlag: Boolean = false,
)

enum class DiscordNsfwProtectionMode {
    HIDE_COMPLETELY,
    GENERIC_SAFE,
    SAFE_COVER_ONLY,
    OFF,
    ;

    companion object {
        fun fromPref(raw: String, legacyHideNsfw: Boolean = true): DiscordNsfwProtectionMode {
            val clean = raw.trim()
            if (clean.isNotEmpty()) {
                entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
            }
            return if (legacyHideNsfw) HIDE_COMPLETELY else OFF
        }
    }
}

enum class DiscordNsfwOverride {
    ALWAYS_NSFW,
    ALWAYS_SAFE,
    ;

    companion object {
        fun fromString(raw: String): DiscordNsfwOverride? =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

data class DiscordNsfwVerdict(
    val isNsfw: Boolean,
    val confidence: Float,
    val reasons: List<String> = emptyList(),
)

/**
 * Multi-signal pre-dispatch privacy classifier for Discord Rich Presence (Point 14).
 *
 * Evaluates explicit flags, source NSFW flag, genres/tags (PT-BR/EN/ES/JA), library categories,
 * adult source naming tokens, and explicit title/description markers before any Discord Gateway or
 * companion payload is constructed. Per-work overrides always take highest precedence.
 */
object DiscordNsfwClassifier {

    private val ADULT_GENRE_TOKENS = setOf(
        "nsfw",
        "hentai",
        "smut",
        "erotica",
        "erotico",
        "erotic",
        "pornographic",
        "pornography",
        "porn",
        "porno",
        "adult",
        "adulto",
        "conteúdo adulto",
        "conteudo adulto",
        "conteúdo sexual",
        "conteudo sexual",
        "conteúdo +18",
        "conteudo +18",
        "18+",
        "+18",
        "r18",
        "r-18",
        "explicit",
        "explicito",
        "ecchi",
        "mature",
        "borderline h",
        "nudez",
        "nudity",
        "lolicon",
        "shotacon",
        "netorare",
        "ntr",
        "ahegao",
        "futanari",
        "doujinshi 18+",
        "yaoi +18",
        "yuri +18",
        "ero",
    )

    private val ADULT_CATEGORY_TOKENS = setOf(
        "nsfw",
        "+18",
        "18+",
        "hentai",
        "adulto",
        "adult",
        "privado",
        "private",
        "restrito",
        "restricted",
        "ecchi",
        "smut",
        "erotica",
        "erotico",
        "porno",
    )

    private val ADULT_SOURCE_EXACT_TOKENS = setOf(
        "hentai",
        "nhentai",
        "e-hentai",
        "exhentai",
        "rule34",
        "hitomi",
        "tsumino",
        "pururin",
        "manhwa18",
        "toonily",
        "porn",
        "nsfw",
        "18+",
        "+18",
        "xxx",
        "hanime",
        "hentaihaven",
        "muchohentai",
        "hiperdex",
        "ohmanga",
    )

    private val EXPLICIT_TEXT_MARKERS = listOf(
        Regex("""\[(?:nsfw|18\+|\+18|r-?18|hentai)]""", RegexOption.IGNORE_CASE),
        Regex("""\((?:nsfw|18\+|\+18|r-?18|hentai)\)""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:hentai|nsfw|r-?18|pornographic|conte[uú]do\s+adulto|expl[ií]cito\s*\+?18)\b""", RegexOption.IGNORE_CASE),
        Regex("""(?:^|\s)\+18(?:\s|$)"""),
    )

    private val WORD_SPLIT = Regex("""[^a-z0-9+]+""")
    private val COMBINING_MARKS = Regex("""\p{Mn}+""")

    private fun stripAccents(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD).replace(COMBINING_MARKS, "")

    fun resolveProtectionMode(preferences: DiscordPreferences): DiscordNsfwProtectionMode {
        val legacyHide = preferences.hideNsfw().get()
        val modePref = preferences.nsfwProtectionMode()
        val rawMode = modePref.get()
        val parsed = DiscordNsfwProtectionMode.fromPref(rawMode, legacyHide)
        // Only fall back to legacy `hideNsfw` when `nsfwProtectionMode` was never explicitly chosen;
        // an explicit `HIDE_COMPLETELY` selection must never be silently downgraded to `OFF`.
        return if (!modePref.isSet() && !legacyHide) {
            DiscordNsfwProtectionMode.OFF
        } else {
            parsed
        }
    }

    fun loadOverrides(preferences: DiscordPreferences): Map<Long, DiscordNsfwOverride> {
        val raw = preferences.nsfwWorkOverridesJson().get().trim()
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { key ->
                    val id = key.toLongOrNull() ?: return@forEach
                    val ov = DiscordNsfwOverride.fromString(obj.optString(key))
                    if (ov != null) put(id, ov)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun setWorkOverride(
        preferences: DiscordPreferences,
        workId: Long,
        override: DiscordNsfwOverride?,
    ) {
        if (workId <= 0L) return
        val current = loadOverrides(preferences).toMutableMap()
        if (override == null) {
            current.remove(workId)
        } else {
            current[workId] = override
        }
        val obj = JSONObject()
        current.forEach { (id, ov) -> obj.put(id.toString(), ov.name) }
        preferences.nsfwWorkOverridesJson().set(obj.toString())
    }

    fun classify(
        metadata: DiscordContentMetadata,
        overrides: Map<Long, DiscordNsfwOverride> = emptyMap(),
    ): DiscordNsfwVerdict {
        val workId = metadata.workId
        if (workId != null && workId > 0L) {
            when (overrides[workId]) {
                DiscordNsfwOverride.ALWAYS_SAFE -> {
                    return DiscordNsfwVerdict(isNsfw = false, confidence = 1.0f, reasons = listOf("override:always_safe"))
                }
                DiscordNsfwOverride.ALWAYS_NSFW -> {
                    return DiscordNsfwVerdict(isNsfw = true, confidence = 1.0f, reasons = listOf("override:always_nsfw"))
                }
                null -> Unit
            }
        }

        val reasons = mutableListOf<String>()
        var score = 0f

        if (metadata.explicitFlag) {
            reasons += "explicit_flag"
            score = maxOf(score, 1.0f)
        }
        if (metadata.sourceIsNsfw) {
            reasons += "source_is_nsfw"
            score = maxOf(score, 0.98f)
        }

        metadata.genres.forEach { genre ->
            val normRaw = genre.trim().lowercase(Locale.ROOT)
            val normAscii = stripAccents(normRaw)
            if (normRaw.isNotEmpty() && (
                    normRaw in ADULT_GENRE_TOKENS ||
                        normAscii in ADULT_GENRE_TOKENS ||
                        ADULT_GENRE_TOKENS.any { tok ->
                            tok.length >= 4 && Regex("""\b${Regex.escape(tok)}\b""").containsMatchIn(normAscii)
                        }
                    )
            ) {
                reasons += "genre:$normRaw"
                score = maxOf(score, if (normAscii == "ecchi" || normAscii == "mature") 0.85f else 0.96f)
            }
        }

        metadata.categoryNames.forEach { cat ->
            val normRaw = cat.trim().lowercase(Locale.ROOT)
            val normAscii = stripAccents(normRaw)
            if (normRaw.isNotEmpty() && (
                    normRaw in ADULT_CATEGORY_TOKENS ||
                        normAscii in ADULT_CATEGORY_TOKENS ||
                        normAscii.split(WORD_SPLIT).any { it in ADULT_CATEGORY_TOKENS }
                    )
            ) {
                reasons += "category:$normRaw"
                score = maxOf(score, 0.92f)
            }
        }

        val cleanSource = stripAccents(metadata.sourceName.orEmpty().trim().lowercase(Locale.ROOT))
        if (cleanSource.isNotEmpty()) {
            val sourceTokens = cleanSource.split(WORD_SPLIT).filter { it.isNotEmpty() }
            val matchedToken = sourceTokens.firstOrNull { it in ADULT_SOURCE_EXACT_TOKENS }
                ?: ADULT_SOURCE_EXACT_TOKENS.firstOrNull { tok ->
                    tok.contains("hentai") && cleanSource.contains(tok)
                }
            if (matchedToken != null) {
                reasons += "source:$matchedToken"
                score = maxOf(score, 0.90f)
            }
        }

        val titleLower = metadata.title.trim()
        val descLower = metadata.description.orEmpty().trim()
        if (titleLower.isNotEmpty() && EXPLICIT_TEXT_MARKERS.any { it.containsMatchIn(titleLower) }) {
            reasons += "title_marker"
            score = maxOf(score, 0.88f)
        }
        if (descLower.isNotEmpty() && EXPLICIT_TEXT_MARKERS.any { it.containsMatchIn(descLower) }) {
            reasons += "description_marker"
            score = maxOf(score, 0.82f)
        }

        return DiscordNsfwVerdict(
            isNsfw = score >= 0.80f && reasons.isNotEmpty(),
            confidence = score,
            reasons = reasons.distinct(),
        )
    }
}
