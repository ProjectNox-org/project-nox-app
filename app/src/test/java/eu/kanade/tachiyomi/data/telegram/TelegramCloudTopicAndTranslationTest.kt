package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.translation.TranslationManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.telegram.TelegramPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

class TelegramCloudTopicAndTranslationTest {

    @TempDir
    lateinit var tempDir: File

    private fun testPrefs(): TelegramPreferences = TelegramPreferences(InMemoryTelegramPrefStore())

    private fun mockContext(): Context {
        val files = File(tempDir, "files").apply { mkdirs() }
        val cache = File(tempDir, "cache").apply { mkdirs() }
        return mockk(relaxed = true) {
            every { filesDir } returns files
            every { cacheDir } returns cache
        }
    }

    @Test
    fun `discoverTopicsFromUpdatesJson parses created, edited, reply events and deduplicates per chat`() {
        val prefs = testPrefs()
        val sampleJson = """
            {
              "ok": true,
              "result": [
                {
                  "update_id": 1001,
                  "message": {
                    "message_id": 10,
                    "message_thread_id": 42,
                    "chat": {"id": -1001234567890, "type": "supergroup", "is_forum": true},
                    "forum_topic_created": {"name": "Mangás Traduzidos"}
                  }
                },
                {
                  "update_id": 1002,
                  "edited_message": {
                    "message_id": 11,
                    "message_thread_id": 42,
                    "chat": {"id": -1001234567890, "type": "supergroup"},
                    "forum_topic_edited": {"name": "Mangás Traduzidos PT-BR"}
                  }
                },
                {
                  "update_id": 1003,
                  "channel_post": {
                    "message_id": 25,
                    "message_thread_id": 77,
                    "chat": {"id": -1001234567890, "type": "supergroup"},
                    "reply_to_message": {
                      "forum_topic_created": {"name": "Solo Leveling"}
                    }
                  }
                },
                {
                  "update_id": 1004,
                  "message": {
                    "message_id": 31,
                    "message_thread_id": 99,
                    "chat": {"id": -1009999999999, "type": "supergroup"},
                    "forum_topic_created": {"name": "Outro Grupo"}
                  }
                },
                {
                  "update_id": 1005,
                  "message": {
                    "message_id": 32,
                    "chat": {"id": -1001234567890, "type": "supergroup"}
                  }
                }
              ]
            }
        """.trimIndent()

        val discovered = TelegramCloudDestination.discoverTopicsFromUpdatesJson(
            chatIdFilter = -1001234567890L,
            updatesJson = sampleJson,
            preferences = prefs,
        )

        assertEquals(2, discovered.size)
        val t42 = discovered.first { it.topicId == 42L }
        val t77 = discovered.first { it.topicId == 77L }
        assertEquals("Mangás Traduzidos PT-BR", t42.title)
        assertEquals("Solo Leveling", t77.title)

        val persisted = TelegramCloudDestination.loadKnownTopics(prefs)
        assertEquals(2, persisted.size)
        assertTrue(persisted.none { it.chatId == "-1009999999999" })
    }

    @Test
    fun `findTopicByNormalizedTitle normalizes accents, punctuation, casing, and whitespace`() {
        val prefs = testPrefs()
        TelegramCloudDestination.recordKnownTopic(prefs, "-100111", 10L, "  Mangás   Traduzidos!  ")
        TelegramCloudDestination.recordKnownTopic(prefs, "-100111", 20L, "Re:Zero — Kara Hajimeru")

        val foundAccents = TelegramCloudDestination.findTopicByNormalizedTitle(
            preferences = prefs,
            chatId = "-100111",
            title = "mangas traduzidos",
        )
        assertNotNull(foundAccents)
        assertEquals(10L, foundAccents!!.topicId)

        val foundPunctuation = TelegramCloudDestination.findTopicByNormalizedTitle(
            preferences = prefs,
            chatId = "-100111",
            title = "RE ZERO   kara  hajimeru!!",
        )
        assertNotNull(foundPunctuation)
        assertEquals(20L, foundPunctuation!!.topicId)

        val wrongChat = TelegramCloudDestination.findTopicByNormalizedTitle(
            preferences = prefs,
            chatId = "-100222",
            title = "mangas traduzidos",
        )
        assertNull(wrongChat)
    }

