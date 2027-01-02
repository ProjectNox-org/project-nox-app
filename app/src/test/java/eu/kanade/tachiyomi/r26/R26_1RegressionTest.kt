package eu.kanade.tachiyomi.r26

import androidx.paging.PagingSource
import eu.kanade.domain.source.interactor.GetEnabledAnimeSources
import eu.kanade.domain.source.interactor.GetEnabledNovelSources
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.SourceLanguageMatcher
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.TelegramSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.util.system.LocaleHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.source.SourceLatestPagingSource
import tachiyomi.data.source.SourcePopularPagingSource
import tachiyomi.data.source.SourceSearchPagingSource
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.source.local.LocalAnimeSource
import tachiyomi.source.local.LocalSource
import java.io.File
import java.lang.reflect.Method
import java.nio.file.Files
import java.security.MessageDigest
import tachiyomi.domain.source.model.Source as DomainSource

class R26_1RegressionTest {

    private class AnimeGroupF(name: String, state: List<AnimeFilter<*>>) : AnimeFilter.Group<AnimeFilter<*>>(name, state)
    private class AnimeCheckF(name: String, state: Boolean = false) : AnimeFilter.CheckBox(name, state)
    private class AnimeTextF(name: String, state: String = "") : AnimeFilter.Text(name, state)
    private class AnimeSortF(name: String, values: Array<String>, state: Selection? = null) :
        AnimeFilter.Sort(name, values, state)

    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = f.get(null)
        val alloc = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        @Suppress("UNCHECKED_CAST")
        return alloc.invoke(unsafe, clazz) as T
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun invokeFormat(
        clazz: Class<*>,
        methodName: String,
        sources: List<DomainSource>,
        pinned: Set<String>,
        enabledLangs: Set<String>,
        disabled: Set<String>,
        sortMode: String = "name_asc",
        lastUsed: Long = -1L,
        allowsNsfw: Boolean = true,
        nsfwIds: Set<Long> = emptySet(),
    ): List<DomainSource> {
        val instance = allocateWithoutConstructor(clazz)
        val m: Method = clazz.declaredMethods.first { it.name == methodName }
        m.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return m.invoke(
            instance,
            sources,
            pinned,
            enabledLangs,
            disabled,
            sortMode,
            lastUsed,
            allowsNsfw,
            nsfwIds,
        ) as List<DomainSource>
    }

    @Test
    fun `reteste 01 canonicalization and language matching keep pt-BR distinct from pt-PT`() {
        assertEquals("pt-BR", LocaleHelper.canonicalizeLanguageCode("pt-BR"))
        assertEquals("pt-BR", LocaleHelper.canonicalizeLanguageCode("pt-br"))
        assertEquals("pt-BR", LocaleHelper.canonicalizeLanguageCode("pt_BR"))
        assertEquals("pt-BR", LocaleHelper.canonicalizeLanguageCode("\u200e pt_br "))
        assertEquals("pt", LocaleHelper.canonicalizeLanguageCode("pt"))
        assertEquals("pt", LocaleHelper.canonicalizeLanguageCode("pt-PT"))
        assertEquals("pt", LocaleHelper.canonicalizeLanguageCode("pt_pt"))
        assertEquals("all", LocaleHelper.canonicalizeLanguageCode("multi"))
        assertEquals("all", LocaleHelper.canonicalizeLanguageCode("ALL"))
        assertEquals("id", LocaleHelper.canonicalizeLanguageCode("in"))
        assertEquals("zh-CN", LocaleHelper.canonicalizeLanguageCode("zh_CN"))
        assertEquals("zh-TW", LocaleHelper.canonicalizeLanguageCode("zh-hant"))
        assertEquals("", LocaleHelper.canonicalizeLanguageCode("   "))
        assertNotEquals(
            LocaleHelper.canonicalizeLanguageCode("pt-BR"),
            LocaleHelper.canonicalizeLanguageCode("pt-PT"),
        )
        assertTrue(SourceLanguageMatcher.matchesInstalledSource("pt_BR", setOf("pt-BR")))
        assertFalse(SourceLanguageMatcher.matchesInstalledSource("pt-PT", setOf("pt-BR")))
        assertTrue(SourceLanguageMatcher.matchesInstalledSource("pt-PT", setOf("pt")))
        assertFalse(SourceLanguageMatcher.matchesInstalledSource("en", setOf("pt-BR")))
        assertTrue(SourceLanguageMatcher.matchesInstalledSource("ja", setOf(SourceLanguageMatcher.ALL_WILDCARD)))
    }

