package eu.kanade.tachiyomi.data.discord

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.discord.DiscordPreferences
import java.util.concurrent.ConcurrentHashMap

class DiscordNsfwAndIdentityTest {

    private fun mutablePrefs(): DiscordPreferences = DiscordPreferences(InMemoryDiscordTestStore())

    @Test
    fun `classifier detects all nsfw signals without false positives on mainstream shounen titles`() {
        val cleanWorks = listOf(
            DiscordContentMetadata(1L, "Attack on Titan", listOf("Action", "Drama", "Fantasy"), "Humanity fights titans.", "MangaDex"),
            DiscordContentMetadata(2L, "One Piece", listOf("Adventure", "Comedy", "Shounen"), "Pirate king journey.", "MANGA Plus"),
            DiscordContentMetadata(3L, "Solo Leveling", listOf("Action", "Fantasy"), "E-rank hunter levels up.", "Asura Scans"),
            DiscordContentMetadata(4L, "Chainsaw Man", listOf("Action", "Supernatural", "Horror"), "Denji and Pochita.", "MangaDex"),
        )
        cleanWorks.forEach { work ->
            val verdict = DiscordNsfwClassifier.classify(work)
            assertFalse(verdict.isNsfw, "Unexpected NSFW flag on ${work.title}: ${verdict.reasons}")
        }

        val byExplicitFlag = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Innocent Title", explicitFlag = true))
        assertTrue(byExplicitFlag.isNsfw)

        val bySourceFlag = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Innocent Title", sourceIsNsfw = true))
        assertTrue(bySourceFlag.isNsfw)

        val byGenrePtBr = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Obra", genres = listOf("Romance", "Conteúdo Adulto")))
        assertTrue(byGenrePtBr.isNsfw)

        val byGenreEcchi = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Obra", genres = listOf("Comedy", "Ecchi")))
        assertTrue(byGenreEcchi.isNsfw)

        val byCategory = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Obra", categoryNames = listOf("Leitura +18")))
        assertTrue(byCategory.isNsfw)

        val bySourceToken = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Obra", sourceName = "NHentai BR"))
        assertTrue(bySourceToken.isNsfw)

        val byTitleMarker = DiscordNsfwClassifier.classify(DiscordContentMetadata(title = "Secret Story [18+]"))
        assertTrue(byTitleMarker.isNsfw)
    }

    @Test
    fun `per-work overrides take strict precedence over heuristic signals`() {
        val prefs = mutablePrefs()
        DiscordNsfwClassifier.setWorkOverride(prefs, 55L, DiscordNsfwOverride.ALWAYS_SAFE)
        DiscordNsfwClassifier.setWorkOverride(prefs, 77L, DiscordNsfwOverride.ALWAYS_NSFW)

        val overrides = DiscordNsfwClassifier.loadOverrides(prefs)

        val forcedSafe = DiscordNsfwClassifier.classify(
            metadata = DiscordContentMetadata(workId = 55L, title = "Series", genres = listOf("Hentai"), sourceIsNsfw = true),
            overrides = overrides,
        )
        assertFalse(forcedSafe.isNsfw)
        assertEquals(listOf("override:always_safe"), forcedSafe.reasons)

        val forcedNsfw = DiscordNsfwClassifier.classify(
            metadata = DiscordContentMetadata(workId = 77L, title = "One Piece", genres = listOf("Adventure")),
            overrides = overrides,
        )
        assertTrue(forcedNsfw.isNsfw)
        assertEquals(listOf("override:always_nsfw"), forcedNsfw.reasons)

        DiscordNsfwClassifier.setWorkOverride(prefs, 55L, null)
        assertFalse(DiscordNsfwClassifier.loadOverrides(prefs).containsKey(55L))
    }

