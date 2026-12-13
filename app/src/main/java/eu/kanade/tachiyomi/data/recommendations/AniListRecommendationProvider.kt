// Adapted from Komikku (https://github.com/komikku-app/komikku) exh.recs.sources.AniListPagingSource (Apache-2.0).
package eu.kanade.tachiyomi.data.recommendations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    ): List<RecommendationItem> = withContext(Dispatchers.IO) {
        val aniMediaType = if (mediaKind == RecommendationMediaKind.ANIME) "ANIME" else "MANGA"
        if (linkedRemoteId != null && linkedRemoteId > 0L) {
            fetchById(linkedRemoteId, aniMediaType)
        } else {
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) emptyList() else fetchBySearch(cleanTitle, aniMediaType)
        }
    }

    private fun fetchById(id: Long, aniMediaType: String): List<RecommendationItem> {
        val query = """
            query Recommendations(${'$'}id: Int!, ${'$'}type: MediaType!) {
              Page {
                media(id: ${'$'}id, type: ${'$'}type) {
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
        return executeGraphQl(query, variables)
    }

    private fun fetchBySearch(search: String, aniMediaType: String): List<RecommendationItem> {
        val query = """
            query Recommendations(${'$'}search: String!, ${'$'}type: MediaType!) {
              Page(perPage: 3) {
                media(search: ${'$'}search, type: ${'$'}type) {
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
            put("search", search)
            put("type", aniMediaType)
        }
        return executeGraphQl(query, variables)
    }

    private fun executeGraphQl(query: String, variables: JsonObject): List<RecommendationItem> {
        val payload = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val req = Request.Builder()
            .url(endpoint)
            .post(payload)
            .build()
        val root = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("AniList HTTP ${resp.code}")
            json.decodeFromString<JsonObject>(resp.body.string())
        }
        val mediaArr = root["data"]?.jsonObject
            ?.get("Page")?.jsonObject
            ?.get("media") as? JsonArray
            ?: return emptyList()

        val seenUrls = HashSet<String>()
        val out = mutableListOf<RecommendationItem>()
        for (mediaEl in mediaArr) {
            val edges = mediaEl.jsonObject["recommendations"]
                ?.jsonObject?.get("edges") as? JsonArray ?: continue
            for (edge in edges) {
                val rec = edge.jsonObject["node"]
                    ?.jsonObject?.get("mediaRecommendation") as? JsonObject ?: continue
                val siteUrl = rec["siteUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                if (!seenUrls.add(siteUrl)) continue
                val recTitle = extractBestTitle(rec)
                if (recTitle.isBlank()) continue
                val cover = rec["coverImage"]?.jsonObject?.get("large")?.jsonPrimitive?.contentOrNull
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
        val english = titleObj["english"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val romaji = titleObj["romaji"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val native = titleObj["native"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val synonym = (rec["synonyms"] as? JsonArray)
            ?.firstOrNull()?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val isJp = rec["countryOfOrigin"]?.jsonPrimitive?.contentOrNull == "JP"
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
