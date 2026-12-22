package eu.kanade.presentation.more.settings.screen

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.os.PowerManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import coil3.gif.MovieDrawable
import coil3.gif.repeatCount
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.domain.ui.model.BackgroundAnimationMode
import eu.kanade.domain.ui.model.DevicePerformanceTier
import eu.kanade.domain.ui.model.PerformanceProfile
import eu.kanade.domain.ui.model.TabletUiMode
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.domain.ui.model.TimeFormat
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.appearance.AppLanguageScreen
import eu.kanade.presentation.more.settings.widget.AccentColorPreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppBackgroundPreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppLayoutStylePreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppThemeModePreferenceWidget
import eu.kanade.presentation.more.settings.widget.AppThemePreferenceWidget
import eu.kanade.presentation.util.rememberIs24HourSystem
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toLocalDateTime
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.label_default
import tachiyomi.i18n.pref_animations_paused_profile
import tachiyomi.i18n.pref_animations_paused_system
import tachiyomi.i18n.pref_app_background
import tachiyomi.i18n.pref_app_background_animations
import tachiyomi.i18n.pref_app_background_animations_summary
import tachiyomi.i18n.pref_app_language
import tachiyomi.i18n.pref_app_theme
import tachiyomi.i18n.pref_category_appearance
import tachiyomi.i18n.pref_category_display
import tachiyomi.i18n.pref_category_theme
import tachiyomi.i18n.pref_custom_bg_apply
import tachiyomi.i18n.pref_custom_bg_preview_title
import tachiyomi.i18n.pref_custom_bg_remove
import tachiyomi.i18n.pref_custom_bg_restore
import tachiyomi.i18n.pref_custom_gif_invalid
import tachiyomi.i18n.pref_custom_gif_pick
import tachiyomi.i18n.pref_custom_gif_pick_summary
import tachiyomi.i18n.pref_custom_gif_selected
import tachiyomi.i18n.pref_custom_png_invalid
import tachiyomi.i18n.pref_custom_png_pick
import tachiyomi.i18n.pref_custom_png_pick_summary
import tachiyomi.i18n.pref_custom_png_selected
import tachiyomi.i18n.pref_dark_theme_pure_black
import tachiyomi.i18n.pref_date_format
import tachiyomi.i18n.pref_display_images_description
import tachiyomi.i18n.pref_group_updates
import tachiyomi.i18n.pref_group_updates_summary
import tachiyomi.i18n.pref_layout_style
import tachiyomi.i18n.pref_panorama_cover
import tachiyomi.i18n.pref_relative_format
import tachiyomi.i18n.pref_relative_format_summary
import tachiyomi.i18n.pref_restore_nox_defaults
import tachiyomi.i18n.pref_restore_nox_defaults_confirm
import tachiyomi.i18n.pref_restore_nox_defaults_summary
import tachiyomi.i18n.pref_tablet_ui_mode
import tachiyomi.i18n.pref_theme_cover_based
import tachiyomi.i18n.pref_theme_cover_based_summary
import tachiyomi.i18n.pref_time_format
import tachiyomi.i18n.relative_time_today
import tachiyomi.i18n.requires_app_restart
import tachiyomi.i18n.restored_nox_defaults
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.time.Clock
import tachiyomi.i18n.pref_category_navigation_visibility
import tachiyomi.i18n.pref_hide_feed_tab
import tachiyomi.i18n.pref_hide_feed_tab_summary
import tachiyomi.i18n.pref_hide_novels
import tachiyomi.i18n.pref_hide_novels_summary
import tachiyomi.i18n.pref_move_history_to_more
import tachiyomi.i18n.pref_move_history_to_more_summary

object SettingsAppearanceScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_appearance

    @Composable
    override fun getPreferences(): List<Preference> {
        val uiPreferences = remember { Injekt.get<UiPreferences>() }

        return listOf(
            getThemeGroup(uiPreferences = uiPreferences),
            getNavigationVisibilityGroup(uiPreferences = uiPreferences),
            getDisplayGroup(uiPreferences = uiPreferences),
        )
    }

    @Composable
    private fun getNavigationVisibilityGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_navigation_visibility),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.hideNovels,
                    title = stringResource(MR.strings.pref_hide_novels),
                    subtitle = stringResource(MR.strings.pref_hide_novels_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.hideFeedTab,
                    title = stringResource(MR.strings.pref_hide_feed_tab),
                    subtitle = stringResource(MR.strings.pref_hide_feed_tab_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.moveHistoryToMore,
                    title = stringResource(MR.strings.pref_move_history_to_more),
                    subtitle = stringResource(MR.strings.pref_move_history_to_more_summary),
                ),
            ),
        )
    }

    @Composable
    private fun getThemeGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current

        val themeModePref = uiPreferences.themeMode
        val themeMode by themeModePref.collectAsState()

        val appThemePref = uiPreferences.appTheme
        val appTheme by appThemePref.collectAsState()

        val amoledPref = uiPreferences.themeDarkAmoled
        val amoled by amoledPref.collectAsState()

        val customAccentPref = uiPreferences.customAccentHex
        val customAccentHex by customAccentPref.collectAsState()

        val layoutStylePref = uiPreferences.layoutStyle
        val layoutStyle by layoutStylePref.collectAsState()

        val backgroundStylePref = uiPreferences.appBackgroundStyle
        val backgroundStyle by backgroundStylePref.collectAsState()

        val backgroundAnimationsPref = uiPreferences.backgroundAnimationsEnabled
        val backgroundAnimationsEnabled by backgroundAnimationsPref.collectAsState()
        val performanceProfilePref = uiPreferences.performanceProfile
        val performanceProfile by performanceProfilePref.collectAsState()
        val backgroundAnimModePref = uiPreferences.backgroundAnimationMode
        val backgroundAnimMode by backgroundAnimModePref.collectAsState()

        val customGifPathPref = uiPreferences.customBackgroundGifPath
        val customGifPath by customGifPathPref.collectAsState()
        val customPngPathPref = uiPreferences.customBackgroundPngPath
        val customPngPath by customPngPathPref.collectAsState()
        val scope = rememberCoroutineScope()
        val invalidGifMsg = stringResource(MR.strings.pref_custom_gif_invalid)
        val invalidPngMsg = stringResource(MR.strings.pref_custom_png_invalid)

        var pendingPreviewPath by remember { mutableStateOf<String?>(null) }
        var pendingPreviewIsGif by remember { mutableStateOf(false) }

        val gifPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val previewPath = withContext(Dispatchers.IO) {
                    runCatching {
                        val maxBytes = 24L * 1024L * 1024L
                        val destDir = File(context.filesDir, "backgrounds").apply { mkdirs() }
                        val previewFile = File(destDir, "preview_${System.currentTimeMillis()}.gif")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val header = ByteArray(6)
                            val hRead = input.read(header)
                            val headerStr = if (hRead == 6) String(header, Charsets.US_ASCII) else ""
                            if (headerStr != "GIF87a" && headerStr != "GIF89a") {
                                return@runCatching null
                            }
                            previewFile.outputStream().use { out ->
                                out.write(header, 0, hRead)
                                val buf = ByteArray(16 * 1024)
                                var total = hRead.toLong()
                                while (true) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    total += n
                                    if (total > maxBytes) {
                                        previewFile.delete()
                                        return@runCatching null
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                            previewFile.absolutePath
                        }
                    }.getOrNull()
                }
                if (previewPath != null) {
                    pendingPreviewPath?.let { old -> runCatching { File(old).delete() } }
                    pendingPreviewIsGif = true
                    pendingPreviewPath = previewPath
                } else {
                    context.toast(invalidGifMsg)
                }
            }
        }

        val pngPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val previewPath = withContext(Dispatchers.IO) {
                    runCatching {
                        val maxBytes = 24L * 1024L * 1024L
                        val destDir = File(context.filesDir, "backgrounds").apply { mkdirs() }
                        val previewFile = File(destDir, "preview_${System.currentTimeMillis()}.png")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            previewFile.outputStream().use { out ->
                                val buf = ByteArray(16 * 1024)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    total += n
                                    if (total > maxBytes) {
                                        previewFile.delete()
                                        return@runCatching null
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                        } ?: return@runCatching null
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(previewFile.absolutePath, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                            previewFile.delete()
                            return@runCatching null
                        }
                        previewFile.absolutePath
                    }.getOrNull()
                }
                if (previewPath != null) {
                    pendingPreviewPath?.let { old -> runCatching { File(old).delete() } }
                    pendingPreviewIsGif = false
                    pendingPreviewPath = previewPath
                } else {
                    context.toast(invalidPngMsg)
                }
            }
        }

        val activePreviewPath = pendingPreviewPath
        if (activePreviewPath != null) {
            val previewFile = remember(activePreviewPath) { File(activePreviewPath) }
            val isGifPreview = pendingPreviewIsGif
            AlertDialog(
                onDismissRequest = {
                    runCatching { previewFile.delete() }
                    pendingPreviewPath = null
                },
                title = { Text(text = stringResource(MR.strings.pref_custom_bg_preview_title)) },
                text = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(9f / 14f)
                            .clip(RoundedCornerShape(12.dp)),
                    ) {
                        val req = remember(activePreviewPath, isGifPreview, context) {
                            ImageRequest.Builder(context)
                                .data(previewFile)
                                .crossfade(false)
                                .allowHardware(!isGifPreview)
                                .apply {
                                    if (isGifPreview) {
                                        repeatCount(MovieDrawable.REPEAT_INFINITE)
                                    }
                                }
                                .memoryCacheKey("bg_preview_${previewFile.name}")
                                .build()
                        }
                        AsyncImage(
                            model = req,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val srcPath = activePreviewPath
                            val gif = isGifPreview
                            pendingPreviewPath = null
                            scope.launch {
                                val finalPath = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val destDir = File(context.filesDir, "backgrounds").apply { mkdirs() }
                                        val ext = if (gif) "gif" else "png"
                                        val destFile = File(destDir, "custom_bg_${System.currentTimeMillis()}.$ext")
                                        val srcFile = File(srcPath)
                                        if (!srcFile.renameTo(destFile)) {
                                            srcFile.copyTo(destFile, overwrite = true)
                                            srcFile.delete()
                                        }
                                        destFile.absolutePath
                                    }.getOrNull()
                                }
                                if (finalPath != null) {
                                    if (gif) {
                                        customGifPath.takeIf { it.isNotBlank() && it != finalPath }
                                            ?.let { runCatching { File(it).delete() } }
                                        customGifPathPref.set(finalPath)
                                        backgroundAnimationsPref.set(true)
                                        if (performanceProfile == PerformanceProfile.MAX_PERFORMANCE) {
                                            performanceProfilePref.set(PerformanceProfile.BALANCED)
                                        } else if (
                                            performanceProfile == PerformanceProfile.CUSTOM &&
                                            backgroundAnimMode == BackgroundAnimationMode.DISABLED
                                        ) {
                                            backgroundAnimModePref.set(BackgroundAnimationMode.REDUCED)
                                        }
                                        backgroundStylePref.set(AppBackgroundStyle.CUSTOM_GIF)
                                    } else {
                                        customPngPath.takeIf { it.isNotBlank() && it != finalPath }
                                            ?.let { runCatching { File(it).delete() } }
                                        customPngPathPref.set(finalPath)
                                        backgroundStylePref.set(AppBackgroundStyle.CUSTOM_PNG)
                                    }
                                } else {
                                    context.toast(if (gif) invalidGifMsg else invalidPngMsg)
                                }
                            }
                        },
                    ) {
                        Text(text = stringResource(MR.strings.pref_custom_bg_apply))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            runCatching { previewFile.delete() }
                            pendingPreviewPath = null
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        var showRestoreConfirmDialog by remember { mutableStateOf(false) }

        if (showRestoreConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showRestoreConfirmDialog = false },
                title = { Text(text = stringResource(MR.strings.pref_restore_nox_defaults)) },
                text = { Text(text = stringResource(MR.strings.pref_restore_nox_defaults_confirm)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showRestoreConfirmDialog = false
                            customGifPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
                            customPngPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
                            customGifPathPref.set("")
                            customPngPathPref.set("")
                            uiPreferences.restoreNoxDefaults()
                            context.toast(MR.strings.restored_nox_defaults)
                            (context as? Activity)?.let { ActivityCompat.recreate(it) }
                        },
                    ) {
                        Text(text = stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showRestoreConfirmDialog = false }) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        val powerManager = remember(context) {
            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        }
        val isCustomGifSelected = backgroundStyle == AppBackgroundStyle.CUSTOM_GIF
        val pausedBySystem = backgroundAnimationsEnabled && !isCustomGifSelected &&
            (powerManager?.isPowerSaveMode == true || !ValueAnimator.areAnimatorsEnabled())
        val pausedByProfile = backgroundAnimationsEnabled && !pausedBySystem && !isCustomGifSelected &&
            DevicePerformanceTier.resolveAnimationMode(
                profile = performanceProfile,
                customMode = backgroundAnimMode,
                animationsEnabled = true,
                context = context,
            ) == BackgroundAnimationMode.DISABLED

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_theme),
            preferenceItems = listOf(
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(MR.strings.pref_layout_style),
                ) {
                    AppLayoutStylePreferenceWidget(
                        value = layoutStyle,
                        onItemClick = { layoutStylePref.set(it) },
                    )
                },
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(MR.strings.pref_app_theme),
                ) {
                    Column {
                        AppThemeModePreferenceWidget(
                            value = themeMode,
                            onItemClick = {
                                themeModePref.set(it)
                                setAppCompatDelegateThemeMode(it)
                            },
                        )

                        AppThemePreferenceWidget(
                            value = appTheme,
                            amoled = amoled,
                            onItemClick = {
                                appThemePref.set(it)
                                runCatching {
                                    Injekt.get<eu.kanade.domain.gamification.NoxGamificationManager>()
                                        .onThemeOrBackgroundChanged()
                                }
                            },
                        )

                        AccentColorPreferenceWidget(
                            valueHex = customAccentHex,
                            onSelectHex = { hex ->
                                customAccentPref.set(hex)
                                runCatching {
                                    Injekt.get<eu.kanade.domain.gamification.NoxGamificationManager>()
                                        .onThemeOrBackgroundChanged()
                                }
                            },
                        )
                    }
                },
                Preference.PreferenceItem.SwitchPreference(
                    preference = amoledPref,
                    title = stringResource(MR.strings.pref_dark_theme_pure_black),
                    enabled = themeMode != ThemeMode.LIGHT,
                    onValueChanged = {
                        (context as? Activity)?.let { ActivityCompat.recreate(it) }
                        true
                    },
                ),
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(MR.strings.pref_app_background),
                ) {
                    AppBackgroundPreferenceWidget(
                        value = backgroundStyle,
                        customPngPath = customPngPath,
                        customGifPath = customGifPath,
                        onItemClick = {
                            backgroundStylePref.set(it)
                            runCatching {
                                Injekt.get<eu.kanade.domain.gamification.NoxGamificationManager>()
                                    .onThemeOrBackgroundChanged(it.name)
                            }
                        },
                        onCustomPickRequest = { requested ->
                            if (requested == AppBackgroundStyle.CUSTOM_PNG) {
                                pngPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
                            } else if (requested == AppBackgroundStyle.CUSTOM_GIF) {
                                gifPicker.launch(arrayOf("image/gif"))
                            }
                        },
                    )
                },
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_custom_png_pick),
                    subtitle = if (customPngPath.isNotBlank() && File(customPngPath).exists()) {
                        stringResource(MR.strings.pref_custom_png_selected)
                    } else {
                        stringResource(MR.strings.pref_custom_png_pick_summary)
                    },
                    onClick = { pngPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp")) },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_custom_gif_pick),
                    subtitle = if (customGifPath.isNotBlank() && File(customGifPath).exists()) {
                        stringResource(MR.strings.pref_custom_gif_selected)
                    } else {
                        stringResource(MR.strings.pref_custom_gif_pick_summary)
                    },
                    onClick = { gifPicker.launch(arrayOf("image/gif")) },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_custom_bg_remove),
                    enabled = (customGifPath.isNotBlank() && File(customGifPath).exists()) ||
                        (customPngPath.isNotBlank() && File(customPngPath).exists()),
                    onClick = {
                        customGifPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
                        customPngPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
                        customGifPathPref.set("")
                        customPngPathPref.set("")
                        if (backgroundStyle == AppBackgroundStyle.CUSTOM_GIF ||
                            backgroundStyle == AppBackgroundStyle.CUSTOM_PNG
                        ) {
                            backgroundStylePref.set(AppBackgroundStyle.NOX_COSMIC)
                        }
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_custom_bg_restore),
                    onClick = {
                        backgroundStylePref.set(AppBackgroundStyle.NOX_COSMIC)
                        backgroundAnimationsPref.set(true)
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = backgroundAnimationsPref,
                    title = stringResource(MR.strings.pref_app_background_animations),
                    subtitle = when {
                        pausedBySystem -> stringResource(MR.strings.pref_animations_paused_system)
                        pausedByProfile -> stringResource(MR.strings.pref_animations_paused_profile)
                        else -> stringResource(MR.strings.pref_app_background_animations_summary)
                    },
                    enabled = backgroundStyle.supportsAnimation,
                    onValueChanged = { enabled ->
                        if (enabled) {
                            if (performanceProfile == PerformanceProfile.MAX_PERFORMANCE) {
                                performanceProfilePref.set(PerformanceProfile.BALANCED)
                            } else if (
                                performanceProfile == PerformanceProfile.CUSTOM &&
                                backgroundAnimMode == BackgroundAnimationMode.DISABLED
                            ) {
                                backgroundAnimModePref.set(BackgroundAnimationMode.REDUCED)
                            }
                        }
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.themeCoverBased,
                    title = stringResource(MR.strings.pref_theme_cover_based),
                    subtitle = stringResource(MR.strings.pref_theme_cover_based_summary),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_restore_nox_defaults),
                    subtitle = stringResource(MR.strings.pref_restore_nox_defaults_summary),
                    onClick = { showRestoreConfirmDialog = true },
                ),
            ),
        )
    }

    @Composable
    private fun getDisplayGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val locale = LocalLocale.current
        val is24HourSystem = rememberIs24HourSystem()

        val now = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).toJavaLocalDateTime() }

        val dateFormat by uiPreferences.dateFormat.collectAsState()
        val formattedDateNow = remember(dateFormat) {
            UiPreferences.dateFormat(dateFormat, locale.platformLocale).format(now)
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_app_language),
                    onClick = { navigator.push(AppLanguageScreen()) },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.tabletUiMode,
                    entries = TabletUiMode.entries
                        .associateWith { stringResource(it.titleRes) },
                    title = stringResource(MR.strings.pref_tablet_ui_mode),
                    onValueChanged = {
                        context.toast(MR.strings.requires_app_restart)
                        true
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.dateFormat,
                    entries = DateFormats
                        .associateWith {
                            val formattedDate = UiPreferences.dateFormat(it, locale.platformLocale).format(now)
                            "${it.ifEmpty { stringResource(MR.strings.label_default) }} ($formattedDate)"
                        },
                    title = stringResource(MR.strings.pref_date_format),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.timeFormat,
                    entries = TimeFormat.entries
                        .associateWith {
                            val formattedTime = UiPreferences.timeFormat(
                                it,
                                locale.platformLocale,
                                is24HourSystem,
                            ).format(now)
                            "${stringResource(it.titleRes)} ($formattedTime)"
                        },
                    title = stringResource(MR.strings.pref_time_format),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.relativeTime,
                    title = stringResource(MR.strings.pref_relative_format),
                    subtitle = stringResource(
                        MR.strings.pref_relative_format_summary,
                        stringResource(MR.strings.relative_time_today),
                        formattedDateNow,
                    ),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.imagesInDescription,
                    title = stringResource(MR.strings.pref_display_images_description),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.panoramaCover,
                    title = stringResource(MR.strings.pref_panorama_cover),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.groupUpdatesByTitle,
                    title = stringResource(MR.strings.pref_group_updates),
                    subtitle = stringResource(MR.strings.pref_group_updates_summary),
                ),
            ),
        )
    }
}

private val DateFormats = listOf(
    "", // Default
    "MM/dd/yy",
    "dd/MM/yy",
    "yyyy-MM-dd",
    "dd MMM yyyy",
    "MMM dd, yyyy",
)
