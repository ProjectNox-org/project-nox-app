package eu.kanade.translation

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import tachiyomi.domain.translation.TranslationPreferences

enum class AutoTranslateDecisionReason {
    USER_REQUESTED,
    SAME_LANGUAGE_SKIPPED,
    MANGA_RULE_NEVER,
    SOURCE_RULE_NEVER,
    GLOBAL_DISABLED,
    SOURCE_LANGUAGE_FILTERED,
    WAITING_FOR_WIFI,
    WAITING_FOR_CHARGING,
    ALLOWED_BY_MANGA_RULE,
    ALLOWED_BY_SOURCE_RULE,
    ALLOWED_BY_GLOBAL_POLICY,
}

data class AutoTranslateDecision(
    val shouldTranslate: Boolean,
    val reason: AutoTranslateDecisionReason,
    val normalizedSourceLang: String,
    val normalizedTargetLang: String,
)

/**
 * Policy governing automatic chapter translation after downloads finish, reconciling
 * source/target language normalization (never auto-translating when equal), per-manga and
 * per-source overrides, global toggle, and Wi-Fi/charging constraints.
 */
object AutoTranslateDownloadPolicy {

    const val RULE_GLOBAL = 0
    const val RULE_ALWAYS = 1
    const val RULE_NEVER = 2

    fun normalizeLanguageCode(raw: String?): String {
        val clean = raw?.trim().orEmpty().lowercase().replace('_', '-')
        if (clean.isEmpty() || clean == "all" || clean == "multi" || clean == "other" || clean == "auto") return ""
        return when {
            clean == "portuguese" || clean.startsWith("pt") -> "pt"
            clean == "english" || clean.startsWith("en") -> "en"
            clean == "japanese" || clean.startsWith("ja") || clean == "jp" -> "ja"
            clean == "korean" || clean.startsWith("ko") || clean == "kr" -> "ko"
            clean == "chinese" || clean.startsWith("zh") -> "zh"
            clean == "spanish" || clean.startsWith("es") -> "es"
            clean == "french" || clean.startsWith("fr") -> "fr"
            clean == "german" || clean.startsWith("de") -> "de"
            clean == "italian" || clean.startsWith("it") -> "it"
            clean == "russian" || clean.startsWith("ru") -> "ru"
            clean == "indonesian" || clean.startsWith("id") || clean == "in" -> "id"
            clean == "vietnamese" || clean.startsWith("vi") -> "vi"
            clean == "thai" || clean.startsWith("th") -> "th"
            clean == "turkish" || clean.startsWith("tr") -> "tr"
            clean == "polish" || clean.startsWith("pl") -> "pl"
            clean == "dutch" || clean.startsWith("nl") -> "nl"
            clean == "hindi" || clean.startsWith("hi") -> "hi"
            else -> clean.substringBefore('-')
        }
    }

    fun isSameLanguage(sourceLang: String?, targetLang: String?): Boolean {
        val src = normalizeLanguageCode(sourceLang)
        val dst = normalizeLanguageCode(targetLang)
        return src.isNotEmpty() && dst.isNotEmpty() && src == dst
    }

