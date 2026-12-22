// Ported & adapted from Nekori (Apache-2.0) / LNReader NovelUpdates implementation for Project Nox.
package eu.kanade.tachiyomi.data.track.novelupdates

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.util.asJsoup
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.FormBody
import okhttp3.Headers
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.domain.track.model.Track as DomainTrack
import tachiyomi.i18n.completed
import tachiyomi.i18n.dropped
import tachiyomi.i18n.on_hold
import tachiyomi.i18n.plan_to_read
import tachiyomi.i18n.reading

/**
 * NovelUpdates tracker implementation (Light Novels only).
 * Website: https://www.novelupdates.com
 */
class NovelUpdates(id: Long) : BaseTracker(id, "NovelUpdates") {

    override val supportsNovelOnly: Boolean = true

    private val baseUrl = "https://www.novelupdates.com"

    override fun getLogo() = R.drawable.ic_tracker_novelupdates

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

    private fun getAuthHeaders(): Headers {
        val cookies = getPassword()
        return Headers.Builder()
            .add("Cookie", cookies)
            .add("Referer", "$baseUrl/")
            .build()
    }

    private suspend fun getNovelId(seriesUrl: String): String? {
        return try {
            val response = client.newCall(GET(seriesUrl, getAuthHeaders())).awaitSuccess()
            val document = response.asJsoup()

            val shortlink = document.select("link[rel=shortlink]").attr("href")
            val shortlinkMatch = Regex("p=(\\d+)").find(shortlink)
            if (shortlinkMatch != null) return shortlinkMatch.groupValues[1]

            val activityLink = document.select("a[href*=activity-stats]").attr("href")
            val activityMatch = Regex("seriesid=(\\d+)").find(activityLink)
            if (activityMatch != null) return activityMatch.groupValues[1]

            val postId = document.select("input#mypostid").attr("value")
            if (postId.isNotEmpty()) return postId

            null
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to get novel ID from $seriesUrl" }
            null
        }
    }

