package mihon.data.extension.service

import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.model.NetworkNovelCatalog
import okio.BufferedSource
import okio.buffer
import okio.gzip
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Shared parser & validator for Project Nox novel plugin catalogs supporting both:
 * - Gzipped (or raw) Protocol Buffers (`projectnox.novels.catalog.v1.NovelIndex`, e.g. `index.pb`)
 * - Traditional LNReader JSON array manifests (e.g. `plugins.min.json`, `plugins.json`)
 */
class NovelCatalogParser(
    private val json: Json,
    private val protoBuf: ProtoBuf,
) {
    data class ParsedCatalog(
        val storeMetadata: NetworkNovelCatalog?,
        val plugins: List<NetworkNovelCatalog.Plugin>,
        val isProtobuf: Boolean,
    )

    fun parse(source: BufferedSource): ParsedCatalog {
        val boundedRaw = readBounded(source, MAX_COMPRESSED_BYTES)
        if (boundedRaw.isEmpty()) {
            throw IOException("Catalog response is empty")
        }

        val rawPayload = if (isGzipMagic(boundedRaw)) {
            decompressBoundedGzip(boundedRaw, MAX_UNCOMPRESSED_BYTES)
        } else {
            if (boundedRaw.size > MAX_UNCOMPRESSED_BYTES) {
                throw IOException("Catalog payload exceeds size limit")
            }
            boundedRaw
        }

        if (rawPayload.isEmpty()) {
            throw IOException("Decompressed catalog payload is empty")
        }

        val payload = stripUtf8Bom(rawPayload)
        if (payload.isEmpty()) {
            throw IOException("Decompressed catalog payload is empty")
        }

        // Protobuf field 1 (string name) starts with tag byte 0x0A, which equals '\n'.
        // A length byte of 0x3C (60), 0x5B (91), or 0x7B (123) would otherwise be
        // misclassified as HTML/JSON when skipping leading whitespace.
        if (payload[0] == 0x0A.toByte()) {
            val pbAttempt = tryParseNovelProtobufStore(payload)
            if (pbAttempt != null) {
                val catalog = pbAttempt.getOrThrow()
                return ParsedCatalog(
                    storeMetadata = catalog,
                    plugins = catalog.plugins,
                    isProtobuf = true,
                )
            }
        }

        val firstNonWhitespace = firstNonWhitespaceByte(payload)
            ?: throw IOException("Catalog payload contains only whitespace")

        // Reject HTML error pages or XML responses explicitly
        if (firstNonWhitespace == '<'.code.toByte()) {
            throw IllegalArgumentException("Received HTML/XML instead of a valid novel catalog")
        }

        if (firstNonWhitespace == '['.code.toByte()) {
            val rawJson = payload.toString(Charsets.UTF_8)
            val parsed = json.decodeFromString<List<NetworkNovelCatalog.Plugin>>(rawJson)
            val normalized = sanitizeAndDeduplicatePlugins(parsed)
            if (normalized.isEmpty()) {
                throw IllegalArgumentException("Novel JSON catalog contains no valid plugins")
            }
            return ParsedCatalog(
                storeMetadata = null,
                plugins = normalized,
                isProtobuf = false,
            )
        }

        if (firstNonWhitespace == '{'.code.toByte()) {
            throw IllegalArgumentException("Expected novel catalog list or Protobuf, found JSON object")
        }

        val catalog = decodeNovelProtobuf(payload)
        val normalized = sanitizeAndDeduplicatePlugins(catalog.plugins)
        if (normalized.isEmpty()) {
            throw IllegalArgumentException("Novel Protobuf catalog contains no valid plugins")
        }
        return ParsedCatalog(
            storeMetadata = catalog.copy(plugins = normalized),
            plugins = normalized,
            isProtobuf = true,
        )
    }

    /**
     * Decodes [payload] strictly as `projectnox.novels.catalog.v1.NovelIndex` and validates
     * schema compatibility, counts, and mandatory plugin fields.
     */
    fun decodeNovelProtobuf(payload: ByteArray): NetworkNovelCatalog {
        val catalog = protoBuf.decodeFromByteArray<NetworkNovelCatalog>(payload)
        validateSchema(catalog)
        return catalog
    }

    /**
     * Best-effort detector for [ExtensionStoreService] to distinguish a `NovelIndex` protobuf
     * from Mihon/Aniyomi `NetworkExtensionStore` protobuf payloads.
     */
    fun tryParseNovelProtobufStore(payload: ByteArray): Result<NetworkNovelCatalog>? {
        val decoded = runCatching { protoBuf.decodeFromByteArray<NetworkNovelCatalog>(payload) }
            .getOrNull() ?: return null

        // NovelIndex always carries a semantic schemaVersion (field 4) and/or plugins (field 10)
        // whereas Mihon/Aniyomi ExtensionStore stores Contact message at field 4 and never uses schema semver.
        val version = decoded.schemaVersion.trim()
        val hasSemver = SEMVER_REGEX.matches(version)
        val looksLikeNovel = hasSemver || (decoded.plugins.isNotEmpty() && decoded.plugins.all { it.id.isNotBlank() && it.scriptUrl.isNotBlank() })
        if (!looksLikeNovel) return null

        return runCatching {
            validateSchema(decoded)
            val normalized = sanitizeAndDeduplicatePlugins(decoded.plugins)
            if (normalized.isEmpty()) {
                throw IllegalArgumentException("Novel Protobuf catalog contains no valid plugins")
            }
            decoded.copy(plugins = normalized)
        }
    }

    private fun validateSchema(catalog: NetworkNovelCatalog) {
        val schema = catalog.schemaVersion.trim()
        if (schema.isEmpty()) {
            throw IllegalArgumentException("Missing schema_version in novel Protobuf catalog")
        }
        if (!SEMVER_REGEX.matches(schema)) {
            throw IllegalArgumentException("Invalid schema_version '$schema' in novel Protobuf catalog")
        }
        val major = schema.substringBefore('.').removePrefix("v").toIntOrNull()
            ?: throw IllegalArgumentException("Unparseable schema_version '$schema'")
        if (major != SUPPORTED_SCHEMA_MAJOR) {
            throw IllegalArgumentException("Unsupported novel catalog schema version: $schema (expected v$SUPPORTED_SCHEMA_MAJOR.x)")
        }
        if (catalog.name.isBlank() && catalog.shortName.isBlank()) {
            throw IllegalArgumentException("Novel catalog missing catalog name")
        }
        if (catalog.pluginCount < 0) {
            throw IllegalArgumentException("Invalid negative plugin_count: ${catalog.pluginCount}")
        }
        if (catalog.pluginCount > 0 && catalog.plugins.isEmpty()) {
            throw IllegalArgumentException("Novel catalog truncated: expected ${catalog.pluginCount} plugins but found 0")
        }
        if (catalog.pluginCount > 0 && catalog.plugins.size != catalog.pluginCount) {
            throw IllegalArgumentException(
                "Novel catalog plugin_count mismatch: header=${catalog.pluginCount}, decoded=${catalog.plugins.size}",
            )
        }
    }

    private fun sanitizeAndDeduplicatePlugins(
        plugins: List<NetworkNovelCatalog.Plugin>,
    ): List<NetworkNovelCatalog.Plugin> {
        val byId = LinkedHashMap<String, NetworkNovelCatalog.Plugin>(plugins.size)
        for (plugin in plugins) {
            val id = plugin.id.trim()
            val name = plugin.name.trim()
            val scriptUrl = plugin.scriptUrl.trim()
            if (id.isEmpty() || name.isEmpty() || scriptUrl.isEmpty()) continue
            if (!isSafeHttpUrl(scriptUrl)) continue

            val cleaned = plugin.copy(
                id = id,
                name = name,
                version = plugin.version.trim(),
                lang = plugin.lang.trim(),
                site = plugin.site.trim(),
                scriptUrl = scriptUrl,
                iconUrl = plugin.iconUrl.trim().takeIf { it.isEmpty() || isSafeHttpUrl(it) }.orEmpty(),
                customJsUrl = plugin.customJsUrl?.trim()?.takeIf { it.isNotEmpty() && isSafeHttpUrl(it) },
                customCssUrl = plugin.customCssUrl?.trim()?.takeIf { it.isNotEmpty() && isSafeHttpUrl(it) },
            )
            val existing = byId[id]
            if (existing == null || isNewerSemver(cleaned.version, existing.version)) {
                byId[id] = cleaned
            }
        }
        return byId.values.toList()
    }

    private fun isSafeHttpUrl(url: String): Boolean {
        return url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)
    }

    private fun isGzipMagic(bytes: ByteArray): Boolean {
        return bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()
    }

    private fun stripUtf8Bom(bytes: ByteArray): ByteArray {
        return if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            bytes.copyOfRange(3, bytes.size)
        } else {
            bytes
        }
    }

    private fun firstNonWhitespaceByte(bytes: ByteArray): Byte? {
        var idx = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            3
        } else {
            0
        }
        while (idx < bytes.size) {
            val b = bytes[idx++]
            val ch = b.toInt() and 0xFF
            if (ch != 0x20 && ch != 0x09 && ch != 0x0A && ch != 0x0D) {
                return b
            }
        }
        return null
    }

    private fun readBounded(source: BufferedSource, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = source.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IOException("Catalog payload exceeds maximum limit of $maxBytes bytes")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun decompressBoundedGzip(compressed: ByteArray, maxBytes: Long): ByteArray {
        val buffer = okio.Buffer().write(compressed)
        return okio.GzipSource(buffer).buffer().use { gzipped ->
            readBounded(gzipped, maxBytes)
        }
    }

    companion object {
        const val SUPPORTED_SCHEMA_MAJOR = 1
        const val MAX_COMPRESSED_BYTES = 16L * 1024L * 1024L
        const val MAX_UNCOMPRESSED_BYTES = 32L * 1024L * 1024L
        private val SEMVER_REGEX = Regex("""^v?\d+\.\d+(\.\d+)?([+-][0-9A-Za-z.-]+)?$""")

        fun isNovelExtensionStore(store: mihon.domain.extension.model.ExtensionStore): Boolean {
            return store.signingKey == "NOVEL_REPO" ||
                store.badgeLabel.equals("Novel", ignoreCase = true) ||
                store.name.contains("Novel", ignoreCase = true) ||
                store.indexUrl.contains("plugins", ignoreCase = true) ||
                store.indexUrl.contains("novel-extensoes", ignoreCase = true) ||
                store.indexUrl.contains("novel-fonte-extensoes", ignoreCase = true)
        }

        fun isNewerSemver(available: String, installed: String): Boolean {
            val aClean = available.trim().removePrefix("v").substringBefore('-').substringBefore('+')
            val iClean = installed.trim().removePrefix("v").substringBefore('-').substringBefore('+')
            val aParts = aClean.split('.').mapNotNull { it.toIntOrNull() }
            val iParts = iClean.split('.').mapNotNull { it.toIntOrNull() }
            if (aParts.isEmpty() || iParts.isEmpty()) return false
            val maxLen = maxOf(aParts.size, iParts.size)
            for (i in 0 until maxLen) {
                val a = aParts.getOrElse(i) { 0 }
                val b = iParts.getOrElse(i) { 0 }
                if (a > b) return true
                if (a < b) return false
            }
            return false
        }
    }
}
