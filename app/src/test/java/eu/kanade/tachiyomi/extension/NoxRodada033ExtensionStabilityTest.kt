package eu.kanade.tachiyomi.extension

import eu.kanade.domain.extension.interactor.isExtensionInstalledOrUntrustedForStore
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.novel.model.NovelExtension
import eu.kanade.tachiyomi.extension.novel.model.NovelPlugin
import eu.kanade.tachiyomi.extension.novel.reconcileNovelPluginCatalog
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionOriginStore
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionSearchHelper
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionUiModel
import eu.kanade.tachiyomi.ui.browse.novel.buildNovelAvailableSections
import eu.kanade.tachiyomi.ui.browse.novel.collectNovelRepoOptions
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.data.extension.model.NetworkExtensionStore
import mihon.data.extension.model.NetworkLegacyExtension
import mihon.data.extension.model.toAvailableExtensions
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.displayRepoName
import mihon.domain.extension.model.resolveDisplayRepoName
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class NoxRodada033ExtensionStabilityTest {

    private fun sampleStore(signingKey: String = "ANIME_REPO", badgeLabel: String = "Anime"): ExtensionStore {
        return ExtensionStore(
            indexUrl = "https://example.org/index.pb",
            name = "Test Store",
            badgeLabel = badgeLabel,
            signingKey = signingKey,
            contact = ExtensionStore.Contact(website = "https://example.org", discord = null),
            isLegacy = false,
            extensionListUrl = "https://example.org/list.pb",
        )
    }

    @Test
    fun `positiveDownloadId stays strictly positive even when hashCode is negative or MIN_VALUE`() {
        val candidates = listOf(
            "polygenelubricants", // hashCode == Int.MIN_VALUE
            "eu.kanade.tachiyomi.animeextension.pt.animesonlinecc",
            "eu.kanade.tachiyomi.extension.en.mangadex",
            "org.example.negativetoken-1",
            "",
        )
        for (pkg in candidates) {
            val id = ExtensionInstaller.positiveDownloadId(pkg)
            assertTrue(id > 0L, "downloadId for '$pkg' was $id (must be > 0)")
        }
        assertEquals(
            ExtensionInstaller.positiveDownloadId("eu.kanade.tachiyomi.animeextension.pt.foo--12"),
            ExtensionInstaller.positiveDownloadId("eu.kanade.tachiyomi.animeextension.pt.foo"),
        )
    }

    @Test
    fun `canonicalPackageKey strips multisrc numeric suffix only when valid package remains`() {
        assertEquals(
            "eu.kanade.tachiyomi.animeextension.pt.animes",
            ExtensionInstaller.canonicalPackageKey("eu.kanade.tachiyomi.animeextension.pt.animes-2"),
        )
        assertEquals(
            "eu.kanade.tachiyomi.animeextension.pt.animes",
            ExtensionInstaller.canonicalPackageKey("eu.kanade.tachiyomi.animeextension.pt.animes--1"),
        )
        assertEquals(
            "eu.kanade.tachiyomi.extension.all.foo-bar",
            ExtensionInstaller.canonicalPackageKey("eu.kanade.tachiyomi.extension.all.foo-bar"),
        )
        assertEquals(
            "foo-1",
            ExtensionInstaller.canonicalPackageKey("foo-1"),
        )
    }

    @Test
    fun `readBytesCapped accepts payloads within limit and rejects oversized streams`() {
        val okPayload = ByteArray(1024) { (it % 127).toByte() }
        val okSource = Buffer().write(okPayload)
        val read = ExtensionStoreService.readBytesCapped(okSource, maxBytes = 2048L)
        assertEquals(okPayload.size, read.size)

        val oversizedSource = Buffer().write(ByteArray(4096) { 0x2A })
        assertThrows(IllegalArgumentException::class.java) {
            ExtensionStoreService.readBytesCapped(oversizedSource, maxBytes = 2048L)
        }
    }

    @Test
    fun `malformed extensionLib and legacy version strings never throw NumberFormatException`() {
        val store = sampleStore()
        val extList = NetworkExtensionStore.ExtensionList(
            extensions = listOf(
                NetworkExtensionStore.Extension(
                    packageName = "eu.kanade.tachiyomi.animeextension.pt.safe",
                    name = "Aniyomi: Safe",
                    versionName = "1.4.2",
                    versionCode = 12,
                    extensionLib = "  not-a-number ",
                    isTorrent = false,
                    contentWarning = NetworkExtensionStore.ContentWarning.UNSPECIFIED,
                    sources = emptyList(),
                    resources = NetworkExtensionStore.Resources(
                        apkUrl = "https://example.org/a.apk",
                        iconUrl = "https://example.org/a.png",
                    ),
                ),
            ),
        )
        val protoParsed = extList.toAvailableExtensions(store)
        assertEquals(1, protoParsed.size)
        assertEquals(0.0, protoParsed.first().libVersion)

        val legacy = NetworkLegacyExtension(
            name = "Aniyomi: Legacy",
            pkg = "eu.kanade.tachiyomi.animeextension.pt.legacy",
            apk = "legacy.apk",
            lang = "pt-BR",
            code = 9,
            version = "vNext",
            nsfw = 0,
            torrent = 0,
            sources = null,
        ).toAvailableExtension(store, "https://example.org")
        assertEquals(1.0, legacy.libVersion)
    }

    @Test
    fun `nfkd search matching handles accents multisource terms and numeric ids without crashing`() {
        val ext = Extension.Available(
            name = "Pão & Mangá Plus",
            isAnime = true,
            isTorrent = false,
            pkgName = "eu.kanade.tachiyomi.animeextension.pt.paomanga",
            apkUrl = "https://example.org/pao.apk",
            iconUrl = "https://example.org/pao.png",
            libVersion = 1.0,
            versionCode = 1,
            versionName = "1.0.1",
            lang = "pt-BR",
            isNsfw = false,
            sources = listOf(
                Extension.Available.Source(
                    id = 424242L,
                    name = "Ação Anime",
                    lang = "pt-BR",
                    baseUrl = "https://acao.example.org",
                ),
            ),
            store = sampleStore(),
        )
        val key = ExtensionSearchHelper.buildKey(ext)
        assertTrue(ExtensionSearchHelper.matches(ext, key, SourceSearchMatcher.splitTerms("pao")))
        assertTrue(ExtensionSearchHelper.matches(ext, key, SourceSearchMatcher.splitTerms("acao")))
        assertTrue(ExtensionSearchHelper.matches(ext, key, SourceSearchMatcher.splitTerms("424242")))
        assertFalse(ExtensionSearchHelper.matches(ext, key, SourceSearchMatcher.splitTerms("inexistente")))
        assertTrue(SourceSearchMatcher.matches("coracao, nada", "Coração Valente"))
    }

    @Test
    fun `mutex serializes concurrent extension refreshes without overlap`() = runBlocking {
        val mutex = Mutex()
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val completed = AtomicInteger(0)

        (1..6).map {
            async {
                mutex.withLock {
                    val now = active.incrementAndGet()
                    maxConcurrent.updateAndGet { prev -> maxOf(prev, now) }
                    delay(20)
                    active.decrementAndGet()
                    completed.incrementAndGet()
                }
            }
        }.awaitAll()

        assertEquals(1, maxConcurrent.get())
        assertEquals(6, completed.get())
    }

    @Test
    fun `displayRepoName resolves official nox keiyoushi and custom repository names cleanly`() {
        val noxManga = ExtensionStore(
            indexUrl = "https://raw.githubusercontent.com/ProjectNox-org/manga-extensoes/repo/index.min.json",
            name = "Nox",
            badgeLabel = "Manga",
            signingKey = "SIG_NOX",
            contact = ExtensionStore.Contact(website = "https://github.com/ProjectNox-org", discord = null),
            isLegacy = false,
            extensionListUrl = null,
        )
        val noxAnime = noxManga.copy(
            indexUrl = "https://cdn.jsdelivr.net/gh/ProjectNox-org/anime-extensoes@main/index.min.json",
        )
        val noxNovel = noxManga.copy(
            indexUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/main/plugins.min.json",
        )
        val keiyoushi = noxManga.copy(
            indexUrl = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
            name = "Extensions",
        )
        val custom = noxManga.copy(
            indexUrl = "https://custom.example.org/repo/index.json",
            name = "Meu Repo Custom",
            badgeLabel = "Custom",
        )

        assertEquals("Project Nox Mangá", noxManga.displayRepoName())
        assertEquals("Project Nox Anime", noxAnime.displayRepoName())
        assertEquals("Project Nox Novel", noxNovel.displayRepoName())
        assertEquals("Keiyoushi", keiyoushi.displayRepoName())
        assertEquals("Meu Repo Custom", custom.displayRepoName())
        assertEquals("Project Nox Novel", resolveDisplayRepoName(noxNovel.indexUrl, ""))
    }

    @Test
    fun `origin resolver never misattributes sideloads or ambiguous multi-repo signatures`() {
        val storeA = sampleStore(signingKey = "SHARED_SIG").copy(
            indexUrl = "https://raw.githubusercontent.com/ProjectNox-org/manga-extensoes/repo/index.min.json",
            name = "Project Nox",
        )
        val storeB = sampleStore(signingKey = "SHARED_SIG").copy(
            indexUrl = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
            name = "Keiyoushi",
        )
        val pkg = "eu.kanade.tachiyomi.extension.pt.exemplo"

        val sideloaded = ExtensionOriginStore.resolveInstalledExtensionOrigin(
            pkgName = pkg,
            signatureHashes = listOf("UNRECOGNIZED_SIG"),
            recordedOrigin = null,
            configuredStores = listOf(storeA, storeB),
        )
        assertNull(sideloaded)

        val ambiguous = ExtensionOriginStore.resolveInstalledExtensionOrigin(
            pkgName = pkg,
            signatureHashes = listOf("SHARED_SIG"),
            recordedOrigin = null,
            configuredStores = listOf(storeA, storeB),
        )
        assertNull(ambiguous)

        val recorded = ExtensionOriginStore.resolveInstalledExtensionOrigin(
            pkgName = pkg,
            signatureHashes = listOf("SHARED_SIG"),
            recordedOrigin = ExtensionOriginStore.RecordedOrigin(
                storeIndexUrl = storeB.indexUrl,
                storeName = "Keiyoushi",
                signatureHash = "SHARED_SIG",
                versionCode = 10L,
            ),
            configuredStores = listOf(storeA, storeB),
        )
        assertEquals(storeB.indexUrl, recorded?.storeIndexUrl)
        assertEquals("Keiyoushi", recorded?.storeName)
    }

    @Test
    fun `multi-repo identical pkgName stays separated across available installed and cross-repo updates`() {
        val noxStore = ExtensionStore(
            indexUrl = "https://raw.githubusercontent.com/ProjectNox-org/manga-extensoes/repo/index.min.json",
            name = "Nox",
            badgeLabel = "Manga",
            signingKey = "SIG_SHARED",
            contact = ExtensionStore.Contact("https://example.org", null),
            isLegacy = false,
            extensionListUrl = null,
        )
        val keiyoushiStore = ExtensionStore(
            indexUrl = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
            name = "Keiyoushi",
            badgeLabel = "Keiyoushi",
            signingKey = "SIG_SHARED",
            contact = ExtensionStore.Contact("https://example.org", null),
            isLegacy = false,
            extensionListUrl = null,
        )
        val pkg = "eu.kanade.tachiyomi.extension.pt.obra"
        val availNox = Extension.Available(
            name = "Obra",
            pkgName = pkg,
            versionName = "1.4.2",
            versionCode = 2,
            libVersion = 1.4,
            lang = "pt-BR",
            isNsfw = false,
            sources = emptyList(),
            apkUrl = "https://nox.example/obra.apk",
            iconUrl = "https://nox.example/obra.png",
            store = noxStore,
        )
        val availKei = availNox.copy(
            versionName = "1.4.5",
            versionCode = 5,
            apkUrl = "https://kei.example/obra.apk",
            store = keiyoushiStore,
        )

        val deduped = deduplicateAvailableExtensionsByStore(listOf(availNox, availKei, availNox.copy(versionCode = 1)))
        assertEquals(2, deduped.size)

        val installedFromNox = Extension.Installed(
            name = "Obra",
            pkgName = pkg,
            versionName = "1.4.2",
            versionCode = 2,
            libVersion = 1.4,
            lang = "pt-BR",
            isNsfw = false,
            pkgFactory = null,
            sources = emptyList(),
            icon = null,
            isShared = false,
            store = noxStore,
            signatureHash = "SIG_SHARED",
            storeName = "Project Nox Mangá",
            storeIndexUrl = noxStore.indexUrl,
        )

        assertTrue(isExtensionInstalledOrUntrustedForStore(availNox, listOf(installedFromNox), emptyList(), deduped))
        assertFalse(isExtensionInstalledOrUntrustedForStore(availKei, listOf(installedFromNox), emptyList(), deduped))

        val reconciled = reconcileInstalledExtension(
            extension = installedFromNox,
            candidatesForPkg = deduped,
            configuredStores = listOf(noxStore, keiyoushiStore),
        )
        assertTrue(reconciled.hasUpdate)
        assertEquals("Project Nox Mangá", reconciled.resolvedStoreName)
        assertEquals("Keiyoushi", reconciled.updateStoreName)
        assertEquals(keiyoushiStore.indexUrl, reconciled.updateStoreIndexUrl)
    }

    @Test
    fun `search filter and groupByRepo preserve language separation and novel multi-repo identity`() {
        val pluginNox = NovelPlugin(
            id = "novel_site",
            name = "Novel Site",
            lang = "pt-BR",
            version = "1.0.0",
            url = "https://nox.example/a.js",
            repoName = "Project Nox Novel",
            repoUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/main/plugins.min.json",
        )
        val pluginCustom = pluginNox.copy(
            version = "1.1.0",
            url = "https://custom.example/a.js",
            repoName = "Custom Novel Repo",
            repoUrl = "https://custom.example/plugins.json",
        )
        val installedNox = NovelExtension.Installed(
            plugin = pluginNox,
            localPath = "/tmp/novel_site.js",
            sources = emptyList(),
        )

        val (updatedInstalled, availList) = reconcileNovelPluginCatalog(
            installed = listOf(installedNox),
            availablePlugins = listOf(pluginNox, pluginCustom),
        )
        assertEquals(1, availList.size)
        assertEquals("Custom Novel Repo", availList.first().plugin.repoName)
        assertTrue(updatedInstalled.first().hasUpdate)
        assertEquals("Custom Novel Repo", updatedInstalled.first().updateRepoName)

        val repoOptions = collectNovelRepoOptions(updatedInstalled, availList)
        assertEquals(2, repoOptions.size)

        val ptEnList = listOf(
            NovelExtension.Available(pluginCustom),
            NovelExtension.Available(pluginCustom.copy(id = "novel_en", name = "English Novel", lang = "en")),
        )
        val groupedByRepoAndLang = buildNovelAvailableSections(
            available = ptEnList,
            groupByRepo = true,
            langDisplayName = { code -> if (code == "pt-BR") "Português (Brasil)" else "English" },
        )
        assertEquals(2, groupedByRepoAndLang.size)
        assertTrue(groupedByRepoAndLang.any { it.first == "Custom Novel Repo · Português (Brasil)" })
        assertTrue(groupedByRepoAndLang.any { it.first == "Custom Novel Repo · English" })
    }

    @Test
    fun `extension search matches punctuation multiword spaceless and package names across manga anime and novel`() {
        val mangaExt = Extension.Available(
            name = "MangaDex (PT-BR)",
            isAnime = false,
            isTorrent = false,
            pkgName = "eu.kanade.tachiyomi.extension.pt.mangadex",
            apkUrl = "https://example.org/mangadex.apk",
            iconUrl = "https://example.org/mangadex.png",
            libVersion = 1.0,
            versionCode = 1,
            versionName = "1.0.0",
            lang = "pt-BR",
            isNsfw = false,
            sources = listOf(
                Extension.Available.Source(
                    id = 1001L,
                    name = "Project-Nox",
                    lang = "pt-BR",
                    baseUrl = "https://projectnox.org",
                ),
            ),
            store = sampleStore(),
        )
        val animeExt = mangaExt.copy(
            name = "AnimeFire: HD",
            isAnime = true,
            pkgName = "eu.kanade.tachiyomi.animeextension.pt.animefire",
            sources = listOf(
                Extension.Available.Source(
                    id = 2002L,
                    name = "Animes-Brasil",
                    lang = "pt-BR",
                    baseUrl = "https://animesbrasil.example.org",
                ),
            ),
        )
        val mangaKey = ExtensionSearchHelper.buildKey(mangaExt)
        val animeKey = ExtensionSearchHelper.buildKey(animeExt)

        // Punctuation & multi-word & spaceless matching for Manga
        assertTrue(ExtensionSearchHelper.matches(mangaExt, mangaKey, SourceSearchMatcher.splitTerms("mangadex pt")))
        assertTrue(ExtensionSearchHelper.matches(mangaExt, mangaKey, SourceSearchMatcher.splitTerms("projectnox")))
        assertTrue(ExtensionSearchHelper.matches(mangaExt, mangaKey, SourceSearchMatcher.splitTerms("project nox")))
        assertTrue(ExtensionSearchHelper.matches(mangaExt, mangaKey, SourceSearchMatcher.splitTerms("pt mangadex")))

        // Punctuation & spaceless matching for Anime
        assertTrue(ExtensionSearchHelper.matches(animeExt, animeKey, SourceSearchMatcher.splitTerms("animefire hd")))
        assertTrue(ExtensionSearchHelper.matches(animeExt, animeKey, SourceSearchMatcher.splitTerms("animes brasil")))
        assertTrue(ExtensionSearchHelper.matches(animeExt, animeKey, SourceSearchMatcher.splitTerms("animesbrasil")))
        assertFalse(ExtensionSearchHelper.matches(animeExt, animeKey, SourceSearchMatcher.splitTerms("novelfull")))

        // Repo name / generic URL noise must NOT match unrelated extensions
        assertFalse(ExtensionSearchHelper.matches(animeExt, animeKey, SourceSearchMatcher.splitTerms("project nox")))
        assertFalse(ExtensionSearchHelper.matches(animeExt, animeKey, SourceSearchMatcher.splitTerms("manga")))

        // Punctuation & spaceless matching for Novel
        val novelBlob = SourceSearchMatcher.buildNormalizedBlob(
            "Re:Library - Novels",
            "re_library",
        )
        assertTrue(SourceSearchMatcher.matchesPreNormalized(novelBlob, SourceSearchMatcher.splitTerms("re library")))
        assertTrue(SourceSearchMatcher.matchesPreNormalized(novelBlob, SourceSearchMatcher.splitTerms("relibrary")))
        assertTrue(
            SourceSearchMatcher.matchesPreNormalized(novelBlob, SourceSearchMatcher.splitTerms("library novels")),
        )
        assertFalse(SourceSearchMatcher.matchesPreNormalized(novelBlob, SourceSearchMatcher.splitTerms("mangadex")))

        // Accented and plain queries for Mangá Livre / Manga Livre
        val mangaLivreExt = mangaExt.copy(
            name = "Manga Livre.to",
            pkgName = "eu.kanade.tachiyomi.extension.pt.mangalivre",
            sources = listOf(
                Extension.Available.Source(
                    id = 3003L,
                    name = "Mangá Livre",
                    lang = "pt-BR",
                    baseUrl = "https://mangalivre.example.org",
                ),
            ),
        )
        val mangaLivreKey = ExtensionSearchHelper.buildKey(mangaLivreExt)
        assertTrue(
            ExtensionSearchHelper.matches(mangaLivreExt, mangaLivreKey, SourceSearchMatcher.splitTerms("Mangá Livre")),
        )
        assertTrue(
            ExtensionSearchHelper.matches(mangaLivreExt, mangaLivreKey, SourceSearchMatcher.splitTerms("Manga Livre")),
        )
        assertTrue(
            ExtensionSearchHelper.matches(mangaLivreExt, mangaLivreKey, SourceSearchMatcher.splitTerms("mangalivre")),
        )
        assertFalse(ExtensionSearchHelper.matches(mangaExt, mangaKey, SourceSearchMatcher.splitTerms("Mangá Livre")))
    }
}