    private suspend fun getReadingListStatus(novelId: String): Long? {
        return try {
            val response = client.newCall(
                GET("$baseUrl/series/?p=$novelId", getAuthHeaders()),
            ).awaitSuccess()
            val document = response.asJsoup()

            val sticon = document.select("div.sticon")
            if (sticon.select("img[src*=addme.png]").isNotEmpty()) {
                return null
            }

            val listLink = sticon.select("span.sttitle a").attr("href")
            val listMatch = Regex("list=(\\d+)").find(listLink)
            listMatch?.groupValues?.get(1)?.toLongOrNull()?.let { listId ->
                when (listId) {
                    0L -> READING
                    1L -> COMPLETED
                    2L -> PLAN_TO_READ
                    3L -> ON_HOLD
                    4L, 5L -> DROPPED
                    else -> READING
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to get NovelUpdates reading list status" }
            null
        }
    }

    private suspend fun getNotesProgress(novelId: String): Int {
        return try {
            val formBody = FormBody.Builder()
                .add("action", "wi_notestagsfic")
                .add("strSID", novelId)
                .build()

            val request = POST(
                "$baseUrl/wp-admin/admin-ajax.php",
                getAuthHeaders(),
                formBody,
            )

            val response = client.newCall(request).awaitSuccess()
            val responseText = response.body.string()
            val cleanedText = responseText.trim().replace(Regex("\\}\\s*0+$"), "}")
            val notesMatch = Regex("\"notes\"\\s*:\\s*\"([^\"]+)\"").find(cleanedText)
            val notes = notesMatch?.groupValues?.get(1) ?: return 0
            val chapterMatch = Regex("total\\s+chapters\\s+read:\\s*(\\d+)", RegexOption.IGNORE_CASE).find(notes)
            chapterMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to get NovelUpdates notes progress" }
            0
        }
    }

    private suspend fun updateNotesProgress(novelId: String, chapters: Int) {
        try {
            val getNotesBody = FormBody.Builder()
                .add("action", "wi_notestagsfic")
                .add("strSID", novelId)
                .build()

            val getRequest = POST(
                "$baseUrl/wp-admin/admin-ajax.php",
                getAuthHeaders(),
                getNotesBody,
            )

            val getResponse = client.newCall(getRequest).awaitSuccess()
            val responseText = getResponse.body.string()
            val cleanedText = responseText.trim().replace(Regex("\\}\\s*0+$"), "}")

            val notesMatch = Regex("\"notes\"\\s*:\\s*\"([^\"]+)\"").find(cleanedText)
            val tagsMatch = Regex("\"tags\"\\s*:\\s*\"([^\"]+)\"").find(cleanedText)
            val existingNotes = notesMatch?.groupValues?.get(1) ?: ""
            val existingTags = tagsMatch?.groupValues?.get(1) ?: ""

            val chapterPattern = Regex("total\\s+chapters\\s+read:\\s*\\d+", RegexOption.IGNORE_CASE)
            val replacement = "total chapters read: $chapters"
            val updatedNotes = if (chapterPattern.containsMatchIn(existingNotes)) {
                existingNotes.replace(chapterPattern, replacement)
            } else {
                if (existingNotes.isEmpty()) {
                    replacement
                } else {
                    "$existingNotes<br/>$replacement"
                }
            }

            val updateBody = FormBody.Builder()
                .add("action", "wi_rlnotes")
                .add("strSID", novelId)
                .add("strNotes", updatedNotes)
                .add("strTags", existingTags)
                .build()

            val updateRequest = POST(
                "$baseUrl/wp-admin/admin-ajax.php",
                getAuthHeaders(),
                updateBody,
            )

            client.newCall(updateRequest).awaitSuccess()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to update NovelUpdates notes progress" }
        }
    }

    private suspend fun moveToList(novelId: String, listId: Long) {
        try {
            val request = GET(
                "$baseUrl/updatelist.php?sid=$novelId&lid=$listId&act=move",
                getAuthHeaders(),
            )
            client.newCall(request).awaitSuccess()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to move NovelUpdates list" }
        }
    }

    private fun statusToListId(status: Long): Long {
        try {
            if (trackPreferences.novelUpdatesUseCustomListMapping.get()) {
                val jsonStr = trackPreferences.novelUpdatesCustomListMapping.get()
                if (jsonStr.isNotEmpty() && jsonStr != "{}") {
                    val mappings = Json.decodeFromString<Map<String, String>>(jsonStr)
                    val listId = mappings[status.toString()]
                    if (listId != null) return listId.toLong()
                }
            }
        } catch (_: Exception) {}

        return when (status) {
            READING -> 0L
            COMPLETED -> 1L
            PLAN_TO_READ -> 2L
            ON_HOLD -> 3L
            DROPPED -> 4L
            else -> 0L
        }
    }

    override suspend fun update(track: Track, didReadChapter: Boolean): Track {
        val novelId = track.remote_id.toString()
        moveToList(novelId, statusToListId(track.status))
        if (track.last_chapter_read > 0) {
            updateNotesProgress(novelId, track.last_chapter_read.toInt())
        }
        return track
    }

    override suspend fun bind(track: Track, hasReadChapters: Boolean): Track {
        val slug = Regex("series/([^/]+)/?").find(track.tracking_url)?.groupValues?.get(1)
        if (slug != null) {
            val novelId = getNovelId("$baseUrl/series/$slug/")
            if (novelId != null) {
                track.remote_id = novelId.toLongOrNull() ?: track.remote_id
            }
        }

        val currentStatus = getReadingListStatus(track.remote_id.toString())
        track.status = currentStatus ?: if (hasReadChapters) READING else PLAN_TO_READ

        val progress = getNotesProgress(track.remote_id.toString())
        if (progress > 0) {
            track.last_chapter_read = progress.toDouble()
        }

        return track
    }

    override suspend fun search(query: String): List<TrackSearch> {
        val encodedQuery = query.replace(" ", "+")
        val url = "$baseUrl/series-finder/?sf=1&sh=$encodedQuery&sort=sdate&order=desc"
        return try {
            val response = client.newCall(GET(url, getAuthHeaders())).awaitSuccess()
            val document = response.asJsoup()
            document.select("div.search_main_box_nu").map { element ->
                val track = TrackSearch.create(id)
                val titleElement = element.select("div.search_title a").first()
                    ?: element.select(".search_title a").first()
                track.title = titleElement?.text()?.trim() ?: ""
                track.tracking_url = titleElement?.attr("href") ?: ""

                val sidSpan = element.select("span[id^=sid]").first()
                val sidId = sidSpan?.attr("id")
                val numericId = sidId?.let {
                    Regex("sid(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull()
                }

                val slug = track.tracking_url.let {
                    Regex("series/([^/]+)/?").find(it)?.groupValues?.get(1) ?: ""
                }

                track.remote_id = numericId ?: slug.hashCode().toLong().let { if (it < 0) -it else it }

                val coverImg = element.select("div.search_img_nu img, .search_img_nu img").first()
                track.cover_url = coverImg?.attr("src")?.let { src ->
                    if (src.startsWith("http")) src else "$baseUrl$src"
                } ?: ""

                val descContainer = element.select("div.search_body_nu").first()
                val hiddenText = descContainer?.select(".testhide")?.text() ?: ""
                val visibleText = descContainer?.text()?.replace(hiddenText, "")?.trim() ?: ""
                track.summary = (visibleText + " " + hiddenText)
                    .replace("... more>>", "")
                    .replace("<<less", "")
                    .replace(Regex("\\s+"), " ")
                    .trim()

                val genreText = element.select("div.search_genre, .search_genre").text()
                track.publishing_status = when {
                    genreText.contains("Completed", ignoreCase = true) -> "Completed"
                    genreText.contains("Ongoing", ignoreCase = true) -> "Ongoing"
                    else -> ""
                }
                track
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "NovelUpdates search failed" }
            emptyList()
        }
    }

    override suspend fun refresh(track: Track): Track {
        val novelId = track.remote_id.toString()
        val status = getReadingListStatus(novelId)
        if (status != null) {
            track.status = status
        }
        val progress = getNotesProgress(novelId)
        if (progress > 0) {
            track.last_chapter_read = progress.toDouble()
        }
        return track
    }

    suspend fun getAvailableReadingLists(): List<Pair<String, String>> {
        return try {
            val response = client.newCall(
                GET("$baseUrl/reading-list/", getAuthHeaders()),
            ).awaitSuccess()
            val document = response.asJsoup()
            val lists = mutableListOf<Pair<String, String>>()

            document.select("div#cssmenu li a").forEach { link ->
                val href = link.attr("href")
                val text = link.text().trim()
                if (href.contains("reading-list/?list=")) {
                    val listId = Regex("list=(\\d+)").find(href)?.groupValues?.get(1)
                    if (listId != null && text.isNotEmpty()) {
                        lists.add(Pair(listId, text))
                    }
                }
            }

            if (lists.isEmpty()) {
                document.select("div.sticon select.stmove option").forEach { option ->
                    val value = option.attr("value")
                    val text = option.text().trim()
                    if (value.isNotEmpty() && value != "---" && value != "Select..." && text.isNotEmpty()) {
                        lists.add(Pair(value, text))
                    }
                }
            }

            lists
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to get NovelUpdates reading lists" }
            emptyList()
        }
    }

    override suspend fun login(username: String, password: String) {
        saveCredentials(username, password)
    }

    override suspend fun setRemoteLastChapterRead(track: Track, chapterNumber: Int) {
        if (!trackPreferences.novelUpdatesMarkChaptersAsRead.get()) return
        super.setRemoteLastChapterRead(track, chapterNumber)
    }

    override suspend fun setRemoteStatus(track: Track, status: Long) {
        if (!trackPreferences.novelUpdatesSyncReadingList.get()) return
        super.setRemoteStatus(track, status)
    }

    companion object {
        const val READING = 1L
        const val COMPLETED = 2L
        const val ON_HOLD = 3L
        const val DROPPED = 4L
        const val PLAN_TO_READ = 5L

        const val LOGIN_URL = "https://www.novelupdates.com/login/"
    }
}