    @Test
    fun `reteste 05 anime nested filter groups preserve types hierarchy and sort state`() {
        val colorCheck = AnimeCheckF("Legendado", true)
        val noteText = AnimeTextF("Estudio", "Ufotable")
        val sub = AnimeGroupF("Subgrupo", listOf(colorCheck, noteText))
        val sort = AnimeSortF("Ordem", arrayOf("Popular", "Recente"), AnimeFilter.Sort.Selection(1, false))
        val root = AnimeGroupF("Raiz", listOf(AnimeFilter.Header("Topo"), AnimeFilter.Separator(), sub))

        assertEquals(3, root.state.size)
        assertTrue(root.state[0] is AnimeFilter.Header)
        assertTrue(root.state[1] is AnimeFilter.Separator)
        val recoveredSub = root.state[2] as AnimeGroupF
        assertEquals(true, (recoveredSub.state[0] as AnimeCheckF).state)
        assertEquals("Ufotable", (recoveredSub.state[1] as AnimeTextF).state)
        assertEquals(1, sort.state?.index)
        assertFalse(sort.state?.ascending ?: true)
    }

    @Test
    fun `reteste 02 and addendum built-in local and telegram sources remain visible in all 3 tabs and clear last pin or hidden`() {
        val mangaLocal = DomainSource(LocalSource.ID, "other", "Fonte local", false, isStub = false, isNovel = false, isAnime = false)
        val telegram = DomainSource(TelegramSource.ID, "other", "Telegram", false, isStub = false, isNovel = false, isAnime = false)
        val animeLocal = DomainSource(LocalAnimeSource.ID, "other", "Fonte local", false, isStub = false, isNovel = false, isAnime = true)
        val ptManga = DomainSource(1001L, "pt-BR", "Mangá PT", true, isStub = false, isNovel = false, isAnime = false)
        val enManga = DomainSource(1002L, "en", "Manga EN", true, isStub = false, isNovel = false, isAnime = false)
        val ptAnime = DomainSource(2001L, "pt-BR", "Anime PT", true, isStub = false, isNovel = false, isAnime = true)
        val ptNovel = DomainSource(3001L, "pt-BR", "Novel PT", true, isStub = false, isNovel = true, isAnime = false)

        val all = listOf(mangaLocal, telegram, animeLocal, ptManga, enManga, ptAnime, ptNovel)
        val onlyPtBr = setOf("pt-BR")

        // Addendum: built-in Local + Telegram survive strict pt-BR language filter across Manga, Anime, Novel
        val mangaOut = invokeFormat(GetEnabledSources::class.java, "formatEnabledSources", all, emptySet(), onlyPtBr, emptySet())
        assertTrue(mangaOut.any { it.id == LocalSource.ID })
        assertTrue(mangaOut.any { it.id == TelegramSource.ID })
        assertTrue(mangaOut.any { it.id == 1001L })
        assertFalse(mangaOut.any { it.id == 1002L })

        val animeOut = invokeFormat(GetEnabledAnimeSources::class.java, "formatEnabledAnimeSources", all, emptySet(), onlyPtBr, emptySet())
        assertTrue(animeOut.any { it.id == LocalAnimeSource.ID })
        assertTrue(animeOut.any { it.id == TelegramSource.ID })
        assertTrue(animeOut.any { it.id == 2001L })
        assertFalse(animeOut.any { it.id == 1001L })

        val novelOut = invokeFormat(GetEnabledNovelSources::class.java, "formatEnabledNovelSources", all, emptySet(), onlyPtBr, emptySet())
        assertTrue(novelOut.any { it.id == LocalSource.ID })
        assertTrue(novelOut.any { it.id == TelegramSource.ID })
        assertTrue(novelOut.any { it.id == 3001L })
        assertFalse(novelOut.any { it.id == 1001L })

        // Reteste 02: pin 2 -> unpin 1 -> unpin last -> empty set stays unpinned; hide -> unhide last -> visible again
        val pinnedTwo = invokeFormat(GetEnabledSources::class.java, "formatEnabledSources", all, setOf("1001", "1002"), setOf("pt-BR", "en"), emptySet())
        assertEquals(2, pinnedTwo.count { Pin.Actual in it.pin })
        val pinnedOne = invokeFormat(GetEnabledSources::class.java, "formatEnabledSources", all, setOf("1001"), setOf("pt-BR", "en"), emptySet())
        assertEquals(1, pinnedOne.count { Pin.Actual in it.pin })
        val pinnedEmpty = invokeFormat(GetEnabledSources::class.java, "formatEnabledSources", all, emptySet(), setOf("pt-BR", "en"), emptySet())
        assertEquals(0, pinnedEmpty.count { it.pin == Pins.pinned })

        val hiddenOne = invokeFormat(GetEnabledSources::class.java, "formatEnabledSources", all, emptySet(), setOf("pt-BR", "en"), setOf("1002"))
        assertFalse(hiddenOne.any { it.id == 1002L })
        val hiddenEmpty = invokeFormat(GetEnabledSources::class.java, "formatEnabledSources", all, emptySet(), setOf("pt-BR", "en"), emptySet())
        assertTrue(hiddenEmpty.any { it.id == 1002L })
    }

