package eu.kanade.tachiyomi.data.telegram

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.TelegramSource
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

@RunWith(AndroidJUnit4::class)
class TelegramRealChannelAuditAndroidTest {

    @Test
    fun auditRealChannelSyncMetadataAndSingleTopicRefresh() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = Injekt.get<TelegramExtensionManager>()
        val sourceManager = Injekt.get<SourceManager>()
        val telegramSource = (sourceManager.get(TelegramSource.ID) as? TelegramSource)
            ?: TelegramSource(context)

        val initOk = manager.ensureInitializedIfSessionExists()
        Log.i(TAG, "ensureInitializedIfSessionExists=$initOk state=${manager.authState.value}")

        var waitedMs = 0L
        while (manager.authState.value != TelegramUserAuthState.Ready && waitedMs < 35_000L) {
            delay(500L)
            waitedMs += 500L
        }
        val finalAuthState = manager.authState.value
        assertTrue(
            "Expected TDLib authState Ready, got $finalAuthState (waited ${waitedMs}ms)",
            finalAuthState == TelegramUserAuthState.Ready,
        )

        manager.ensureCatalogLoaded()

        val targetLink = "https://t.me/c/2084353799"
        val existingChannel = manager.channels.value.firstOrNull { ch ->
            ch.chatId == -1002084353799L ||
                ch.link.contains("2084353799")
        }
        val channel = if (existingChannel != null) {
            existingChannel
        } else {
            val addResult = manager.addChannelLink(targetLink)
            assertTrue("addChannelLink failed: ${addResult.exceptionOrNull()?.message}", addResult.isSuccess)
            addResult.getOrThrow()
        }

        val joinedRes = manager.listJoinedChannels(200)
        val joinedChats = joinedRes.getOrNull().orEmpty()
        val targetInJoined = joinedChats.any { it.chatId == -1002084353799L }

        val syncT0 = System.nanoTime()
        val (syncedChannel, newCount) = manager.syncChannelWithCount(channel.id)
        val syncMs = (System.nanoTime() - syncT0) / 1_000_000L
        val channelWorks = manager.works.value.filter { it.channelId == channel.id }

        val popularT0 = System.nanoTime()
        val popularPage = telegramSource.getPopularManga(1)
        val popularMs = (System.nanoTime() - popularT0) / 1_000_000L

        val preferredWork = channelWorks.firstOrNull { it.topicId == 46314 }
            ?: channelWorks.firstOrNull {
                it.title.contains("Red Storm", ignoreCase = true)
            }
            ?: channelWorks.firstOrNull {
                it.customCoverPath.isNotBlank() && it.description.isNotBlank() && (it.topicId ?: 0) > 0
            }
            ?: channelWorks.firstOrNull { (it.topicId ?: 0) > 0 }
            ?: channelWorks.firstOrNull()

        val report = JSONObject().apply {
            put("authState", finalAuthState::class.simpleName ?: "Unknown")
            put("authWaitMs", waitedMs)
            put("joinedChannelsOk", joinedRes.isSuccess)
            put("joinedChannelsCount", joinedChats.size)
            put("targetInJoined", targetInJoined)
            put("joinedForumCount", joinedChats.count { it.isForum })
            put("channelIdHash", channel.id.hashCode())
            put("channelChatId", syncedChannel?.chatId ?: channel.chatId)
            put("channelIsForum", syncedChannel?.isForum ?: channel.isForum)
            put("channelStatus", syncedChannel?.status ?: channel.status)
            put("channelErrorDetail", syncedChannel?.errorDetail ?: channel.errorDetail)
            put("channelDocsCount", syncedChannel?.docs?.size ?: channel.docs.size)
            put("syncChannelMs", syncMs)
            put("syncNewDocsCount", newCount)
            put("worksCount", channelWorks.size)
            put("worksWithTopicIdCount", channelWorks.count { (it.topicId ?: 0) > 0 })
            put("worksWithCoverCount", channelWorks.count { it.customCoverPath.isNotBlank() && File(it.customCoverPath).exists() })
            put("worksWithSynopsisCount", channelWorks.count { it.description.isNotBlank() })
            put("worksWithTagsCount", channelWorks.count { it.genres.isNotEmpty() || it.tags.isNotEmpty() || it.categories.isNotEmpty() })
            put("getPopularMangaMs", popularMs)
            put("getPopularMangaCount", popularPage.mangas.size)
            put("getPopularMangaHasNext", popularPage.hasNextPage)
        }

