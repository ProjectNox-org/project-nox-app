package eu.kanade.tachiyomi.extension.external

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@Serializable
data class StremioResourceSpec(
    val name: String,
    val types: List<String> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
)

@Serializable
data class StremioCatalogSpec(
    val type: String,
    val id: String,
    val name: String = "",
    val supportsSearch: Boolean = false,
    val requiresSearch: Boolean = false,
    val supportsSkip: Boolean = false,
    val extraSupported: List<String> = emptyList(),
    val extraRequired: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
)

@Serializable
data class StremioManifest(
    val id: String,
    val version: String,
    val name: String,
    val description: String = "",
    val logo: String = "",
    val types: List<String> = emptyList(),
    val resources: List<StremioResourceSpec> = emptyList(),
    val catalogs: List<StremioCatalogSpec> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
    val baseUrl: String,
    val manifestUrl: String,
    val sourceId: Long,
) {
    fun supportsResource(name: String): Boolean =
        resources.any { it.name.equals(name, ignoreCase = true) }

    /** Returns browsable catalogs (excluding search-only catalogs like FenixFlix `busca_fenix`). */
    fun browsableCatalogs(): List<StremioCatalogSpec> = catalogs.filterNot { it.requiresSearch }

    /** Returns search-capable catalogs (preferring dedicated search catalogs first). */
    fun searchCatalogs(): List<StremioCatalogSpec> =
        catalogs.filter { it.supportsSearch }.sortedByDescending { it.requiresSearch }
}

@Serializable
data class StremioMetaPreview(
    val id: String,
    val type: String,
    val name: String,
    val poster: String = "",
    val background: String = "",
    val logo: String = "",
    val posterShape: String = "poster",
    val releaseInfo: String = "",
    val imdbRating: String = "",
    val description: String = "",
) {
    fun bestPosterUrl(): String =
        poster.trim().ifBlank { background.trim() }.ifBlank { logo.trim() }
}

@Serializable
data class StremioVideoItem(
    val id: String,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val released: String = "",
    val overview: String = "",
    val thumbnail: String = "",
)

@Serializable
data class StremioMetaDetail(
    val id: String,
    val type: String,
    val name: String,
    val poster: String = "",
    val background: String = "",
    val logo: String = "",
    val description: String = "",
    val genres: List<String> = emptyList(),
    val releaseInfo: String = "",
    val imdbRating: String = "",
    val runtime: String = "",
    val cast: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    val writer: List<String> = emptyList(),
    val country: String = "",
    val status: String = "",
    val website: String = "",
    val videos: List<StremioVideoItem> = emptyList(),
)

@Serializable
data class StremioStreamItem(
    val title: String,
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val isTorrentInfoHash: Boolean = false,
    val infoHash: String = "",
    val unsupportedReason: String? = null,
    val name: String = "",
    val qualityLabel: String = "",
    val audioLanguages: List<String> = emptyList(),
    val externalUrl: String = "",
    val filename: String = "",
    val subtitles: List<StremioSubtitleItem> = emptyList(),
)

@Serializable
data class StremioSubtitleItem(
    val id: String,
    val url: String,
    val lang: String,
)

/**
 * Clean-room HTTP client for the open Stremio Addon Protocol (`manifest.json`, `/catalog`,
 * `/meta`, `/stream`, `/subtitles`). Shared by Stremio add-ons and Nuvio HTTP add-ons.
 */