    @Test
    fun `reteste 13 paging source handles empty page beyond 1 deduplicates loops and rejects unsupported latest`() = runTest {
        val networkToLocal = mockk<NetworkToLocalManga>()
        coEvery { networkToLocal.invoke(any<List<Manga>>()) } answers { firstArg() }

        val makeManga = { url: String, title: String ->
            SManga.create().apply {
                this.url = url
                this.title = title
            }
        }

        val src = object : Source {
            override val id = 777L
            override val name = "Fake Source"
            override val lang = "pt-BR"
            override val supportsLatest = false
            override suspend fun getPopularManga(page: Int): MangasPage = when (page) {
                1 -> MangasPage(listOf(makeManga("/m/1", "Um"), makeManga("/m/2", "Dois")), true)
                2 -> MangasPage(listOf(makeManga("/m/1", "Um"), makeManga("/m/2", "Dois")), true) // duplicate page
                else -> MangasPage(emptyList(), false)
            }
            override suspend fun getLatestUpdates(page: Int): MangasPage = throw AssertionError("Must not be called")
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
                if (page == 1) MangasPage(listOf(makeManga("/s/1", query)), true)
                else MangasPage(emptyList(), true)
            override suspend fun getMangaUpdate(
                manga: SManga,
                chapters: List<SChapter>,
                fetchDetails: Boolean,
                fetchChapters: Boolean,
            ): SMangaUpdate = throw UnsupportedOperationException()
            override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
        }

        val makePaging = { clazz: Class<*> ->
            val inst = allocateWithoutConstructor(clazz)
            val base = tachiyomi.data.source.BaseSourcePagingSource::class.java
            base.getDeclaredField("source").apply { isAccessible = true; set(inst, src) }
            base.getDeclaredField("networkToLocalManga").apply { isAccessible = true; set(inst, networkToLocal) }
            base.getDeclaredField("seenManga").apply { isAccessible = true; set(inst, hashSetOf<String>()) }
            inst
        }

        val pop = makePaging(SourcePopularPagingSource::class.java) as SourcePopularPagingSource

        val p1 = pop.load(PagingSource.LoadParams.Refresh(null, 20, false)) as PagingSource.LoadResult.Page
        assertEquals(2, p1.data.size)
        assertEquals(2L, p1.nextKey)

        // Duplicate-only page yields nextKey = null (stops infinite pagination loop)
        val p2 = pop.load(PagingSource.LoadParams.Append(2L, 20, false)) as PagingSource.LoadResult.Page
        assertTrue(p2.data.isEmpty())
        assertNull(p2.nextKey)

        // Search returning empty page > 1 yields clean empty Page with nextKey = null
        val search = makePaging(SourceSearchPagingSource::class.java) as SourceSearchPagingSource
        SourceSearchPagingSource::class.java.getDeclaredField("query").apply { isAccessible = true; set(search, "Teste") }
        SourceSearchPagingSource::class.java.getDeclaredField("filters").apply { isAccessible = true; set(search, FilterList()) }
        val s1 = search.load(PagingSource.LoadParams.Refresh(null, 20, false)) as PagingSource.LoadResult.Page
        assertEquals(1, s1.data.size)
        val s2 = search.load(PagingSource.LoadParams.Append(2L, 20, false)) as PagingSource.LoadResult.Page
        assertTrue(s2.data.isEmpty())
        assertNull(s2.nextKey)

        // Latest on supportsLatest == false throws UnsupportedOperationException inside LoadResult.Error
        val latest = makePaging(SourceLatestPagingSource::class.java) as SourceLatestPagingSource
        val lRes = latest.load(PagingSource.LoadParams.Refresh(null, 20, false))
        assertTrue(lRes is PagingSource.LoadResult.Error)
        assertTrue((lRes as PagingSource.LoadResult.Error).throwable is UnsupportedOperationException)
    }