        if (preferredWork != null) {
            val smanga = SManga.create().apply {
                title = preferredWork.title
                url = "${TelegramSource.EXT_WORK_PREFIX}${preferredWork.id}"
            }

            val r1T0 = System.nanoTime()
            val update1 = telegramSource.getMangaUpdate(
                manga = smanga,
                chapters = emptyList(),
                fetchDetails = true,
                fetchChapters = true,
            )
            val r1Ms = (System.nanoTime() - r1T0) / 1_000_000L

            val r2T0 = System.nanoTime()
            val update2 = telegramSource.getMangaUpdate(
                manga = smanga,
                chapters = update1.chapters,
                fetchDetails = true,
                fetchChapters = true,
            )
            val r2Ms = (System.nanoTime() - r2T0) / 1_000_000L

            val refreshedWork = manager.works.value.firstOrNull { it.id == preferredWork.id } ?: preferredWork
            val coverFile = refreshedWork.customCoverPath.takeIf { it.isNotBlank() }?.let(::File)
            val genresAll = (refreshedWork.genres + refreshedWork.tags + refreshedWork.categories)
                .filter { it.isNotBlank() }
                .distinct()

            val workObj = JSONObject().apply {
                put("title", refreshedWork.title)
                put("topicId", refreshedWork.topicId ?: JSONObject.NULL)
                put("hasCover", coverFile?.exists() == true)
                put("coverBytes", coverFile?.takeIf { it.exists() }?.length() ?: 0L)
                put("hasSynopsis", refreshedWork.description.isNotBlank())
                put("synopsisLen", refreshedWork.description.length)
                put("genresCount", genresAll.size)
                put("genresSample", JSONArray(genresAll.take(8)))
                put("singleTopicRefresh1Ms", r1Ms)
                put("singleTopicRefresh2Ms", r2Ms)
                put("chaptersCount1", update1.chapters.size)
                put("chaptersCount2", update2.chapters.size)
                put("firstChapterName", update2.chapters.firstOrNull()?.name ?: "")
                put("lastChapterName", update2.chapters.lastOrNull()?.name ?: "")
                put("smangaHasThumbnail", !update2.manga.thumbnail_url.isNullOrBlank())
                put("smangaHasGenre", !update2.manga.genre.isNullOrBlank())
            }
            report.put("inspectedWork", workObj)

            val outSample = JSONArray()
            channelWorks.take(8).forEach { w ->
                outSample.put(
                    JSONObject().apply {
                        put("title", w.title)
                        put("topicId", w.topicId ?: JSONObject.NULL)
                        put("hasCover", w.customCoverPath.isNotBlank() && File(w.customCoverPath).exists())
                        put("hasSynopsis", w.description.isNotBlank())
                        put("tagsCount", (w.genres + w.tags + w.categories).distinct().size)
                    },
                )
            }
            report.put("sampleWorks", outSample)
        }

        val outFile = File(context.getExternalFilesDir(null), "tg_real_audit.json")
        outFile.writeText(report.toString(2))
        Log.i(TAG, "Saved sanitized audit report to ${outFile.absolutePath}")
        assertTrue("Expected non-zero works from channel -1002084353799", channelWorks.isNotEmpty())
        assertTrue("Expected non-zero popular manga from TelegramSource", popularPage.mangas.isNotEmpty())
    }

    companion object {
        private const val TAG = "TelegramRealAudit"
    }
}
