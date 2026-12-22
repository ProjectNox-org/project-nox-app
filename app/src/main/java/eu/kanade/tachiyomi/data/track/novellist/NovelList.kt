// Ported & adapted from Nekori (Apache-2.0) / LNReader NovelList implementation for Project Nox.
package eu.kanade.tachiyomi.data.track.novellist

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.domain.track.model.Track as DomainTrack
import tachiyomi.i18n.completed
import tachiyomi.i18n.dropped
import tachiyomi.i18n.on_hold
import tachiyomi.i18n.plan_to_read
import tachiyomi.i18n.reading

/**
 * NovelList tracker implementation (Light Novels only).
 * Website: https://www.novellist.co
 * API Base: https://novellist-be-960019704910.asia-east1.run.app
 */
class NovelList(id: Long) : BaseTracker(id, "NovelList") {

    override val supportsNovelOnly: Boolean = true

    private val json: Json = Json { ignoreUnknownKeys = true }
    private val baseUrl = "https://novellist-be-960019704910.asia-east1.run.app"

    override fun getLogo() = R.drawable.ic_tracker_novellist

    override fun getStatusList() = listOf(READING, COMPLETED, ON_HOLD, DROPPED, PLAN_TO_READ)

    override fun getStatus(status: Long): StringResource? {
        return when (status) {
            READING -> MR.strings.reading
            COMPLETED -> MR.strings.completed
            ON_HOLD -> MR.strings.on_hold
            DROPPED -> MR.strings.dropped
            PLAN_TO_READ -> MR.strings.plan_to_read
            else -> null
        }
    }

    override fun getReadingStatus() = READING
    override fun getRereadingStatus() = READING
    override fun getCompletionStatus() = COMPLETED

    override fun getScoreList(): List<String> = listOf(
        "10", "9", "8", "7", "6", "5", "4", "3", "2", "1", "",
    )

    override fun indexToScore(index: Int): Double {
        return if (index == 10) 0.0 else (10 - index).toDouble()
    }

    override fun get10PointScore(track: DomainTrack): Double = track.score

    override fun displayScore(track: DomainTrack): String {
        return if (track.score == 0.0) "-" else track.score.toInt().toString()
    }

    private fun mapStatusToApi(status: Long): String {
        return when (status) {
            READING -> "IN_PROGRESS"
            COMPLETED -> "COMPLETED"
            ON_HOLD -> "PLANNED"
            DROPPED -> "DROPPED"
            PLAN_TO_READ -> "PLANNED"
            else -> "IN_PROGRESS"
        }
    }

    private fun mapStatusFromApi(status: String): Long {
        return when (status) {
            "IN_PROGRESS" -> READING
            "COMPLETED" -> COMPLETED
            "PLANNED" -> PLAN_TO_READ
            "DROPPED" -> DROPPED
            else -> READING
        }
    }

    private fun getUuidFromTrack(track: Track): String {
        return track.tracking_url.substringAfter("#", "")
    }