    @Test
    fun `section 22 local details json preserves bytes unknown fields and creates no noxml`() = runTest {
        val dir = Files.createTempDirectory("r26-1-local-details-").toFile()
        val seriesDir = File(dir, "Aventura_Coração_日本語").apply { mkdirs() }
        val detailsFile = File(seriesDir, "details.json")
        val rawJson = """
            {
              "title": "Obra Customizada R26.1",
              "author": "Autor Teste",
              "artist": "Artista Teste",
              "description": "Descrição preservada",
              "genre": ["Ação", "Fantasia"],
              "status": "1",
              "custom_unknown_field": {"keep": true, "unicode": "日本語 العربية"}
            }
        """.trimIndent()
        detailsFile.writeText(rawJson, Charsets.UTF_8)
        File(seriesDir, "cover.jpg").writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        val hashBefore = sha256(detailsFile)

        try {
            val uniDir = com.hippo.unifile.UniFile.fromFile(seriesDir)!!
            val coverManager = mockk<tachiyomi.source.local.image.LocalCoverManager>()
            every { coverManager.find(any()) } returns null
            val fs = mockk<tachiyomi.source.local.io.LocalSourceFileSystem>()
            every { fs.getEntry(any()) } returns uniDir
            val ctx = mockk<android.content.Context>(relaxed = true)

            val localSource = allocateWithoutConstructor(LocalSource::class.java)
            LocalSource::class.java.getDeclaredField("context").apply { isAccessible = true; set(localSource, ctx) }
            LocalSource::class.java.getDeclaredField("fileSystem").apply { isAccessible = true; set(localSource, fs) }
            LocalSource::class.java.getDeclaredField("coverManager").apply { isAccessible = true; set(localSource, coverManager) }
            LocalSource::class.java.getDeclaredField("json\$delegate").apply {
                isAccessible = true
                set(localSource, lazy { kotlinx.serialization.json.Json { ignoreUnknownKeys = true } })
            }

            val m = SManga.create().apply { url = "Aventura_Coração_日本語"; title = "Fallback" }
            val getDetails = LocalSource::class.java.getDeclaredMethod(
                "getMangaDetails",
                SManga::class.java,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            val updated = kotlinx.coroutines.runBlocking {
                kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<SManga> { cont ->
                    getDetails.invoke(localSource, m, cont)
                }
            }
            assertEquals("Obra Customizada R26.1", updated.title)
            assertEquals("Autor Teste", updated.author)
            assertEquals("Descrição preservada", updated.description)
            assertEquals(hashBefore, sha256(detailsFile), "details.json must remain byte-identical")
            assertFalse(File(seriesDir, ".noxml").exists(), ".noxml must NOT be created")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `addendum sources group ordering places other after online languages`() {
        val src = File("src/main/java/eu/kanade/tachiyomi/ui/browse/source/SourcesViewModel.kt").readText()
        assertTrue(src.contains("""d1 == "other" && d2 != "other" && d2 != "" -> 1"""))
        assertTrue(src.contains("""d2 == "other" && d1 != "other" && d1 != "" -> -1"""))
        val addons = File("src/main/java/eu/kanade/tachiyomi/ui/browse/external/AddonsStoreTab.kt").readText()
        assertTrue(addons.contains("streaming_ext_prefs"))
        assertTrue(addons.contains("Agrupar por repositório"))
        assertTrue(addons.contains("collapsed_repos"))
        assertTrue(addons.contains("Expandir todos"))
    }
}
