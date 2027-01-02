package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.setting.PlayerSettingsScreen
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_search
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.aniyomi.label_player_settings
import tachiyomi.i18n.aniyomi.pref_player_settings_summary
import tachiyomi.i18n.app_name
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.pref_category_translations
import tachiyomi.i18n.at.pref_translation_summary
import tachiyomi.i18n.browse
import tachiyomi.i18n.label_data_storage
import tachiyomi.i18n.label_settings
import tachiyomi.i18n.label_showcase
import tachiyomi.i18n.nox_sync_subtitle
import tachiyomi.i18n.nox_sync_title
import tachiyomi.i18n.pref_advanced_summary
import tachiyomi.i18n.pref_appearance_summary
import tachiyomi.i18n.pref_backup_summary
import tachiyomi.i18n.pref_browse_summary
import tachiyomi.i18n.pref_category_about
import tachiyomi.i18n.pref_category_advanced
import tachiyomi.i18n.pref_category_appearance
import tachiyomi.i18n.pref_category_debrid
import tachiyomi.i18n.pref_category_discord
import tachiyomi.i18n.pref_debrid_summary
import tachiyomi.i18n.pref_category_downloads
import tachiyomi.i18n.pref_category_library
import tachiyomi.i18n.pref_category_performance
import tachiyomi.i18n.pref_category_reader
import tachiyomi.i18n.pref_category_security
import tachiyomi.i18n.pref_category_tracking
import tachiyomi.i18n.pref_discord_summary
import tachiyomi.i18n.pref_downloads_summary
import tachiyomi.i18n.pref_library_summary
import tachiyomi.i18n.pref_performance_summary
import tachiyomi.i18n.pref_reader_summary
import tachiyomi.i18n.pref_security_summary
import tachiyomi.i18n.pref_telegram
import tachiyomi.i18n.pref_telegram_summary
import tachiyomi.i18n.pref_tracking_summary
import tachiyomi.i18n.settings_group_content
import tachiyomi.i18n.settings_group_personalization
import tachiyomi.i18n.settings_group_services
import tachiyomi.i18n.settings_group_system
import tachiyomi.i18n.showcase_summary
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen

object SettingsMainScreen : Screen() {

    @Composable
    override fun Content() {
        Content(twoPane = false)
    }

    @Composable
    private fun getPalerSurface(): Color {
        val surface = MaterialTheme.colorScheme.surface
        val dark = isSystemInDarkTheme()
        return remember(surface, dark) {
            val arr = FloatArray(3)
            ColorUtils.colorToHSL(surface.toArgb(), arr)
            arr[2] = if (dark) {
                arr[2] - 0.05f
            } else {
                arr[2] + 0.02f
            }.coerceIn(0f, 1f)
            Color.hsl(arr[0], arr[1], arr[2])
        }
    }