    private fun buildAuthenticatedRequest(url: String): Request.Builder {
        val token = getPassword()
        return Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "*/*")
            .addHeader("Accept-Language", "en-US,en;q=0.5")
            .addHeader("Origin", "https://www.novellist.co")
            .addHeader("Referer", "https://www.novellist.co/")
            .addHeader("Sec-Fetch-Dest", "empty")
            .addHeader("Sec-Fetch-Mode", "cors")
            .addHeader("Sec-Fetch-Site", "cross-site")
    }

    private suspend fun sendOptionsRequest(url: String, method: String) {
        try {
            val request = Request.Builder()
                .url(url)
                .method("OPTIONS", null)
                .addHeader("Accept", "*/*")
                .addHeader("Access-Control-Request-Method", method)
                .addHeader("Access-Control-Request-Headers", "authorization,content-type")
                .addHeader("Origin", "https://www.novellist.co")
                .addHeader("Referer", "https://www.novellist.co/")
                .addHeader("Sec-Fetch-Dest", "empty")
                .addHeader("Sec-Fetch-Mode", "cors")
                .addHeader("Sec-Fetch-Site", "cross-site")
                .build()
            client.newCall(request).awaitSuccess()
        } catch (e: Exception) {
            logcat(LogPriority.DEBUG) { "NovelList OPTIONS preflight failed: ${e.message}" }
        }
    }

    override suspend fun update(track: Track, didReadChapter: Boolean): Track {
        val uuid = getUuidFromTrack(track)
        if (uuid.isEmpty()) return track

        val url = "$baseUrl/api/users/current/reading-list/$uuid"
        sendOptionsRequest(url, "PUT")

        val requestBody = buildJsonObject {
            put("chapter_count", track.last_chapter_read.toInt())
            put("status", mapStatusToApi(track.status))
            if (track.score > 0) {
                put("rating", track.score.toInt())
            }
        }.toString().toRequestBody("application/json".toMediaType())

        val request = buildAuthenticatedRequest(url)
            .put(requestBody)
            .build()

        client.newCall(request).awaitSuccess()
        return track
    }

    override suspend fun bind(track: Track, hasReadChapters: Boolean): Track {
        val uuid = getUuidFromTrack(track)
        if (uuid.isEmpty()) return track

        val url = "$baseUrl/api/users/current/reading-list/$uuid"
        sendOptionsRequest(url, "PUT")

        val requestBody = buildJsonObject {
            put("status", if (hasReadChapters) "IN_PROGRESS" else "PLANNED")
            put("chapter_count", track.last_chapter_read.toInt())
        }.toString().toRequestBody("application/json".toMediaType())

        val request = buildAuthenticatedRequest(url)
            .put(requestBody)
            .build()

        client.newCall(request).awaitSuccess()

        track.status = if (hasReadChapters) READING else PLAN_TO_READ
        return track
    }

    override suspend fun search(query: String): List<TrackSearch> {
        val requestBody = buildJsonObject {
            put("page", 1)
            put("sort_order", "MOST_TRENDING")
            put("title_search_query", query)
            put("language", "UNKNOWN")
            putJsonArray("label_ids") {}
            putJsonArray("excluded_label_ids") {}
        }.toString().toRequestBody("application/json".toMediaType())

        val request = okhttp3.Request.Builder()
            .url("$baseUrl/api/novels/filter")
            .post(requestBody)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .addHeader("Origin", "https://www.novellist.co")
            .addHeader("Referer", "https://www.novellist.co/")
            .build()

        return try {
            val response = client.newCall(request).awaitSuccess()
            val responseBody = response.body.string()

            val jsonArray = json.decodeFromString<List<JsonObject>>(responseBody)
            jsonArray.map { obj ->
                val track = TrackSearch.create(id)
                val idString = obj["id"]?.jsonPrimitive?.contentOrNull ?: ""
                track.remote_id = idString.hashCode().toLong().let { if (it < 0) -it else it }
                track.title = obj["english_title"]?.jsonPrimitive?.contentOrNull
                    ?: obj["raw_title"]?.jsonPrimitive?.contentOrNull
                    ?: obj["title"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                track.alternativeTitles = listOfNotNull(
                    obj["english_title"]?.jsonPrimitive?.contentOrNull,
                    obj["raw_title"]?.jsonPrimitive?.contentOrNull,
                    obj["title"]?.jsonPrimitive?.contentOrNull,
                ).distinct()
                track.cover_url = obj["cover_image_link"]?.jsonPrimitive?.contentOrNull
                    ?: obj["image_url"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                track.summary = obj["description"]?.jsonPrimitive?.contentOrNull ?: ""
                val slug = obj["slug"]?.jsonPrimitive?.contentOrNull ?: idString
                track.tracking_url = "https://www.novellist.co/novels/$slug#$idString"
                track.publishing_status = obj["status"]?.jsonPrimitive?.contentOrNull ?: ""
                track
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "NovelList search failed" }
            emptyList()
        }
    }

    override suspend fun refresh(track: Track): Track {
        val uuid = getUuidFromTrack(track)
        if (uuid.isEmpty()) return track

        val url = "$baseUrl/api/users/current/reading-list/$uuid"
        val request = buildAuthenticatedRequest(url)
            .get()
            .build()

        return try {
            val response = client.newCall(request).awaitSuccess()
            with(json) {
                val obj = response.parseAs<JsonObject>()
                track.status = mapStatusFromApi(obj["status"]?.jsonPrimitive?.contentOrNull ?: "IN_PROGRESS")
                track.last_chapter_read = obj["chapter_count"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
                track.score = obj["rating"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
            }
            track
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "NovelList refresh failed" }
            track
        }
    }

    override suspend fun login(username: String, password: String) {
        if (password.isBlank()) {
            throw Exception("Access token is required. Please login via WebView first.")
        }
        saveCredentials(username.ifBlank { "NovelList User" }, password)
    }

    override suspend fun setRemoteLastChapterRead(track: Track, chapterNumber: Int) {
        if (!trackPreferences.novelListMarkChaptersAsRead.get()) return
        super.setRemoteLastChapterRead(track, chapterNumber)
    }

    override suspend fun setRemoteStatus(track: Track, status: Long) {
        if (!trackPreferences.novelListSyncReadingList.get()) return
        super.setRemoteStatus(track, status)
    }

    companion object {
        const val READING = 1L
        const val COMPLETED = 2L
        const val ON_HOLD = 3L
        const val DROPPED = 4L
        const val PLAN_TO_READ = 5L

        const val LOGIN_URL = "https://www.novellist.co/login"
    }
}
