// Adapted from Komikku (https://github.com/komikku-app/komikku) exh.recs.sources.MyAnimeListPagingSource (Apache-2.0).
package eu.kanade.tachiyomi.data.recommendations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Queries Jikan v4 public MyAnimeList API for manga or anime recommendations without requiring
 * login or adding the work to the library.
 */
class MyAnimeListRecommendationProvider(
    private val client: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val endpoint: String = DEFAULT_ENDPOINT,
) {

    suspend fun fetch(
        title: String,
        mediaKind: RecommendationMediaKind,
        linkedRemoteId: Long? = null,
    ): List<RecommendationItem> = withContext(Dispatchers.IO) {
        val segment = if (mediaKind == RecommendationMediaKind.ANIME) "anime" else "manga"
        val malId = if (linkedRemoteId != null && linkedRemoteId > 0L) {
            linkedRemoteId.toString()
        } else {
            val cleanTitle = title.trim()
            if (cleanTitle.isEmpty()) return@withContext emptyList()
            resolveMalIdBySearch(cleanTitle, segment) ?: return@withContext emptyList()
        }
        fetchRecsById(malId, segment)
    }

    private fun resolveMalIdBySearch(search: String, segment: String): String? {
        val url = endpoint.toHttpUrl().newBuilder()
            .addPathSegment(segment)
            .addQueryParameter("q", search)
            .addQueryParameter("limit", "1")
            .build()
        val root = client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("MAL/Jikan search HTTP ${resp.code}")
            json.decodeFromString<JsonObject>(resp.body.string())
        }
        val dataArr = root["data"] as? JsonArray ?: return null
        val first = dataArr.firstOrNull() as? JsonObject ?: return null
        return first["mal_id"]?.jsonPrimitive?.contentOrNull
    }

    private fun fetchRecsById(malId: String, segment: String): List<RecommendationItem> {
        val url = endpoint.toHttpUrl().newBuilder()
            .addPathSegment(segment)
            .addPathSegment(malId)
            .addPathSegment("recommendations")
            .build()
        val root = client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("MAL/Jikan recs HTTP ${resp.code}")
            json.decodeFromString<JsonObject>(resp.body.string())
        }
        val dataArr = root["data"] as? JsonArray ?: return emptyList()
        return dataArr.mapNotNull { el ->
            val entry = el.jsonObject["entry"] as? JsonObject ?: return@mapNotNull null
            val recTitle = entry["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val recUrl = entry["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val images = entry["images"] as? JsonObject
            val cover = images?.get("webp")?.jsonObject?.get("image_url")?.jsonPrimitive?.contentOrNull
                ?: images?.get("jpg")?.jsonObject?.get("image_url")?.jsonPrimitive?.contentOrNull
            RecommendationItem(
                id = "mal:$recUrl",
                title = recTitle,
                coverUrl = cover,
                url = recUrl,
                providerName = PROVIDER_NAME,
                providerCategory = CATEGORY_COMMUNITY,
            )
        }
    }

    companion object {
        const val PROVIDER_ID = "mal"
        const val PROVIDER_NAME = "MyAnimeList"
        const val CATEGORY_COMMUNITY = "Recomendações da comunidade"
        private const val DEFAULT_ENDPOINT = "https://api.jikan.moe/v4/"
    }
}