    fun evaluate(
        origin: TranslationRequestOrigin,
        sourceLangRaw: String?,
        targetLangRaw: String?,
        globalEnabled: Boolean,
        allowedSourceLanguages: Set<String>,
        perSourceRule: Int,
        perMangaRule: Int,
        legacyPerMangaEnabled: Boolean,
        onlyWifi: Boolean,
        onlyCharging: Boolean,
        isWifiConnected: Boolean,
        isCharging: Boolean,
        explicitSourceLangRaw: String? = null,
    ): AutoTranslateDecision {
        val normSrc = normalizeLanguageCode(sourceLangRaw)
        val normDst = normalizeLanguageCode(targetLangRaw)
        val normExplicitSrc = normalizeLanguageCode(explicitSourceLangRaw)
        val hasExplicitDifferentPair = normExplicitSrc.isNotEmpty() && normDst.isNotEmpty() && normExplicitSrc != normDst

        if (origin == TranslationRequestOrigin.USER_ACTION) {
            return AutoTranslateDecision(true, AutoTranslateDecisionReason.USER_REQUESTED, normSrc, normDst)
        }

        // Never auto-translate chapters already in the reader's configured target language,
        // unless the user explicitly configured a different source language (e.g., EN -> PT on a PT/multi extension, or PT -> EN).
        if (!hasExplicitDifferentPair && normSrc.isNotEmpty() && normDst.isNotEmpty() && normSrc == normDst) {
            return AutoTranslateDecision(false, AutoTranslateDecisionReason.SAME_LANGUAGE_SKIPPED, normSrc, normDst)
        }

        if (perMangaRule == RULE_NEVER) {
            return AutoTranslateDecision(false, AutoTranslateDecisionReason.MANGA_RULE_NEVER, normSrc, normDst)
        }
        val allowReason: AutoTranslateDecisionReason? = when {
            perMangaRule == RULE_ALWAYS || legacyPerMangaEnabled ->
                AutoTranslateDecisionReason.ALLOWED_BY_MANGA_RULE
            perSourceRule == RULE_NEVER ->
                return AutoTranslateDecision(false, AutoTranslateDecisionReason.SOURCE_RULE_NEVER, normSrc, normDst)
            perSourceRule == RULE_ALWAYS ->
                AutoTranslateDecisionReason.ALLOWED_BY_SOURCE_RULE
            !globalEnabled ->
                return AutoTranslateDecision(false, AutoTranslateDecisionReason.GLOBAL_DISABLED, normSrc, normDst)
            else -> {
                val normalizedAllowed = allowedSourceLanguages.map(::normalizeLanguageCode).filter { it.isNotEmpty() }.toSet()
                val matchesLang = hasExplicitDifferentPair || normalizedAllowed.isEmpty() || normSrc.isEmpty() || normSrc in normalizedAllowed
                if (!matchesLang) {
                    return AutoTranslateDecision(
                        false,
                        AutoTranslateDecisionReason.SOURCE_LANGUAGE_FILTERED,
                        normSrc,
                        normDst,
                    )
                }
                AutoTranslateDecisionReason.ALLOWED_BY_GLOBAL_POLICY
            }
        }

        if (onlyWifi && !isWifiConnected) {
            return AutoTranslateDecision(false, AutoTranslateDecisionReason.WAITING_FOR_WIFI, normSrc, normDst)
        }
        if (onlyCharging && !isCharging) {
            return AutoTranslateDecision(false, AutoTranslateDecisionReason.WAITING_FOR_CHARGING, normSrc, normDst)
        }

        return AutoTranslateDecision(true, allowReason!!, normSrc, normDst)
    }

    fun evaluateForDevice(
        context: Context,
        preferences: TranslationPreferences,
        origin: TranslationRequestOrigin,
        sourceLangRaw: String?,
        sourceId: Long,
        mangaId: Long,
    ): AutoTranslateDecision {
        return evaluate(
            origin = origin,
            sourceLangRaw = sourceLangRaw,
            targetLangRaw = preferences.translateToLanguage().get(),
            globalEnabled = preferences.autoTranslateAfterDownload().get(),
            allowedSourceLanguages = preferences.autoTranslateSourceLanguages().get(),
            perSourceRule = preferences.autoTranslateSourceRule(sourceId).get(),
            perMangaRule = preferences.autoTranslateMangaRule(mangaId).get(),
            legacyPerMangaEnabled = preferences.autoTranslateManga(mangaId).get(),
            onlyWifi = preferences.autoTranslateOnlyWifi().get(),
            onlyCharging = preferences.autoTranslateOnlyCharging().get(),
            isWifiConnected = isOnUnmeteredWifi(context),
            isCharging = isDeviceCharging(context),
            explicitSourceLangRaw = preferences.translateFromLanguage().get(),
        )
    }

    private fun isOnUnmeteredWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun isDeviceCharging(context: Context): Boolean {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }
}
