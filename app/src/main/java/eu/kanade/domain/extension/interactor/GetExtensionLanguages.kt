package eu.kanade.domain.extension.interactor

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import com.murgupluoglu.flagkit.R as FlagR

class GetExtensionLanguages(
    private val preferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
) {
    fun subscribe(): Flow<List<String>> {
        return combine(
            preferences.enabledLanguages.changes(),
            extensionManager.availableExtensionsFlow,
        ) { enabledLanguage, availableExtensions ->
            val enabledNormalized = enabledLanguage.map(::normalizeLanguageCode).toSet()
            availableExtensions
                .flatMap { ext ->
                    ext.sources.map { normalizeLanguageCode(it.lang) }
                }
                .distinct()
                .sortedWith(
                    compareBy<String> { it !in enabledNormalized }.then(LocaleHelper.comparator),
                )
        }
    }

    // Attribution: Language-to-flag mapping adapted from Komikku (GetExtensionLanguages).
    companion object {
        fun normalizeLanguageCode(lang: String): String {
            val trimmed = lang.trim()
            if (trimmed.isEmpty()) return trimmed
            val lower = trimmed.lowercase()
            return when (lower) {
                "zh-tw", "zh_tw", "zh-hant" -> "zh-TW"
                "zh-cn", "zh_cn", "zh-hans" -> "zh-CN"
                "pt-br", "pt_br" -> "pt-BR"
                "es-419", "es_419" -> "es-419"
                else -> lower
            }
        }
        fun getLanguageIconID(lang: String): Int? {
            val direct = mapLanguageCodeToFlagDrawable(lang)
            if (direct != null) return direct
            val normalized = LocaleHelper.mapNovelLangToCode(lang)
            return if (normalized != lang) mapLanguageCodeToFlagDrawable(normalized) else null
        }

        private fun mapLanguageCodeToFlagDrawable(lang: String): Int? {
            return when (lang) {
                "all" -> R.drawable.ic_flag_un
                "af" -> FlagR.drawable.za
                "am" -> FlagR.drawable.et
                "ar" -> FlagR.drawable.eg
                "az" -> FlagR.drawable.az
                "be" -> FlagR.drawable.by
                "bg" -> FlagR.drawable.bg
                "bn" -> FlagR.drawable.bd
                "br" -> FlagR.drawable.fr
                "bs" -> FlagR.drawable.ba
                "ca" -> FlagR.drawable.es
                "ceb" -> FlagR.drawable.ph
                "cn" -> FlagR.drawable.cn
                "co" -> FlagR.drawable.es
                "cs" -> FlagR.drawable.cz
                "da" -> FlagR.drawable.dk
                "de" -> FlagR.drawable.de
                "el" -> FlagR.drawable.gr
                "en" -> FlagR.drawable.us
                "eo" -> R.drawable.ic_flag_esperanto
                "es-419" -> FlagR.drawable.mx
                "es" -> FlagR.drawable.es
                "et" -> FlagR.drawable.ee
                "eu" -> FlagR.drawable.es
                "fa" -> FlagR.drawable.ir
                "fi" -> FlagR.drawable.fi
                "fil" -> FlagR.drawable.ph
                "fo" -> FlagR.drawable.fo
                "fr" -> FlagR.drawable.fr
                "ga" -> FlagR.drawable.ie
                "gn" -> FlagR.drawable.py
                "gu" -> FlagR.drawable.in_
                "ha" -> FlagR.drawable.ng
                "he" -> FlagR.drawable.il
                "hi" -> FlagR.drawable.in_
                "hr" -> FlagR.drawable.hr
                "ht" -> FlagR.drawable.ht
                "hu" -> FlagR.drawable.hu
                "hy" -> FlagR.drawable.am
                "id" -> FlagR.drawable.id
                "ig" -> FlagR.drawable.ng
                "is" -> FlagR.drawable.is_
                "it" -> FlagR.drawable.it
                "ja" -> FlagR.drawable.jp
                "jv" -> FlagR.drawable.id
                "ka" -> FlagR.drawable.ge
                "kk" -> FlagR.drawable.kz
                "km" -> FlagR.drawable.kh
                "kn" -> FlagR.drawable.in_
                "ko" -> FlagR.drawable.kr
                "kr" -> FlagR.drawable.ng
                "ku" -> FlagR.drawable.iq
                "ky" -> FlagR.drawable.kg
                "lb" -> FlagR.drawable.lu
                "lmo" -> FlagR.drawable.it
                "lo" -> FlagR.drawable.la
                "lt" -> FlagR.drawable.lt
                "lv" -> FlagR.drawable.lv
                "mg" -> FlagR.drawable.mg
                "mi" -> FlagR.drawable.nz
                "mk" -> FlagR.drawable.mk
                "ml" -> FlagR.drawable.in_
                "mn" -> FlagR.drawable.mn
                "mo" -> FlagR.drawable.md
                "mr" -> FlagR.drawable.in_
                "ms" -> FlagR.drawable.my
                "mt" -> FlagR.drawable.mt
                "my" -> FlagR.drawable.mm
                "ne" -> FlagR.drawable.np
                "nl" -> FlagR.drawable.nl
                "no" -> FlagR.drawable.no
                "ny" -> FlagR.drawable.mw
                "pl" -> FlagR.drawable.pl
                "ps" -> FlagR.drawable.af
                "pt-BR", "pt-br" -> FlagR.drawable.br
                "pt-PT", "pt-pt" -> FlagR.drawable.pt
                "pt" -> FlagR.drawable.pt
                "rm" -> FlagR.drawable.ch
                "ro" -> FlagR.drawable.ro
                "ru" -> FlagR.drawable.ru
                "sd" -> FlagR.drawable.pk
                "sh" -> FlagR.drawable.hr
                "si" -> FlagR.drawable.lk
                "sk" -> FlagR.drawable.sk
                "sl" -> FlagR.drawable.si
                "sm" -> FlagR.drawable.ws
                "sn" -> FlagR.drawable.zw
                "so" -> FlagR.drawable.so
                "sq" -> FlagR.drawable.al
                "sr" -> FlagR.drawable.hr
                "st" -> FlagR.drawable.ls
                "sv" -> FlagR.drawable.se
                "sw" -> FlagR.drawable.tz
                "ta" -> FlagR.drawable.in_
                "te" -> FlagR.drawable.in_
                "tg" -> FlagR.drawable.tj
                "th" -> FlagR.drawable.th
                "ti" -> FlagR.drawable.er
                "tk" -> FlagR.drawable.tm
                "tl" -> FlagR.drawable.ph
                "to" -> FlagR.drawable.to
                "tr" -> FlagR.drawable.tr
                "uk" -> FlagR.drawable.ua
                "ur" -> FlagR.drawable.pk
                "uz" -> FlagR.drawable.uz
                "vec" -> FlagR.drawable.it
                "vi" -> FlagR.drawable.vn
                "yo" -> FlagR.drawable.ng
                "zh-Hans", "zh-hans", "zh-CN", "zh-cn" -> FlagR.drawable.cn
                "zh-Hant", "zh-hant", "zh-TW", "zh-tw" -> FlagR.drawable.tw
                "zh" -> FlagR.drawable.cn
                "zu" -> FlagR.drawable.za
                "gl" -> FlagR.drawable.es
                "in" -> FlagR.drawable.id
                "nb-NO", "nb-no", "nn" -> FlagR.drawable.no
                "sc" -> FlagR.drawable.it
                "sdh" -> FlagR.drawable.ir
                "sah" -> FlagR.drawable.ru
                "cv" -> FlagR.drawable.ru
                "sa" -> FlagR.drawable.in_
                "ka-GE", "ka-ge" -> FlagR.drawable.ge
                else -> null
            }
        }
    }
}