    @Composable
    fun Content(twoPane: Boolean) {
        val navigator = LocalNavigator.currentOrThrow
        val backPress = LocalBackPress.currentOrThrow
        val bgActive = eu.kanade.presentation.theme.background.LocalNoxBackgroundActive.current
        val containerColor = when {
            bgActive -> Color.Transparent
            twoPane -> getPalerSurface()
            else -> MaterialTheme.colorScheme.surface
        }
        val topBarState = rememberTopAppBarState()

        androidx.compose.runtime.LaunchedEffect(Unit) {
            runCatching {
                val isIncognito = Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
                Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>()
                    .updateAppNavigationPresence(
                        eu.kanade.tachiyomi.data.discord.DiscordAppScreen.SETTINGS,
                        isIncognito = isIncognito,
                    )
            }
        }

        Scaffold(
            glassHeader = true,
            topBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(topBarState),
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.label_settings),
                    navigateUp = backPress::invoke,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_search),
                                    icon = Icons.Outlined.Search,
                                    onClick = { navigator.navigate(SettingsSearchScreen(), twoPane) },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = scrollBehavior,
                    backgroundColor = if (bgActive) Color.Transparent else null,
                )
            },
            containerColor = containerColor,
            content = { contentPadding ->
                val state = rememberLazyListState()
                val indexSelected = if (twoPane) {
                    items.indexOfFirst { it.screen::class == navigator.items.first()::class }
                        .also {
                            LaunchedEffect(it) {
                                if (it >= 0) {
                                    state.animateScrollToItem(it)
                                    if (it > 0) {
                                        // Lift scroll
                                        topBarState.contentOffset = topBarState.heightOffsetLimit
                                    }
                                }
                            }
                        }
                } else {
                    null
                }

                val layoutDirection = LocalLayoutDirection.current
                LazyColumn(
                    state = state,
                    modifier = Modifier
                        .padding(
                            top = contentPadding.calculateTopPadding(),
                            bottom = contentPadding.calculateBottomPadding(),
                        )
                        .clipToBounds(),
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = 24.dp,
                    ),
                ) {
                    itemsIndexed(
                        items = items,
                        key = { _, item -> item.screen.key },
                    ) { index, item ->
                        // Grouped settings cards (adapted from Yōmotsu v0.24.0, Apache-2.0) keeping all 16 Nox items.
                        val first = items.getOrNull(index - 1)?.section != item.section
                        val last = items.getOrNull(index + 1)?.section != item.section
                        val selected = indexSelected == index
                        val topR = if (first) 20.dp else 4.dp
                        val botR = if (last) 20.dp else 4.dp
                        val cardShape = RoundedCornerShape(
                            topStart = topR,
                            topEnd = topR,
                            bottomStart = botR,
                            bottomEnd = botR,
                        )
                        val isDarkSurface = isSystemInDarkTheme() || MaterialTheme.colorScheme.surface.red < 0.35f
                        val isHighlighted = twoPane && selected
                        val rowBg = when {
                            isHighlighted -> MaterialTheme.colorScheme.primary.copy(alpha = if (isDarkSurface) 0.24f else 0.16f)
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
                        }
                        val rowBorderColor = if (isHighlighted) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                        } else {
                            Color.Transparent
                        }
                        val contentColor = if (isHighlighted) {
                            if (isDarkSurface) Color(0xFFF3E8FF) else MaterialTheme.colorScheme.primary
                        } else {
                            LocalContentColor.current
                        }
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            if (first) {
                                Text(
                                    text = stringResource(item.section.titleRes),
                                    modifier = Modifier
                                        .padding(start = 8.dp, top = 14.dp, bottom = 7.dp)
                                        .semantics { heading() },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val secondaryAccent = eu.kanade.presentation.theme.LocalNoxSecondaryAccent.current
                            val (medallionBg, medallionTint) = when (item.section) {
                                Section.PERSONALIZATION -> {
                                    val c = MaterialTheme.colorScheme.primary
                                    c.copy(alpha = if (isDarkSurface) 0.19f else 0.12f) to (if (isDarkSurface) Color(0xFFD8B4FE) else Color(0xFF6B21A8))
                                }
                                Section.CONTENT -> {
                                    val c = if (isDarkSurface) Color(0xFF38BDF8) else Color(0xFF0284C7)
                                    c.copy(alpha = if (isDarkSurface) 0.15f else 0.11f) to (if (isDarkSurface) Color(0xFF7DD3FC) else Color(0xFF0369A1))
                                }
                                Section.SERVICES -> {
                                    secondaryAccent.copy(alpha = if (isDarkSurface) 0.15f else 0.13f) to (if (isDarkSurface) secondaryAccent else Color(0xFFB45309))
                                }
                                Section.SYSTEM -> {
                                    val c = if (isDarkSurface) Color(0xFF94A3B8) else Color(0xFF475569)
                                    c.copy(alpha = if (isDarkSurface) 0.17f else 0.11f) to (if (isDarkSurface) Color(0xFFCBD5E1) else Color(0xFF334155))
                                }
                            }
                            val indicatorColor = MaterialTheme.colorScheme.primary
                            CompositionLocalProvider(LocalContentColor provides contentColor) {
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier
                                        .padding(vertical = 1.5.dp)
                                        .clip(cardShape)
                                        .background(rowBg)
                                        .then(
                                            if (isHighlighted) {
                                                Modifier.border(
                                                    width = 1.dp,
                                                    color = rowBorderColor,
                                                    shape = cardShape,
                                                )
                                            } else {
                                                Modifier
                                            },
                                        ),
                                ) {
                                    TextPreferenceWidget(
                                        title = item.titleOverride ?: stringResource(item.titleRes),
                                        subtitle = item.subtitleOverride ?: item.formatSubtitle(),
                                        icon = item.icon,
                                        iconTint = medallionTint,
                                        iconContainerColor = medallionBg,
                                        onPreferenceClick = { navigator.navigate(item.screen, twoPane) },
                                    )
                                    if (isHighlighted) {
                                        androidx.compose.foundation.layout.Box(
                                            modifier = Modifier
                                                .align(androidx.compose.ui.Alignment.CenterStart)
                                                .padding(vertical = 10.dp)
                                                .width(3.dp)
                                                .height(28.dp)
                                                .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                                                .background(indicatorColor),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    private fun Navigator.navigate(screen: VoyagerScreen, twoPane: Boolean) {
        if (twoPane) replaceAll(screen) else push(screen)
    }

    private enum class Section(val titleRes: StringResource) {
        PERSONALIZATION(MR.strings.settings_group_personalization),
        CONTENT(MR.strings.settings_group_content),
        SERVICES(MR.strings.settings_group_services),
        SYSTEM(MR.strings.settings_group_system),
    }

    private data class Item(
        val section: Section,
        val titleRes: StringResource,
        val subtitleRes: StringResource? = null,
        val formatSubtitle: @Composable () -> String? = { subtitleRes?.let { stringResource(it) } },
        val icon: ImageVector,
        val screen: VoyagerScreen,
        val titleOverride: String? = null,
        val subtitleOverride: String? = null,
    )

    private val items = listOf(
        // Personalization
        Item(
            section = Section.PERSONALIZATION,
            titleRes = MR.strings.pref_category_appearance,
            subtitleRes = MR.strings.pref_appearance_summary,
            icon = Icons.Outlined.Palette,
            screen = SettingsAppearanceScreen,
        ),
        Item(
            section = Section.PERSONALIZATION,
            titleRes = MR.strings.pref_category_performance,
            subtitleRes = MR.strings.pref_performance_summary,
            icon = Icons.Outlined.Speed,
            screen = SettingsPerformanceScreen,
        ),
        Item(
            section = Section.PERSONALIZATION,
            titleRes = MR.strings.label_showcase,
            subtitleRes = MR.strings.showcase_summary,
            icon = Icons.Outlined.AccountCircle,
            screen = eu.kanade.tachiyomi.ui.profile.NoxShowcaseScreen(),
        ),
        // Content
        Item(
            section = Section.CONTENT,
            titleRes = MR.strings.pref_category_library,
            subtitleRes = MR.strings.pref_library_summary,
            icon = Icons.Outlined.CollectionsBookmark,
            screen = SettingsLibraryScreen,
        ),
        Item(
            section = Section.CONTENT,
            titleRes = MR.strings.pref_category_reader,
            subtitleRes = MR.strings.pref_reader_summary,
            icon = Icons.AutoMirrored.Outlined.ChromeReaderMode,
            screen = SettingsReaderScreen,
        ),
        Item(
            section = Section.CONTENT,
            titleRes = AYMR.strings.label_player_settings,
            subtitleRes = AYMR.strings.pref_player_settings_summary,
            icon = Icons.Outlined.PlayCircleOutline,
            screen = PlayerSettingsScreen,
        ),
        Item(
            section = Section.CONTENT,
            titleRes = MR.strings.pref_category_downloads,
            subtitleRes = MR.strings.pref_downloads_summary,
            icon = Icons.Outlined.GetApp,
            screen = SettingsDownloadScreen,
        ),
        Item(
            section = Section.CONTENT,
            titleRes = MR.strings.browse,
            subtitleRes = MR.strings.pref_browse_summary,
            icon = Icons.Outlined.Explore,
            screen = SettingsBrowseScreen,
        ),
        // Services
        Item(
            section = Section.SERVICES,
            titleRes = MR.strings.pref_telegram,
            subtitleRes = MR.strings.pref_telegram_summary,
            icon = Icons.Outlined.CloudUpload,
            screen = SettingsTelegramScreen,
        ),
        Item(
            section = Section.SERVICES,
            titleRes = ATMR.strings.pref_category_translations,
            subtitleRes = ATMR.strings.pref_translation_summary,
            icon = Icons.Outlined.Translate,
            screen = SettingsTranslationScreen,
        ),
        Item(
            section = Section.SERVICES,
            titleRes = MR.strings.pref_category_tracking,
            subtitleRes = MR.strings.pref_tracking_summary,
            icon = Icons.Outlined.Sync,
            screen = SettingsTrackingScreen,
        ),
        Item(
            section = Section.SERVICES,
            titleRes = MR.strings.pref_category_discord,
            subtitleRes = MR.strings.pref_discord_summary,
            icon = Icons.Outlined.Forum,
            screen = SettingsDiscordScreen,
        ),
        Item(
            section = Section.SERVICES,
            titleRes = MR.strings.pref_category_debrid,
            subtitleRes = MR.strings.pref_debrid_summary,
            icon = Icons.Outlined.CloudUpload,
            screen = SettingsDebridScreen,
        ),
        // System
        Item(
            section = Section.SYSTEM,
            titleRes = MR.strings.label_data_storage,
            subtitleRes = MR.strings.pref_backup_summary,
            icon = Icons.Outlined.Storage,
            screen = SettingsDataScreen,
        ),
        Item(
            section = Section.SYSTEM,
            titleRes = MR.strings.nox_sync_title,
            subtitleRes = MR.strings.nox_sync_subtitle,
            icon = Icons.Outlined.Sync,
            screen = eu.kanade.tachiyomi.ui.more.NoxSyncScreen(),
        ),
        Item(
            section = Section.SYSTEM,
            titleRes = MR.strings.pref_category_security,
            subtitleRes = MR.strings.pref_security_summary,
            icon = Icons.Outlined.Security,
            screen = SettingsSecurityScreen,
        ),
        Item(
            section = Section.SYSTEM,
            titleRes = MR.strings.pref_category_advanced,
            subtitleRes = MR.strings.pref_advanced_summary,
            icon = Icons.Outlined.Code,
            screen = SettingsAdvancedScreen,
        ),
        Item(
            section = Section.SYSTEM,
            titleRes = MR.strings.pref_category_about,
            formatSubtitle = {
                val appName = stringResource(MR.strings.app_name)
                val version = AboutScreen.getVersionName(withBuildDate = false)
                if (appName.endsWith(" Dev", ignoreCase = true) && version.startsWith("Dev ", ignoreCase = true)) {
                    "$appName ${version.removePrefix("Dev ")}"
                } else {
                    "$appName $version"
                }
            },
            icon = Icons.Outlined.Info,
            screen = AboutScreen,
        ),
    )
}
