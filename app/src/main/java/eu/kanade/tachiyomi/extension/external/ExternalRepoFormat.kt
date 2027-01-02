package eu.kanade.tachiyomi.extension.external

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Supported external audiovisual repository / add-on ecosystems for Project Nox.
 *
 * Clean-room unified contract (Option C): one entry point under Browse -> Anime -> Extensions
 * with automatic format detection and manual fallback when ambiguous.
 */
enum class ExternalRepoFormat(val id: String, val badgeLabel: String) {
    ANIYOMI("aniyomi", "Aniyomi"),
    STREMIO("stremio", "Stremio"),
    NUVIO_JS("nuvio_js", "Nuvio JS"),
    CLOUDSTREAM("cloudstream", "CloudStream"),
}

/**
 * Deterministic 64-bit source ID generator with namespace prefix so homonymous providers
 * across Aniyomi, CloudStream, Nuvio JS, and Stremio can never collide.
 *
 * Sets bit 63 = 1 (matching `AnimeHttpSource.ANIME_ID_FLAG`) to isolate audiovisual sources
 * from Manga/Novel positive 63-bit IDs.
 */
object ExternalSourceId {
    const val ANIME_NAMESPACE_BIT: Long = Long.MIN_VALUE

    fun compute(format: ExternalRepoFormat, rawKey: String): Long {
        val namespaced = "${format.id}:${rawKey.trim().lowercase()}"
        val digest = MessageDigest.getInstance("MD5").digest(namespaced.toByteArray(StandardCharsets.UTF_8))
        var acc = 0L
        for (i in 0 until 8) {
            acc = (acc shl 8) or (digest[i].toLong() and 0xFFL)
        }
        return acc or ANIME_NAMESPACE_BIT
    }
}

/**
 * Strict URL validation shared by Stremio, Nuvio JS, and CloudStream clients.
 * Allows HTTPS everywhere and plain HTTP only for loopback test servers (`127.0.0.1`/`localhost`/`[::1]`).
 */
object ExternalUrlGuard {
    const val MAX_MANIFEST_BYTES: Long = 10L * 1024L * 1024L
    const val MAX_PLUGIN_ARCHIVE_BYTES: Long = 32L * 1024L * 1024L

    fun normalizeAndValidate(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotBlank()) { "Repository or add-on URL must not be empty" }
        require(trimmed.none { ch -> ch.isWhitespace() || ch.code < 0x20 || ch.code == 0x7F }) {
            "Repository or add-on URL must not contain whitespace or control characters"
        }
        val normalized = if (trimmed.startsWith("stremio://", ignoreCase = true)) {
            "https://" + trimmed.substring("stremio://".length)
        } else {
            trimmed
        }
        val schemeEnd = normalized.indexOf("://")
        require(schemeEnd > 0) { "Invalid URL scheme" }
        val rawScheme = normalized.substring(0, schemeEnd).lowercase()
        require(rawScheme == "https" || rawScheme == "http") {
            "Only HTTPS URLs are permitted (HTTP allowed only for localhost tests)"
        }
        val parsed = normalized.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid URL format")
        val host = parsed.host.lowercase()
        require(host.isNotBlank()) { "Invalid URL host" }
        require(parsed.port in 1..65535) { "Invalid URL port" }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "Embedded URL credentials are not permitted"
        }
        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        require(parsed.isHttps || (!parsed.isHttps && isLoopback)) {
            "Only HTTPS URLs are permitted (HTTP allowed only for localhost tests)"
        }
        return normalized
    }

    fun isHtmlOrXmlPayload(bytes: ByteArray): Boolean {
        for (b in bytes) {
            val c = b.toInt().toChar()
            if (c.isWhitespace()) continue
            return c == '<'
        }
        return false
    }
}

/**
 * Auto-detects the ecosystem format from URL hints and response payload structure.
 */
object ExternalRepoFormatDetector {
    fun detect(url: String, body: String): ExternalRepoFormat? {
        val trimmed = body.trimStart()
        if (trimmed.startsWith("<")) {
            throw IllegalArgumentException("Received HTML/XML instead of a valid repository manifest")
        }
        val lowerUrl = url.lowercase()
        val lowerBody = trimmed.lowercase()

        // 1. CloudStream repo.json (`pluginLists`) or direct plugins.json (`.cs3` + `internalName`)
        if (trimmed.startsWith("{") && "\"pluginlists\"" in lowerBody) {
            return ExternalRepoFormat.CLOUDSTREAM
        }
        if (trimmed.startsWith("[") && ".cs3" in lowerBody && "\"internalname\"" in lowerBody) {
            return ExternalRepoFormat.CLOUDSTREAM
        }

        // 2. Nuvio JS plugin repository manifest (JS scripts referenced via `providers`/`scrapers`/`plugins` + `.js`/`scriptUrl`/`filename`)
        // Checked before Stremio because real Nuvio JS repos also end in `/manifest.json`.
        val hasStremioResources = "\"resources\"" in lowerBody
        val hasNuvioContainer =
            "\"providers\"" in lowerBody || "\"scrapers\"" in lowerBody || "\"plugins\"" in lowerBody
        val hasNuvioScriptHint =
            ".js" in lowerBody || "\"scripturl\"" in lowerBody || "\"filename\"" in lowerBody
        if (trimmed.startsWith("{") && hasNuvioContainer && (hasNuvioScriptHint || "\"scrapers\"" in lowerBody) && !hasStremioResources) {
            return ExternalRepoFormat.NUVIO_JS
        }
        if (trimmed.startsWith("[") && ".js" in lowerBody && "\"url\"" in lowerBody) {
            return ExternalRepoFormat.NUVIO_JS
        }

        // 3. Stremio manifest.json (also covers Nuvio HTTP add-ons — single shared engine!)
        if (trimmed.startsWith("{") &&
            hasStremioResources &&
            "\"types\"" in lowerBody &&
            "\"id\"" in lowerBody &&
            "\"scrapers\"" !in lowerBody &&
            (lowerUrl.endsWith("/manifest.json") || "\"catalogs\"" in lowerBody || "\"idprefixes\"" in lowerBody)
        ) {
            return ExternalRepoFormat.STREMIO
        }

        // 4. Aniyomi legacy index
        if (lowerUrl.endsWith("index.min.json") || lowerUrl.endsWith("index.pb")) {
            return ExternalRepoFormat.ANIYOMI
        }
        if (trimmed.startsWith("[") && "\"apk\"" in lowerBody && "\"pkg\"" in lowerBody) {
            return ExternalRepoFormat.ANIYOMI
        }

        return null
    }
}
