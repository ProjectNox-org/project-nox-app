package eu.kanade.translation.data

import eu.kanade.tachiyomi.R
import tachiyomi.core.common.preference.Preference

enum class TranslationFont(
    val label: String,
    val res: Int,
    val preferenceValue: Int,
) {
    MANGA_MASTER_BB("Manga Master BB", R.font.manga_master_bb, 1),
    BUBBLE_SANS("Bubble Sans (Scan HQ)", R.font.bubble_sans, 3),
    COMIC_SPICE("ComicSpice", R.font.comic_spice, 4),
    BALSAMIQ_SANS("Balsamiq Sans", R.font.balsamiq_sans, 5),
    COMIC_NEUE("Comic Neue", R.font.comic_neue_bold, 6),
    BANGERS("Bangers (Impacto)", R.font.bangers, 7),
    PATRICK_HAND("Patrick Hand (Manuscrita)", R.font.patrick_hand, 8),
    COMIC_NEUE_ITALIC("Comic Neue Itálica", R.font.comic_neue_bold_italic, 9),
    ;

    companion object {
        @Deprecated("Replaced by PT-BR complete scanlation default BUBBLE_SANS")
        val ANIME_ACE: TranslationFont
            get() = BUBBLE_SANS

        val DEFAULT: TranslationFont = BUBBLE_SANS

        val selectableEntries: List<TranslationFont> = listOf(
            BUBBLE_SANS,
            MANGA_MASTER_BB,
            COMIC_NEUE,
            BANGERS,
            PATRICK_HAND,
            COMIC_NEUE_ITALIC,
            COMIC_SPICE,
            BALSAMIQ_SANS,
        )

        fun fromPreferenceValue(value: Int): TranslationFont {
            return entries.firstOrNull { it.preferenceValue == value } ?: DEFAULT
        }

        fun fromPref(pref: Preference<Int>): TranslationFont {
            val storedValue = pref.get()
            val font = fromPreferenceValue(storedValue)
            if (font.preferenceValue != storedValue) {
                pref.set(font.preferenceValue)
            }
            return font
        }
    }
}
