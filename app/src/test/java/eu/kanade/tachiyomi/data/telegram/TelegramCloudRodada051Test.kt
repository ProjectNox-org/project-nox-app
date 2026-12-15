package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.telegram.TelegramPreferences
import java.util.concurrent.ConcurrentHashMap

class TelegramCloudRodada051Test {

    @Test
    fun `enableTelegramCloud is false by default on clean store`() {
        val prefs = TelegramPreferences(TgTestPrefStore())
        assertFalse(prefs.enableTelegramCloud.get())
    }

    @Test
    fun `forum manual mode blocks upload cleanly when work has no bound topic`() = runTest {
        val prefs = TelegramPreferences(TgTestPrefStore()).apply {
            chatId.set("-1006064564688")
            cloudChatIsForum.set(true)
            cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
        }
        val manager = TelegramCloudManager(context = mockk<Context>(relaxed = true), preferences = prefs)
        val manga = Manga.create().copy(id = 77L, title = "Unbound Work")

        val dest = manager.resolveOrEnsureDestinationForUpload(
            manga = manga,
            isNovel = false,
            isTranslated = false,
        )
        assertNull(dest, "Manual mode on forum must never fall back silently to General when no topic is bound")
    }

    @Test
    fun `explicit one-time overrideTopicId routes to selected topic without mutating saved work binding`() = runTest {
        val prefs = TelegramPreferences(TgTestPrefStore()).apply {
            chatId.set("-1006064564688")
            cloudChatIsForum.set(true)
            cloudTopicOrganizeMode.set(TelegramTopicOrganizeMode.MANUAL.name)
        }
        val manager = TelegramCloudManager(context = mockk<Context>(relaxed = true), preferences = prefs)
        val manga = Manga.create().copy(id = 88L, title = "Solo Leveling")

        val oneTime = manager.resolveOrEnsureDestinationForUpload(
            manga = manga,
            isNovel = false,
            isTranslated = false,
            overrideTopicId = 42L,
        )
        assertEquals(-1006064564688L, oneTime?.chatId)
        assertEquals(42L, oneTime?.topicId)
        assertTrue(TelegramCloudDestination.loadWorkDestinations(prefs).isEmpty())

        TelegramCloudDestination.upsertWorkDestination(
            prefs,
            TelegramWorkDestination(
                mangaId = 88L,
                mangaTitle = "Solo Leveling",
                chatId = "-1006064564688",
                topicId = 99L,
                topicTitle = "Solo Leveling",
            ),
        )
        val saved = manager.resolveOrEnsureDestinationForUpload(
            manga = manga,
            isNovel = false,
            isTranslated = false,
        )
        assertEquals(99L, saved?.topicId)

        TelegramCloudDestination.clearWorkDestination(prefs, mangaId = 88L, mangaTitle = "Solo Leveling")
        assertTrue(TelegramCloudDestination.loadWorkDestinations(prefs).isEmpty())
    }

    @Test
    fun `local upload queue item carries sourceId and optional overrideTopicId`() {
        val item = LocalUploadQueueItem(
            id = "q1",
            mangaId = 10L,
            mangaTitle = "Work",
            mangaUrl = "work-url",
            chapterId = 20L,
            chapterName = "Ch 1",
            chapterUrl = "ch-1",
            sourceId = 999L,
            chapterScanlator = "Scan",
            overrideTopicId = 55L,
        )
        assertEquals(999L, item.sourceId)
        assertEquals("Scan", item.chapterScanlator)
        assertEquals(55L, item.overrideTopicId)
    }
}

private class TgTestPrefStore : PreferenceStore {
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
        override fun stateIn(scope: CoroutineScope): StateFlow<T> = flow.stateIn(scope, SharingStarted.Eagerly, get())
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
