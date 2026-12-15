package mihon.core.migration.migrations

import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext

class TranslationFontMigration : Migration {
    override val version: Float = 76f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        val preferenceStore = migrationContext.get<PreferenceStore>() ?: return@withIOContext false
        migrate(preferenceStore.getInt("translation_font", DEFAULT_PTBR_FONT_VALUE))
        true
    }

    internal fun migrate(preference: Preference<Int>) {
        val current = preference.get()
        if (current == LEGACY_ANIME_ACE_VALUE || current !in SUPPORTED_VALUES) {
            preference.set(DEFAULT_PTBR_FONT_VALUE)
        }
    }

    private companion object {
        const val LEGACY_ANIME_ACE_VALUE = 0
        const val DEFAULT_PTBR_FONT_VALUE = 3
        val SUPPORTED_VALUES = setOf(1, 3, 4, 5, 6, 7, 8, 9)
    }
}
