// Adapted from Komikku (https://github.com/komikku-app/komikku) exh.recs.sources.MangaUpdatesPagingSource (Apache-2.0).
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Queries MangaUpdates v1 public API for Community Recommendations and Similar Titles
 * with a single series detail request per work.
 */
class MangaUpdatesRecommendationProvider(
    private val client: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val endpoint: String = DEFAULT_ENDPOINT,
) {

    data class MangaUpdatesSplitResult(
        val community: List<RecommendationItem>,
        val similar: List<RecommendationItem>,
    )

    suspend fun fetch(
        title: String,
        linkedRemoteId: Long? = null,
    ): MangaUpdatesSplitResult = fetch(
        candidateQueries = listOf(title),
        linkedRemoteId = linkedRemoteId,
    )

    suspend fun fetch(
        candidateQueries: List<String>,
        linkedRemoteId: Long? = null,
    ): MangaUpdatesSplitResult = withContext(Dispatchers.IO) {
        val seriesId = if (linkedRemoteId != null && linkedRemoteId > 0L) {
            linkedRemoteId.toString()
        } else {
            val cleanQueries = candidateQueries.map { it.trim() }.filter { it.length >= 2 }.distinct()
            if (cleanQueries.isEmpty()) return@withContext MangaUpdatesSplitResult(emptyList(), emptyList())
            searchSeriesId(cleanQueries) ?: return@withContext MangaUpdatesSplitResult(emptyList(), emptyList())
        }
        fetchBySeriesId(seriesId)
    }

    private fun searchSeriesId(queries: List<String>): String? {
        val url = endpoint.toHttpUrl().newBuilder()
            .addPathSegments("series/search")
            .build()
        for (search in queries.take(3)) {
            val payload = buildJsonObject {
                put("search", search)
                put("stype", "title")
            }.toString().toRequestBody(JSON_MEDIA_TYPE)
            val root = client.newCall(Request.Builder().url(url).post(payload).build()).execute().use { resp ->
                if (!resp.isSuccessful) error("MangaUpdates search HTTP ${resp.code}")
                json.decodeFromString<JsonObject>(resp.body.string())
            }
            val results = root["results"] as? JsonArray ?: continue
            val matched = results.take(5).mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val record = obj["record"] as? JsonObject ?: return@mapNotNull null
                val candidates = listOfNotNull(
                    (obj["hit_title"] as? JsonPrimitive)?.contentOrNull,
                    (record["title"] as? JsonPrimitive)?.contentOrNull,
                ).filter { it.isNotBlank() }
                val score = RecommendationTitleMatcher.matchScore(queries, candidates)
                if (score >= 0.72) (record["series_id"] as? JsonPrimitive)?.contentOrNull to score else null
            }.maxByOrNull { it.second }?.first
            if (!matched.isNullOrBlank()) return matched
        }
        return null
    }

    private fun fetchBySeriesId(seriesId: String): MangaUpdatesSplitResult {
        val url = endpoint.toHttpUrl().newBuilder()
            .addPathSegment("series")
            .addPathSegment(seriesId)
            .build()
        val root = client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaUpdates series HTTP ${resp.code}")
            json.decodeFromString<JsonObject>(resp.body.string())
        }
        val community = parseSection(
            arr = root["recommendations"] as? JsonArray,
            category = CATEGORY_COMMUNITY,
            prefix = "mu_comm",
        )
        val similar = parseSection(
            arr = root["category_recommendations"] as? JsonArray,
            category = CATEGORY_SIMILAR,
            prefix = "mu_sim",
        )
        return MangaUpdatesSplitResult(community = community, similar = similar)
    }

    private fun parseSection(
        arr: JsonArray?,
        category: String,
        prefix: String,
    ): List<RecommendationItem> {
        if (arr == null) return emptyList()
        return arr.mapNotNull { el ->
            val rec = el as? JsonObject ?: return@mapNotNull null
            val recTitle = (rec["series_name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val recUrl = (rec["series_url"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val cover = ((rec["series_image"] as? JsonObject)
                ?.get("url") as? JsonObject)
                ?.let { (it["original"] as? JsonPrimitive)?.contentOrNull }
            RecommendationItem(
                id = "$prefix:$recUrl",
                title = recTitle,
                coverUrl = cover,
                url = recUrl,
                providerName = PROVIDER_NAME,
                providerCategory = category,
            )
        }
    }

    companion object {
        const val PROVIDER_NAME = "MangaUpdates"
        const val CATEGORY_COMMUNITY = "Recomendações da comunidade"
        const val CATEGORY_SIMILAR = "Títulos semelhantes"
        private const val DEFAULT_ENDPOINT = "https://api.mangaupdates.com/v1/"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
