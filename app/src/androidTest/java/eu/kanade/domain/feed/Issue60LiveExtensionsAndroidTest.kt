package eu.kanade.domain.feed

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.INovelSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Issue60LiveExtensionsAndroidTest {

    private fun mutateFirstSelectableFilter(filters: FilterList, preferLabels: List<String> = emptyList()): String? {
        fun visit(items: List<*>): String? {
            // Try preferred labels first (e.g. Dublado / Legendado on anime sources)
            for (pref in preferLabels) {
                for (item in items) {
                    when (item) {
                        is AnimeFilter.CheckBox -> if (item.name.contains(pref, ignoreCase = true) && !item.state) {
                            item.state = true; return "AnimeCheck:${item.name}"
                        }
                        is Filter.CheckBox -> if (item.name.contains(pref, ignoreCase = true) && !item.state) {
                            item.state = true; return "MangaCheck:${item.name}"
                        }
                        is AnimeFilter.Select<*> -> {
                            val idx = item.values.indexOfFirst { it.toString().contains(pref, ignoreCase = true) }
                            if (idx > 0) {
                                item.state = idx; return "AnimeSelect:${item.name}=${item.values[idx]}"
                            }
                        }
                        is Filter.Select<*> -> {
                            val idx = item.values.indexOfFirst { it.toString().contains(pref, ignoreCase = true) }
                            if (idx > 0) {
                                item.state = idx; return "MangaSelect:${item.name}=${item.values[idx]}"
                            }
                        }
                        is AnimeFilter.Group<*> -> visit(item.state)?.let { return it }
                        is Filter.Group<*> -> visit(item.state)?.let { return it }
                    }
                }
            }
            // Otherwise mutate first non-default interactive filter
            for (item in items) {
                when (item) {
                    is AnimeFilter.Select<*> -> if (item.values.size > 1 && item.state == 0) {
                        item.state = 1; return "AnimeSelect:${item.name}=${item.values[1]}"
                    }
                    is Filter.Select<*> -> if (item.values.size > 1 && item.state == 0) {
                        item.state = 1; return "MangaSelect:${item.name}=${item.values[1]}"
                    }
                    is AnimeFilter.CheckBox -> if (!item.state) {
                        item.state = true; return "AnimeCheck:${item.name}"
                    }
                    is Filter.CheckBox -> if (!item.state) {
                        item.state = true; return "MangaCheck:${item.name}"
                    }
                    is AnimeFilter.TriState -> if (item.state == AnimeFilter.TriState.STATE_IGNORE) {
                        item.state = AnimeFilter.TriState.STATE_INCLUDE; return "AnimeTri:${item.name}"
                    }
                    is Filter.TriState -> if (item.state == Filter.TriState.STATE_IGNORE) {
                        item.state = Filter.TriState.STATE_INCLUDE; return "MangaTri:${item.name}"
                    }
                    is AnimeFilter.Group<*> -> visit(item.state)?.let { return it }
                    is Filter.Group<*> -> visit(item.state)?.let { return it }
                }
            }
            return null
        }
        return visit(filters.list)
    }

    private fun hasInteractiveFilter(filters: FilterList): Boolean {
        fun visit(items: List<*>): Boolean = items.any { item ->
            when (item) {
                is AnimeFilter.Header, is AnimeFilter.Separator,
                is Filter.Header, is Filter.Separator -> false
                is AnimeFilter.Group<*> -> visit(item.state)
                is Filter.Group<*> -> visit(item.state)
                is AnimeFilter.Select<*> -> item.values.size > 1
                is Filter.Select<*> -> item.values.size > 1
                is AnimeFilter<*>, is Filter<*> -> true
                else -> false
            }
        }
        return visit(filters.list)
    }

    private fun describeFilters(filters: FilterList): String =
        filters.list.joinToString(",") { "${it?.javaClass?.simpleName}:${(it as? Filter<*>)?.name}" }

    @Test
    fun savedFiltersAndFeedWorkEndToEndAcrossRealMangaAnimeAndNovelExtensions(): Unit = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val extensionManager = Injekt.get<ExtensionManager>()
        val novelExtManager = Injekt.get<NovelExtensionManager>()
        val sourceManager = Injekt.get<SourceManager>() as AndroidSourceManager
        val store = AndroidPreferenceStore(context)
        val savedPrefs = SavedSearchPreferences(store)
        val feedPrefs = FeedPreferences(store)

        // Trust any temporarily installed test extensions cleanly for live testing.
        // Note: ExtensionManager flows use SharingStarted.WhileSubscribed, so we must collect
        // the flows directly instead of reading `.value` with zero active collectors.
        novelExtManager.loadInstalledExtensions()
        val untrustedBatch = withTimeoutOrNull(8_000L) {
            extensionManager.untrustedExtensionsFlow.first { list ->
                list.isNotEmpty() || extensionManager.isInitialized.value
            }
        }.orEmpty()
        untrustedBatch.forEach { extensionManager.trust(it) }

        val trustedJob = launch(kotlinx.coroutines.Dispatchers.IO) {
            extensionManager.installedExtensionsFlow.collect { }
        }

        // Wait up to 20s for trusted Manga/Anime/Novel sources to surface interactive filters
        // (lazy anime sources fetch filters over HTTP on initial getFilterList() calls)
        val deadline = System.currentTimeMillis() + 20_000L
        var animeSources: List<AnimeCatalogueSource> = emptyList()
        var mangaSources: List<CatalogueSource> = emptyList()
        var novelSources: List<INovelSource> = emptyList()
        try {
            while (System.currentTimeMillis() < deadline) {
                val allOnline = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    sourceManager.getOnlineSources()
                }
                animeSources = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    allOnline.filterIsInstance<AnimeCatalogueSource>()
                        .filter { runCatching { hasInteractiveFilter(it.getFilterList()) }.getOrDefault(false) }
                }
                novelSources = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    allOnline.filterIsInstance<INovelSource>()
                        .filter { it is CatalogueSource && runCatching { hasInteractiveFilter(it.getFilterList()) }.getOrDefault(false) }
                }
                mangaSources = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    allOnline.filterIsInstance<CatalogueSource>()
                        .filter { it !is AnimeCatalogueSource && it !is INovelSource }
                        .filter { runCatching { hasInteractiveFilter(it.getFilterList()) }.getOrDefault(false) }
                }
                if (animeSources.isNotEmpty() && mangaSources.isNotEmpty() && novelSources.isNotEmpty()) break
                delay(700L)
            }
        } finally {
            trustedJob.cancel()
        }

        val diagMsg = buildString {
            val allOnline = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                sourceManager.getOnlineSources()
            }
            append("trustedBatch=${untrustedBatch.map { it.pkgName }} ")
            append(
                "online=${
                    allOnline.map { s ->
                        val desc = runCatching {
                            when (s) {
                                is AnimeCatalogueSource -> describeFilters(s.getFilterList())
                                is CatalogueSource -> describeFilters(s.getFilterList())
                                else -> "non-catalogue"
                            }
                        }.getOrElse { "err:${it.javaClass.simpleName}" }
                        "${s.name}[$desc]"
                    }
                } ",
            )
            append("counts(manga=${mangaSources.size},anime=${animeSources.size},novel=${novelSources.size})")
        }
        android.util.Log.i("Issue60Diag", diagMsg)

        // Skip cleanly during clean-slate full instrumentation runs after temporary test extensions are uninstalled
        Assume.assumeTrue(
            "Temporary test extensions (Manga/Anime/Novel with filters) required: $diagMsg",
            animeSources.isNotEmpty() && mangaSources.isNotEmpty() && novelSources.isNotEmpty(),
        )

        val origSavedRaw = savedPrefs.raw.get()
        val origFeedRaw = feedPrefs.rawSections.get()

        try {
            savedPrefs.raw.set("")
            feedPrefs.rawSections.set("")

            val testedSummary = JSONArray()
            val targets = listOf(
                Triple("Manga", mangaSources.first(), listOf("Ação", "Fantasia", "Status")),
                Triple("Anime", animeSources.first(), listOf("Dublado", "Legendado", "Status", "Gênero")),
                Triple("Novel", novelSources.first() as CatalogueSource, listOf("Ação", "Fantasia", "Gênero")),
            )

            for ((mediaLabel, src, preferredLabels) in targets) {
                val defaults = src.getFilterList()
                val mutated = src.getFilterList()
                val chosenFilterDesc = mutateFirstSelectableFilter(mutated, preferredLabels)
                assertNotNull("Expected selectable filter on $mediaLabel source ${src.name}", chosenFilterDesc)

                val filtersJson = SourceFilterSerializer.serialize(mutated, defaults)
                assertTrue("Serialized filtersJson blank for ${src.name}", filtersJson.isNotBlank())
                val humanSummary = SourceFilterSerializer.summarize(filtersJson)
                assertTrue("Filter summary blank for ${src.name}", humanSummary.isNotBlank())

                // 1) Save filter-only preset (empty query)
                val filterOnly = savedPrefs.add(
                    sourceId = src.id,
                    name = "$mediaLabel Only",
                    query = "",
                    filtersJson = filtersJson,
                )
                assertEquals("", filterOnly.query)
                assertTrue(filterOnly.filtersJson.isNotBlank())

                // 2) Save filter + query preset
                val withQuery = savedPrefs.add(
                    sourceId = src.id,
                    name = "$mediaLabel Query",
                    query = "leveling",
                    filtersJson = filtersJson,
                )
                assertEquals("leveling", withQuery.query)

                // 3) Rename / update saved preset
                val updated = savedPrefs.update(
                    id = filterOnly.id,
                    name = "$mediaLabel Renamed",
                    query = "isekai",
                    filtersJson = filtersJson,
                )
                assertEquals("$mediaLabel Renamed", updated?.name)
                assertEquals("isekai", updated?.query)

                // 4) Apply saved filters to a fresh FilterList
                val freshTarget = src.getFilterList()
                val applyReport = SourceFilterSerializer.applyTo(freshTarget, updated!!.filtersJson)
                assertTrue("Failed to apply saved filter on ${src.name}: $applyReport", applyReport.appliedCount >= 1)
                assertTrue("Missing filters after apply on ${src.name}: ${applyReport.missingFilters}", applyReport.missingFilters.isEmpty())

                // 5) Add BOTH Saved Search section and Custom Search+Filter section to Feed
                val secSaved = FeedSection(
                    id = "sec_saved_${src.id}",
                    sourceId = src.id,
                    sourceName = src.name,
                    media = mediaLabel,
                    kind = FeedSectionKind.SAVED_SEARCH,
                    query = updated.query,
                    savedSearchId = updated.id,
                    savedSearchName = updated.name,
                    filtersJson = updated.filtersJson,
                )
                val secCustom = FeedSection(
                    id = "sec_custom_${src.id}",
                    sourceId = src.id,
                    sourceName = src.name,
                    media = mediaLabel,
                    kind = FeedSectionKind.SEARCH,
                    query = "",
                    savedSearchName = "Custom $mediaLabel",
                    filtersJson = filtersJson,
                )
                feedPrefs.add(secSaved)
                feedPrefs.add(secCustom)

                // 6) Verify remove works cleanly
                savedPrefs.remove(withQuery.id)
                assertNull(savedPrefs.getById(withQuery.id))

                testedSummary.put(
                    JSONObject()
                        .put("media", mediaLabel)
                        .put("sourceId", src.id)
                        .put("sourceName", src.name)
                        .put("mutatedFilter", chosenFilterDesc)
                        .put("summary", humanSummary)
                        .put("appliedCount", applyReport.appliedCount),
                )
            }

            // 7) Backup & Restore preservation round-trip via real PreferenceRestorer + BackupPreferenceSanitizer
            val snapshotSaved = savedPrefs.raw.get()
            val snapshotFeed = feedPrefs.rawSections.get()
            assertEquals(3, savedPrefs.all().size)
            assertEquals(6, feedPrefs.sections().size)

            val backupPrefs = listOf(
                BackupPreference("pref_saved_searches", StringPreferenceValue(snapshotSaved)),
                BackupPreference("pref_feed_sections", StringPreferenceValue(snapshotFeed)),
            )
            // Verify sanitizer accepts both
            assertTrue(
                BackupPreferenceSanitizer.evaluate(
                    "pref_saved_searches",
                    snapshotSaved,
                    BackupPreferenceSanitizer.Origin.PROJECT_NOX,
                    null,
                ) is BackupPreferenceSanitizer.Decision.Accept,
            )
            assertTrue(
                BackupPreferenceSanitizer.evaluate(
                    "pref_feed_sections",
                    snapshotFeed,
                    BackupPreferenceSanitizer.Origin.PROJECT_NOX,
                    null,
                ) is BackupPreferenceSanitizer.Decision.Accept,
            )

            // Wipe prefs & restore
            savedPrefs.raw.set("")
            feedPrefs.rawSections.set("")
            assertTrue(savedPrefs.all().isEmpty())
            assertTrue(feedPrefs.sections().isEmpty())

            PreferenceRestorer(preferenceStore = store, context = context).restoreApp(
                preferences = backupPrefs,
                backupCategories = null,
                scheduleJobs = false,
            )
            assertEquals(3, savedPrefs.all().size)
            assertEquals(6, feedPrefs.sections().size)
            assertFalse(feedPrefs.sections().any { it.filtersJson.isBlank() })

            val report = JSONObject()
                .put("testedCount", testedSummary.length())
                .put("savedSearchCountAfterRestore", savedPrefs.all().size)
                .put("feedSectionCountAfterRestore", feedPrefs.sections().size)
                .put("sources", testedSummary)

            File(context.getExternalFilesDir(null)!!, "issue60_live_extensions_result.json").writeText(report.toString(2))
        } finally {
            savedPrefs.raw.set(origSavedRaw)
            feedPrefs.rawSections.set(origFeedRaw)
        }
    }
}
