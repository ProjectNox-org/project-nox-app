package eu.kanade.presentation.more.settings.screen.browse

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * R22.1 — Shared structured URL validation, deduplication (PR #116 safe),
 * and sensitive error-message redaction for extension repositories.
 *
 * Parity contract with Desktop `repoUrl.ts`, `errors.ts`, and Rust `repo.rs`.
 */
object RepoUrlValidator {

    enum class ErrorKind {
        EMPTY,
        WHITESPACE_OR_CONTROL,
        INVALID_URL,
        NON_HTTPS,
        MISSING_HOST,
        EMBEDDED_CREDENTIALS,
        DUPLICATE,
    }

    data class ValidationResult(
        val ok: Boolean,
        val normalized: String,
        val errorKind: ErrorKind? = null,
    )

    private val URL_CREDS_REGEX = Regex("(?i)https?://[^@\\s/]+@")
    private val BEARER_REGEX = Regex("(?i)\\bbearer\\s+[^\\s,;\"'&]+")
    private val HEADER_AUTH_REGEX = Regex("(?im)\\b(authorization|set-cookie|cookie)\\s*:\\s*[^\\r\\n]+")
    private val QUERY_SECRET_REGEX = Regex(
        "(?i)([?&;])(secret|sig|auth|token|api[_-]?key|api[_-]?hash|password|senha|cookie|authorization|bearer)=([^&#\\s\"']*)",
    )
    private val KV_SECRET_REGEX = Regex(
        "(?i)(\"?\\b(?:secret|sig|auth|token|api[_-]?key|api[_-]?hash|password|senha|cookie|set-cookie|authorization|bearer)\\b\"?)\\s*([:=])\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s,;&\"'\\r\\n}]*)",
    )
    private val STACK_FRAME_REGEX = Regex("(?m)^\\s*at\\s+[\\w.$<>]+\\([^\\r\\n]*\\)\\s*$")

    private fun hasControlOrWhitespace(value: String): Boolean =
        value.any { ch -> ch.isWhitespace() || ch.code < 0x20 || ch.code == 0x7F }

    /**
     * Lowercases only scheme + host, strips `#fragment` and trailing slashes on path,
     * and preserves `%xx` percent-encoding and query parameters verbatim (PR #116).
     */
    fun dedupeKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val noHash = trimmed.substringBefore('#')
        val qIdx = noHash.indexOf('?')
        val beforeQuery = if (qIdx >= 0) noHash.substring(0, qIdx) else noHash
        val query = if (qIdx >= 0) noHash.substring(qIdx) else ""
        val schemeSep = beforeQuery.indexOf("://")
        val normalizedBase = if (schemeSep > 0) {
            val scheme = beforeQuery.substring(0, schemeSep).lowercase()
            val rest = beforeQuery.substring(schemeSep + 3)
            val pathSep = rest.indexOf('/')
            if (pathSep >= 0) {
                val authority = rest.substring(0, pathSep).lowercase()
                val path = rest.substring(pathSep).trimEnd('/')
                "$scheme://$authority$path"
            } else {
                "$scheme://${rest.lowercase()}"
            }
        } else {
            beforeQuery.trimEnd('/')
        }
        return "$normalizedBase$query"
    }

    fun redactUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parsed: HttpUrl? = trimmed.toHttpUrlOrNull()
        if (parsed != null) {
            val portPart = if (parsed.port != HttpUrl.defaultPort(parsed.scheme)) ":${parsed.port}" else ""
            return "${parsed.scheme}://${parsed.host}$portPart${parsed.encodedPath}"
        }
        return trimmed
            .replace(URL_CREDS_REGEX, "https://[redacted]@")
            .substringBefore('?')
            .substringBefore('#')
    }

    fun validate(
        raw: String,
        existingUrls: Collection<String> = emptyList(),
        ignoreUrl: String? = null,
    ): ValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.EMPTY)
        }
        if (hasControlOrWhitespace(trimmed)) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.WHITESPACE_OR_CONTROL)
        }
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.INVALID_URL)
        }
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme != "https") {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.NON_HTTPS)
        }
        val afterScheme = trimmed.substring(schemeEnd + 3)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.MISSING_HOST)
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.INVALID_URL)
        if (!parsed.isHttps) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.NON_HTTPS)
        }
        if (parsed.host.isBlank()) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.MISSING_HOST)
        }
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return ValidationResult(ok = false, normalized = "", errorKind = ErrorKind.EMBEDDED_CREDENTIALS)
        }

        val key = dedupeKey(trimmed)
        val ignoreKey = ignoreUrl?.let(::dedupeKey).orEmpty()
        val isDup = existingUrls.any { existing ->
            val ek = dedupeKey(existing)
            ek == key && ek != ignoreKey
        }
        if (isDup) {
            return ValidationResult(ok = false, normalized = trimmed, errorKind = ErrorKind.DUPLICATE)
        }

        // Preserve original trimmed URL verbatim so %20 / %C3%A9 / Unicode are never double-encoded.
        return ValidationResult(ok = true, normalized = trimmed, errorKind = null)
    }

    /**
     * Redacts sensitive tokens, credentials, headers, and stack frames from error strings
     * while keeping useful non-sensitive diagnostic text intact.
     */
    fun sanitizeError(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace(URL_CREDS_REGEX, "https://[redacted]@")
            .replace(HEADER_AUTH_REGEX) { m -> "${m.groupValues[1]}: [redacted]" }
            .replace(BEARER_REGEX, "Bearer [redacted]")
            .replace(QUERY_SECRET_REGEX) { m -> "${m.groupValues[1]}${m.groupValues[2]}=[redacted]" }
            .replace(KV_SECRET_REGEX) { m ->
                val k = m.groupValues[1]
                val sep = m.groupValues[2]
                if (k.startsWith("\"")) "$k$sep\"[redacted]\"" else "$k$sep[redacted]"
            }
            .replace(STACK_FRAME_REGEX, "")
            .replace(Regex("[\\r\\n]{3,}"), "\n\n")
            .trim()
            .take(1200)
    }
}
