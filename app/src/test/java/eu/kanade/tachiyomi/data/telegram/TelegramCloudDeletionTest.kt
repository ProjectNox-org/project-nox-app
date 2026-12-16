package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.telegram.TelegramPreferences
import java.util.concurrent.ConcurrentHashMap

class TelegramCloudDeletionTest {

    @Test
    fun `pending upload identity includes chat and message ids`() {
        assertNotEquals(
            PendingUploadKey(chatId = 10L, messageId = 20L),
            PendingUploadKey(chatId = 11L, messageId = 20L),
        )
    }

    @Test
    fun `deletion groups chapters by their stored chat`() {
        val batches = buildTelegramDeletionBatches(
            chapters = listOf(
                chapter(messageId = 2_000_001L, chatId = -100L),
                chapter(messageId = 2_000_002L, chatId = 25L),
                chapter(messageId = 2_000_003L, chatId = -100L),
            ),
            fallbackChatId = 99L,
        )

        assertEquals(
            listOf(
                TelegramDeletionBatch(chatId = -100L, messageIds = listOf(2_000_001L, 2_000_003L)),
                TelegramDeletionBatch(chatId = 25L, messageIds = listOf(2_000_002L)),
            ),
            batches,
        )
    }

    @Test
    fun `legacy chapter uses configured destination when chat is absent`() {
        val batches = buildTelegramDeletionBatches(
            chapters = listOf(chapter(messageId = 2_000_001L, chatId = 0L)),
            fallbackChatId = -200L,
        )

        assertEquals(listOf(TelegramDeletionBatch(-200L, listOf(2_000_001L))), batches)
    }

    @Test
    fun `deletion is blocked when a stored message has no known chat`() {
        val batches = buildTelegramDeletionBatches(
            chapters = listOf(chapter(messageId = 2_000_001L, chatId = 0L)),
            fallbackChatId = 0L,
        )

        assertNull(batches)
    }

    @Test
    fun `clean install defaults telegram cloud translation mode to ORIGINAL raw`() {
        val prefs = TelegramPreferences(TestTelegramPrefStore())
        assertEquals("ORIGINAL", prefs.cloudTranslationUploadMode.get())
        assertEquals(
            TelegramTranslationUploadMode.ORIGINAL,
            TelegramTranslationUploadMode.fromPref(prefs.cloudTranslationUploadMode.get()),
        )
    }

    @Test
    fun `anti-duplication detects already uploaded chapter in same chat index`() {
        val existingIndex = listOf(
            CloudManga(
                title = "Solo Leveling",
                chapters = mutableListOf(
                    CloudChapter(
                        name = "Chapter 202 [Traduzido]",
                        messageId = 81L,
                        fileId = 0,
                        remoteFileId = "BQACAgEAAx0C...",
                        chatId = -1006064564688L,
                    ),
                ),
            ),
        )
        assertTrue(
            TelegramCloudManager.isAlreadySyncedInCloud(
                seriesTitle = "Solo Leveling",
                chapterName = "Chapter 202 [Traduzido]",
                sha256 = "",
                sizeBytes = 0L,
                syncedHashes = emptyList(),
                cloudIndex = existingIndex,
                targetChatId = -1006064564688L,
            ),
        )
        assertFalse(
            TelegramCloudManager.isAlreadySyncedInCloud(
                seriesTitle = "Solo Leveling",
                chapterName = "Chapter 203 [Traduzido]",
                sha256 = "",
                sizeBytes = 0L,
                syncedHashes = emptyList(),
                cloudIndex = existingIndex,
                targetChatId = -1006064564688L,
            ),
        )
    }

    private fun chapter(messageId: Long, chatId: Long) = CloudChapter(
        name = "Chapter 1",
        messageId = messageId,
        fileId = 0,
        remoteFileId = "",
        chatId = chatId,
    )

    private class TestTelegramPrefStore : PreferenceStore {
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
            override fun stateIn(scope: kotlinx.coroutines.CoroutineScope): kotlinx.coroutines.flow.StateFlow<T> = flow
        }

        override fun getString(key: String, defaultValue: String): Preference<String> = pref(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long): Preference<Long> = pref(key, defaultValue)
        override fun getInt(key: String, defaultValue: Int): Preference<Int> = pref(key, defaultValue)
        override fun getFloat(key: String, defaultValue: Float): Preference<Float> = pref(key, defaultValue)
        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> = pref(key, defaultValue)
        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> = pref(key, defaultValue)
        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = pref(key, defaultValue)

        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = pref(key, defaultValue)

        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = pref(key, defaultValue)
        override fun getAll(): Map<String, *> = map
    }
}
