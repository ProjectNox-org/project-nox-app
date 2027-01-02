package eu.kanade.tachiyomi.extension.external

import android.content.Context
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import dalvik.system.DexClassLoader
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Clean-room compatibility shim and isolated `DexClassLoader` loader for CloudStream `.cs3` archives (Issue #92 + R9).
 * Zero GPL-3.0 implementation code copied from CloudStream.
 */
data class CloudStreamLoadResult(
    val validated: ValidatedCs3Archive,
    val status: CompatibilityStatus,
    val message: String,
    val registeredProviders: List<String> = emptyList(),
) {
    enum class CompatibilityStatus {
        LOADED,
        VALIDATED_METADATA_ONLY,
        BLOCKED_NATIVE_LIBS,
        BLOCKED_INVALID_ARCHIVE,
    }
}

data class Cs3CatalogItem(
    val name: String,
    val url: String,
    val posterUrl: String = "",
    val type: String = "",
)

data class Cs3EpisodeItem(
    val name: String,
    val data: String,
    val season: Int? = null,
    val episode: Int? = null,
    val dubStatus: String? = null,
    val posterUrl: String = "",
    val description: String = "",
    val runTime: Int? = null,
    val date: Long? = null,
)

data class Cs3MainPageSpec(
    val name: String,
    val data: String,
    val horizontalImages: Boolean = false,
)

data class Cs3MainPageResult(
    val items: List<Cs3CatalogItem>,
    val mainPages: List<Cs3MainPageSpec>,
    val hasNextPage: Boolean,
)

data class Cs3LoadDetails(
    val name: String,
    val url: String,
    val plot: String = "",
    val posterUrl: String = "",
    val episodes: List<Cs3EpisodeItem> = emptyList(),
    val type: String = "",
    val year: Int? = null,
    val duration: Int? = null,
    val score: Double? = null,
    val tags: List<String> = emptyList(),
    val showStatus: String = "",
    val backgroundPosterUrl: String = "",
    val webUrl: String = "",
    val isMovie: Boolean = false,
    val isLive: Boolean = false,
    val movieDataUrl: String = "",
)

data class Cs3StreamLink(
    val name: String,
    val source: String,
    val url: String,
    val referer: String = "",
    val isM3u8: Boolean = false,
    val quality: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<Pair<String, String>> = emptyList(),
)

object CloudStreamRuntimeShim {

    private val defaultHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun downloadCs3Archive(
        context: Context,
        rawUrl: String,
        expectedSha256Hex: String? = null,
        httpClient: OkHttpClient = defaultHttp,
    ): File {
        val safeUrl = ExternalUrlGuard.normalizeAndValidate(rawUrl)
        val dir = File(context.applicationContext.filesDir, "external_ecosystems/cs3").apply { mkdirs() }
        val key = sha256Hex(safeUrl.toByteArray(Charsets.UTF_8)).take(20)
        val dst = File(dir, "$key.cs3")
        val tmp = File(dir, "$key.cs3.tmp")
        val req = Request.Builder().url(safeUrl).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} baixando plugin .cs3")
            }
            val bytes = resp.body.bytes()
            require(bytes.size in 1..ExternalUrlGuard.MAX_PLUGIN_ARCHIVE_BYTES.toInt()) {
                "Tamanho do arquivo .cs3 fora do limite permitido (${bytes.size} bytes)."
            }
            if (!expectedSha256Hex.isNullOrBlank()) {
                val expected = expectedSha256Hex.trim().lowercase().removePrefix("sha256-")
                val actual = sha256Hex(bytes)
                require(actual == expected) {
                    "Falha de integridade SHA-256 no .cs3 (esperado ${expected.take(12)}..., obtido ${actual.take(12)}...)."
                }
            }
            tmp.writeBytes(bytes)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                dst.writeBytes(bytes)
                tmp.delete()
            }
        }
        return dst
    }

    fun inspectAndGate(
        cs3File: File,
        allowNativeLibs: Boolean = false,
        context: Context? = null,
    ): CloudStreamLoadResult {
        val archive = try {
            Cs3ArchiveValidator.validate(cs3File)
        } catch (e: Throwable) {
            throw IllegalArgumentException("Blocked unsafe or invalid .cs3 archive: ${e.message}", e)
        }
        if (archive.hasNativeLibs && !allowNativeLibs) {
            return CloudStreamLoadResult(
                validated = archive,
                status = CloudStreamLoadResult.CompatibilityStatus.BLOCKED_NATIVE_LIBS,
                message = "Plugin '${archive.pluginClassName}' contains native .so libraries and is blocked by sandbox policy.",
            )
        }
        if (context == null) {
            return CloudStreamLoadResult(
                validated = archive,
                status = CloudStreamLoadResult.CompatibilityStatus.VALIDATED_METADATA_ONLY,
                message = "Archive validated (SHA-256 ${archive.sha256.take(12)}...). Contexto Android ausente para carregamento DexClassLoader.",
            )
        }
        return try {
            val roFile = File(context.codeCacheDir, "cs3_ro_${archive.sha256.take(16)}.cs3")
            if (!roFile.exists() || roFile.length() != cs3File.length()) {
                val tmp = File(context.codeCacheDir, "cs3_ro_${archive.sha256.take(16)}.tmp")
                cs3File.copyTo(tmp, overwrite = true)
                tmp.setReadOnly()
                if (roFile.exists()) {
                    roFile.setWritable(true)
                    roFile.delete()
                }
                if (!tmp.renameTo(roFile)) {
                    cs3File.copyTo(roFile, overwrite = true)
                }
            }
            // Android 14+ (API 34–37) requires DEX/JAR/CS3 files loaded by DexClassLoader to be read-only.
            roFile.setReadOnly()
            val optDir = File(context.codeCacheDir, "cs3_odex_${archive.sha256.take(16)}").apply { mkdirs() }
            val loader = DexClassLoader(
                roFile.absolutePath,
                optDir.absolutePath,
                null,
                CloudStreamRuntimeShim::class.java.classLoader,
            )
            val beforeNames = APIHolder.allProviders.map { "${it.name}|${it.lang}" }.toSet()
            val cls = loader.loadClass(archive.pluginClassName)
            val instance = cls.getDeclaredConstructor().newInstance()
            val oneArgCtx = cls.methods.firstOrNull {
                it.name == "load" && it.parameterCount == 1 && Context::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            val zeroArgLoad = cls.methods.firstOrNull { it.name == "load" && it.parameterCount == 0 }
            val oneArgLoad = cls.methods.firstOrNull { it.name == "load" && it.parameterCount == 1 }
            when {
                oneArgCtx != null -> oneArgCtx.invoke(instance, context)
                zeroArgLoad != null -> zeroArgLoad.invoke(instance)
                oneArgLoad != null -> oneArgLoad.invoke(instance, context)
            }
            val delta = APIHolder.allProviders
                .filter { "${it.name}|${it.lang}" !in beforeNames }
                .map { it.name }
            val resolved = if (delta.isNotEmpty()) delta else listOf(archive.pluginClassName)
            CloudStreamLoadResult(
                validated = archive,
                status = CloudStreamLoadResult.CompatibilityStatus.LOADED,
                message = "Plugin '${archive.pluginClassName}' carregado via DexClassLoader somente-leitura (SHA-256 ${archive.sha256.take(12)}...).",
                registeredProviders = resolved,
            )
        } catch (t: Throwable) {
            CloudStreamLoadResult(
                validated = archive,
                status = CloudStreamLoadResult.CompatibilityStatus.VALIDATED_METADATA_ONLY,
                message = "Plugin '${archive.pluginClassName}' validado, mas requer APIs adicionais: ${t::class.simpleName}: ${t.message}",
            )
        }
    }

    fun findProvider(providerName: String): MainAPI? {
        val clean = providerName.trim()
        if (clean.isEmpty()) return APIHolder.allProviders.firstOrNull()
        return APIHolder.allProviders.firstOrNull { it.name.trim().equals(clean, ignoreCase = true) }
            ?: APIHolder.allProviders.firstOrNull { it.javaClass.name.contains(clean, ignoreCase = true) }
    }

    /**
     * Ensures a persisted `.cs3` plugin is loaded into the in-process read-only DexClassLoader
     * (recovering transparently after app restart) and returns the matching MainAPI provider.
     */
    fun ensureCs3PluginLoaded(
        context: Context,
        localPath: String,
        providerNames: List<String>,
        fallbackName: String = "",
    ): MainAPI? {
        val candidates = (providerNames + listOf(fallbackName)).map { it.trim() }.filter { it.isNotEmpty() }
        for (c in candidates) {
            findProvider(c)?.let { return it }
        }
        val file = File(localPath)
        if (!file.isFile) return null
        val loaded = inspectAndGate(file, allowNativeLibs = false, context = context)
        if (loaded.status != CloudStreamLoadResult.CompatibilityStatus.LOADED) return null
        for (c in (loaded.registeredProviders + candidates).map { it.trim() }.filter { it.isNotEmpty() }) {
            findProvider(c)?.let { return it }
        }
        return null
    }

    suspend fun fetchMainPageSection(
        provider: MainAPI,
        page: Int = 1,
        sectionName: String? = null,
        sectionData: String? = null,
    ): Cs3MainPageResult {
        val mpSpecs = provider.mainPage.map { Cs3MainPageSpec(it.name, it.data, it.horizontalImages) }
        val req = if (!sectionData.isNullOrBlank()) {
            MainPageRequest(name = sectionName.orEmpty().ifBlank { "Home" }, data = sectionData)
        } else {
            val first = provider.mainPage.firstOrNull()
            if (first != null) {
                MainPageRequest(name = first.name, data = first.data, horizontalImages = first.horizontalImages)
            } else {
                MainPageRequest(name = "Home", data = provider.mainUrl)
            }
        }
        val home = provider.getMainPage(page, req)
        val items = home?.items
            ?.flatMap { it.list }
            ?.distinctBy { it.url }
            ?.map { Cs3CatalogItem(it.name, it.url, it.posterUrl.orEmpty(), it.type?.name.orEmpty()) }
            .orEmpty()
        return Cs3MainPageResult(items = items, mainPages = mpSpecs, hasNextPage = home?.hasNext ?: false)
    }

    suspend fun fetchMainPageOrSearch(
        provider: MainAPI,
        query: String? = null,
        page: Int = 1,
    ): List<Cs3CatalogItem> {
        val cleanQ = query?.trim().orEmpty()
        if (cleanQ.isNotEmpty()) {
            val paged = runCatching { provider.search(cleanQ, page)?.items }.getOrNull()
            val list = paged ?: provider.search(cleanQ).orEmpty()
            return list.map { Cs3CatalogItem(it.name, it.url, it.posterUrl.orEmpty(), it.type?.name.orEmpty()) }
        }
        return fetchMainPageSection(provider, page = page).items
    }

    suspend fun loadDetails(provider: MainAPI, url: String): Cs3LoadDetails {
        val res = provider.load(url) ?: error("Provedor '${provider.name}' não retornou detalhes.")
        val isMovie = res is MovieLoadResponse
        val isLive = res is com.lagradost.cloudstream3.LiveStreamLoadResponse
        val movieDataUrl = when (res) {
            is MovieLoadResponse -> res.dataUrl
            is com.lagradost.cloudstream3.LiveStreamLoadResponse -> res.dataUrl
            else -> ""
        }
        // Preserve Season 0 (Specials) and null (unnumbered) without coercing to 1;
        // do NOT fabricate fake Season 1 / Episode 1 entries for movies or live streams.
        val episodes = when (res) {
            is TvSeriesLoadResponse -> res.episodes.mapIndexed { i, ep ->
                Cs3EpisodeItem(
                    name = ep.name?.takeIf(String::isNotBlank) ?: if (ep.episode != null) "Episódio ${ep.episode}" else "Episódio ${i + 1}",
                    data = ep.data,
                    season = ep.season,
                    episode = ep.episode,
                    posterUrl = ep.posterUrl.orEmpty(),
                    description = ep.description.orEmpty(),
                    runTime = ep.runTime,
                    date = ep.date,
                )
            }
            is AnimeLoadResponse -> res.episodes.entries.flatMap { (dub, list) ->
                list.mapIndexed { i, ep ->
                    Cs3EpisodeItem(
                        name = ep.name?.takeIf(String::isNotBlank) ?: if (ep.episode != null) "Episódio ${ep.episode}" else "Episódio ${i + 1}",
                        data = ep.data,
                        season = ep.season,
                        episode = ep.episode,
                        dubStatus = dub.name,
                        posterUrl = ep.posterUrl.orEmpty(),
                        description = ep.description.orEmpty(),
                        runTime = ep.runTime,
                        date = ep.date,
                    )
                }
            }
            else -> emptyList()
        }
        val bg = when (res) {
            is AnimeLoadResponse -> res.backgroundPosterUrl.orEmpty()
            is TvSeriesLoadResponse -> res.backgroundPosterUrl.orEmpty()
            is MovieLoadResponse -> res.backgroundPosterUrl.orEmpty()
            else -> ""
        }
        val showStatus = when (res) {
            is AnimeLoadResponse -> res.showStatus?.name.orEmpty()
            is TvSeriesLoadResponse -> res.showStatus?.name.orEmpty()
            else -> ""
        }
        val webUrl = res.url.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }.orEmpty()
        return Cs3LoadDetails(
            name = res.name,
            url = res.url,
            plot = res.plot.orEmpty(),
            posterUrl = res.posterUrl.orEmpty(),
            episodes = episodes,
            type = res.type.name,
            year = res.year,
            duration = res.duration,
            score = res.score?.value,
            tags = res.tags.orEmpty(),
            showStatus = showStatus,
            backgroundPosterUrl = bg,
            webUrl = webUrl,
            isMovie = isMovie,
            isLive = isLive,
            movieDataUrl = movieDataUrl,
        )
    }

    suspend fun loadLinks(provider: MainAPI, data: String): List<Cs3StreamLink> {
        val subs = mutableListOf<Pair<String, String>>()
        val links = mutableListOf<Cs3StreamLink>()
        provider.loadLinks(
            data = data,
            isCasting = false,
            subtitleCallback = { sub -> subs.add(sub.lang to sub.url) },
            callback = { link ->
                if (link.url.isNotBlank()) {
                    links.add(
                        Cs3StreamLink(
                            name = link.name,
                            source = link.source,
                            url = link.url,
                            referer = link.referer,
                            isM3u8 = link.isM3u8,
                            quality = link.quality,
                            headers = link.headers,
                            subtitles = subs.toList(),
                        ),
                    )
                }
            },
        )
        return links
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
