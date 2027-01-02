package eu.kanade.tachiyomi.extension.external

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@Serializable
data class RegisteredExternalRepo(
    val id: String,
    val url: String,
    val name: String,
    val format: ExternalRepoFormat,
    val enabled: Boolean = true,
    val itemCount: Int = 0,
    val addedAtEpochMs: Long = System.currentTimeMillis(),
)

sealed interface ExternalRepoAddResult {
    data class Stremio(val manifest: StremioManifest, val record: RegisteredExternalRepo) : ExternalRepoAddResult
    data class Nuvio(val manifest: NuvioRepoManifest, val record: RegisteredExternalRepo) : ExternalRepoAddResult
    data class CloudStream(val manifest: CloudStreamRepoManifest, val record: RegisteredExternalRepo) : ExternalRepoAddResult
    data class AniyomiRedirect(val url: String) : ExternalRepoAddResult
}

/**
 * Atomic local store + unified dispatcher for external audiovisual ecosystems
 * (Stremio Addon HTTP, Nuvio JS Plugins, CloudStream `.cs3` repositories).
 *
 * Clean install starts with zero pre-configured repositories. Never persists or syncs secrets.
 */
class ExternalEcosystemManager(
    private val storeFile: File,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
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
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val stremioClient = StremioAddonClient(httpClient)
    private val nuvioParser = NuvioRepoParser(httpClient)
    private val cloudStreamParser = CloudStreamRepoParser(httpClient)

    @Synchronized
    fun listRepos(): List<RegisteredExternalRepo> {
        if (!storeFile.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<List<RegisteredExternalRepo>>(
                storeFile.readText(StandardCharsets.UTF_8).removePrefix("\uFEFF"),
            )
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun setEnabled(repoId: String, enabled: Boolean) {
        val updated = listRepos().map { if (it.id == repoId) it.copy(enabled = enabled) else it }
        persist(updated)
    }

    @Synchronized
    fun removeRepo(repoId: String) {
        val updated = listRepos().filterNot { it.id == repoId }
        persist(updated)
    }

    fun addOrAutoDetect(rawUrl: String, forcedFormat: ExternalRepoFormat? = null): ExternalRepoAddResult {
        val safeUrl = ExternalUrlGuard.normalizeAndValidate(rawUrl)
        val effectiveFormat = forcedFormat ?: run {
            val probeBody = fetchTextBounded(safeUrl)
            ExternalRepoFormatDetector.detect(safeUrl, probeBody)
                ?: throw IllegalArgumentException(
                    "Could not auto-detect repository format. Please select Aniyomi, Stremio, Nuvio JS, or CloudStream manually.",
                )
        }

        return when (effectiveFormat) {
            ExternalRepoFormat.ANIYOMI -> ExternalRepoAddResult.AniyomiRedirect(safeUrl)
            ExternalRepoFormat.STREMIO -> {
                val manifest = stremioClient.fetchManifest(safeUrl)
                val record = RegisteredExternalRepo(
                    id = "stremio:${manifest.id.lowercase()}",
                    url = manifest.manifestUrl,
                    name = manifest.name,
                    format = ExternalRepoFormat.STREMIO,
                    itemCount = manifest.catalogs.size,
                )
                upsert(record)
                ExternalRepoAddResult.Stremio(manifest, record)
            }
            ExternalRepoFormat.NUVIO_JS -> {
                val manifest = nuvioParser.fetchRepository(safeUrl)
                val record = RegisteredExternalRepo(
                    id = "nuvio:${deterministicRepoIdHash(manifest.repoUrl)}",
                    url = manifest.repoUrl,
                    name = manifest.name,
                    format = ExternalRepoFormat.NUVIO_JS,
                    itemCount = manifest.plugins.size,
                )
                upsert(record)
                ExternalRepoAddResult.Nuvio(manifest, record)
            }
            ExternalRepoFormat.CLOUDSTREAM -> {
                val manifest = cloudStreamParser.fetchRepository(safeUrl)
                val record = RegisteredExternalRepo(
                    id = "cloudstream:${deterministicRepoIdHash(manifest.repoUrl)}",
                    url = manifest.repoUrl,
                    name = manifest.name,
                    format = ExternalRepoFormat.CLOUDSTREAM,
                    itemCount = manifest.plugins.size,
                )
                upsert(record)
                ExternalRepoAddResult.CloudStream(manifest, record)
            }
        }
    }

    @Synchronized
    private fun upsert(record: RegisteredExternalRepo) {
        val current = listRepos().filterNot { it.id == record.id || it.url.equals(record.url, ignoreCase = true) }
        persist(current + record)
    }

    private fun persist(repos: List<RegisteredExternalRepo>) {
        storeFile.parentFile?.mkdirs()
        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        tmp.writeText(json.encodeToString(repos), StandardCharsets.UTF_8)
        if (!tmp.renameTo(storeFile)) {
            storeFile.writeText(json.encodeToString(repos), StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    private fun deterministicRepoIdHash(url: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(url.trim().lowercase().toByteArray(StandardCharsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun fetchTextBounded(url: String): String {
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching $url")
            val maxBytes = ExternalUrlGuard.MAX_MANIFEST_BYTES
            val out = java.io.ByteArrayOutputStream()
            resp.body.byteStream().use { input ->
                val buf = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    require(total <= maxBytes) { "Manifest exceeds size limit" }
                    out.write(buf, 0, n)
                }
            }
            val bytes = out.toByteArray()
            val offset = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
            val cleanBytes = if (offset > 0) bytes.copyOfRange(offset, bytes.size) else bytes
            require(!ExternalUrlGuard.isHtmlOrXmlPayload(cleanBytes)) {
                "Received HTML/XML instead of a valid repository manifest"
            }
            return cleanBytes.toString(StandardCharsets.UTF_8)
        }
    }
}
