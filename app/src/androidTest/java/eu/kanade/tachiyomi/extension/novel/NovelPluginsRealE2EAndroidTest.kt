package eu.kanade.tachiyomi.extension.novel

import android.app.Application
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager
import eu.kanade.tachiyomi.extension.novel.model.NovelPlugin
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NovelPluginsRealE2EAndroidTest {

    private data class TargetSpec(
        val id: String,
        val fallbackName: String,
        val fallbackLang: String,
        val fallbackSite: String,
        val fallbackUrl: String,
        val searchQuery: String,
    )

    private val targets = listOf(
        TargetSpec(
            id = "allnovel",
            fallbackName = "AllNovel",
            fallbackLang = "English",
            fallbackSite = "https://novelfull.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/english/AllNovel[readnovelfull].js",
            searchQuery = "martial",
        ),
        TargetSpec(
            id = "novelfull",
            fallbackName = "NovelFull",
            fallbackLang = "English",
            fallbackSite = "https://novelfull.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/english/NovelFull[readnovelfull].js",
            searchQuery = "sword",
        ),
        TargetSpec(
            id = "readnovelfull",
            fallbackName = "ReadNovelFull",
            fallbackLang = "English",
            fallbackSite = "https://readnovelfull.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/english/ReadNovelFull[readnovelfull].js",
            searchQuery = "shadow",
        ),
        TargetSpec(
            id = "centralnovel",
            fallbackName = "Central Novel",
            fallbackLang = "Português",
            fallbackSite = "https://centralnovel.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/portuguese/CentralNovel[lightnovelwp].js",
            searchQuery = "magia",
        ),
        TargetSpec(
            id = "boxnovel",
            fallbackName = "BoxNovel",
            fallbackLang = "English",
            fallbackSite = "https://novelnice.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/english/BoxNovel[madara].js",
            searchQuery = "mage",
        ),
        TargetSpec(
            id = "royalroad",
            fallbackName = "Royal Road",
            fallbackLang = "English",
            fallbackSite = "https://www.royalroad.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/english/royalroad.js",
            searchQuery = "mother",
        ),
        TargetSpec(
            id = "scribblehub",
            fallbackName = "Scribble Hub",
            fallbackLang = "English",
            fallbackSite = "https://www.scribblehub.com/",
            fallbackUrl = "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.js/src/plugins/english/scribblehub.js",
            searchQuery = "magic",
        ),
    )

    @Test
    fun validateRealLnReaderV3PluginsAndCleanUp(): Unit = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val extManager = Injekt.get<NovelExtensionManager>()
        val network = Injekt.get<NetworkHelper>()
        val json = Injekt.get<Json>()
        val catalogById = runCatching {
            val resp = network.client.newCall(
                GET("https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/.dist/plugins.min.json"),
            ).execute()
            val body = resp.body.string()
            resp.close()
            json.parseToJsonElement(body).jsonArray.associateBy {
                it.jsonObject["id"]?.jsonPrimitive?.content.orEmpty()
            }
        }.getOrDefault(emptyMap())

        val results = mutableListOf<org.json.JSONObject>()
        val installedByTest = mutableListOf<String>()
        var moduleNotFoundCount = 0

        try {
            for ((idx, spec) in targets.withIndex()) {
                val entry = catalogById[spec.id]?.jsonObject
                val plugin = NovelPlugin(
                    id = spec.id,
                    name = entry?.get("name")?.jsonPrimitive?.content ?: spec.fallbackName,
                    site = entry?.get("site")?.jsonPrimitive?.content ?: spec.fallbackSite,
                    lang = entry?.get("lang")?.jsonPrimitive?.content ?: spec.fallbackLang,
                    version = entry?.get("version")?.jsonPrimitive?.content ?: "1.0.0",
                    url = entry?.get("url")?.jsonPrimitive?.content ?: spec.fallbackUrl,
                )

                val latch = CountDownLatch(1)
                var installedOk = false
                extManager.installPlugin(plugin) { ok ->
                    installedOk = ok
                    latch.countDown()
                }
                latch.await(30, TimeUnit.SECONDS)
                if (installedOk) installedByTest += spec.id

                // Reload installed extensions to verify persistence
                extManager.loadInstalledExtensions()
                val installedExt = extManager.installedExtensions.value.firstOrNull { it.plugin.id == spec.id }
                val wrapper = installedExt?.sources?.firstOrNull() as? NovelSourceWrapper

                val row = org.json.JSONObject().apply {
                    put("id", spec.id)
                    put("name", plugin.name)
                    put("site", plugin.site)
                    put("installed", installedOk)
                    put("persistedOnReload", installedExt != null)
                }

                if (wrapper == null) {
                    row.put("status", "INSTALL_FAILED")
                    results += row
                    continue
                }

                var firstNovel: SManga? = null
                var popCount = 0
                var latCount = 0
                var searchCount = 0
                var detailsOk = false
                var chaptersCount = 0
                var chapterHtmlLen = 0
                var savedHtmlOk = false
                var failureMsg: String? = null

                val popRes = runCatching { wrapper.getPopularManga(1) }
                popRes.onSuccess { page ->
                    popCount = page.mangas.size
                    firstNovel = page.mangas.firstOrNull()
                }.onFailure { failureMsg = "popular: ${it.message}" }

                val latRes = runCatching { wrapper.getLatestUpdates(1) }
                latRes.onSuccess { page ->
                    latCount = page.mangas.size
                    if (firstNovel == null) firstNovel = page.mangas.firstOrNull()
                }.onFailure { if (failureMsg == null) failureMsg = "latest: ${it.message}" }

                val searchRes = runCatching { wrapper.getSearchManga(1, spec.searchQuery, FilterList()) }
                searchRes.onSuccess { page ->
                    searchCount = page.mangas.size
                    if (firstNovel == null) firstNovel = page.mangas.firstOrNull()
                }.onFailure { if (failureMsg == null) failureMsg = "search: ${it.message}" }

                val picked = firstNovel
                if (picked != null) {
                    val updRes = runCatching {
                        wrapper.getMangaUpdate(picked, emptyList(), fetchDetails = true, fetchChapters = true)
                    }
                    val update = updRes.getOrNull()
                    if (update != null) {
                        detailsOk = update.manga.title.isNotBlank() || !update.manga.description.isNullOrBlank()
                        chaptersCount = update.chapters.size
                    } else if (updRes.isFailure && failureMsg == null) {
                        failureMsg = "details/chapters: ${updRes.exceptionOrNull()?.message}"
                    }

                    val firstCh = update?.chapters?.firstOrNull()
                    if (firstCh != null) {
                        val txtRes = runCatching { wrapper.getChapterText(picked.url, firstCh.url) }
                        val html = txtRes.getOrNull()
                        if (!html.isNullOrBlank()) {
                            chapterHtmlLen = html.length
                            val testMangaId = 9_510_000L + idx
                            val testChapterId = 9_520_000L + idx
                            val cacheFile = NovelDownloadManager.getChapterFile(testMangaId, testChapterId)
                            cacheFile.parentFile?.mkdirs()
                            cacheFile.writeText(html)
                            val reread = cacheFile.takeIf { it.exists() }?.readText()
                            savedHtmlOk = !reread.isNullOrBlank() && reread == html
                            cacheFile.delete()
                        } else if (txtRes.isFailure && failureMsg == null) {
                            failureMsg = "chapterText: ${txtRes.exceptionOrNull()?.message}"
                        }
                    }
                }

                if (failureMsg?.contains("Module not found", ignoreCase = true) == true) {
                    moduleNotFoundCount++
                }

                val status = when {
                    popCount > 0 && detailsOk && chaptersCount > 0 && savedHtmlOk -> "PASS_FULL"
                    popCount > 0 || searchCount > 0 -> "PARTIAL_OK"
                    failureMsg?.contains("403") == true || failureMsg?.contains("challenge", ignoreCase = true) == true || failureMsg?.contains("Cloudflare", ignoreCase = true) == true -> "BLOCKED_CLOUDFLARE"
                    else -> "SITE_OR_PARSE_ERROR"
                }

                row.put("popularCount", popCount)
                row.put("latestCount", latCount)
                row.put("searchCount", searchCount)
                row.put("detailsOk", detailsOk)
                row.put("chaptersCount", chaptersCount)
                row.put("chapterHtmlLen", chapterHtmlLen)
                row.put("savedHtmlOk", savedHtmlOk)
                row.put("status", status)
                if (failureMsg != null) row.put("error", failureMsg!!.take(300))
                results += row
            }
        } finally {
            for (pid in installedByTest) {
                extManager.uninstallPlugin(pid)
            }
            delay(1500)
            extManager.loadInstalledExtensions()
        }

        val remainingIds = extManager.installedExtensions.value.map { it.plugin.id }.toSet()
        for (pid in installedByTest) {
            assertFalse("Temp plugin $pid was not uninstalled!", pid in remainingIds)
        }

        val outFile = File(context.getExternalFilesDir(null), "rodada051_novel_e2e.json")
        val report = org.json.JSONObject().apply {
            put("moduleNotFoundCount", moduleNotFoundCount)
            put("testedPlugins", results.size)
            put("plugins", org.json.JSONArray(results))
        }
        outFile.writeText(report.toString(2))

        assertTrue("Expected zero QuickJS Module not found errors across all real plugins", moduleNotFoundCount == 0)
        assertTrue(
            "Expected at least one plugin with full or partial live flow success",
            results.any { it.optString("status") == "PASS_FULL" || it.optString("status") == "PARTIAL_OK" },
        )
    }
}