    @Test
    fun `mediaTopicName and enums parse modes consistently`() {
        assertEquals("Mangás", TelegramCloudDestination.mediaTopicName(isNovel = false, isAnime = false, isTranslated = false))
        assertEquals("Mangás Traduzidos", TelegramCloudDestination.mediaTopicName(isNovel = false, isAnime = false, isTranslated = true))
        assertEquals("Animes", TelegramCloudDestination.mediaTopicName(isNovel = false, isAnime = true, isTranslated = false))
        assertEquals("Novels", TelegramCloudDestination.mediaTopicName(isNovel = true, isAnime = false, isTranslated = false))
        assertEquals("Novels Traduzidas", TelegramCloudDestination.mediaTopicName(isNovel = true, isAnime = false, isTranslated = true))

        assertEquals(TelegramTopicOrganizeMode.AUTO_BY_WORK, TelegramTopicOrganizeMode.fromPref("auto_by_work"))
        assertEquals(TelegramTopicOrganizeMode.AUTO_BY_MEDIA, TelegramTopicOrganizeMode.fromPref("AUTO_BY_MEDIA"))
        assertEquals(TelegramTopicOrganizeMode.MANUAL, TelegramTopicOrganizeMode.fromPref("unknown"))

        assertEquals(TelegramTranslationUploadMode.ORIGINAL, TelegramTranslationUploadMode.fromPref("original"))
        assertEquals(TelegramTranslationUploadMode.TRANSLATED, TelegramTranslationUploadMode.fromPref("TRANSLATED"))
        assertEquals(TelegramTranslationUploadMode.BOTH, TelegramTranslationUploadMode.fromPref("both"))
        assertEquals(TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO, TelegramTranslationUploadMode.fromPref("bogus"))
    }

    @Test
    fun `resolveOrEnsureDestinationForUpload maps AUTO_BY_WORK and AUTO_BY_MEDIA topics for forum chats`() = runBlocking {
        val prefs = testPrefs().apply {
            chatId.set("-100555666777")
            cloudChatIsForum.set(true)
            cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.AUTO_BY_WORK.name)
        }
        TelegramCloudDestination.recordKnownTopic(prefs, "-100555666777", 301L, "Omniscient Reader")
        TelegramCloudDestination.recordKnownTopic(prefs, "-100555666777", 401L, "Mangás Traduzidos")

        val mgr = TelegramCloudManager(mockContext(), prefs)
        val manga = Manga.create().copy(id = 7L, title = "  Omniscient   Reader ")

        val workDest = mgr.resolveOrEnsureDestinationForUpload(manga, isNovel = false, isTranslated = false)
        assertNotNull(workDest)
        assertEquals(301L, workDest!!.topicId)

        prefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.AUTO_BY_MEDIA.name)
        val mediaDest = mgr.resolveOrEnsureDestinationForUpload(manga, isNovel = false, isTranslated = true)
        assertNotNull(mediaDest)
        assertEquals(401L, mediaDest!!.topicId)

        prefs.cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
        val blockedManualForum = mgr.resolveOrEnsureDestinationForUpload(manga, isNovel = false, isTranslated = true)
        assertNull(blockedManualForum)

        prefs.cloudChatIsForum.set(false)
        val nonForumManual = mgr.resolveOrEnsureDestinationForUpload(manga, isNovel = false, isTranslated = true)
        assertNotNull(nonForumManual)
        assertNull(nonForumManual!!.topicId)
    }

    @Test
    fun `sequential Issue 47 upload materializes translated CBZ, preserves original when BOTH or failed`() = runBlocking {
        val prefs = testPrefs().apply {
            enableTelegramCloud.set(false)
            chatId.set("-100888777666")
            deleteLocalAfterUpload.set(true)
        }
        val renderedDir = File(tempDir, "rendered").apply { mkdirs() }
        val page1Bytes = "RIFF-FAKE-WEBP-PAGE-1".toByteArray()
        val page2Bytes = "RIFF-FAKE-WEBP-PAGE-2".toByteArray()
        val page1 = File(renderedDir, "0001.webp").apply { writeBytes(page1Bytes) }
        val page2 = File(renderedDir, "0002.webp").apply { writeBytes(page2Bytes) }

        val originalCbz = File(tempDir, "Cap_01.cbz").apply { writeText("ORIGINAL_CBZ_BYTES") }
        val originalUni = UniFile.fromFile(originalCbz)!!

        val manga = Manga.create().copy(id = 101L, title = "Tower of God")
        val chapter = Chapter.create().copy(id = 202L, mangaId = 101L, name = "Cap. 01")

        val translationMgr = mockk<TranslationManager>()
        every {
            translationMgr.getRenderedChapterArchiveSource(
                match { it.id == 101L },
                match { it.id == 202L },
            )
        } returns ("MangaDex" to listOf(UniFile.fromFile(page1)!!, UniFile.fromFile(page2)!!))
        Injekt.addSingletonFactory<TranslationManager> { translationMgr }

        val mgr = spyk(TelegramCloudManager(mockContext(), prefs))
        val capturedCbz = slot<UniFile>()
        val capturedAllowDelete = mutableListOf<Boolean>()
        val capturedTranslatedFlags = mutableListOf<Boolean>()
        val capturedExtraFiles = mutableListOf<UniFile?>()

        coEvery {
            mgr.uploadChapter(
                manga = any(),
                chapter = any(),
                cbzFile = capture(capturedCbz),
                allowDeleteLocal = capture(capturedAllowDelete),
                isTranslated = capture(capturedTranslatedFlags),
                stagedOwnedFile = any(),
                onVerifiedDeleteExtraFile = captureNullable(capturedExtraFiles),
            )
        } returns Unit

        // Enable cloud after spy construction so init doesn't touch native TDLib
        prefs.enableTelegramCloud.set(true)

        // 1) TRANSLATED_WHEN_AUTO + failure: must NOT upload nor delete local original
        prefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO.name)
        mgr.enqueueDeferredPostTranslationUpload(manga, chapter, originalUni)
        assertTrue(originalCbz.exists(), "Local original must remain untouched while translation runs")
        mgr.handlePostTranslationUpload(manga, chapter, translationSucceeded = false)
        coVerify(exactly = 0) { mgr.uploadChapter(any(), any(), any(), any(), any(), any(), any()) }
        assertTrue(originalCbz.exists(), "Failed translation must preserve original local CBZ")

        // 2) TRANSLATED + success: materializes real CBZ containing rendered store pages & marks extra file
        prefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.TRANSLATED.name)
        mgr.enqueueDeferredPostTranslationUpload(manga, chapter, originalUni)
        mgr.handlePostTranslationUpload(manga, chapter, translationSucceeded = true)
        coVerify(exactly = 1) { mgr.uploadChapter(any(), any(), any(), any(), any(), any(), any()) }
        assertTrue(capturedTranslatedFlags.last())
        assertTrue(capturedAllowDelete.last())
        assertEquals(originalCbz.absolutePath, capturedExtraFiles.last()?.filePath)

        val builtFile = File(capturedCbz.captured.filePath!!)
        assertTrue(builtFile.exists() && builtFile.length() > 0L)
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(builtFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entries[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertEquals(listOf("0001.webp", "0002.webp"), entries.keys.toList())
        assertArrayEquals(page1Bytes, entries["0001.webp"])
        assertArrayEquals(page2Bytes, entries["0002.webp"])
        builtFile.delete()

        // 3) BOTH + success: uploads original with allowDeleteLocal=false, then translated with allowDeleteLocal=true
        capturedAllowDelete.clear()
        capturedTranslatedFlags.clear()
        capturedExtraFiles.clear()
        prefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.BOTH.name)
        mgr.enqueueDeferredPostTranslationUpload(manga, chapter, originalUni)
        mgr.handlePostTranslationUpload(manga, chapter, translationSucceeded = true)
        assertEquals(listOf(false, true), capturedTranslatedFlags)
        assertEquals(listOf(false, true), capturedAllowDelete)
        assertEquals(originalCbz.absolutePath, capturedExtraFiles.last()?.filePath)

        // 4) Queue failure fallback (`releaseDeferredOriginalUpload`): sends original safely
        capturedAllowDelete.clear()
        capturedTranslatedFlags.clear()
        prefs.cloudTranslationUploadMode.set(TelegramTranslationUploadMode.ORIGINAL.name)
        mgr.enqueueDeferredPostTranslationUpload(manga, chapter, originalUni)
        mgr.releaseDeferredOriginalUpload(manga, chapter)
        assertEquals(listOf(false), capturedTranslatedFlags)
        assertTrue(originalCbz.exists(), "Local original preserved when enqueue/release handoff releases without deletion confirmation")
    }
}

private class InMemoryTelegramPrefStore : PreferenceStore {
    private val map = ConcurrentHashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
        override fun key(): String = key
        override fun get(): T = (map[key] as? T) ?: defaultValue
        override fun set(value: T) {
            map[key] = value
            flow.value = value
        }
        override fun isSet(): Boolean = map.containsKey(key)
        override fun delete() {
            map.remove(key)
            flow.value = defaultValue
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> = flow
        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            flow.stateIn(scope, SharingStarted.Eagerly, get())
    }

    override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
    override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
    override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
    override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
    override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
    override fun <T> getObjectFromString(key: String, defaultValue: T, serializer: (T) -> String, deserializer: (String) -> T) = pref(key, defaultValue)
    override fun <T> getObjectFromInt(key: String, defaultValue: T, serializer: (T) -> Int, deserializer: (Int) -> T) = pref(key, defaultValue)
    override fun <T> getObjectSetFromStringSet(key: String, defaultValue: Set<T>, serializer: (T) -> String, deserializer: (String) -> T?) = pref(key, defaultValue)
    override fun getAll(): Map<String, *> = map
}
