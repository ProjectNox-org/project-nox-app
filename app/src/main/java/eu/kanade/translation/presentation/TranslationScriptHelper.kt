package eu.kanade.translation.presentation

/**
 * Script-aware utilities for typography, shaping, hyphenation, and line-height measurement.
 * Guarantees RTL (Arabic/Hebrew/Persian) and CJK scripts never use Latin comic fonts lacking
 * glyphs, Latin-only hyphenation, or Latin ascender/descender height samples.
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

    fun containsCjk(text: String): Boolean {
        return text.any { ch ->
            ch in '\u3040'..'\u30FF' ||
                ch in '\u3400'..'\u4DBF' ||
                ch in '\u4E00'..'\u9FFF' ||
                ch in '\uAC00'..'\uD7AF'
        }
    }

    /** Only Latin words may use syllable hyphenation; breaking Arabic breaks contextual shaping! */
    fun allowSyllableHyphenation(word: String): Boolean {
        return !containsArabicOrRtl(word) && !containsCjk(word)
    }

    /** Representative tall/diacritic sample matching the script of [text] for accurate line-height. */
    fun lineHeightSampleFor(text: String): String {
        return when {
            containsArabicOrRtl(text) -> "الأفغقينًٌٍّ"
            containsCjk(text) -> "日本語한국어中文|Ág"
            else -> "ÁÉÃÇÉÔÓgpqy|"
        }
    }
}
