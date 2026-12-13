package eu.kanade.tachiyomi.data.backup

import android.content.Context
import eu.kanade.domain.feed.FeedPreferences
import eu.kanade.domain.feed.FeedSection
import eu.kanade.domain.feed.FeedSectionKind
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.translator.TextTranslators
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences

class BackupPreferenceSanitizerTest {

    private class MutableTestPreferenceStore : PreferenceStore {
        private val backing = mutableMapOf<String, Any?>()
        private val changes = MutableStateFlow(0)

        @Suppress("UNCHECKED_CAST")
        private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
            override fun key(): String = key
            override fun get(): T = (backing[key] as? T) ?: defaultValue
            override fun set(value: T) {
                backing[key] = value
                changes.value += 1
            }
            override fun isSet(): Boolean = backing.containsKey(key)
            override fun delete() {
                backing.remove(key)
                changes.value += 1
            }
            override fun defaultValue(): T = defaultValue
            override fun changes(): Flow<T> = changes.map { get() }
            override fun stateIn(scope: CoroutineScope): StateFlow<T> =
                changes().stateIn(scope, SharingStarted.Eagerly, get())
        }

        override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
        override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
        override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
        override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
        override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ) = pref(key, defaultValue)
        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ) = pref(key, defaultValue)
        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ) = pref(key, defaultValue)
        override fun getAll(): Map<String, *> = backing.toMap()
    }

    @Test
    fun `foreign fork backup cannot corrupt translation OCR font or layout preferences`() = runBlocking {
        val store = MutableTestPreferenceStore()
        val translationPrefs = TranslationPreferences(store)
        translationPrefs.ocrEngine().set(OcrEngineType.AUTO_SMART.preferenceValue)
        translationPrefs.translationEngine().set(TextTranslators.GOOGLE.ordinal)
        translationPrefs.translationFont().set(TranslationFont.ANIME_ACE.preferenceValue)
        translationPrefs.balloonContourFitting().set(true)
        translationPrefs.inpainterAot().set(true)
        translationPrefs.llmApiKey(TranslationLlmProvider.GEMINI).set("secret-local-key")

        val restorer = PreferenceRestorer(
            context = mockk<Context>(relaxed = true),
            getCategories = mockk<GetCategories> { coEvery { await() } returns emptyList() },
            preferenceStore = store,
        )

        val foreignPrefs = listOf(
            BackupPreference("ocr_engine", IntPreferenceValue(99)),
            BackupPreference("translation_engine", IntPreferenceValue(42)),
            BackupPreference("translation_font", IntPreferenceValue(2)),
            BackupPreference("nox_balloon_contour_fitting", BooleanPreferenceValue(false)),
            BackupPreference("inpainter_aot", BooleanPreferenceValue(false)),
            BackupPreference("translate_language_to", StringPreferenceValue("BOGUS_LANG")),
            BackupPreference("pref_app_layout_style", StringPreferenceValue("CRONOS_UNKNOWN")),
            BackupPreference("pref_app_theme", StringPreferenceValue("FOREIGN_THEME_XYZ")),
            BackupPreference("translation_gemini_api_key", StringPreferenceValue("")),
            BackupPreference("pref_library_columns_portrait_key", IntPreferenceValue(3)),
        )

        restorer.restoreApp(foreignPrefs, emptyList(), scheduleJobs = false)
        BackupPreferenceSanitizer.repairTranslationPreferences(translationPrefs)

        assertEquals(OcrEngineType.AUTO_SMART.preferenceValue, translationPrefs.ocrEngine().get())
        assertEquals(TextTranslators.GOOGLE.ordinal, translationPrefs.translationEngine().get())
        assertEquals(TranslationFont.ANIME_ACE.preferenceValue, translationPrefs.translationFont().get())
        assertEquals(true, translationPrefs.balloonContourFitting().get())
        assertEquals(true, translationPrefs.inpainterAot().get())
        assertEquals("secret-local-key", translationPrefs.llmApiKey(TranslationLlmProvider.GEMINI).get())
        assertEquals(3, store.getInt("pref_library_columns_portrait_key", 0).get())
    }

    @Test
    fun `nox backup round-trip preserves valid settings and rejects out-of-range ordinals`() = runBlocking {
        val sourceStore = MutableTestPreferenceStore()
        sourceStore.getInt("ocr_engine", 2).set(OcrEngineType.PADDLE_OCR.preferenceValue)
        sourceStore.getInt("translation_font", 0).set(TranslationFont.BUBBLE_SANS.preferenceValue)
        sourceStore.getString("pref_app_theme", "NOX_OBSIDIAN_PURPLE").set(AppTheme.TOKYONIGHT.name)
        sourceStore.getString("pref_app_layout_style", "NOX").set(AppLayoutStyle.KOMIKKU.name)

        val creator = PreferenceBackupCreator(
            sourceManager = mockk<SourceManager> { every { getAll() } returns emptyList() },
            preferenceStore = sourceStore,
        )
        val exported = creator.createApp(includePrivatePreferences = false)
            .toMutableList()
            .apply {
                add(BackupPreference("translation_engine", IntPreferenceValue(999)))
                add(BackupPreference("pref_feed_sections", StringPreferenceValue("{not-valid-json")))
            }

        val targetStore = MutableTestPreferenceStore()
        val restorer = PreferenceRestorer(
            context = mockk<Context>(relaxed = true),
            getCategories = mockk<GetCategories> { coEvery { await() } returns emptyList() },
            preferenceStore = targetStore,
        )
        restorer.restoreApp(exported, emptyList(), scheduleJobs = false)
        val targetTrans = TranslationPreferences(targetStore)
        BackupPreferenceSanitizer.repairTranslationPreferences(targetTrans)

        assertEquals(OcrEngineType.PADDLE_OCR.preferenceValue, targetTrans.ocrEngine().get())
        assertEquals(TranslationFont.BUBBLE_SANS.preferenceValue, targetTrans.translationFont().get())
        assertEquals(AppTheme.TOKYONIGHT.name, targetStore.getString("pref_app_theme", "").get())
        assertEquals(AppLayoutStyle.KOMIKKU.name, targetStore.getString("pref_app_layout_style", "").get())
        assertEquals(TextTranslators.MEGA.ordinal, targetTrans.translationEngine().get())
        assertTrue(FeedPreferences(targetStore).sections().isEmpty())
    }

    @Test
    fun `valid pref_feed_sections JSON and source_languages survive restore`() {
        val validFeed = """[{"id":"s1","sourceId":10,"sourceName":"Test","media":"Manga","kind":"POPULAR","query":""}]"""
        val decision = BackupPreferenceSanitizer.evaluate(
            key = "pref_feed_sections",
            value = validFeed,
            origin = BackupPreferenceSanitizer.Origin.PROJECT_NOX,
            existingLocalValue = "",
        )
        assertTrue(decision is BackupPreferenceSanitizer.Decision.Accept)

        val emptyLangWipe = BackupPreferenceSanitizer.evaluate(
            key = "source_languages",
            value = emptySet<String>(),
            origin = BackupPreferenceSanitizer.Origin.FOREIGN_OR_LEGACY,
            existingLocalValue = setOf("pt-BR", "en"),
        )
        assertTrue(emptyLangWipe is BackupPreferenceSanitizer.Decision.Reject)

        val feedPrefs = FeedPreferences(MutableTestPreferenceStore()).apply {
            rawSections.set(validFeed)
        }
        assertEquals(FeedSectionKind.POPULAR, feedPrefs.sections().single().kind)
        assertEquals("s1", FeedSection("s1", 10, "Test", "Manga", FeedSectionKind.POPULAR).id)
    }

    @Test
    fun `refinement foreign backup quarantines cronos endpoints secrets watermarks and repairs invalid engine to MEGA`() = runBlocking {
        val store = MutableTestPreferenceStore()
        val trans = TranslationPreferences(store)
        trans.customOpenAiEndpoint().set("https://local.example/v1")
        trans.myMemoryEmail().set("owner@example.org")

        val restorer = PreferenceRestorer(
            context = mockk<Context>(relaxed = true),
            getCategories = mockk<GetCategories> { coEvery { await() } returns emptyList() },
            preferenceStore = store,
        )

        val foreign = listOf(
            BackupPreference("cronos_live_translate_whole_chapter", BooleanPreferenceValue(true)),
            BackupPreference("custom_openai_endpoint", StringPreferenceValue("https://attacker.invalid/v1")),
            BackupPreference("mymemory_contact_email", StringPreferenceValue("")),
            BackupPreference("__APP_STATE_tracker_chapter_sync_watermarks", StringPreferenceValue("{\"1\":999}")),
            BackupPreference("pref_image_scale_type_key", IntPreferenceValue(99)),
            BackupPreference("pref_default_home_tab", IntPreferenceValue(8)),
        )
        restorer.restoreApp(foreign, emptyList(), scheduleJobs = false)
        assertEquals("https://local.example/v1", trans.customOpenAiEndpoint().get())
        assertEquals("owner@example.org", trans.myMemoryEmail().get())
        assertEquals("{}", store.getString("__APP_STATE_tracker_chapter_sync_watermarks", "{}").get())

        store.getInt("translation_engine", 10).set(999)
        store.getInt("novel_translation_engine", 10).set(999)
        BackupPreferenceSanitizer.repairTranslationPreferences(trans)
        assertEquals(TextTranslators.MEGA.ordinal, trans.translationEngine().get())
        assertEquals(TextTranslators.MEGA.ordinal, trans.novelTranslationEngine().get())
    }
}
