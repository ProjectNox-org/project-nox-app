package eu.kanade.tachiyomi.ui.browse

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.layout.HomeChromeLayout
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import eu.kanade.tachiyomi.ui.home.HomeScreen
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.service.SourceManager

class Phase5UiContractsTest {

    @Test
    fun `all five fork layout styles are defined distinctly`() {
        AppLayoutStyle.entries shouldBe listOf(
            AppLayoutStyle.NOX,
            AppLayoutStyle.YOKAI,
            AppLayoutStyle.TADAMI,
            AppLayoutStyle.KOMIKKU,
            AppLayoutStyle.MIHON,
        )
    }

    @Test
    fun `HomeScreen exposes distinct nav contracts for phone floating vs tablet rail`() {
        HomeChromeLayout.isTabletUi(393) shouldBe false
        HomeChromeLayout.isTabletUi(800) shouldBe true
        // Smoke reference ensures HomeScreen tab types remain intact
        HomeScreen.Tab.Library().mangaIdToOpen shouldBe null
    }

    @Test
    fun `SearchViewModel preserves distinct sources sharing identical name and lang and respects pinned and disabled IDs`() {
        val source1 = dummySource(id = 1001L, name = "SameName", lang = "pt-BR")
        val source2 = dummySource(id = 2002L, name = "SameName", lang = "pt-BR")
        val disabled = dummySource(id = 3003L, name = "DisabledOne", lang = "pt-BR")

        val prefs = mockk<SourcePreferences>(relaxed = true)
        every { prefs.enabledLanguages } returns pref(setOf("pt-BR", "en"))
        every { prefs.disabledSources } returns pref(setOf("3003"))
        every { prefs.pinnedSources } returns pref(setOf("2002"))
        every { prefs.globalSearchFilterState } returns pref(false)

        val sourceManager = mockk<SourceManager>()
        every { sourceManager.getAll() } returns listOf(source1, source2, disabled)

        val extManager = mockk<ExtensionManager>(relaxed = true)
        val viewModel = object : SearchViewModel(
            sourcePreferences = prefs,
            sourceManager = sourceManager,
            extensionManager = extManager,
            networkToLocalManga = mockk(relaxed = true),
            getManga = mockk(relaxed = true),
            preferences = prefs,
            ioDispatcher = Dispatchers.Unconfined,
        ) {}

        val enabled = viewModel.getEnabledSources()
        enabled shouldHaveSize 2
        // Pinned source 2002 must rank before unpinned 1001 even though both share "SameName (pt-BR)"
        enabled.first().id shouldBe 2002L
        enabled.last().id shouldBe 1001L

        val resultMap = mapOf(
            source1 to SearchItemResult.Success(emptyList()),
            source2 to SearchItemResult.Success(emptyList()),
        ).toSortedMap(viewModel.sortComparator(mapOf(
            source1 to SearchItemResult.Success(emptyList()),
            source2 to SearchItemResult.Success(emptyList()),
        )))
        resultMap.size shouldBe 2
        resultMap shouldContainKey source1
        resultMap shouldContainKey source2
    }

    private fun <T> pref(value: T): Preference<T> = mockk {
        every { get() } returns value
        every { changes() } returns flowOf(value)
    }

    private fun dummySource(id: Long, name: String, lang: String): Source = mockk(relaxed = true) {
        every { this@mockk.id } returns id
        every { this@mockk.name } returns name
        every { this@mockk.lang } returns lang
    }
}