class StremioAddonClient(
    private val httpClient: OkHttpClient = sharedHttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun canonicalizeManifestUrl(rawUrl: String): String {
        val valid = ExternalUrlGuard.normalizeAndValidate(rawUrl).trimEnd('/')
        return if (valid.endsWith("/manifest.json", ignoreCase = true)) valid else "$valid/manifest.json"
    }

    fun fetchManifest(rawUrl: String): StremioManifest {
        val manifestUrl = canonicalizeManifestUrl(rawUrl)
        val body = getBounded(manifestUrl)
        return parseManifest(manifestUrl, body)
    }

    fun parseManifest(manifestUrl: String, body: String): StremioManifest {
        val obj = json.parseToJsonElement(body).jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        require(id.isNotBlank() && name.isNotBlank() && version.isNotBlank()) {
            "Stremio manifest missing required id/name/version"
        }
        val baseUrl = manifestUrl.substringBeforeLast("/manifest.json", missingDelimiterValue = manifestUrl).trimEnd('/')
        val types = (obj["types"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val idPrefixes = (obj["idPrefixes"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val resources = (obj["resources"] as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.let { StremioResourceSpec(name = it, types = types, idPrefixes = idPrefixes) }
                is JsonObject -> {
                    val rName = el["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val rTypes = (el["types"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty().ifEmpty { types }
                    val rPref = (el["idPrefixes"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty().ifEmpty { idPrefixes }
                    StremioResourceSpec(name = rName, types = rTypes, idPrefixes = rPref)
                }
                else -> null
            }
        }.orEmpty()
        val catalogs = (obj["catalogs"] as? JsonArray)?.mapNotNull { el ->
            val co = el as? JsonObject ?: return@mapNotNull null
            val cType = co["type"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val cId = co["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val cName = co["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val extraArr = co["extra"] as? JsonArray
            val extraSupported = extraArr?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }.orEmpty()
            val extraRequired = extraArr?.mapNotNull { extra ->
                val eo = extra as? JsonObject ?: return@mapNotNull null
                val req = eo["isRequired"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true
                if (req) eo["name"]?.jsonPrimitive?.contentOrNull else null
            }.orEmpty()
            val supportsSearch = extraSupported.any { it.equals("search", ignoreCase = true) } ||
                (co["extraSupported"] as? JsonArray)?.any { it.jsonPrimitive.contentOrNull.equals("search", ignoreCase = true) } == true
            val requiresSearch = extraRequired.any { it.equals("search", ignoreCase = true) } ||
                (co["extraRequired"] as? JsonArray)?.any { it.jsonPrimitive.contentOrNull.equals("search", ignoreCase = true) } == true
            val supportsSkip = extraSupported.any { it.equals("skip", ignoreCase = true) } ||
                (co["extraSupported"] as? JsonArray)?.any { it.jsonPrimitive.contentOrNull.equals("skip", ignoreCase = true) } == true
            val genres = buildList {
                extraArr?.forEach { extra ->
                    val eo = extra as? JsonObject ?: return@forEach
                    if (eo["name"]?.jsonPrimitive?.contentOrNull.equals("genre", ignoreCase = true)) {
                        (eo["options"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
                            ?.forEach { g -> if (g !in this) add(g) }
                    }
                }
                (co["genres"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
                    ?.forEach { g -> if (g !in this) add(g) }
            }
            StremioCatalogSpec(
                type = cType,
                id = cId,
                name = cName,
                supportsSearch = supportsSearch,
                requiresSearch = requiresSearch,
                supportsSkip = supportsSkip,
                extraSupported = extraSupported,
                extraRequired = extraRequired,
                genres = genres,
            )
        }.orEmpty()

        return StremioManifest(
            id = id,
            version = version,
            name = name,
            description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            logo = obj["logo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            types = types,
            resources = resources,
            catalogs = catalogs,
            idPrefixes = idPrefixes,
            baseUrl = baseUrl,
            manifestUrl = manifestUrl,
            sourceId = ExternalSourceId.compute(ExternalRepoFormat.STREMIO, id),
        )
    }

    fun fetchCatalog(
        manifest: StremioManifest,
        type: String,
        catalogId: String,
        search: String? = null,
        skip: Int = 0,
        genre: String? = null,
    ): List<StremioMetaPreview> {
        val extras = buildList {
            if (!search.isNullOrBlank()) add("search=${encodeSegment(search)}")
            if (!genre.isNullOrBlank() && !genre.equals("all", ignoreCase = true)) add("genre=${encodeSegment(genre)}")
            if (skip > 0) add("skip=$skip")
        }
        val url = if (extras.isEmpty()) {
            "${manifest.baseUrl}/catalog/${encodeSegment(type)}/${encodeSegment(catalogId)}.json"
        } else {
            "${manifest.baseUrl}/catalog/${encodeSegment(type)}/${encodeSegment(catalogId)}/${extras.joinToString("&")}.json"
        }
        val obj = json.parseToJsonElement(getBounded(url)).jsonObject
        return (obj["metas"] as? JsonArray)?.mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val id = m["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = m["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            StremioMetaPreview(
                id = id,
                type = m["type"]?.jsonPrimitive?.contentOrNull ?: type,
                name = name,
                poster = m["poster"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                background = m["background"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                logo = m["logo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                posterShape = m["posterShape"]?.jsonPrimitive?.contentOrNull ?: "poster",
                releaseInfo = m["releaseInfo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                imdbRating = m["imdbRating"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                description = m["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.orEmpty()
    }

    fun fetchMeta(manifest: StremioManifest, type: String, id: String): StremioMetaDetail {
        val url = "${manifest.baseUrl}/meta/${encodeSegment(type)}/${encodeSegment(id)}.json"
        val obj = json.parseToJsonElement(getBounded(url)).jsonObject
        val m = obj["meta"]?.jsonObject ?: throw IllegalStateException("Stremio meta response missing 'meta' object")
        val videos = (m["videos"] as? JsonArray)?.mapNotNull { el ->
            val vo = el as? JsonObject ?: return@mapNotNull null
            val vid = vo["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            StremioVideoItem(
                id = vid,
                title = vo["title"]?.jsonPrimitive?.contentOrNull ?: vo["name"]?.jsonPrimitive?.contentOrNull ?: vid,
                season = vo["season"]?.jsonPrimitive?.intOrNull,
                episode = vo["episode"]?.jsonPrimitive?.intOrNull,
                released = vo["released"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                overview = vo["overview"]?.jsonPrimitive?.contentOrNull
                    ?: vo["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                thumbnail = vo["thumbnail"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.orEmpty()
        val genresList = (m["genres"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.takeIf { it.isNotEmpty() }
            ?: (m["genre"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val strList = { k: String -> (m[k] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotBlank) }.orEmpty() }
        val imdb = m["imdbRating"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val website = extractLegitimateWebUrl(m)
        return StremioMetaDetail(
            id = m["id"]?.jsonPrimitive?.contentOrNull ?: id,
            type = m["type"]?.jsonPrimitive?.contentOrNull ?: type,
            name = m["name"]?.jsonPrimitive?.contentOrNull ?: id,
            poster = m["poster"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            background = m["background"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            logo = m["logo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            description = m["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            genres = genresList,
            releaseInfo = m["releaseInfo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            imdbRating = imdb,
            runtime = m["runtime"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cast = strList("cast"),
            director = strList("director"),
            writer = strList("writer"),
            country = m["country"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            status = m["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            website = website,
            videos = videos,
        )
    }

    fun fetchStreams(manifest: StremioManifest, type: String, videoId: String): List<StremioStreamItem> {
        val url = "${manifest.baseUrl}/stream/${encodeSegment(type)}/${encodeSegment(videoId)}.json"
        val obj = json.parseToJsonElement(getBounded(url)).jsonObject
        return parseStreamsResponse(obj)
    }

    fun parseStreamsBody(body: String): List<StremioStreamItem> {
        val obj = json.parseToJsonElement(body).jsonObject
        return parseStreamsResponse(obj)
    }

    private fun parseStreamsResponse(obj: JsonObject): List<StremioStreamItem> {
        return (obj["streams"] as? JsonArray)?.mapNotNull { el ->
            val so = el as? JsonObject ?: return@mapNotNull null
            val name = so["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val rawTitle = so["title"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: so["description"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: ""
            val title = rawTitle.ifBlank { name }.ifBlank { "Stream" }
            val streamUrl = so["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val externalUrl = so["externalUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val infoHash = so["infoHash"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val hints = so["behaviorHints"] as? JsonObject
            val filename = hints?.get("filename")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val resolution = so["resolution"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val qualityLabel = resolution.ifBlank {
                filename.ifBlank {
                    Regex("""\b(2160p|4K|1440p|1080p|720p|480p|360p)\b""", RegexOption.IGNORE_CASE)
                        .find("$name $title")?.value.orEmpty()
                }
            }
            val audioLanguages = (so["audioLanguages"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
                .orEmpty()
            val headers = hints
                ?.get("proxyHeaders")?.let { it as? JsonObject }
                ?.get("request")?.let { it as? JsonObject }
                ?.entries
                ?.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }
                ?.toMap()
                .orEmpty()
            val inlineSubs = (so["subtitles"] as? JsonArray)?.mapNotNull { subEl ->
                val subObj = subEl as? JsonObject ?: return@mapNotNull null
                val sUrl = subObj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (sUrl.isBlank()) return@mapNotNull null
                StremioSubtitleItem(
                    id = subObj["id"]?.jsonPrimitive?.contentOrNull ?: sUrl,
                    url = sUrl,
                    lang = subObj["lang"]?.jsonPrimitive?.contentOrNull ?: "und",
                )
            }.orEmpty()

            when {
                streamUrl.startsWith("https://") || streamUrl.startsWith("http://") -> StremioStreamItem(
                    title = title,
                    url = streamUrl,
                    headers = headers,
                    name = name,
                    qualityLabel = qualityLabel,
                    audioLanguages = audioLanguages,
                    externalUrl = externalUrl,
                    filename = filename,
                    subtitles = inlineSubs,
                )
                infoHash.isNotBlank() -> StremioStreamItem(
                    title = title,
                    isTorrentInfoHash = true,
                    infoHash = infoHash,
                    unsupportedReason = "Torrent infoHash requires an external/P2P engine not enabled in this build",
                    name = name,
                    qualityLabel = qualityLabel,
                    audioLanguages = audioLanguages,
                    filename = filename,
                )
                else -> null
            }
        }.orEmpty()
    }

    fun fetchSubtitles(manifest: StremioManifest, type: String, videoId: String): List<StremioSubtitleItem> {
        val url = "${manifest.baseUrl}/subtitles/${encodeSegment(type)}/${encodeSegment(videoId)}.json"
        val obj = json.parseToJsonElement(getBounded(url)).jsonObject
        return (obj["subtitles"] as? JsonArray)?.mapNotNull { el ->
            val so = el as? JsonObject ?: return@mapNotNull null
            val id = so["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val subUrl = so["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val lang = so["lang"]?.jsonPrimitive?.contentOrNull ?: "und"
            StremioSubtitleItem(id = id, url = subUrl, lang = lang)
        }.orEmpty()
    }

    private fun getBounded(url: String): String {
        val safeUrl = ExternalUrlGuard.normalizeAndValidate(url)
        val req = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) ProjectNox/0.4.1 Mobile Safari/537.36")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} fetching $safeUrl")
            }
            val bytes = resp.body.bytes()
            require(bytes.size <= ExternalUrlGuard.MAX_MANIFEST_BYTES) {
                "Response exceeds ${ExternalUrlGuard.MAX_MANIFEST_BYTES / (1024 * 1024)} MiB safety limit"
            }
            require(!ExternalUrlGuard.isHtmlOrXmlPayload(bytes)) {
                "Received HTML/XML instead of JSON from $safeUrl"
            }
            return bytes.toString(StandardCharsets.UTF_8)
        }
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

    companion object {
        val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    try {
                        ExternalUrlGuard.normalizeAndValidate(chain.request().url.toString())
                    } catch (e: IllegalArgumentException) {
                        throw java.io.IOException(e.message ?: "Redirect URL rejected", e)
                    }
                    chain.proceed(chain.request())
                }
                .build()
        }

        internal fun extractLegitimateWebUrl(meta: JsonObject): String {
            fun safeHttp(raw: String?): String? {
                val t = raw?.trim().orEmpty()
                if (t.isBlank()) return null
                return if (t.startsWith("https://", ignoreCase = true) || t.startsWith("http://", ignoreCase = true)) {
                    runCatching {
                        val u = java.net.URI(t)
                        if (!u.host.isNullOrBlank()) t else null
                    }.getOrNull()
                } else {
                    null
                }
            }
            for (k in listOf("website", "homepage", "webUrl")) {
                safeHttp(meta[k]?.jsonPrimitive?.contentOrNull)?.let { return it }
            }
            (meta["links"] as? JsonArray)?.forEach { el ->
                val lo = el as? JsonObject ?: return@forEach
                val cat = lo["category"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (!cat.equals("share", ignoreCase = true)) {
                    safeHttp(lo["url"]?.jsonPrimitive?.contentOrNull)?.let { return it }
                }
            }
            return ""
        }
    }
}
