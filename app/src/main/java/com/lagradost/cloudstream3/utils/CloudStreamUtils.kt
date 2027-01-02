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

/**
 * Clean-room isolated DataStore shim for CloudStream plugins (e.g. Netcinez).
 * Never touches host app preferences or secrets.
 */
object DataStore {
    const val PREFERENCES_NAME: String = "nox_cs3_datastore"
    val mapper get() = com.lagradost.cloudstream3.mapper
    private val memory = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun android.content.Context.getSharedPrefs(): android.content.SharedPreferences =
        getSharedPreferences(PREFERENCES_NAME, android.content.Context.MODE_PRIVATE)

    fun getFolderName(folder: String, path: String): String = "$folder/$path"

    fun android.content.Context.removeKey(path: String) {
        memory.remove(path)
        getSharedPrefs().edit().remove(path).apply()
    }

    fun android.content.Context.removeKey(folder: String, path: String) {
        removeKey(getFolderName(folder, path))
    }

    fun android.content.Context.containsKey(path: String): Boolean =
        memory.containsKey(path) || getSharedPrefs().contains(path)

    fun android.content.Context.containsKey(folder: String, path: String): Boolean =
        containsKey(getFolderName(folder, path))

    fun android.content.Context.setKey(path: String, value: Any?) {
        if (value == null) {
            removeKey(path)
            return
        }
        memory[path] = value
        runCatching {
            getSharedPrefs().edit().putString(path, mapper.writeValueAsString(value)).apply()
        }
    }

    fun android.content.Context.setKey(folder: String, path: String, value: Any?) {
        setKey(getFolderName(folder, path), value)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> android.content.Context.getKey(path: String, valueType: Class<T>): T? {
        (memory[path] as? T)?.let { return it }
        val raw = getSharedPrefs().getString(path, null) ?: return null
        return runCatching { mapper.readValue(raw, valueType) }.getOrNull()
    }

    inline fun <reified T : Any> android.content.Context.getKey(path: String, defVal: T? = null): T? =
        getKey(path, T::class.java) ?: defVal

    inline fun <reified T : Any> android.content.Context.getKey(folder: String, path: String, defVal: T? = null): T? =
        getKey(getFolderName(folder, path), T::class.java) ?: defVal
}

/**
 * Clean-room bounded Dean Edwards JS packer unpacker (`eval(function(p,a,c,k,e,d)...)`).
 * Performs deterministic string substitution only — never executes JavaScript.
 */
class JsUnpacker(private val packedJS: String?) {
    private val packedRegex = Regex(
        """\}\s*\('((?:\\'|[^'])*)',\s*(\d+),\s*(\d+),\s*'((?:\\'|[^'])*)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL,
    )

    fun detect(): Boolean {
        val src = packedJS ?: return false
        return src.length <= 512_000 && packedRegex.containsMatchIn(src)
    }

    fun unpack(): String? {
        val src = packedJS ?: return null
        if (src.length > 512_000) return null
        val match = packedRegex.find(src) ?: return null
        val payload = match.groupValues[1].replace("\\'", "'").replace("\\\\", "\\")
        val radix = match.groupValues[2].toIntOrNull()?.coerceIn(2, 62) ?: return null
        val count = match.groupValues[3].toIntOrNull()?.coerceIn(0, 20_000) ?: return null
        val symtab = match.groupValues[4].split('|')
        if (symtab.isEmpty()) return null

        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        fun encodeRadix(num: Int): String {
            if (num == 0) return "0"
            var n = num
            val sb = StringBuilder()
            while (n > 0) {
                sb.append(alphabet[n % radix])
                n /= radix
            }
            return sb.reverse().toString()
        }

        val lookup = HashMap<String, String>(count)
        for (i in 0 until minOf(count, symtab.size)) {
            val token = symtab[i]
            if (token.isNotEmpty()) lookup[encodeRadix(i)] = token
        }
        return Regex("""\b\w+\b""").replace(payload) { m -> lookup[m.value] ?: m.value }
    }
}
