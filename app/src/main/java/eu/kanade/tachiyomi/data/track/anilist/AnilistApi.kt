package eu.kanade.tachiyomi.data.track.anilist

import android.net.Uri
import androidx.core.net.toUri
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.anilist.dto.ALAddMangaResult
import eu.kanade.tachiyomi.data.track.anilist.dto.ALCurrentUserResult
import eu.kanade.tachiyomi.data.track.anilist.dto.ALOAuth
import eu.kanade.tachiyomi.data.track.anilist.dto.ALSearchResult
import eu.kanade.tachiyomi.data.track.anilist.dto.ALUserListMangaQueryResult
import eu.kanade.tachiyomi.data.track.anilist.dto.ALUserViewerData
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.interceptor.rateLimit
import eu.kanade.tachiyomi.network.jsonMime
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import tachiyomi.domain.merge.model.ContentType
import uy.kohesive.injekt.injectLazy
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import tachiyomi.domain.track.model.Track as DomainTrack

class AnilistApi(val client: OkHttpClient, interceptor: AnilistInterceptor) {

    private val json: Json by injectLazy()

    private val authClient = client.newBuilder()
        .addInterceptor(interceptor)
        .rateLimit(permits = 85, period = 1.minutes)
        .build()

    suspend fun addLibManga(track: Track): Track {
        return withIOContext {
            val query = $$"""
            |mutation AddManga($mangaId: Int, $progress: Int, $status: MediaListStatus, $private: Boolean) {
                |SaveMediaListEntry (mediaId: $mangaId, progress: $progress, status: $status, private: $private) {
                |   id
                |   status
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("mangaId", track.remote_id)
                    put("progress", track.last_chapter_read.toInt().coerceAtLeast(0))
                    put("status", track.toApiStatus())
                    put("private", track.private)
                }
            }
            with(json) {
                executeGraphQL("AddManga", payload)
                    .parseAs<ALAddMangaResult>()
                    .let {
                        track.library_id = it.data.entry.id
                        track
                    }
            }
        }
    }

    suspend fun updateLibManga(track: Track): Track {
        return withIOContext {
            val query = $$"""
            |mutation UpdateManga(
                |$listId: Int, $progress: Int, $status: MediaListStatus, $private: Boolean,
                |$score: Int, $startedAt: FuzzyDateInput, $completedAt: FuzzyDateInput
            |) {
                |SaveMediaListEntry(
                    |id: $listId, progress: $progress, status: $status, private: $private,
                    |scoreRaw: $score, startedAt: $startedAt, completedAt: $completedAt
                |) {
                    |id
                    |status
                    |progress
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("listId", track.library_id)
                    put("progress", track.last_chapter_read.toInt().coerceAtLeast(0))
                    put("status", track.toApiStatus())
                    put("score", track.score.toInt().coerceIn(0, 100))
                    put("startedAt", createDate(track.started_reading_date))
                    put("completedAt", createDate(track.finished_reading_date))
                    put("private", track.private)
                }
            }
            executeGraphQL("UpdateManga", payload).close()
            track
        }
    }

    suspend fun deleteLibManga(track: DomainTrack) {
        withIOContext {
            val query = $$"""
            |mutation DeleteManga($listId: Int) {
                |DeleteMediaListEntry(id: $listId) {
                    |deleted
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("listId", track.libraryId)
                }
            }
            executeGraphQL("DeleteManga", payload).close()
        }
    }

    private fun mediaSelection(mediaType: ContentType): Pair<String, String> {
        val isAnime = mediaType == ContentType.ANIME
        val typeParam = when (mediaType) {
            ContentType.ANIME -> "type: ANIME"
            // Novels are manga entries on AniList, so only the format filter excludes them
            ContentType.NOVEL -> "type: MANGA"
            else -> "type: MANGA, format_not_in: [NOVEL]"
        }
        val countField = if (isAnime) "episodes" else "chapters"
        val fields = $$"""
            |id
            |staff {
                |edges {
                    |role
                    |id
                    |node {
                        |name {
                            |full
                            |userPreferred
                            |native
                        |}
                    |}
                |}
            |}
            |title {
                |userPreferred
                |romaji
                |english
                |native
            |}
            |synonyms
            |coverImage {
                |large
            |}
            |format
            |countryOfOrigin
            |status
            |$$countField
            |description
            |startDate {
                |year
                |month
                |day
            |}
            |averageScore
        """.trimMargin()
        return typeParam to fields
    }

    suspend fun search(search: String, mediaType: ContentType = ContentType.MANGA): List<TrackSearch> {
        return withIOContext {
            val (typeParam, selectionFields) = mediaSelection(mediaType)
            val query = $$"""
            |query Search($query: String) {
                |Page (perPage: 50) {
                    |media(search: $query, $$typeParam) {
                        |$$selectionFields
                    |}
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("query", search)
                }
            }
            with(json) {
                executeGraphQL("Search", payload)
                    .parseAs<ALSearchResult>()
                    .data.page.media
                    .map { it.toALManga().toTrack() }
            }
        }
    }

