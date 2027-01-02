package eu.kanade.tachiyomi.extension.external

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@Serializable
data class NuvioPluginEntry(
    val id: String,
    val name: String,
    val version: String,
    val lang: String = "en",
    val scriptUrl: String,
    val contentTypes: List<String> = emptyList(),
    val enabled: Boolean = true,
    val isNsfw: Boolean = false,
    val sourceId: Long,
)

@Serializable
data class NuvioRepoManifest(
    val name: String,
    val description: String = "",
    val repoUrl: String,
    val plugins: List<NuvioPluginEntry>,
)

/**
 * Clean-room parser for Nuvio JavaScript plugin repositories.
 *
 * Execution note: On Android, plugins execute inside an **isolated** `app.cash.quickjs.QuickJs`
 * instance (no shared globals with Light Novels, no filesystem access, no Nox Sync/Telegram/AI
 * tokens, hard timeout). Modules importing forbidden Node.js primitives (`fs`, `child_process`,
 * `net`, `dgram`) are rejected before evaluation.
 */
object NuvioPluginSafety {
    private val FORBIDDEN_PATTERNS = listOf(
        Regex("""\brequire\s*\(\s*['"](node:)?(fs|child_process|net|dgram|os|process)['"]\s*\)"""),
        Regex("""\bimport\s+[^;]*\bfrom\s*['"](node:)?(fs|child_process|net|dgram|os|process)['"]"""),
    )

    fun validateScriptSource(jsSource: String) {
        require(jsSource.toByteArray(StandardCharsets.UTF_8).size <= 4 * 1024 * 1024) { "JS plugin exceeds 4 MiB safety limit" }
        for (pat in FORBIDDEN_PATTERNS) {
            require(!pat.containsMatchIn(jsSource)) {
                "Rejected JS plugin referencing forbidden host module (${pat.pattern})"
            }
        }
    }
}

class NuvioRepoParser(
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
    private val json = Json { ignoreUnknownKeys = true }

    fun fetchRepository(rawUrl: String): NuvioRepoManifest {
        val safeUrl = ExternalUrlGuard.normalizeAndValidate(rawUrl)
        val req = Request.Builder().url(safeUrl).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching Nuvio repo $safeUrl")
            val maxBytes = ExternalUrlGuard.MAX_MANIFEST_BYTES
            val out = java.io.ByteArrayOutputStream()
            resp.body.byteStream().use { input ->
                val buf = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    require(total <= maxBytes) { "Nuvio manifest exceeds size limit" }
                    out.write(buf, 0, n)
                }
            }
            val bytes = out.toByteArray()
            val offset = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
            val cleanBytes = if (offset > 0) bytes.copyOfRange(offset, bytes.size) else bytes
            require(!ExternalUrlGuard.isHtmlOrXmlPayload(cleanBytes)) { "Received HTML/XML instead of Nuvio JSON manifest" }
            return parseRepository(safeUrl, cleanBytes.toString(StandardCharsets.UTF_8))
        }
    }

    fun parseRepository(repoUrl: String, body: String): NuvioRepoManifest {
        val baseUrl = repoUrl.substringBeforeLast('/', missingDelimiterValue = repoUrl)
        val element = json.parseToJsonElement(body.removePrefix("\uFEFF"))
        val repoName: String
        val description: String
        val rawPlugins: JsonArray

        if (element is JsonObject) {
            repoName = element["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Nuvio JS Repository" }
            description = element["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            rawPlugins = (element["providers"] as? JsonArray)
                ?: (element["scrapers"] as? JsonArray)
                ?: (element["plugins"] as? JsonArray)
                ?: throw IllegalArgumentException("Nuvio manifest missing 'providers'/'plugins' array")
        } else {
            repoName = "Nuvio JS Repository"
            description = ""
            rawPlugins = element.jsonArray
        }

        val plugins = rawPlugins.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["internalName"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim() ?: id
            val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim() ?: "1.0.0"
            val lang = resolveNuvioLanguage(obj)
            val rawScript = obj["scriptUrl"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["url"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["filename"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@mapNotNull null
            val scriptUrl = if (rawScript.startsWith("http://") || rawScript.startsWith("https://")) {
                ExternalUrlGuard.normalizeAndValidate(rawScript)
            } else {
                ExternalUrlGuard.normalizeAndValidate("$baseUrl/${rawScript.trimStart('/')}")
            }
            val contentTypes = (obj["supportedTypes"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            val isNsfw = obj["nsfw"]?.jsonPrimitive?.booleanOrNull
                ?: obj["isNsfw"]?.jsonPrimitive?.booleanOrNull
                ?: false
            NuvioPluginEntry(
                id = id,
                name = name,
                version = version,
                lang = lang,
                scriptUrl = scriptUrl,
                contentTypes = contentTypes,
                enabled = enabled,
                isNsfw = isNsfw,
                sourceId = ExternalSourceId.compute(ExternalRepoFormat.NUVIO_JS, "${repoUrl.lowercase()}:$id"),
            )
        }
        require(plugins.isNotEmpty()) { "Nuvio manifest contains no valid JS plugins" }
        return NuvioRepoManifest(name = repoName, description = description, repoUrl = repoUrl, plugins = plugins)
    }

    internal fun resolveNuvioLanguage(obj: JsonObject): String {
        for (key in listOf("contentLanguage", "language", "lang", "languages")) {
            val el = obj[key] ?: continue
            if (el is kotlinx.serialization.json.JsonPrimitive && el.isString) {
                val s = el.contentOrNull?.trim().orEmpty()
                if (s.isNotEmpty()) return s
            }
            if (el is JsonArray) {
                val langs = el.mapNotNull { item ->
                    (item as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }
                if (langs.isNotEmpty()) {
                    langs.firstOrNull {
                        val lo = it.lowercase().replace('_', '-')
                        lo == "pt-br" || lo == "br"
                    }?.let { return it }
                    langs.firstOrNull {
                        val lo = it.lowercase().replace('_', '-')
                        lo == "pt" || lo.startsWith("pt-")
                    }?.let { return it }
                    return if (langs.size == 1) langs[0] else "all"
                }
            }
        }
        return "en"
    }
}
