package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.util.fastMap
import androidx.core.content.ContextCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.TriStateListDialog
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import kotlinx.coroutines.launch
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.ResetCategoryFlags
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_NETWORK_NOT_METERED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MARK_DUPLICATE_CHAPTER_READ_EXISTING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MARK_DUPLICATE_CHAPTER_READ_NEW
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_bookmark
import tachiyomi.i18n.action_download
import tachiyomi.i18n.action_edit_categories
import tachiyomi.i18n.action_mark_as_read
import tachiyomi.i18n.action_merge_source_icons
import tachiyomi.i18n.action_series_merging
import tachiyomi.i18n.categories
import tachiyomi.i18n.categorized_display_settings
import tachiyomi.i18n.charging
import tachiyomi.i18n.connected_to_wifi
import tachiyomi.i18n.default_category
import tachiyomi.i18n.default_category_summary
import tachiyomi.i18n.disabled
import tachiyomi.i18n.label_merged_series
import tachiyomi.i18n.library_grouping_author
import tachiyomi.i18n.library_grouping_none
import tachiyomi.i18n.library_grouping_source
import tachiyomi.i18n.library_grouping_status
import tachiyomi.i18n.library_grouping_tag
import tachiyomi.i18n.network_not_metered
import tachiyomi.i18n.num_categories
import tachiyomi.i18n.pref_behavior
import tachiyomi.i18n.pref_category_library
import tachiyomi.i18n.pref_category_library_update
import tachiyomi.i18n.pref_chapter_swipe_end
import tachiyomi.i18n.pref_chapter_swipe_start
import tachiyomi.i18n.pref_group_discovery
import tachiyomi.i18n.pref_hidden_categories
import tachiyomi.i18n.pref_hidden_categories_summary
import tachiyomi.i18n.pref_hide_missing_chapter_indicators
import tachiyomi.i18n.pref_library_grouping
import tachiyomi.i18n.pref_library_grouping_summary
import tachiyomi.i18n.pref_library_update_categories_details
import tachiyomi.i18n.pref_library_update_interval
import tachiyomi.i18n.pref_library_update_refresh_metadata
import tachiyomi.i18n.pref_library_update_refresh_metadata_summary
import tachiyomi.i18n.pref_library_update_restriction
import tachiyomi.i18n.pref_library_update_show_tab_badge
import tachiyomi.i18n.pref_library_update_smart_update
import tachiyomi.i18n.pref_mark_duplicate_read_chapter_read
import tachiyomi.i18n.pref_mark_duplicate_read_chapter_read_existing
import tachiyomi.i18n.pref_mark_duplicate_read_chapter_read_new
import tachiyomi.i18n.pref_series_merging_summary
import tachiyomi.i18n.pref_single_list_library
import tachiyomi.i18n.pref_single_list_library_summary
import tachiyomi.i18n.pref_suggest_group_same_title
import tachiyomi.i18n.pref_suggest_group_same_title_summary
import tachiyomi.i18n.pref_suggestions_from_sources
import tachiyomi.i18n.pref_suggestions_from_sources_summary
import tachiyomi.i18n.pref_taste_profile
import tachiyomi.i18n.pref_taste_profile_summary
import tachiyomi.i18n.pref_update_only_completely_read
import tachiyomi.i18n.pref_update_only_in_release_period
import tachiyomi.i18n.pref_update_only_non_completed
import tachiyomi.i18n.pref_update_only_started
import tachiyomi.i18n.restrictions
import tachiyomi.i18n.update_12hour
import tachiyomi.i18n.update_24hour
import tachiyomi.i18n.update_48hour
import tachiyomi.i18n.update_72hour
import tachiyomi.i18n.update_never
import tachiyomi.i18n.update_weekly
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.i18n.pref_manage_duplicates
import tachiyomi.i18n.pref_manage_duplicates_summary

object SettingsLibraryScreen : SearchableSettings {

    @Composable
    @ReadOnlyComposable
    override fun getTitleRes() = MR.strings.pref_category_library

    @Composable
    override fun getPreferences(): List<Preference> {
        val getCategories = remember { Injekt.get<GetCategories>() }
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }
        val allCategories by getCategories.subscribe().collectAsState(initial = emptyList())

