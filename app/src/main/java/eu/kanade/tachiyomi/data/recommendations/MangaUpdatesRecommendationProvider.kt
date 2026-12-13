// Adapted from Komikku (https://github.com/komikku-app/komikku) exh.recs.sources.MangaUpdatesPagingSource (Apache-2.0).
package eu.kanade.tachiyomi.data.recommendations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    ): MangaUpdatesSplitResult = withContext(Dispatchers.IO) {
        val seriesId = if (linkedRemoteId != null && linkedRemoteId > 0L) {
            linkedRemoteId.toString()
        } else {
            val clean = title.trim()
            if (clean.isEmpty()) return@withContext MangaUpdatesSplitResult(emptyList(), emptyList())
            searchSeriesId(clean) ?: return@withContext MangaUpdatesSplitResult(emptyList(), emptyList())
        }
        fetchBySeriesId(seriesId)
    }

    private fun searchSeriesId(search: String): String? {
        val url = endpoint.toHttpUrl().newBuilder()
            .addPathSegments("series/search")
            .build()
        val payload = buildJsonObject {
            put("search", search)
            put("stype", "title")
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val root = client.newCall(Request.Builder().url(url).post(payload).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("MangaUpdates search HTTP ${resp.code}")
            json.decodeFromString<JsonObject>(resp.body.string())
        }
        val results = root["results"] as? JsonArray ?: return null
        val first = results.firstOrNull() as? JsonObject ?: return null
        return first["record"]?.jsonObject?.get("series_id")?.jsonPrimitive?.contentOrNull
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
            val recTitle = rec["series_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val recUrl = rec["series_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val cover = rec["series_image"]?.jsonObject
                ?.get("url")?.jsonObject
                ?.get("original")?.jsonPrimitive?.contentOrNull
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
