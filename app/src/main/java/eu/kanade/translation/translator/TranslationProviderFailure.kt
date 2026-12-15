package eu.kanade.translation.translator

import kotlinx.coroutines.CancellationException
import org.json.JSONException
import java.io.IOException

enum class TranslationProviderId(val label: String) {
    GEMINI("Gemini"),
    DEEPL("DeepL"),
    GROQ("Groq Cloud"),
    GROK("Grok (xAI)"),
    AZURE_TRANSLATOR("Azure Translator"),
    DEEPSEEK("DeepSeek"),
    LIBRE_TRANSLATE("LibreTranslate"),
    CUSTOM_OPENAI("Custom OpenAI"),
    GOOGLE("Google Tradutor"),
    MYMEMORY("MyMemory"),
}

enum class TranslationFailureCategory {
    INVALID_KEY,
    FORBIDDEN_OR_BLOCKED,
    RATE_LIMIT,
    MODEL_NOT_FOUND,
    INSUFFICIENT_CREDITS,
    QUOTA_EXHAUSTED,
    CONNECTION,
    SERVER,
    MALFORMED_RESPONSE,
    UNKNOWN,
}

class TranslationProviderException(
    val provider: TranslationProviderId,
    val category: TranslationFailureCategory,
    val retryable: Boolean,
    message: String,
    cause: Throwable? = null,
    val statusCode: Int? = null,
    val retryAfterSeconds: Long? = null,
) : Exception(message, cause)

object TranslationProviderFailureMapper {

    fun fromHttp(
        provider: TranslationProviderId,
        statusCode: Int,
        responseBody: String,
        retryAfterHeader: String? = null,
    ): TranslationProviderException {
        val body = responseBody.lowercase()
        val retryAfter = retryAfterHeader?.trim()?.toLongOrNull()?.coerceIn(1L, 120L)
        val category = when {
            statusCode == 429 && (
                body.indicatesCreditsOrQuota() ||
                    provider == TranslationProviderId.GROQ && isGroqDailyQuotaExhausted(responseBody)
                ) -> TranslationFailureCategory.INSUFFICIENT_CREDITS
            statusCode == 429 -> TranslationFailureCategory.RATE_LIMIT
            statusCode == 402 -> TranslationFailureCategory.INSUFFICIENT_CREDITS
            provider == TranslationProviderId.DEEPL && statusCode == 456 ->
                // Preserve INSUFFICIENT_CREDITS category for existing unit tests, with statusCode=456 marker
                TranslationFailureCategory.INSUFFICIENT_CREDITS
            statusCode == 401 -> TranslationFailureCategory.INVALID_KEY
            statusCode == 403 -> TranslationFailureCategory.FORBIDDEN_OR_BLOCKED
            statusCode == 404 && provider != TranslationProviderId.DEEPL ->
                TranslationFailureCategory.MODEL_NOT_FOUND
            statusCode >= 500 -> TranslationFailureCategory.SERVER
            body.indicatesInvalidKey() -> TranslationFailureCategory.INVALID_KEY
            body.indicatesRateLimit() -> TranslationFailureCategory.RATE_LIMIT
            body.indicatesCreditsOrQuota() -> TranslationFailureCategory.INSUFFICIENT_CREDITS
            body.indicatesMissingModel() -> TranslationFailureCategory.MODEL_NOT_FOUND
            else -> TranslationFailureCategory.SERVER
        }
        return failure(
            provider = provider,
            category = category,
            retryable = category == TranslationFailureCategory.SERVER && statusCode >= 500,
            cause = null,
            statusCode = statusCode,
            retryAfterSeconds = retryAfter,
        )
    }

    fun fromThrowable(
        provider: TranslationProviderId,
        throwable: Throwable,
    ): TranslationProviderException {
        if (throwable is CancellationException) throw throwable
        if (throwable is TranslationProviderException) return throwable

        val causes = generateSequence(throwable) { it.cause }.toList()
        val message = causes.joinToString(" ") { it.message.orEmpty() }.lowercase()
        val category = when {
            causes.any { it is JSONException } -> TranslationFailureCategory.MALFORMED_RESPONSE
            causes.any { it is IOException } -> TranslationFailureCategory.CONNECTION
            message.indicatesInvalidKey() -> TranslationFailureCategory.INVALID_KEY
            message.indicatesRateLimit() -> TranslationFailureCategory.RATE_LIMIT
            message.indicatesCreditsOrQuota() -> TranslationFailureCategory.INSUFFICIENT_CREDITS
            message.indicatesMissingModel() -> TranslationFailureCategory.MODEL_NOT_FOUND
            message.contains("timeout") || message.contains("timed out") -> TranslationFailureCategory.CONNECTION
            message.contains("internal server") || message.contains("service unavailable") ->
                TranslationFailureCategory.SERVER
            else -> TranslationFailureCategory.UNKNOWN
        }
        return failure(
            provider = provider,
            category = category,
            retryable = category == TranslationFailureCategory.CONNECTION ||
                category == TranslationFailureCategory.SERVER,
            cause = throwable,
        )
    }