        return listOf(
            getCategoriesGroup(LocalNavigator.currentOrThrow, allCategories, libraryPreferences),
            getGlobalUpdateGroup(allCategories, libraryPreferences),
            getMergedSeriesGroup(libraryPreferences),
            getDiscoveryGroup(libraryPreferences, allCategories),
            getBehaviorGroup(libraryPreferences),
        )
    }

    @Composable
    private fun getCategoriesGroup(
        navigator: Navigator,
        allCategories: List<Category>,
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        val scope = rememberCoroutineScope()
        val userCategoriesCount = allCategories.filterNot(Category::isSystemCategory).size

        // For default category
        val ids = listOf(libraryPreferences.defaultCategory.defaultValue()) +
            allCategories.fastMap { it.id.toInt() }
        val labels = listOf(stringResource(MR.strings.default_category_summary)) +
            allCategories.fastMap { it.visualName }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.categories),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.action_edit_categories),
                    subtitle = pluralStringResource(
                        MR.plurals.num_categories,
                        count = userCategoriesCount,
                        userCategoriesCount,
                    ),
                    onClick = { navigator.push(CategoryScreen()) },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.defaultCategory,
                    entries = ids.zip(labels).toMap(),
                    title = stringResource(MR.strings.default_category),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.categorizedDisplaySettings,
                    title = stringResource(MR.strings.categorized_display_settings),
                    onValueChanged = {
                        if (!it) {
                            scope.launch {
                                Injekt.get<ResetCategoryFlags>().await()
                            }
                        }
                        true
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getGlobalUpdateGroup(
        allCategories: List<Category>,
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current

        val autoUpdateIntervalPref = libraryPreferences.autoUpdateInterval
        val autoUpdateCategoriesPref = libraryPreferences.updateCategories
        val autoUpdateCategoriesExcludePref = libraryPreferences.updateCategoriesExclude

        val autoUpdateInterval by autoUpdateIntervalPref.collectAsState()

        val included by autoUpdateCategoriesPref.collectAsState()
        val excluded by autoUpdateCategoriesExcludePref.collectAsState()
        var showCategoriesDialog by rememberSaveable { mutableStateOf(false) }
        if (showCategoriesDialog) {
            TriStateListDialog(
                title = stringResource(MR.strings.categories),
                message = stringResource(MR.strings.pref_library_update_categories_details),
                items = allCategories,
                initialChecked = included.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                initialInversed = excluded.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                itemLabel = { it.visualName },
                onDismissRequest = { showCategoriesDialog = false },
                onValueChanged = { newIncluded, newExcluded ->
                    autoUpdateCategoriesPref.set(newIncluded.map { it.id.toString() }.toSet())
                    autoUpdateCategoriesExcludePref.set(newExcluded.map { it.id.toString() }.toSet())
                    showCategoriesDialog = false
                },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_library_update),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = autoUpdateIntervalPref,
                    entries = mapOf(
                        0 to stringResource(MR.strings.update_never),
                        12 to stringResource(MR.strings.update_12hour),
                        24 to stringResource(MR.strings.update_24hour),
                        48 to stringResource(MR.strings.update_48hour),
                        72 to stringResource(MR.strings.update_72hour),
                        168 to stringResource(MR.strings.update_weekly),
                    ),
                    title = stringResource(MR.strings.pref_library_update_interval),
                    onValueChanged = {
                        LibraryUpdateJob.setupTask(context, it)
                        true
                    },
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = libraryPreferences.autoUpdateDeviceRestrictions,
                    entries = mapOf(
                        DEVICE_ONLY_ON_WIFI to stringResource(MR.strings.connected_to_wifi),
                        DEVICE_NETWORK_NOT_METERED to stringResource(MR.strings.network_not_metered),
                        DEVICE_CHARGING to stringResource(MR.strings.charging),
                    ),
                    title = stringResource(MR.strings.pref_library_update_restriction),
                    subtitle = stringResource(MR.strings.restrictions),
                    enabled = autoUpdateInterval > 0,
                    onValueChanged = {
                        // Post to event looper to allow the preference to be updated.
                        ContextCompat.getMainExecutor(context).execute { LibraryUpdateJob.setupTask(context) }
                        true
                    },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.categories),
                    subtitle = getCategoriesLabel(
                        allCategories = allCategories,
                        included = included,
                        excluded = excluded,
                    ),
                    onClick = { showCategoriesDialog = true },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.autoUpdateMetadata,
                    title = stringResource(MR.strings.pref_library_update_refresh_metadata),
                    subtitle = stringResource(MR.strings.pref_library_update_refresh_metadata_summary),
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = libraryPreferences.autoUpdateMangaRestrictions,
                    entries = mapOf(
                        MANGA_HAS_UNREAD to stringResource(MR.strings.pref_update_only_completely_read),
                        MANGA_NON_READ to stringResource(MR.strings.pref_update_only_started),
                        MANGA_NON_COMPLETED to stringResource(MR.strings.pref_update_only_non_completed),
                        MANGA_OUTSIDE_RELEASE_PERIOD to stringResource(MR.strings.pref_update_only_in_release_period),
                    ),
                    title = stringResource(MR.strings.pref_library_update_smart_update),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.newShowUpdatesCount,
                    title = stringResource(MR.strings.pref_library_update_show_tab_badge),
                ),
            ),
        )
    }

    @Composable
    private fun getMergedSeriesGroup(
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.label_merged_series),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.seriesMergingEnabled,
                    title = stringResource(MR.strings.action_series_merging),
                    subtitle = stringResource(MR.strings.pref_series_merging_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.autoMergeSameTitle,
                    title = stringResource(MR.strings.pref_suggest_group_same_title),
                    subtitle = stringResource(MR.strings.pref_suggest_group_same_title_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.showMergeSourceIcons,
                    title = stringResource(MR.strings.action_merge_source_icons),
                ),
            ),
        )
    }

    @Composable
    private fun getDiscoveryGroup(
        libraryPreferences: LibraryPreferences,
        allCategories: List<Category>,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_group_discovery),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.tasteProfileEnabled,
                    title = stringResource(MR.strings.pref_taste_profile),
                    subtitle = stringResource(MR.strings.pref_taste_profile_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.suggestionsFromSources,
                    title = stringResource(MR.strings.pref_suggestions_from_sources),
                    subtitle = stringResource(MR.strings.pref_suggestions_from_sources_summary),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.singleListLibrary,
                    title = stringResource(MR.strings.pref_single_list_library),
                    subtitle = stringResource(MR.strings.pref_single_list_library_summary),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.libraryGrouping,
                    entries = mapOf(
                        tachiyomi.domain.library.model.LibraryGrouping.NONE to
                            stringResource(MR.strings.library_grouping_none),
                        tachiyomi.domain.library.model.LibraryGrouping.SOURCE to
                            stringResource(MR.strings.library_grouping_source),
                        tachiyomi.domain.library.model.LibraryGrouping.AUTHOR to
                            stringResource(MR.strings.library_grouping_author),
                        tachiyomi.domain.library.model.LibraryGrouping.STATUS to
                            stringResource(MR.strings.library_grouping_status),
                        tachiyomi.domain.library.model.LibraryGrouping.TAG to
                            stringResource(MR.strings.library_grouping_tag),
                    ),
                    title = stringResource(MR.strings.pref_library_grouping),
                    subtitle = stringResource(MR.strings.pref_library_grouping_summary),
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = libraryPreferences.hiddenCategories,
                    entries = allCategories
                        .filterNot { it.isSystemCategory }
                        .associate { it.id.toString() to it.visualName },
                    title = stringResource(MR.strings.pref_hidden_categories),
                    subtitle = stringResource(MR.strings.pref_hidden_categories_summary),
                ),
            ),
        )
    }

    @Composable
    private fun getBehaviorGroup(
        libraryPreferences: LibraryPreferences,
    ): Preference.PreferenceGroup {
        val navigator = LocalNavigator.currentOrThrow
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_behavior),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.swipeToStartAction,
                    entries = mapOf(
                        LibraryPreferences.ChapterSwipeAction.Disabled to
                            stringResource(MR.strings.disabled),
                        LibraryPreferences.ChapterSwipeAction.ToggleBookmark to
                            stringResource(MR.strings.action_bookmark),
                        LibraryPreferences.ChapterSwipeAction.ToggleRead to
                            stringResource(MR.strings.action_mark_as_read),
                        LibraryPreferences.ChapterSwipeAction.Download to
                            stringResource(MR.strings.action_download),
                    ),
                    title = stringResource(MR.strings.pref_chapter_swipe_start),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = libraryPreferences.swipeToEndAction,
                    entries = mapOf(
                        LibraryPreferences.ChapterSwipeAction.Disabled to
                            stringResource(MR.strings.disabled),
                        LibraryPreferences.ChapterSwipeAction.ToggleBookmark to
                            stringResource(MR.strings.action_bookmark),
                        LibraryPreferences.ChapterSwipeAction.ToggleRead to
                            stringResource(MR.strings.action_mark_as_read),
                        LibraryPreferences.ChapterSwipeAction.Download to
                            stringResource(MR.strings.action_download),
                    ),
                    title = stringResource(MR.strings.pref_chapter_swipe_end),
                ),
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = libraryPreferences.markDuplicateReadChapterAsRead,
                    entries = mapOf(
                        MARK_DUPLICATE_CHAPTER_READ_EXISTING to
                            stringResource(MR.strings.pref_mark_duplicate_read_chapter_read_existing),
                        MARK_DUPLICATE_CHAPTER_READ_NEW to
                            stringResource(MR.strings.pref_mark_duplicate_read_chapter_read_new),
                    ),
                    title = stringResource(MR.strings.pref_mark_duplicate_read_chapter_read),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = libraryPreferences.hideMissingChapters,
                    title = stringResource(MR.strings.pref_hide_missing_chapter_indicators),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_manage_duplicates),
                    subtitle = stringResource(MR.strings.pref_manage_duplicates_summary),
                    onClick = {
                        navigator.push(eu.kanade.tachiyomi.ui.library.duplicates.GlobalDuplicatesScreen())
                    },
                ),
            ),
        )
    }
}