    suspend fun searchById(mediaId: Long, mediaType: ContentType = ContentType.MANGA): TrackSearch? {
        return withIOContext {
            val (typeParam, selectionFields) = mediaSelection(mediaType)
            val query = $$"""
            |query SearchById($id: Int) {
                |Page (perPage: 1) {
                    |media(id: $id, $$typeParam) {
                        |$$selectionFields
                    |}
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("id", mediaId)
                }
            }
            with(json) {
                executeGraphQL("SearchById", payload)
                    .parseAs<ALSearchResult>()
                    .data.page.media
                    .firstOrNull()
                    ?.toALManga()
                    ?.toTrack()
            }
        }
    }

    suspend fun findLibManga(track: Track, userid: Int): Track? {
        return withIOContext {
            val mediaType = if (track.tracking_url.contains("/anime", ignoreCase = true)) "ANIME" else "MANGA"
            val query = $$"""
            |query ($id: Int!, $manga_id: Int!, $type: MediaType!) {
                |Page {
                    |mediaList(userId: $id, type: $type, mediaId: $manga_id) {
                        |id
                        |status
                        |scoreRaw: score(format: POINT_100)
                        |progress
                        |private
                        |startedAt {
                            |year
                            |month
                            |day
                        |}
                        |completedAt {
                            |year
                            |month
                            |day
                        |}
                        |media {
                            |id
                            |title {
                                |userPreferred
                            |}
                            |coverImage {
                                |large
                            |}
                            |format
                            |status
                            |chapters
                            |episodes
                            |description
                            |startDate {
                                |year
                                |month
                                |day
                            |}
                            |staff {
                                |edges {
                                    |role
                                    |id
                                    |node {
                                        |name {
                                            |full
                                            |userPreferred
                                            |native
                                        |}
                                    |}
                                |}
                            |}
                        |}
                    |}
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("id", userid)
                    put("manga_id", track.remote_id)
                    put("type", mediaType)
                }
            }
            with(json) {
                executeGraphQL("FindLibMedia", payload)
                    .parseAs<ALUserListMangaQueryResult>()
                    .data.page.mediaList
                    .map { it.toALUserManga() }
                    .firstOrNull()
                    ?.toTrack()
            }
        }
    }

    suspend fun getLibManga(track: Track, userId: Int): Track {
        return findLibManga(track, userId) ?: throw Exception("Could not find manga")
    }

    fun createOAuth(token: String): ALOAuth {
        return ALOAuth(token, "Bearer", System.currentTimeMillis() + 31536000000, 31536000000)
    }

    suspend fun getCurrentUser(): ALUserViewerData {
        return withIOContext {
            val query = """
            |query User {
                |Viewer {
                    |id
                    |name
                    |mediaListOptions {
                        |scoreFormat
                    |}
                |}
            |}
            |
            """.trimMargin()
            val payload = buildJsonObject {
                put("query", query)
            }
            with(json) {
                executeGraphQL("Viewer", payload)
                    .parseAs<ALCurrentUserResult>()
                    .data.viewer
            }
        }
    }

    private suspend fun executeGraphQL(operation: String, payload: JsonObject): Response {
        val response = authClient.newCall(
            POST(
                API_URL,
                body = payload.toString().toRequestBody(jsonMime),
            ),
        ).await()
        if (!response.isSuccessful) {
            val code = response.code
            val rawBody = runCatching { response.body.string() }.getOrDefault("")
            response.close()
            val errorMessage = extractSanitizedGraphQLError(rawBody)
            logcat(LogPriority.ERROR) {
                "AniList $operation failed with HTTP $code: $errorMessage"
            }
            throw IOException("HTTP error $code: $errorMessage")
        }
        return response
    }

    internal fun extractSanitizedGraphQLError(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return "Empty error response"
        val parsed = runCatching {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            obj["errors"]?.jsonArray
                ?.mapNotNull { it.jsonObject["message"]?.jsonPrimitive?.content }
                ?.joinToString("; ")
        }.getOrNull()
        val candidate = (parsed ?: trimmed)
            .replace(Regex("""Bearer\s+[A-Za-z0-9\-._~+/]+=*""", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
            .replace(Regex("""token["']?\s*[:=]\s*["']?[A-Za-z0-9\-._~+/=]+""", RegexOption.IGNORE_CASE), "token=[REDACTED]")
        return candidate.take(300)
    }

    private fun createDate(dateValue: Long): JsonObject {
        if (dateValue == 0L) {
            return buildJsonObject {
                put("year", JsonNull)
                put("month", JsonNull)
                put("day", JsonNull)
            }
        }

        val dateTime = Instant.fromEpochMilliseconds(dateValue).toLocalDateTime(TimeZone.currentSystemDefault())
        return buildJsonObject {
            put("year", dateTime.year)
            put("month", dateTime.month.number)
            put("day", dateTime.day)
        }
    }

    companion object {
        private const val CLIENT_ID = "16329"
        private const val API_URL = "https://graphql.anilist.co/"
        private const val BASE_URL = "https://anilist.co/api/v2/"
        private const val BASE_MANGA_URL = "https://anilist.co/manga/"
        private const val BASE_ANIME_URL = "https://anilist.co/anime/"

        fun mangaUrl(mediaId: Long): String {
            return BASE_MANGA_URL + mediaId
        }

        fun animeUrl(mediaId: Long): String {
            return BASE_ANIME_URL + mediaId
        }

        fun authUrl(): Uri = "${BASE_URL}oauth/authorize".toUri().buildUpon()
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("response_type", "token")
            .build()
    }
}
