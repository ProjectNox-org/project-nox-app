// Adapted from Komikku (https://github.com/komikku-app/komikku) exh.recs.sources.MyAnimeListPagingSource (Apache-2.0).
package eu.kanade.tachiyomi.data.recommendations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
        val segment = if (mediaKind == RecommendationMediaKind.ANIME) "anime" else "manga"
        val malId = if (linkedRemoteId != null && linkedRemoteId > 0L) {
            linkedRemoteId.toString()
        } else {
            val cleanQueries = candidateQueries.map { it.trim() }.filter { it.length >= 2 }.distinct()
            if (cleanQueries.isEmpty()) return@withContext emptyList()
            resolveMalIdBySearch(cleanQueries, segment, mediaKind) ?: return@withContext emptyList()
        }
        fetchRecsById(malId, segment)
    }

    private fun resolveMalIdBySearch(
        queries: List<String>,
        segment: String,
        mediaKind: RecommendationMediaKind,
    ): String? {
        for (search in queries.take(3)) {
            val builder = endpoint.toHttpUrl().newBuilder()
                .addPathSegment(segment)
                .addQueryParameter("q", search)
                .addQueryParameter("limit", "5")
            if (mediaKind == RecommendationMediaKind.NOVEL) {
                builder.addQueryParameter("type", "lightnovel")
            }
            val url = builder.build()
            val root = client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) error("MAL/Jikan search HTTP ${resp.code}")
                json.decodeFromString<JsonObject>(resp.body.string())
            }
            val dataArr = root["data"] as? JsonArray ?: continue
            val matched = dataArr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val candidates = buildList {
                    (obj["title"] as? JsonPrimitive)?.contentOrNull?.let(::add)
                    (obj["title_english"] as? JsonPrimitive)?.contentOrNull?.let(::add)
                    (obj["title_japanese"] as? JsonPrimitive)?.contentOrNull?.let(::add)
                    (obj["title_synonyms"] as? JsonArray)?.forEach { syn ->
                        (syn as? JsonPrimitive)?.contentOrNull?.let(::add)
                    }
                    (obj["titles"] as? JsonArray)?.forEach { tEl ->
                        ((tEl as? JsonObject)?.get("title") as? JsonPrimitive)?.contentOrNull?.let(::add)
                    }
                }.filter { it.isNotBlank() }
                val score = RecommendationTitleMatcher.matchScore(queries, candidates)
                if (score >= 0.72) (obj["mal_id"] as? JsonPrimitive)?.contentOrNull to score else null
            }.maxByOrNull { it.second }?.first
            if (!matched.isNullOrBlank()) return matched
        }
        return null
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
            val entry = (el as? JsonObject)?.get("entry") as? JsonObject ?: return@mapNotNull null
            val recTitle = (entry["title"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val recUrl = (entry["url"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val images = entry["images"] as? JsonObject
            val cover = ((images?.get("webp") as? JsonObject)?.get("image_url") as? JsonPrimitive)?.contentOrNull
                ?: ((images?.get("jpg") as? JsonObject)?.get("image_url") as? JsonPrimitive)?.contentOrNull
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
