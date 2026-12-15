package eu.kanade.tachiyomi.data.telegram

import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.telegram.TelegramPreferences

class TelegramTdlibTopicDiscoveryTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun fakePrefs(
        initialChatId: String = "-1006064564688",
        initialKnownJson: String = "[]",
        initialWorksJson: String = "[]",
    ): Triple<TelegramPreferences, () -> String, () -> String> {
        var chatIdVal = initialChatId
        var knownVal = initialKnownJson
        var worksVal = initialWorksJson

        fun stringPref(getter: () -> String, setter: (String) -> Unit): Preference<String> {
            val p = mockk<Preference<String>>(relaxed = true)
            every { p.get() } answers { getter() }
            every { p.set(any()) } answers { setter(firstArg()) }
            return p
        }

        val prefs = mockk<TelegramPreferences>(relaxed = true)
        every { prefs.chatId } returns stringPref({ chatIdVal }, { chatIdVal = it })
        every { prefs.cloudKnownTopicsJson } returns stringPref({ knownVal }, { knownVal = it })
        every { prefs.cloudWorkDestinationsJson } returns stringPref({ worksVal }, { worksVal = it })
        return Triple(prefs, { knownVal }, { worksVal })
    }

    @Test
    fun `QrCodeMatrixEncoder produces valid finder-patterned matrix for tdlib login url`() {
        val m = QrCodeMatrixEncoder.encode("tg://login?token=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789")
        assertTrue(m.size >= 29)
        // Top-left 7x7 finder outer corners are black, inner ring is white, center 3x3 is black
        assertTrue(m.get(0, 0))
        assertTrue(m.get(6, 0))
        assertTrue(m.get(0, 6))
        assertFalse(m.get(1, 1))
        assertTrue(m.get(3, 3))
        // Top-right & bottom-left finders also present
        assertTrue(m.get(m.size - 1, 0))
        assertTrue(m.get(0, m.size - 1))
    }

    @Test
    fun `supergroupIdFromTdChatId derives exact bare supergroup id from -100 prefix`() {
        assertEquals(6064564688L, TelegramExtensionManager.supergroupIdFromTdChatId(-1006064564688L))
        assertNull(TelegramExtensionManager.supergroupIdFromTdChatId(-12345L))
        assertNull(TelegramExtensionManager.supergroupIdFromTdChatId(12345L))
    }

    @Test
    fun `GetForumTopics pagination continues on partial advancing page and stops on empty zero-topic or stagnant cursor`() {
        assertFalse(
            TelegramExtensionManager.shouldStopForumTopicPagination(
                pageCount = 100,
                nextOffsetDate = 1700000100,
                nextOffsetMsgId = 500L,
                nextOffsetTopicId = 101,
                prevOffsetDate = 0,
                prevOffsetMsgId = 0L,
                prevOffsetTopicId = 0,
            ),
        )
        assertFalse(
            TelegramExtensionManager.shouldStopForumTopicPagination(
                pageCount = 12,
                nextOffsetDate = 1700000200,
                nextOffsetMsgId = 600L,
                nextOffsetTopicId = 43,
                prevOffsetDate = 1700000100,
                prevOffsetMsgId = 500L,
                prevOffsetTopicId = 101,
            ),
        )
        assertTrue(
            TelegramExtensionManager.shouldStopForumTopicPagination(
                pageCount = 0,
                nextOffsetDate = 1700000200,
                nextOffsetMsgId = 600L,
                nextOffsetTopicId = 43,
                prevOffsetDate = 1700000100,
                prevOffsetMsgId = 500L,
                prevOffsetTopicId = 101,
            ),
        )
        assertTrue(
            TelegramExtensionManager.shouldStopForumTopicPagination(
                pageCount = 12,
                nextOffsetDate = 1700000200,
                nextOffsetMsgId = 600L,
                nextOffsetTopicId = 0,
                prevOffsetDate = 1700000100,
                prevOffsetMsgId = 500L,
                prevOffsetTopicId = 101,
            ),
        )
        assertTrue(
            TelegramExtensionManager.shouldStopForumTopicPagination(
                pageCount = 100,
                nextOffsetDate = 1700000100,
                nextOffsetMsgId = 500L,
                nextOffsetTopicId = 101,
                prevOffsetDate = 1700000100,
                prevOffsetMsgId = 500L,
                prevOffsetTopicId = 101,
            ),
        )
    }

    @Test
    fun `reconcileKnownTopicsFromTdlib preserves work bindings across renames and keeps zero General fallback`() {
        val chatId = "-1006064564688"
        val initialWorks = json.encodeToString(
            listOf(
                TelegramWorkDestination(
                    mangaId = 77L,
                    mangaTitle = "Solo Leveling",
                    chatId = chatId,
                    topicId = 42L,
                    topicTitle = "Old Title",
                ),
            ),
        )
        val initialKnown = json.encodeToString(
            listOf(
                TelegramKnownTopic(chatId = chatId, topicId = 999L, title = "Deleted Topic"),
                TelegramKnownTopic(chatId = "-100999", topicId = 5L, title = "Other Group Topic"),
            ),
        )
        val (prefs, _, _) = fakePrefs(
            initialChatId = chatId,
            initialKnownJson = initialKnown,
            initialWorksJson = initialWorks,
        )

        TelegramCloudDestination.reconcileKnownTopicsFromTdlib(
            preferences = prefs,
            chatId = chatId,
            authoritativeTopics = listOf(
                TelegramKnownTopic(chatId = chatId, topicId = 1L, title = "General", isClosed = false),
                TelegramKnownTopic(chatId = chatId, topicId = 42L, title = "Solo Leveling (Renamed)", isClosed = false),
                TelegramKnownTopic(chatId = chatId, topicId = 88L, title = "Closed Archive", isClosed = true),
            ),
        )

        val topicsForGroup = TelegramCloudDestination.loadKnownTopicsForChat(prefs, chatId)
        assertEquals(listOf(1L, 42L, 88L), topicsForGroup.map { it.topicId }.sorted())
        assertFalse(topicsForGroup.any { it.topicId == 999L }, "Deleted topic must be pruned on authoritative sync")
        assertEquals(1, TelegramCloudDestination.loadKnownTopicsForChat(prefs, "-100999").size, "Other chats untouched")

        val boundWork = TelegramCloudDestination.loadWorkDestinations(prefs).first { it.mangaId == 77L }
        assertEquals(42L, boundWork.topicId)
        assertEquals("Solo Leveling (Renamed)", boundWork.topicTitle)

        // Closed topic stays flagged and must never silently fall back to General
        assertTrue(TelegramCloudDestination.isTopicClosed(prefs, chatId, 88L))
        assertNotNull(TelegramCloudDestination.resolveDestination(prefs, mangaId = 77L))
    }

    @Test
    fun `TelegramConnectedAccount formats clean public label without phone exposure`() {
        assertEquals(
            "Project Nox (@projectnox)",
            TelegramConnectedAccount(12345L, "Project Nox", "@projectnox").formattedLabel(),
        )
        assertEquals(
            "Project Nox",
            TelegramConnectedAccount(12345L, "Project Nox", null).formattedLabel(),
        )
        assertEquals(
            "@noxuser",
            TelegramConnectedAccount(12345L, "", "noxuser").formattedLabel(),
        )
        assertEquals(
            "#999",
            TelegramConnectedAccount(999L, " ", "").formattedLabel(),
        )
    }

    @Test
    fun `hasPersistedSessionInDir detects only existing TDLib binlog or sqlite database`() {
        val tmpDir = kotlin.io.path.createTempDirectory("tdlib_session_test").toFile()
        try {
            assertFalse(TelegramExtensionManager.hasPersistedSessionInDir(tmpDir))
            java.io.File(tmpDir, "td.binlog").writeText("session")
            assertTrue(TelegramExtensionManager.hasPersistedSessionInDir(tmpDir))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
