package eu.kanade.translation.presentation

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.toFontFamily
import androidx.core.content.res.ResourcesCompat
import eu.kanade.tachiyomi.R
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.model.TranslationBlock

/**
 * Adapted from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only) with Arabic/RTL script support
 * via bundled Noto Sans Arabic Bold (SIL OFL 1.1).
 */
internal object TranslationTypeFonts {
    private val shout by lazy { Font(resId = R.font.bangers, weight = FontWeight.Normal).toFontFamily() }
    private val box by lazy { Font(resId = R.font.balsamiq_sans, weight = FontWeight.Bold).toFontFamily() }
    private val effect by lazy { Font(resId = R.font.comic_spice, weight = FontWeight.Bold).toFontFamily() }
    private val handwritten by lazy { Font(resId = R.font.patrick_hand, weight = FontWeight.Normal).toFontFamily() }
    private val whisper by lazy { Font(resId = R.font.comic_neue_bold_italic, weight = FontWeight.Bold).toFontFamily() }
    private val systemUi by lazy { FontFamily.SansSerif }
    private val arabic by lazy { Font(resId = R.font.noto_sans_arabic_bold, weight = FontWeight.Bold).toFontFamily() }

    fun familyFor(
        regionType: String,
        dialogue: FontFamily,
        fontStyle: String? = null,
        text: String = "",
    ): FontFamily {
        if (text.isNotEmpty() && TranslationScriptHelper.containsArabicScript(text)) {
            return arabic
        }
        if (text.isNotEmpty() && TranslationScriptHelper.containsNonLatinSystemFallbackScript(text)) {
            // System Noto Sans fallback guarantees zero tofu (□□□) across Hebrew, CJK, Cyrillic, Greek, Thai, Indic, Vietnamese, etc.
            return FontFamily.SansSerif
        }
        return when {
            fontStyle == "sistema" || regionType == TranslationBlock.REGION_TYPE_SYSTEM -> systemUi
            fontStyle == "manuscrita" -> handwritten
            fontStyle == "sussurro" || fontStyle == "whisper" || fontStyle == "italico" -> whisper
            fontStyle == "grito" -> shout
            fontStyle == "narracao" -> box
            regionType == TranslationBlock.REGION_TYPE_SHOUT -> shout
            regionType == TranslationBlock.REGION_TYPE_CAPTION -> box
            regionType == TranslationBlock.REGION_TYPE_THOUGHT -> whisper
            regionType == TranslationBlock.REGION_TYPE_SFX -> effect
            else -> dialogue
        }
    }

    fun fontResIdFor(
        regionType: String,
        dialogueFont: TranslationFont,
        fontStyle: String? = null,
        text: String = "",
        fontPerBalloonType: Boolean = true,
    ): Int = when {
        text.isNotEmpty() && TranslationScriptHelper.containsArabicScript(text) -> R.font.noto_sans_arabic_bold
        !fontPerBalloonType -> dialogueFont.res
        fontStyle == "manuscrita" -> R.font.patrick_hand
        fontStyle == "sussurro" || fontStyle == "whisper" || fontStyle == "italico" -> R.font.comic_neue_bold_italic
        fontStyle == "grito" -> R.font.bangers
        fontStyle == "narracao" -> R.font.balsamiq_sans
        regionType == TranslationBlock.REGION_TYPE_SHOUT -> R.font.bangers
        regionType == TranslationBlock.REGION_TYPE_CAPTION -> R.font.balsamiq_sans
        regionType == TranslationBlock.REGION_TYPE_THOUGHT -> R.font.comic_neue_bold_italic
        regionType == TranslationBlock.REGION_TYPE_SFX -> R.font.comic_spice
        else -> dialogueFont.res
    }

    fun typefaceFor(
        context: Context,
        regionType: String,
        dialogueFont: TranslationFont,
        fontStyle: String? = null,
        text: String = "",
        fontPerBalloonType: Boolean = true,
    ): Typeface {
        if (text.isNotEmpty() && TranslationScriptHelper.containsArabicScript(text)) {
            return runCatching { ResourcesCompat.getFont(context, R.font.noto_sans_arabic_bold) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        }
        if (text.isNotEmpty() && TranslationScriptHelper.containsNonLatinSystemFallbackScript(text)) {
            return Typeface.DEFAULT_BOLD
        }
        if (fontPerBalloonType && (fontStyle == "sistema" || regionType == TranslationBlock.REGION_TYPE_SYSTEM)) {
            return Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val resId = fontResIdFor(
            regionType = regionType,
            dialogueFont = dialogueFont,
            fontStyle = fontStyle,
            text = text,
            fontPerBalloonType = fontPerBalloonType,
        )
        val candidate = runCatching { ResourcesCompat.getFont(context, resId) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        // Guard extended Latin diacritics (Polish/Czech/Romanian/Turkish/Lithuanian/etc.) against missing glyphs (□□□).
        return if (text.isNotEmpty() && !TranslationScriptHelper.hasAllGlyphs(candidate, text)) {
            Typeface.DEFAULT_BOLD
        } else {
            candidate
        }
    }
}
