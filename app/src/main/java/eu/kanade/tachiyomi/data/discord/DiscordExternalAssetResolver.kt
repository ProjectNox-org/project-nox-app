// Adapted from Komikku (commit 15610e67e4a13e20f104bc515923ddcdc6a92fdc).
package eu.kanade.tachiyomi.data.discord

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Resolves external cover URLs to Discord proxy assets (`mp:...`) with bounded in-memory caching
 * and batched HTTP requests. Safely skips private URLs and never leaks tokens.
 */
class DiscordExternalAssetResolver(
    private val applicationId: String,
    private val tokenProvider: () -> String,
    private val client: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val endpointOverride: String? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    @Serializable
    data class ExternalAssetResponse(
        val url: String? = null,
        @SerialName("external_asset_path")
        val externalAssetPath: String? = null,
    )

    private data class CachedEntry(
        val resolvedUri: String,
        val expiresAtMs: Long,
    )

    suspend fun resolveAssetUri(imageUrl: String?): String? {
        val cleanUrl = imageUrl?.trim().orEmpty()
        if (cleanUrl.isBlank()) return null
        if (cleanUrl.startsWith("mp:")) return cleanUrl
        val resolved = resolveAssetUris(listOf(cleanUrl))
        return resolved[cleanUrl]
    }

    suspend fun resolveAssetUris(imageUrls: List<String?>): Map<String, String> = withContext(Dispatchers.IO) {
        val cleanUrls = imageUrls
            .mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }
            .distinct()
        if (cleanUrls.isEmpty()) return@withContext emptyMap()

        val result = LinkedHashMap<String, String>(cleanUrls.size)
        val pending = mutableListOf<String>()
        val now = clockMs()

        for (url in cleanUrls) {
            when {
                url.startsWith("mp:") -> result[url] = url
                DiscordCoverFraming.isTelegramPrivateUrl(url) -> Unit
                !url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true) -> Unit
                else -> {
                    val cached = cache[url]
                    if (cached != null && cached.expiresAtMs > now) {
                        result[url] = cached.resolvedUri
                    } else {
                        if (cached != null) cache.remove(url)
                        pending += url
                    }
                }
            }
        }

        if (pending.isEmpty()) return@withContext result

        val cleanAppId = applicationId.trim()
        if (!DiscordOAuthClient.isValidApplicationId(cleanAppId)) return@withContext result
        val token = tokenProvider().trim()
        if (token.isBlank()) return@withContext result
        if (now < rateLimitCooldownUntilMs.get()) return@withContext result

        val endpoint = endpointOverride ?: "https://discord.com/api/v9/applications/$cleanAppId/external-assets"
        val payload = JSONObject().put("urls", JSONArray(pending)).toString()
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", token)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        runCatching {
            client.newCall(req).execute().use { res ->
                if (res.code == 429) {
                    val retryAfterMs = (res.header("Retry-After")?.toDoubleOrNull()?.times(1000L)?.toLong() ?: 15_000L)
                        .coerceIn(5_000L, 60_000L)
                    rateLimitCooldownUntilMs.set(clockMs() + retryAfterMs)
                    logcat(LogPriority.WARN) { "[DiscordExternalAsset] HTTP 429 cooldown ${retryAfterMs}ms" }
                    return@use
                }
                if (!res.isSuccessful) {
                    logcat(LogPriority.WARN) { "[DiscordExternalAsset] HTTP ${res.code}" }
                    return@use
                }
                val body = res.body?.string().orEmpty()
                val items = json.decodeFromString<List<ExternalAssetResponse>>(body)
                val expiry = clockMs() + CACHE_TTL_MS
                items.forEachIndexed { index, item ->
                    val rawPath = item.externalAssetPath
                        ?.takeIf { it.isNotBlank() && !it.contains("external/Not Found", ignoreCase = true) }
                        ?: return@forEachIndexed
                    val normalized = if (rawPath.startsWith("mp:")) rawPath else "mp:$rawPath"
                    val keyUrl = item.url?.trim()?.takeIf { it.isNotBlank() } ?: pending.getOrNull(index) ?: return@forEachIndexed
                    cacheResolved(keyUrl, normalized, expiry)
                    result[keyUrl] = normalized
                    // Also cache under original requested URL if server returned a canonicalized string
                    pending.getOrNull(index)?.let { requestedUrl ->
                        if (requestedUrl != keyUrl) {
                            cacheResolved(requestedUrl, normalized, expiry)
                            result[requestedUrl] = normalized
                        }
                    }
                }
            }
        }.onFailure {
            logcat(LogPriority.WARN) { "[DiscordExternalAsset] Failed: ${it::class.simpleName}" }
        }

        result
    }

    private fun cacheResolved(url: String, resolvedUri: String, expiresAtMs: Long) {
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val now = System.currentTimeMillis()
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.expiresAtMs <= now) {
                    iterator.remove()
                }
            }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.entries.firstOrNull()?.key?.let { cache.remove(it) }
            }
        }
        cache[url] = CachedEntry(resolvedUri = resolvedUri, expiresAtMs = expiresAtMs)
    }

    companion object {
        private const val CACHE_TTL_MS = 30L * 60L * 1000L
        internal const val MAX_CACHE_ENTRIES = 256
        private val cache = ConcurrentHashMap<String, CachedEntry>()
        private val rateLimitCooldownUntilMs = AtomicLong(0L)

        fun clearCache() {
            cache.clear()
        }

        internal fun currentCacheSizeForTests(): Int = cache.size

        internal fun clearCacheForTests() {
            clearCache()
            rateLimitCooldownUntilMs.set(0L)
        }
    }
}
