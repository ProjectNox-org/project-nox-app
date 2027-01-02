@file:JvmName("ExtractorApiKt")
package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.SubtitleFile

private val QUALITY_NUMBER_REGEX = Regex("""(\d{3,4})p?""", RegexOption.IGNORE_CASE)

/**
 * Matches CloudStream3 `ExtractorApiKt.getQualityFromName(String)` ABI signature.
 */
fun getQualityFromName(qualityName: String?): Int {
    val clean = qualityName?.trim()?.lowercase().orEmpty()
    if (clean.isEmpty()) return Qualities.Unknown.value
    val byLabel = getQualityFromString(clean)
    if (byLabel != Qualities.Unknown.value) return byLabel
    val num = QUALITY_NUMBER_REGEX.find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()
    return when {
        num == null -> Qualities.Unknown.value
        num >= 2000 -> Qualities.P2160.value
        num >= 1400 -> Qualities.P1440.value
        num >= 1000 -> Qualities.P1080.value
        num >= 700 -> Qualities.P720.value
        num >= 480 -> Qualities.P480.value
        num >= 360 -> Qualities.P360.value
        num >= 240 -> Qualities.P240.value
        num >= 144 -> Qualities.P144.value
        else -> Qualities.Unknown.value
    }
}

/**
 * Matches CloudStream3 `ExtractorApiKt.INFER_TYPE` sentinel used by `newExtractorLink`.
 */
val INFER_TYPE: ExtractorLinkType = ExtractorLinkType.VIDEO

suspend fun newExtractorLink(
    source: String,
    name: String,
    url: String,
    type: ExtractorLinkType = ExtractorLinkType.VIDEO,
    initializer: suspend ExtractorLink.() -> Unit = {},
): ExtractorLink {
    val resolvedType = if (type == INFER_TYPE) {
        val lo = url.lowercase()
        when {
            lo.contains(".m3u8") -> ExtractorLinkType.M3U8
            lo.contains(".mpd") -> ExtractorLinkType.DASH
            lo.startsWith("magnet:") -> ExtractorLinkType.MAGNET
            else -> ExtractorLinkType.VIDEO
        }
    } else {
        type
    }
    val link = ExtractorLink(
        source = source,
        name = name,
        url = url,
        type = resolvedType,
    )
    link.initializer()
    return link
}

suspend fun loadExtractor(
    url: String,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit,
): Boolean = loadExtractor(url, null, subtitleCallback, callback)

suspend fun loadExtractor(
    url: String,
    referer: String? = null,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit,
): Boolean {
    val cleanUrl = url.trim()
    val matchers = APIHolder.allExtractors.asReversed().filter { ext ->
        val host = ext.mainUrl.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
        host.isNotBlank() && cleanUrl.contains(host, ignoreCase = true)
    }
    var emitted = false
    for (match in matchers) {
        val ok = runCatching {
            var localEmitted = false
            match.getUrl(cleanUrl, referer, subtitleCallback) { link ->
                localEmitted = true
                callback(link)
            }
            if (!localEmitted) {
                match.getUrl(cleanUrl, referer).orEmpty().forEach { link ->
                    localEmitted = true
                    callback(link)
                }
            }
            localEmitted
        }.getOrDefault(false)
        if (ok) {
            emitted = true
            break
        }
    }
    if (!emitted) {
        val lower = cleanUrl.lowercase()
        val isHls = lower.contains(".m3u8")
        val isDirect = isHls || lower.contains(".mp4") || lower.contains(".mkv") || lower.contains(".webm")
        if (isDirect && (lower.startsWith("https://") || lower.startsWith("http://"))) {
            callback(
                ExtractorLink(
                    source = "Direct",
                    name = if (isHls) "HLS Stream" else "Direct Video",
                    url = cleanUrl,
                    referer = referer ?: "",
                    type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
                ),
            )
            emitted = true
        }
    }
    return emitted
}
