package eu.kanade.domain.ui

import android.text.format.DateFormat
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.PerformanceProfile
import eu.kanade.domain.ui.model.TabletUiMode
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.domain.ui.model.TimeFormat
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.core.common.util.system.logcat
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

class UiPreferences(
    preferenceStore: PreferenceStore,
) {

    val themeMode: Preference<ThemeMode> = preferenceStore.getEnum("pref_theme_mode_key", ThemeMode.DARK)

    val appTheme: Preference<AppTheme> = preferenceStore.getEnum(
        "pref_app_theme",
        AppTheme.NOX_OBSIDIAN_PURPLE,
    )

    val layoutStyle: Preference<AppLayoutStyle> = preferenceStore.getEnum(
        "pref_app_layout_style",
        AppLayoutStyle.NOX,
    )

    val appBackgroundStyle: Preference<AppBackgroundStyle> = preferenceStore.getEnum(
        "pref_app_background_style",
        AppBackgroundStyle.NOX_COSMIC,
    )

    val backgroundAnimationsEnabled: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_app_background_animations",
        true,
    )

    val performanceProfile: Preference<PerformanceProfile> = preferenceStore.getEnum(
        "pref_performance_profile",
        PerformanceProfile.AUTO,
    )

    val backgroundAnimationMode: Preference<BackgroundAnimationMode> = preferenceStore.getEnum(
        "pref_background_animation_mode",
        BackgroundAnimationMode.REDUCED,
    )

    val reducedImageCache: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_reduced_image_cache",
        false,
    )

    val lowConcurrencyMode: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_low_concurrency_mode",
        false,
    )

    val customBackgroundGifPath: Preference<String> = preferenceStore.getString(
        "pref_custom_background_gif_path",
        "",
    )

    val customBackgroundPngPath: Preference<String> = preferenceStore.getString(
        "pref_custom_background_png_path",
        "",
    )

    val themeDarkAmoled: Preference<Boolean> = preferenceStore.getBoolean("pref_theme_dark_amoled_key", true)

    val customAccentHex: Preference<String> = preferenceStore.getString("pref_custom_accent_hex", "")

    fun restoreNoxDefaults() {
        themeMode.set(ThemeMode.DARK)
        layoutStyle.set(AppLayoutStyle.NOX)
        appTheme.set(AppTheme.NOX_OBSIDIAN_PURPLE)
        appBackgroundStyle.set(AppBackgroundStyle.NOX_COSMIC)
        backgroundAnimationsEnabled.set(true)
        performanceProfile.set(PerformanceProfile.AUTO)
        backgroundAnimationMode.set(BackgroundAnimationMode.REDUCED)
        reducedImageCache.set(false)
        lowConcurrencyMode.set(false)
        themeDarkAmoled.set(true)
        customAccentHex.set("")
        hideNovels.set(false)
        hideFeedTab.set(false)
        moveHistoryToMore.set(false)
    }

    val relativeTime: Preference<Boolean> = preferenceStore.getBoolean("relative_time_v2", true)

    val dateFormat: Preference<String> = preferenceStore.getString("app_date_format", "")

    val timeFormat: Preference<TimeFormat> = preferenceStore.getEnum("app_time_format", TimeFormat.FOLLOW_LANGUAGE)

    val tabletUiMode: Preference<TabletUiMode> = preferenceStore.getEnum("tablet_ui_mode", TabletUiMode.AUTOMATIC)

    val imagesInDescription: Preference<Boolean> = preferenceStore.getBoolean("pref_render_images_description", true)

    val panoramaCover: Preference<Boolean> = preferenceStore.getBoolean("pref_panorama_cover", false)

    val themeCoverBased: Preference<Boolean> = preferenceStore.getBoolean("pref_theme_cover_based", false)

    val groupUpdatesByTitle: Preference<Boolean> = preferenceStore.getBoolean("pref_group_updates_by_title", true)

    val lastUsedLibraryMedia: Preference<String> = preferenceStore.getString("last_used_library_media", "Manga")

    val lastUsedBrowseMedia: Preference<String> = preferenceStore.getString("last_used_browse_media", "Manga")

    val hideNovels: Preference<Boolean> = preferenceStore.getBoolean("pref_hide_novels", false)

    val hideFeedTab: Preference<Boolean> = preferenceStore.getBoolean("pref_hide_feed_tab", false)

    val moveHistoryToMore: Preference<Boolean> = preferenceStore.getBoolean("pref_move_history_to_more", false)

    companion object {
        fun dateFormat(format: String, locale: Locale = Locale.getDefault()): DateTimeFormatter = when (format) {
            "" -> DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale)
            else -> DateTimeFormatter.ofPattern(format, locale)
        }

        fun timeFormat(timeFormat: TimeFormat, locale: Locale = Locale.getDefault(), is24HourSystem: Boolean = false): DateTimeFormatter {
            val use24Hours = when (timeFormat) {
                TimeFormat.FOLLOW_LANGUAGE -> {
                    return DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
                }

                TimeFormat.FOLLOW_SYSTEM -> is24HourSystem
                TimeFormat.HOURS_24 -> true
                TimeFormat.HOURS_12 -> false
            }

            val skeleton = if (use24Hours) "Hm" else "hm"
            val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
            return try {
                DateTimeFormatter.ofPattern(pattern, locale)
            } catch (e: IllegalArgumentException) {
                val fallbackPattern = if (use24Hours) "HH:mm" else "h:mm a"
                logcat(LogPriority.ERROR, e) {
                    "Failed to apply best pattern ('$pattern'), falling back to '$fallbackPattern'"
                }
                DateTimeFormatter.ofPattern(fallbackPattern, locale)
            }
        }

        fun dateTimeFormat(
            dateFormat: String,
            timeFormat: TimeFormat,
            locale: Locale = Locale.getDefault(),
            is24HourSystem: Boolean = false,
        ): DateTimeFormatter {
            return DateTimeFormatterBuilder()
                .append(dateFormat(dateFormat, locale))
                .appendLiteral(' ')
                .append(timeFormat(timeFormat, locale, is24HourSystem))
                .toFormatter(locale)
        }
    }
}
