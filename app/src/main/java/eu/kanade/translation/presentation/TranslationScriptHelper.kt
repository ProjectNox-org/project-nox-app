package eu.kanade.translation.presentation

import android.graphics.Paint
import android.graphics.Typeface

/**
 * Script-aware utilities for typography, shaping, hyphenation, line breaking, and line-height
 * measurement across all supported output scripts (Latin/extended diacritics, Cyrillic, Greek,
 * Arabic/Persian/Urdu, Hebrew, CJK, Thai, Devanagari/Bengali/Tamil/Indic, Georgian, Armenian).
 */
object TranslationScriptHelper {

    fun containsArabicOrRtl(text: String): Boolean {
        for (ch in text) {
            val dir = Character.getDirectionality(ch)
            if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC ||
                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING ||
                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE
            ) {
                return true
            }
            if (ch in '\u0600'..'\u06FF' ||
                ch in '\u0750'..'\u077F' ||
                ch in '\u08A0'..'\u08FF' ||
                ch in '\uFB50'..'\uFDFF' ||
                ch in '\uFE70'..'\uFEFF' ||
                ch in '\u0590'..'\u05FF'
            ) {
                return true
            }
        }
        return false
    }

    fun containsHebrew(text: String): Boolean = text.any { it in '\u0590'..'\u05FF' || it in '\uFB1D'..'\uFB4F' }

    fun containsArabicScript(text: String): Boolean = text.any {
        it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' ||
            it in '\u08A0'..'\u08FF' || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF'
    }

    fun containsCjk(text: String): Boolean = text.any { ch ->
        ch in '\u3040'..'\u30FF' ||
            ch in '\u3400'..'\u4DBF' ||
            ch in '\u4E00'..'\u9FFF' ||
            ch in '\uAC00'..'\uD7AF'
    }

    fun containsThai(text: String): Boolean = text.any { it in '\u0E00'..'\u0E7F' }

    fun containsDevanagari(text: String): Boolean = text.any { it in '\u0900'..'\u097F' }

    fun containsGreek(text: String): Boolean = text.any { it in '\u0370'..'\u03FF' }

    fun containsTamilOrTelugu(text: String): Boolean = text.any { it in '\u0B80'..'\u0C7F' }

    fun containsNonLatinSystemFallbackScript(text: String): Boolean = text.any { ch ->
        ch in '\u0370'..'\u03FF' || // Greek
            ch in '\u0400'..'\u052F' || // Cyrillic
            ch in '\u0530'..'\u058F' || // Armenian
            ch in '\u0590'..'\u05FF' || // Hebrew
            ch in '\u0900'..'\u0DFF' || // Indic (Devanagari, Bengali, Gurmukhi, Gujarati, Oriya, Tamil, Telugu, Kannada, Malayalam, Sinhala)
            ch in '\u0E00'..'\u0EFF' || // Thai & Lao
            ch in '\u1000'..'\u10FF' || // Myanmar & Georgian
            ch in '\u1200'..'\u137F' || // Ethiopic (Amharic)
            ch in '\u1780'..'\u17FF' || // Khmer
            ch in '\u3040'..'\u30FF' || // Hiragana/Katakana
            ch in '\u3400'..'\u4DBF' || // CJK Ext A
            ch in '\u4E00'..'\u9FFF' || // CJK Unified
            ch in '\uAC00'..'\uD7AF' || // Hangul
            ch in '\u1E00'..'\u1EFF' // Vietnamese / extended Latin diacritics
    }

    fun hasAllGlyphs(typeface: Typeface, text: String): Boolean {
        if (text.isEmpty()) return true
        val paint = Paint().apply { this.typeface = typeface }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val step = Character.charCount(cp)
            if (cp > 0x7F && !Character.isWhitespace(cp) && Character.getType(cp) != Character.FORMAT.toInt()) {
                val sample = text.substring(i, i + step)
                if (!paint.hasGlyph(sample)) return false
            }
            i += step
        }
        return true
    }

    /** Only Latin words may use syllable hyphenation; breaking RTL/CJK/Thai/Indic breaks shaping! */
    fun allowSyllableHyphenation(word: String): Boolean {
        return !containsArabicOrRtl(word) && !containsCjk(word) && !containsThai(word) &&
            !containsNonLatinSystemFallbackScript(word)
    }

    fun localeForText(text: String): java.util.Locale = when {
        containsHebrew(text) -> java.util.Locale.forLanguageTag("he")
        containsArabicScript(text) -> java.util.Locale.forLanguageTag("ar")
        containsThai(text) -> java.util.Locale.forLanguageTag("th")
        else -> java.util.Locale.getDefault()
    }

    /** Representative tall/diacritic sample matching the script of [text] for accurate line-height. */
    fun lineHeightSampleFor(text: String): String {
        return when {
            containsArabicScript(text) -> "الأفغقينًٌٍّ"
            containsHebrew(text) -> "שָׁלוֹם לְךָ|"
            containsThai(text) -> "ก้ำปู่ยี่ไทย|"
            containsCjk(text) -> "日本語한국어中文|Ág"
            containsNonLatinSystemFallbackScript(text) -> "ПриветΕλहिं|Ág"
            else -> "ÁÉÃÇÉÔÓgpqy|"
        }
    }
}
