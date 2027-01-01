package eu.kanade.tachiyomi.data.backup.restore.restorers

import android.content.Context
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.sourcePreferences
import logcat.LogPriority
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.plusAssign
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class PreferenceRestorer(
    private val context: Context,
    private val getCategories: GetCategories = Injekt.get(),
    private val preferenceStore: PreferenceStore = Injekt.get(),
) {
    suspend fun restoreApp(
        preferences: List<BackupPreference>,
        backupCategories: List<BackupCategory>?,
        scheduleJobs: Boolean = true,
    ) {
        restorePreferences(
            preferences,
            preferenceStore,
            backupCategories,
            isAppPreferences = true,
        )

        if (scheduleJobs) {
            LibraryUpdateJob.setupTask(context)
            BackupCreateJob.setupTask(context)
        }
    }

    suspend fun restoreSource(preferences: List<BackupSourcePreferences>) {
        preferences.forEach {
            val sourcePrefs = AndroidPreferenceStore(context, sourcePreferences(it.sourceKey))
            restorePreferences(it.prefs, sourcePrefs)
        }
    }

    private suspend fun restorePreferences(
        toRestore: List<BackupPreference>,
        preferenceStore: PreferenceStore,
        backupCategories: List<BackupCategory>? = null,
        isAppPreferences: Boolean = false,
    ) {
        val allCategories = if (backupCategories != null) getCategories.await() else emptyList()
        val categoriesByNameAndType = allCategories.associateBy { it.name to it.mediaType }
        val backupCategoriesById = backupCategories?.associateBy { it.id.toString() }.orEmpty()
        val prefs = preferenceStore.getAll()
        val rawMap = if (isAppPreferences) {
            toRestore.associate { (key, value) ->
                val unpacked: Any? = when (value) {
                    is IntPreferenceValue -> value.value
                    is LongPreferenceValue -> value.value
                    is FloatPreferenceValue -> value.value
                    is StringPreferenceValue -> value.value
                    is BooleanPreferenceValue -> value.value
                    is StringSetPreferenceValue -> value.value
                }
                key to unpacked
            }
        } else {
            emptyMap()
        }
        val origin = if (isAppPreferences) {
            BackupPreferenceSanitizer.detectOrigin(rawMap)
        } else {
            BackupPreferenceSanitizer.Origin.PROJECT_NOX
        }

        toRestore.forEach { (key, value) ->
            try {
                val unpacked: Any? = when (value) {
                    is IntPreferenceValue -> value.value
                    is LongPreferenceValue -> value.value
                    is FloatPreferenceValue -> value.value
                    is StringPreferenceValue -> value.value
                    is BooleanPreferenceValue -> value.value
                    is StringSetPreferenceValue -> value.value
                }
                if (isAppPreferences) {
                    when (val decision = BackupPreferenceSanitizer.evaluate(key, unpacked, origin, prefs[key], context)) {
                        is BackupPreferenceSanitizer.Decision.Reject -> {
                            logcat(LogPriority.INFO) { "Skipped preference <$key>: ${decision.reason}" }
                            return@forEach
                        }
                        is BackupPreferenceSanitizer.Decision.Accept -> {
                            val effective = decision.overrideValue ?: unpacked
                            applyValidatedPreference(
                                key = key,
                                originalValue = value,
                                effective = effective,
                                existingLocal = prefs[key],
                                preferenceStore = preferenceStore,
                                backupCategoriesById = backupCategoriesById,
                                categoriesByNameAndType = categoriesByNameAndType,
                            )
                            return@forEach
                        }
                    }
                } else if (
                    key.startsWith("__APP_STATE_") ||
                    (
                        (key.startsWith("__PRIVATE_") || key in setOf("api_key", "token", "password")) &&
                            (unpacked as? String)?.isBlank() == true &&
                            !(prefs[key] as? String).isNullOrBlank()
                        )
                ) {
                    logcat(LogPriority.INFO) { "Skipped unsafe source preference <$key>" }
                    return@forEach
                }
                applyValidatedPreference(
                    key = key,
                    originalValue = value,
                    effective = unpacked,
                    existingLocal = prefs[key],
                    preferenceStore = preferenceStore,
                    backupCategoriesById = backupCategoriesById,
                    categoriesByNameAndType = categoriesByNameAndType,
                )
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to restore preference <$key>" }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun applyValidatedPreference(
        key: String,
        originalValue: eu.kanade.tachiyomi.data.backup.models.PreferenceValue,
        effective: Any?,
        existingLocal: Any?,
        preferenceStore: PreferenceStore,
        backupCategoriesById: Map<String, BackupCategory>,
        categoriesByNameAndType: Map<Pair<String, Category.MediaType>, Category>,
    ) {
        when (originalValue) {
            is IntPreferenceValue -> {
                if (existingLocal is Int?) {
                    val intVal = (effective as? Number)?.toInt() ?: originalValue.value
                    val newValue = if (key == LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY) {
                        backupCategoriesById[intVal.toString()]
                            ?.let { backupCategory ->
                                categoriesByNameAndType[backupCategory.name to backupCategory.toCategory(0L).mediaType]?.id?.toInt()
                            }
                    } else {
                        intVal
                    }
                    newValue?.let { preferenceStore.getInt(key).set(it) }
                }
            }
            is LongPreferenceValue -> {
                if (existingLocal is Long?) {
                    val longVal = (effective as? Number)?.toLong() ?: originalValue.value
                    preferenceStore.getLong(key).set(longVal)
                }
            }
            is FloatPreferenceValue -> {
                if (existingLocal is Float?) {
                    val floatVal = (effective as? Number)?.toFloat() ?: originalValue.value
                    preferenceStore.getFloat(key).set(floatVal)
                }
            }
            is StringPreferenceValue -> {
                if (existingLocal is String?) {
                    val strVal = (effective as? String) ?: originalValue.value
                    preferenceStore.getString(key).set(strVal)
                }
            }
            is BooleanPreferenceValue -> {
                if (existingLocal is Boolean?) {
                    val boolVal = (effective as? Boolean) ?: originalValue.value
                    preferenceStore.getBoolean(key).set(boolVal)
                }
            }
            is StringSetPreferenceValue -> {
                if (existingLocal is Set<*>?) {
                    val setVal = (effective as? Set<String>) ?: originalValue.value
                    val restored = restoreCategoriesPreference(
                        key,
                        setVal,
                        preferenceStore,
                        backupCategoriesById,
                        categoriesByNameAndType,
                    )
                    if (!restored) preferenceStore.getStringSet(key).set(setVal)
                }
            }
        }
    }

    private fun restoreCategoriesPreference(
        key: String,
        value: Set<String>,
        preferenceStore: PreferenceStore,
        backupCategoriesById: Map<String, BackupCategory>,
        categoriesByNameAndType: Map<Pair<String, Category.MediaType>, Category>,
    ): Boolean {
        val categoryPreferences = LibraryPreferences.categoryPreferenceKeys + DownloadPreferences.categoryPreferenceKeys
        if (key !in categoryPreferences) return false

        val ids = value.mapNotNull {
            backupCategoriesById[it]?.let { backupCategory ->
                categoriesByNameAndType[backupCategory.name to backupCategory.toCategory(0L).mediaType]?.id?.toString()
            }
        }

        if (ids.isNotEmpty()) {
            preferenceStore.getStringSet(key) += ids
        }
        return true
    }
}
