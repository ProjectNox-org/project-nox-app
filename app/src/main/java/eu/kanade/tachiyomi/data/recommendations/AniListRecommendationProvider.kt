// Adapted from Komikku (https://github.com/komikku-app/komikku) exh.recs.sources.AniListPagingSource (Apache-2.0).
package eu.kanade.tachiyomi.data.recommendations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Queries AniList GraphQL public API for title recommendations (by tracker ID when linked,
 * or by title search even when the work is not favorited or logged in).
 */
class AniListRecommendationProvider(
    private val client: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val endpoint: String = DEFAULT_ENDPOINT,
) {

    suspend fun fetch(
        title: String,
        mediaKind: RecommendationMediaKind,
        linkedRemoteId: Long? = null,
    ): List<RecommendationItem> = fetch(
        candidateQueries = listOf(title),
        mediaKind = mediaKind,
        linkedRemoteId = linkedRemoteId,
    )

    suspend fun fetch(
        candidateQueries: List<String>,
        mediaKind: RecommendationMediaKind,
        linkedRemoteId: Long? = null,
    ): List<RecommendationItem> = withContext(Dispatchers.IO) {
        val aniMediaType = if (mediaKind == RecommendationMediaKind.ANIME) "ANIME" else "MANGA"
        if (linkedRemoteId != null && linkedRemoteId > 0L) {
            fetchById(linkedRemoteId, aniMediaType)
        } else {
            val cleanQueries = candidateQueries.map { it.trim() }.filter { it.length >= 2 }.distinct()
            if (cleanQueries.isEmpty()) emptyList() else fetchBySearch(cleanQueries, mediaKind, aniMediaType)
        }
    }

    private fun fetchById(id: Long, aniMediaType: String): List<RecommendationItem> {
        val query = """
            query Recommendations(${'$'}id: Int!, ${'$'}type: MediaType!) {
              Page {
                media(id: ${'$'}id, type: ${'$'}type) {
                  title { romaji english native }
                  synonyms
                  recommendations(perPage: 20, sort: [RATING_DESC, ID]) {
                    edges {
                      node {
                        mediaRecommendation {
                          countryOfOrigin
                          siteUrl
                          title { romaji english native }
                          synonyms
                          coverImage { large }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val variables = buildJsonObject {
            put("id", id)
            put("type", aniMediaType)
        }
        return parseRecommendations(
            root = executeRawGraphQl(query, variables),
            queriesForFilter = null,
        )
    }

    private fun fetchBySearch(
        queries: List<String>,
        mediaKind: RecommendationMediaKind,
        aniMediaType: String,
    ): List<RecommendationItem> {
        val formatClause = when (mediaKind) {
            RecommendationMediaKind.NOVEL -> ", format_in: [NOVEL]"
            RecommendationMediaKind.MANGA -> ", format_not: NOVEL"
            RecommendationMediaKind.ANIME -> ""
        }
        val query = """
            query Recommendations(${'$'}search: String!, ${'$'}type: MediaType!) {
              Page(perPage: 10) {
                media(search: ${'$'}search, type: ${'$'}type$formatClause) {
                  title { romaji english native }
                  synonyms
                  recommendations(perPage: 20, sort: [RATING_DESC, ID]) {
                    edges {
                      node {
                        mediaRecommendation {
                          countryOfOrigin
                          siteUrl
                          title { romaji english native }
                          synonyms
                          coverImage { large }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        for (q in queries.take(3)) {
            val variables = buildJsonObject {
                put("search", q)
                put("type", aniMediaType)
            }
            val matches = parseRecommendations(
                root = executeRawGraphQl(query, variables),
                queriesForFilter = queries,
            )
            if (matches.isNotEmpty()) return matches
        }
        return emptyList()
    }

    private fun executeRawGraphQl(query: String, variables: JsonObject): JsonObject {
        val payload = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val req = Request.Builder()
            .url(endpoint)
            .post(payload)
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("AniList HTTP ${resp.code}")
            json.decodeFromString<JsonObject>(resp.body.string())
        }
    }

    private fun parseRecommendations(
        root: JsonObject,
        queriesForFilter: List<String>?,
    ): List<RecommendationItem> {
        val mediaArr = (((root["data"] as? JsonObject)
            ?.get("Page") as? JsonObject)
            ?.get("media") as? JsonArray)
            ?: return emptyList()

        val selectedMedia = if (queriesForFilter == null) {
            mediaArr.mapNotNull { it as? JsonObject }
        } else {
            // Komikku AniListPagingSource post-filter with confident title matching
            val scored = mediaArr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val titleObj = obj["title"] as? JsonObject
                val candTitles = buildList {
                    (titleObj?.get("romaji") as? JsonPrimitive)?.contentOrNull?.let(::add)
                    (titleObj?.get("english") as? JsonPrimitive)?.contentOrNull?.let(::add)
                    (titleObj?.get("native") as? JsonPrimitive)?.contentOrNull?.let(::add)
                    (obj["synonyms"] as? JsonArray)?.forEach { syn ->
                        (syn as? JsonPrimitive)?.contentOrNull?.let(::add)
                    }
                }.filter { it.isNotBlank() }
                val score = RecommendationTitleMatcher.matchScore(queriesForFilter, candTitles)
                if (score >= 0.72) obj to score else null
            }.sortedByDescending { it.second }
            if (scored.isEmpty()) return emptyList()
            listOf(scored.first().first)
        }

        val seenUrls = HashSet<String>()
        val out = mutableListOf<RecommendationItem>()
        for (mediaObj in selectedMedia) {
            val edges = (mediaObj["recommendations"] as? JsonObject)
                ?.get("edges") as? JsonArray ?: continue
            for (edge in edges) {
                val rec = ((edge as? JsonObject)?.get("node") as? JsonObject)
                    ?.get("mediaRecommendation") as? JsonObject ?: continue
                val siteUrl = (rec["siteUrl"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                if (!seenUrls.add(siteUrl)) continue
                val recTitle = extractBestTitle(rec)
                if (recTitle.isBlank()) continue
                val cover = ((rec["coverImage"] as? JsonObject)?.get("large") as? JsonPrimitive)?.contentOrNull
                out += RecommendationItem(
                    id = "anilist:$siteUrl",
                    title = recTitle,
                    coverUrl = cover,
                    url = siteUrl,
                    providerName = PROVIDER_NAME,
                    providerCategory = CATEGORY_COMMUNITY,
                )
            }
        }
        return out
    }

    private fun extractBestTitle(rec: JsonObject): String {
        val titleObj = rec["title"] as? JsonObject ?: return ""
        val english = (titleObj["english"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val romaji = (titleObj["romaji"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val native = (titleObj["native"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val synonym = ((rec["synonyms"] as? JsonArray)
            ?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val isJp = (rec["countryOfOrigin"] as? JsonPrimitive)?.contentOrNull == "JP"
        return when {
            english != null -> english
            isJp && romaji != null -> romaji
            synonym != null -> synonym
            romaji != null -> romaji
            native != null -> native
            else -> ""
        }
    }

    companion object {
        const val PROVIDER_ID = "anilist"
        const val PROVIDER_NAME = "AniList"
        const val CATEGORY_COMMUNITY = "Recomendações da comunidade"
        private const val DEFAULT_ENDPOINT = "https://graphql.anilist.co/"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
