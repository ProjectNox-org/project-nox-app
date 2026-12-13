package eu.kanade.translation.memory

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal data class AniListCharacterName(
    val full: String,
    val native: String = "",
    val first: String = "",
    val last: String = "",
)

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only), hardened for Project Nox privacy/offline policy.
 * Seeds a manga's learned glossary with main character names from AniList only when online translation consent
 * is granted and strict offline mode is disabled.
 */
internal object AniListGlossarySeeder {
    private const val ENDPOINT = "https://graphql.anilist.co"
    private const val REQUEST_TIMEOUT_MS = 10_000L
    private const val RETRY_AFTER_FAILURE_MS = 7L * 24 * 60 * 60 * 1000
    private const val RETRY_AFTER_NETWORK_FAILURE_MS = 24L * 60 * 60 * 1000
    private const val MAX_TITLE_LENGTH = 200

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Job>()

    private val QUERY = "query (\$search: String) { Media(search: \$search, type: MANGA) { id " +
        "characters(sort: [ROLE, RELEVANCE], perPage: 25) { nodes { name { full native first last } } } } }"

    internal fun isNetworkAllowed(preferences: TranslationPreferences?): Boolean {
        val resolved = preferences ?: runCatching { Injekt.get<TranslationPreferences>() }.getOrNull() ?: return false
        val strictOffline = runCatching { resolved.translationStrictOfflineMode().get() }.getOrDefault(false)
        if (strictOffline) return false
        return runCatching { resolved.onlineTranslationConsentGranted().get() }.getOrDefault(false)
    }

    fun seedInBackground(
        mangaTitle: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        preferences: TranslationPreferences? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Job? = runCatching {
        if (!isNetworkAllowed(preferences)) return@runCatching null
        val title = mangaTitle.trim()
        if (title.isEmpty() || title.length > MAX_TITLE_LENGTH) return@runCatching null
        val key = LearnedGlossaryStore.scopeKey(title, fromLang.code, toLang.code) ?: return@runCatching null
        if (!isDue(LearnedGlossaryStore.state(title, fromLang.code, toLang.code), nowMs)) return@runCatching null
        inFlight[key]?.takeIf { it.isActive }?.let { return@runCatching it }
        val job = scope.launch {
            try {
                seed(title, fromLang, toLang)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                logcat(LogPriority.WARN) { "[NoxGlossary] AniList seeding failed: ${error::class.simpleName}" }
            } finally {
                inFlight.remove(key)
            }
        }
        inFlight[key] = job
        job
    }.getOrNull()

    internal fun isDue(state: LearnedGlossaryFile?, nowMs: Long): Boolean {
        if (state == null || state.aniListAttemptAtMs <= 0L) return true
        if (state.aniListSucceeded) return false
        val wait = if (state.aniListNetworkFailure) RETRY_AFTER_NETWORK_FAILURE_MS else RETRY_AFTER_FAILURE_MS
        return nowMs - state.aniListAttemptAtMs >= wait
    }

    private suspend fun seed(title: String, fromLang: TextRecognizerLanguage, toLang: TextTranslatorLanguage) {
        var networkFailure = false
        val characters: List<AniListCharacterName>? = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            var found: List<AniListCharacterName> = emptyList()
            for (search in titleVariants(title)) {
                val result = try {
                    fetchCharacters(search)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    networkFailure = true
                    break
                } catch (_: Exception) {
                    null
                }
                if (!result.isNullOrEmpty()) {
                    found = result
                    break
                }
            }
            found
        }
        val timedOut = characters == null
        val terms = characters?.let { aniListTerms(it, latinSource = fromLang == TextRecognizerLanguage.ENGLISH) }
            .orEmpty()
        val succeeded = terms.isNotEmpty()
        LearnedGlossaryStore.update(title, fromLang.code, toLang.code) { file ->
            val merged = if (succeeded) {
                LearnedGlossary.merge(file.terms, terms)
            } else {
                file.terms
            }
            file.copy(
                terms = merged,
                aniListAttemptAtMs = System.currentTimeMillis(),
                aniListSucceeded = succeeded,
                aniListNetworkFailure = !succeeded && (networkFailure || timedOut),
            )
        }
        logcat(LogPriority.DEBUG) {
            "[NoxGlossary] AniList seeding: ${if (succeeded) "${terms.size} names" else "no result"}"
        }
    }

