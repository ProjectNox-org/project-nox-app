package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.mapper
import java.net.URLEncoder

enum class ExtractorLinkType {
    VIDEO,
    M3U8,
    DASH,
    TORRENT,
    MAGNET,
    INDIRECT,
}

enum class Qualities(val value: Int) {
    Unknown(0),
    P144(144),
    P240(240),
    P360(360),
    P480(480),
    P720(720),
    P1080(1080),
    P1440(1440),
    P2160(2160),
}

open class ExtractorLink(
    open val source: String,
    open val name: String,
    open val url: String,
    open var referer: String = "",
    open var quality: Int = Qualities.Unknown.value,
    open var type: ExtractorLinkType = ExtractorLinkType.VIDEO,
    open var headers: Map<String, String> = emptyMap(),
    open var extractorData: String? = null,
) {
    val isM3u8: Boolean
        get() = type == ExtractorLinkType.M3U8 || url.contains(".m3u8", ignoreCase = true)
}

abstract class ExtractorApi {
    open val name: String = ""
    open val mainUrl: String = ""
    open val requiresReferer: Boolean = false

    open suspend fun getUrl(
        url: String,
        referer: String? = null,
        subtitleCallback: (SubtitleFile) -> Unit = {},
        callback: (ExtractorLink) -> Unit = {},
    ) {
    }

    open suspend fun getUrl(url: String, referer: String? = null): List<ExtractorLink>? = null
}

object AppUtils {
    fun toJson(obj: Any): String = mapper.writeValueAsString(obj)
}

object StringUtils {
    fun encodeUri(str: String): String = URLEncoder.encode(str, "UTF-8").replace("+", "%20")
}

fun getQualityFromString(quality: String?): Int {
    val q = quality?.trim()?.lowercase().orEmpty()
    if (q.isEmpty()) return Qualities.Unknown.value
    return when {
        "2160" in q || "4k" in q || "uhd" in q -> Qualities.P2160.value
        "1440" in q || "2k" in q -> Qualities.P1440.value
        "1080" in q || "fhd" in q || "fullhd" in q || "full hd" in q -> Qualities.P1080.value
        "720" in q || q == "hd" -> Qualities.P720.value
        "480" in q || q == "sd" -> Qualities.P480.value
        "360" in q -> Qualities.P360.value
        "240" in q -> Qualities.P240.value
        "144" in q -> Qualities.P144.value
        else -> Qualities.Unknown.value
    }
}

/**
 * Clean-room HLS playlist helper matching the binary signature invoked by CloudStream plugins.
 */
class M3u8Helper {
    companion object {
        private val streamInfRes = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)

        suspend fun generateM3u8(
            source: String,
            streamUrl: String,
            referer: String,
            quality: Int? = null,
            headers: Map<String, String> = emptyMap(),
            name: String = source,
        ): List<ExtractorLink> {
            val cleanUrl = streamUrl.trim()
            if (cleanUrl.isBlank()) return emptyList()
            val mergedHeaders = buildMap {
                putAll(headers)
                if (referer.isNotBlank() && keys.none { it.equals("referer", ignoreCase = true) }) {
                    put("Referer", referer)
                }
            }
            val defaultLink = ExtractorLink(
                source = source,
                name = name,
                url = cleanUrl,
                referer = referer,
                quality = quality ?: Qualities.Unknown.value,
                type = ExtractorLinkType.M3U8,
                headers = mergedHeaders,
            )
            return runCatching {
                val resp = com.lagradost.cloudstream3.app.get(
                    cleanUrl,
                    headers = mergedHeaders,
                    referer = referer.ifBlank { null },
                    timeout = 12L,
                )
                if (!resp.isSuccessful || !resp.text.contains("#EXT-X-STREAM-INF")) {
                    return@runCatching listOf(defaultLink)
                }
                val baseUri = java.net.URI(resp.url)
                val out = mutableListOf<ExtractorLink>()
                val lines = resp.text.lines()
                var i = 0
                while (i < lines.size) {
                    val line = lines[i].trim()
                    if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                        val h = streamInfRes.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        var j = i + 1
                        while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) {
                            j++
                        }
                        if (j < lines.size) {
                            val variantRaw = lines[j].trim()
                            val variantUrl = runCatching { baseUri.resolve(variantRaw).toString() }.getOrDefault(variantRaw)
                            val q = h ?: quality ?: Qualities.Unknown.value
                            val label = if (h != null) "$name (${h}p)" else name
                            out.add(
                                ExtractorLink(
                                    source = source,
                                    name = label,
                                    url = variantUrl,
                                    referer = referer,
                                    quality = q,
                                    type = ExtractorLinkType.M3U8,
                                    headers = mergedHeaders,
                                ),
                            )
                        }
                        i = j
                    }
                    i++
                }
                if (out.isNotEmpty()) out.sortedByDescending { it.quality } else listOf(defaultLink)
            }.getOrDefault(listOf(defaultLink))
        }
    }
}
