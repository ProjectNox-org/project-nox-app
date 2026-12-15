package eu.kanade.tachiyomi.data.track.anilist.dto

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import eu.kanade.tachiyomi.data.track.anilist.AnilistApi
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import java.text.SimpleDateFormat
import java.util.Locale

private val HTML_PARAGRAPH_BREAK_REGEX = Regex("(?is)</p>\\s*<p[^>]*>")
private val HTML_BREAK_REGEX = Regex("(?is)<br\\s*/?>")
private val HTML_BLOCK_END_REGEX = Regex("(?is)</(p|div|li|h[1-6]|tr|blockquote)>")
private val HTML_LIST_ITEM_REGEX = Regex("(?is)<li[^>]*>")
private val HTML_TAG_REGEX = Regex("(?is)<[^>]+>")
private val HTML_NUMERIC_ENTITY_REGEX = Regex("(?i)&#(x?[0-9a-f]+);")
private val HTML_EXCESS_NEWLINES_REGEX = Regex("\\n{3,}")

private val NAMED_HTML_ENTITIES = mapOf(
    "&nbsp;" to " ",
    "&amp;" to "&",
    "&lt;" to "<",
    "&gt;" to ">",
    "&quot;" to "\"",
    "&apos;" to "'",
    "&#39;" to "'",
    "&mdash;" to "—",
    "&ndash;" to "–",
    "&hellip;" to "…",
    "&rsquo;" to "’",
    "&lsquo;" to "‘",
    "&rdquo;" to "”",
    "&ldquo;" to "“",
)

internal fun cleanTrackSummaryHtml(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val withBreaks = raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(HTML_PARAGRAPH_BREAK_REGEX, "\n\n")
        .replace(HTML_BREAK_REGEX, "\n")
        .replace(HTML_BLOCK_END_REGEX, "\n")
        .replace(HTML_LIST_ITEM_REGEX, "\n")
    val stripped = HTML_TAG_REGEX.replace(withBreaks, "")
    var decoded = stripped
    NAMED_HTML_ENTITIES.forEach { (entity, replacement) ->
        if (decoded.contains(entity, ignoreCase = true)) {
            decoded = decoded.replace(entity, replacement, ignoreCase = true)
        }
    }
    decoded = HTML_NUMERIC_ENTITY_REGEX.replace(decoded) { match ->
        val token = match.groupValues[1]
        val codePoint = if (token.startsWith("x", ignoreCase = true)) {
            token.substring(1).toIntOrNull(16)
        } else {
            token.toIntOrNull(10)
        }
        if (codePoint != null && codePoint in 1..0xFFFF) {
            Char(codePoint).toString()
        } else {
            match.value
        }
    }
    return decoded
        .lines()
        .joinToString("\n") { it.trim() }
        .replace(HTML_EXCESS_NEWLINES_REGEX, "\n\n")
        .trim()
}

data class ALManga(
    val remoteId: Long,
    val title: String,
    val imageUrl: String,
    val description: String?,
    val format: String,
    val publishingStatus: String,
    val startDateFuzzy: Long,
    val totalChapters: Long,
    val averageScore: Int,
    val staff: ALStaff,
    val alternativeTitles: List<String> = emptyList(),
) {
    fun toTrack() = TrackSearch.create(TrackerManager.ANILIST).apply {
        remote_id = remoteId
        title = this@ALManga.title
        total_chapters = totalChapters
        cover_url = imageUrl
        summary = cleanTrackSummaryHtml(description)
        alternativeTitles = this@ALManga.alternativeTitles
        score = averageScore.toDouble()
        tracking_url = if (format in listOf("TV", "TV_SHORT", "TV-SHORT", "MOVIE", "SPECIAL", "OVA", "ONA", "MUSIC")) {
            AnilistApi.animeUrl(remote_id)
        } else {
            AnilistApi.mangaUrl(remote_id)
        }
        publishing_status = publishingStatus
        publishing_type = format
        if (startDateFuzzy != 0L) {
            start_date = try {
                val outputDf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                outputDf.format(startDateFuzzy)
            } catch (e: IllegalArgumentException) {
                ""
            }
        }
        staff.edges.forEach {
            val name = it.node.name() ?: return@forEach
            if ("Story" in it.role) authors += name
            if ("Art" in it.role) artists += name
        }
    }
}

data class ALUserManga(
    val libraryId: Long,
    val listStatus: String,
    val scoreRaw: Int,
    val chaptersRead: Int,
    val startDateFuzzy: Long,
    val completedDateFuzzy: Long,
    val manga: ALManga,
    val private: Boolean,
) {
    fun toTrack() = Track.create(TrackerManager.ANILIST).apply {
        remote_id = manga.remoteId
        title = manga.title
        status = toTrackStatus()
        score = scoreRaw.toDouble()
        started_reading_date = startDateFuzzy
        finished_reading_date = completedDateFuzzy
        last_chapter_read = chaptersRead.toDouble()
        library_id = libraryId
        total_chapters = manga.totalChapters
        tracking_url = manga.toTrack().tracking_url
        private = this@ALUserManga.private
    }

    private fun toTrackStatus() = when (listStatus) {
        "CURRENT" -> Anilist.READING
        "COMPLETED" -> Anilist.COMPLETED
        "PAUSED" -> Anilist.ON_HOLD
        "DROPPED" -> Anilist.DROPPED
        "PLANNING" -> Anilist.PLAN_TO_READ
        "REPEATING" -> Anilist.REREADING
        else -> Anilist.PLAN_TO_READ
    }
}