    private suspend fun fetchCharacters(search: String): List<AniListCharacterName> {
        val body = JSONObject()
            .put("query", QUERY)
            .put("variables", JSONObject().put("search", search))
            .toString()
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("Accept", "application/json")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        return TranslationNetworkHelper.sharedClient.newCall(request).await().use { response ->
            val raw = response.body.string()
            if (!response.isSuccessful && response.code != 404) {
                if (response.code == 429 || response.code >= 500) throw IOException("AniList HTTP ${response.code}")
                emptyList()
            } else {
                parseAniListCharacters(raw)
            }
        }
    }

    internal fun titleVariants(title: String): List<String> {
        val original = title.trim()
        val stripped = original
            .replace(Regex("""\([^)]*\)|\[[^\]]*]|（[^）]*）|【[^】]*】"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return listOf(original, stripped).filter { it.isNotEmpty() }.distinct()
    }

    internal fun parseAniListCharacters(raw: String): List<AniListCharacterName> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val nodes: JSONArray = root.optJSONObject("data")
            ?.optJSONObject("Media")
            ?.optJSONObject("characters")
            ?.optJSONArray("nodes")
            ?: return emptyList()
        val result = mutableListOf<AniListCharacterName>()
        for (index in 0 until nodes.length()) {
            val name = nodes.optJSONObject(index)?.optJSONObject("name") ?: continue
            val full = name.optCleanString("full")
            if (full.isEmpty()) continue
            result += AniListCharacterName(
                full = full,
                native = name.optCleanString("native"),
                first = name.optCleanString("first"),
                last = name.optCleanString("last"),
            )
        }
        return result
    }

    internal fun aniListTerms(characters: List<AniListCharacterName>, latinSource: Boolean): List<LearnedGlossaryTerm> {
        val terms = mutableListOf<LearnedGlossaryTerm>()
        fun add(src: String, dst: String) {
            val cleanSrc = src.trim()
            val cleanDst = stripMacrons(dst.trim())
            if (cleanSrc.length >= 2 && cleanDst.isNotEmpty()) {
                terms += LearnedGlossaryTerm(cleanSrc, cleanDst, LearnedGlossaryTerm.ORIGIN_ANILIST)
            }
        }
        for (character in characters) {
            val full = character.full.trim()
            if (full.isEmpty()) continue
            if (latinSource) {
                add(stripMacrons(full), full)
                continue
            }
            val native = character.native.trim()
            if (native.isEmpty() || native.none(LearnedGlossary::isCjkOrKana)) continue
            add(native, full)
            val spaceParts = native.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (spaceParts.size == 2) {
                add(spaceParts.joinToString(""), full)
                if (character.last.isNotBlank()) add(spaceParts[0], character.last)
                if (character.first.isNotBlank()) add(spaceParts[1], character.first)
            }
            val dotParts = native.split('・', '･', '=', '＝').map(String::trim).filter { it.isNotEmpty() }
            val fullWords = full.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (dotParts.size >= 2 && dotParts.size == fullWords.size) {
                dotParts.zip(fullWords).forEach { (part, word) ->
                    if (part.any(LearnedGlossary::isCjkOrKana)) add(part, word)
                }
            }
        }
        return terms
    }

    private fun stripMacrons(text: String): String {
        val map = mapOf(
            'ā' to 'a', 'ī' to 'i', 'ū' to 'u', 'ē' to 'e', 'ō' to 'o',
            'Ā' to 'A', 'Ī' to 'I', 'Ū' to 'U', 'Ē' to 'E', 'Ō' to 'O',
            'â' to 'a', 'î' to 'i', 'û' to 'u', 'ê' to 'e', 'ô' to 'o',
        )
        return buildString(text.length) { text.forEach { append(map[it] ?: it) } }
    }

    private fun JSONObject.optCleanString(key: String): String {
        if (isNull(key)) return ""
        return optString(key, "").replace(Regex("\\s+"), " ").trim()
    }
}