    @Test
    fun `pre-dispatch nsfw protection modes enforce HIDE_COMPLETELY, GENERIC_SAFE, SAFE_COVER_ONLY, and OFF`() {
        val adultMeta = DiscordContentMetadata(
            workId = 90L,
            title = "Restricted Work [NSFW]",
            genres = listOf("Smut", "Adulto"),
            sourceName = "AdultSource",
        )
        val adultCover = "https://example.org/explicit-cover.jpg"

        // 1) HIDE_COMPLETELY
        val prefsHide = mutablePrefs().apply {
            enabled().set(true)
            showManga().set(true)
            nsfwProtectionMode().set(DiscordNsfwProtectionMode.HIDE_COMPLETELY.name)
        }
        val snapHide = DiscordRichPresenceManager(prefsHide).updateMangaPresence(
            title = adultMeta.title,
            chapterName = "Cap. 9",
            currentPage = 4,
            totalPages = 22,
            coverUrl = adultCover,
            metadata = adultMeta,
        )
        assertFalse(snapHide.active)
        assertEquals("nsfw_hidden", snapHide.suppressedReason)
        assertEquals("", snapHide.details)

        // 2) GENERIC_SAFE
        val prefsGeneric = mutablePrefs().apply {
            enabled().set(true)
            showManga().set(true)
            showCover().set(true)
            showTimestamp().set(true)
            nsfwProtectionMode().set(DiscordNsfwProtectionMode.GENERIC_SAFE.name)
        }
        val snapGeneric = DiscordRichPresenceManager(prefsGeneric).updateMangaPresence(
            title = adultMeta.title,
            chapterName = "Cap. 9",
            currentPage = 4,
            totalPages = 22,
            coverUrl = adultCover,
            metadata = adultMeta,
        )
        assertTrue(snapGeneric.active)
        assertEquals("Project Nox", snapGeneric.details)
        assertEquals("Sessão privada", snapGeneric.state)
        assertEquals(DiscordCoverMode.NOX_LOGO_FALLBACK, snapGeneric.coverMode)
        assertEquals(DiscordCoverFraming.NOX_LOGO_ASSET_KEY, snapGeneric.largeImageKeyOrUrl)
        assertFalse(snapGeneric.details.contains("Restricted"))
        val gwGeneric = DiscordRichPresenceManager.buildGatewayActivity(snapGeneric)
        assertEquals("Project Nox", gwGeneric.name)
        assertEquals("Sessão privada", gwGeneric.details)
        assertEquals(DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL, gwGeneric.assets?.largeImage)

        // 3) SAFE_COVER_ONLY
        val prefsSafeCover = mutablePrefs().apply {
            enabled().set(true)
            showManga().set(true)
            showCover().set(true)
            nsfwProtectionMode().set(DiscordNsfwProtectionMode.SAFE_COVER_ONLY.name)
        }
        val snapSafeCover = DiscordRichPresenceManager(prefsSafeCover).updateMangaPresence(
            title = adultMeta.title,
            chapterName = "Cap. 9",
            currentPage = 4,
            totalPages = 22,
            coverUrl = adultCover,
            metadata = adultMeta,
        )
        assertTrue(snapSafeCover.active)
        assertEquals(adultMeta.title, snapSafeCover.details)
        assertEquals(DiscordCoverMode.NOX_LOGO_FALLBACK, snapSafeCover.coverMode)
        assertEquals(DiscordCoverFraming.NOX_LOGO_ASSET_KEY, snapSafeCover.largeImageKeyOrUrl)
        assertFalse(snapSafeCover.largeImageKeyOrUrl.contains("explicit-cover"))

        // 4) OFF
        val prefsOff = mutablePrefs().apply {
            enabled().set(true)
            showManga().set(true)
            showCover().set(true)
            nsfwProtectionMode().set(DiscordNsfwProtectionMode.OFF.name)
        }
        val snapOff = DiscordRichPresenceManager(prefsOff).updateMangaPresence(
            title = adultMeta.title,
            chapterName = "Cap. 9",
            currentPage = 4,
            totalPages = 22,
            coverUrl = adultCover,
            metadata = adultMeta,
        )
        assertTrue(snapOff.active)
        assertEquals(DiscordCoverMode.REMOTE_COVER, snapOff.coverMode)
        assertEquals(DiscordCoverFraming.framePublicCoverUrlToSquare(adultCover), snapOff.largeImageKeyOrUrl)
    }

    @Test
    fun `DiscordPresenceStyle formats NOX_SIGNATURE, COMPACT, and MINIMAL distinctly with Nox identity`() {
        val prefs = mutablePrefs().apply {
            enabled().set(true)
            showManga().set(true)
            showCover().set(true)
            nsfwProtectionMode().set(DiscordNsfwProtectionMode.HIDE_COMPLETELY.name)
        }

        prefs.presenceStyle().set(DiscordPresenceStyle.NOX_SIGNATURE.name)
        val sigSnap = DiscordRichPresenceManager(prefs).updateMangaPresence(
            title = "Solo Leveling",
            chapterName = "Chapter 45",
            currentPage = 7,
            totalPages = 20,
            coverUrl = "https://example.org/sl.jpg",
        )
        val sigGw = DiscordRichPresenceManager.buildGatewayActivity(sigSnap)
        assertEquals("Project Nox", sigGw.name)
        assertEquals("Solo Leveling", sigGw.details)
        assertEquals("Capítulo 45 · Pág. 7/20", sigGw.state)

        prefs.presenceStyle().set(DiscordPresenceStyle.COMPACT.name)
        val compactSnap = DiscordRichPresenceManager(prefs).updateMangaPresence(
            title = "Solo Leveling",
            chapterName = "Chapter 45",
            currentPage = 7,
            totalPages = 20,
            coverUrl = "https://example.org/sl.jpg",
        )
        val compactGw = DiscordRichPresenceManager.buildGatewayActivity(compactSnap)
        assertEquals("Project Nox", compactGw.name)
        assertEquals("Solo Leveling", compactGw.details)
        assertEquals("Capítulo 45 · Pág. 7/20", compactGw.state)

        prefs.presenceStyle().set(DiscordPresenceStyle.MINIMAL.name)
        val minSnap = DiscordRichPresenceManager(prefs).updateMangaPresence(
            title = "Solo Leveling",
            chapterName = "Chapter 45",
            currentPage = 7,
            totalPages = 20,
            coverUrl = "https://example.org/sl.jpg",
        )
        val minGw = DiscordRichPresenceManager.buildGatewayActivity(minSnap)
        assertEquals("Project Nox", minGw.name)
        assertEquals("Lendo no Project Nox", minGw.details)
        assertEquals("Capítulo 45 · Pág. 7/20", minGw.state)
    }

    @Test
    fun `explicit HIDE_COMPLETELY overrides legacy hideNsfw=false and accented categories match`() {
        val prefs = mutablePrefs().apply {
            hideNsfw().set(false)
            nsfwProtectionMode().set(DiscordNsfwProtectionMode.HIDE_COMPLETELY.name)
        }
        assertEquals(
            DiscordNsfwProtectionMode.HIDE_COMPLETELY,
            DiscordNsfwClassifier.resolveProtectionMode(prefs),
        )
        assertTrue(
            DiscordNsfwClassifier.classify(
                DiscordContentMetadata(title = "Obra", genres = listOf("Erótico")),
            ).isNsfw,
        )
        assertTrue(
            DiscordNsfwClassifier.classify(
                DiscordContentMetadata(title = "Obra", categoryNames = listOf("Conteúdo +18")),
            ).isNsfw,
        )
    }
}

private class InMemoryDiscordTestStore : PreferenceStore {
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