    fun missingKey(provider: TranslationProviderId): TranslationProviderException = failure(
        provider = provider,
        category = TranslationFailureCategory.INVALID_KEY,
        retryable = false,
        cause = null,
    )

    fun missingModel(provider: TranslationProviderId): TranslationProviderException = failure(
        provider = provider,
        category = TranslationFailureCategory.MODEL_NOT_FOUND,
        retryable = false,
        cause = null,
    )

    fun malformedResponse(
        provider: TranslationProviderId,
        cause: Throwable,
    ): TranslationProviderException = failure(
        provider = provider,
        category = TranslationFailureCategory.MALFORMED_RESPONSE,
        retryable = false,
        cause = cause,
    )

    private fun failure(
        provider: TranslationProviderId,
        category: TranslationFailureCategory,
        retryable: Boolean,
        cause: Throwable?,
        statusCode: Int? = null,
        retryAfterSeconds: Long? = null,
    ) = TranslationProviderException(
        provider = provider,
        category = category,
        retryable = retryable,
        message = userMessage(provider, category),
        cause = cause,
        statusCode = statusCode,
        retryAfterSeconds = retryAfterSeconds,
    )

    private fun userMessage(
        provider: TranslationProviderId,
        category: TranslationFailureCategory,
    ): String = when (category) {
        TranslationFailureCategory.INVALID_KEY ->
            "${provider.label}: chave da API ausente ou inválida (HTTP 401)."
        TranslationFailureCategory.FORBIDDEN_OR_BLOCKED ->
            "${provider.label}: acesso bloqueado ou permissão insuficiente para esta credencial (HTTP 403)."
        TranslationFailureCategory.RATE_LIMIT ->
            if (provider == TranslationProviderId.GOOGLE) {
                GoogleTranslateRateLimiter.FRIENDLY_RATE_LIMIT_MESSAGE
            } else {
                "${provider.label}: limite de requisições atingido (HTTP 429). Aguarde antes de continuar."
            }
        TranslationFailureCategory.MODEL_NOT_FOUND ->
            "${provider.label}: modelo não encontrado ou indisponível. Verifique o modelo configurado."
        TranslationFailureCategory.INSUFFICIENT_CREDITS,
        TranslationFailureCategory.QUOTA_EXHAUSTED,
        -> "${provider.label}: créditos ou franquia gratuita esgotados para concluir a tradução."
        TranslationFailureCategory.CONNECTION ->
            "${provider.label}: falha de conexão. Verifique sua internet e tente novamente."
        TranslationFailureCategory.SERVER ->
            "${provider.label}: o serviço recusou ou não conseguiu processar a tradução. Tente novamente mais tarde."
        TranslationFailureCategory.MALFORMED_RESPONSE ->
            "${provider.label}: resposta inválida do serviço de tradução."
        TranslationFailureCategory.UNKNOWN ->
            "${provider.label}: não foi possível concluir a tradução."
    }

    private fun String.indicatesInvalidKey(): Boolean =
        contains("api_key_invalid") || contains("invalid api key") || contains("invalid key") ||
            contains("unauthorized") || contains("authentication failed")

    private fun String.indicatesRateLimit(): Boolean =
        contains("rate limit") || contains("too many requests")

    private fun String.indicatesCreditsOrQuota(): Boolean =
        contains("resource_exhausted") || contains("insufficient credit") ||
            contains("quota exceeded") || contains("quota exhausted") ||
            contains("billing limit") || contains("payment required")

    private fun String.indicatesMissingModel(): Boolean =
        (contains("model") && (contains("not found") || contains("unavailable"))) ||
            contains("no endpoints found")
}

object TranslationRefusalDetector {
    private val throwableMarkers = listOf(
        "prohibited_content",
        "image_safety",
        "finish_reason=safety",
        "reason: safety",
        "content_filter",
        "content_policy",
        "moderation",
        "refusal",
        "blocked or truncated",
        "safety_block",
        "unsafe content",
    )

    private val textMarkers = listOf(
        "i cannot translate",
        "i can't translate",
        "i am unable to translate",
        "i'm unable to translate",
        "i'm sorry, i cannot",
        "i'm sorry, but i cannot",
        "cannot assist with",
        "cannot fulfill this request",
        "violates my safety",
        "against my content policy",
        "explicit sexual content",
        "desculpe, não posso traduzir",
        "desculpe, mas não posso traduzir",
        "não posso traduzir este conteúdo",
        "não consigo traduzir conteúdo",
        "como uma ia",
        "como um modelo de linguagem",
    )

    fun isRefusalThrowable(throwable: Throwable?): Boolean {
        if (throwable == null) return false
        return generateSequence(throwable) { it.cause }.any { err ->
            val msg = err.message?.lowercase().orEmpty()
            msg.isNotEmpty() && throwableMarkers.any { msg.contains(it) }
        }
    }

    fun isRefusalText(text: String?): Boolean {
        val norm = text?.trim()?.lowercase().orEmpty()
        if (norm.length < 14) return false
        return textMarkers.any { norm.contains(it) }
    }
}
