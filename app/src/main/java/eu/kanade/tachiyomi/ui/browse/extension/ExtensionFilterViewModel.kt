package eu.kanade.tachiyomi.ui.browse.extension

import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.viewmodel.StateViewModel
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

enum class ExtensionFilterType {
    MANGA,
    ANIME,
    NOVEL,
}

class ExtensionFilterViewModel(
    val type: ExtensionFilterType = ExtensionFilterType.MANGA,
    private val preferences: SourcePreferences = Injekt.get(),
    private val extensionManager: ExtensionManager = Injekt.get(),
    private val novelExtensionManager: NovelExtensionManager = Injekt.get(),
) : StateViewModel<ExtensionFilterState>(ExtensionFilterState.Loading) {

    companion object {
        val TYPE_KEY = CreationExtras.Key<ExtensionFilterType>()

        val Factory = viewModelFactory {
            initializer {
                ExtensionFilterViewModel(
                    type = get(TYPE_KEY) ?: ExtensionFilterType.MANGA,
                )
            }
        }
    }

    private val _events: Channel<ExtensionFilterEvent> = Channel()
    val events: Flow<ExtensionFilterEvent> = _events.receiveAsFlow()

    init {
        val (langPref, availableLanguagesFlow) = when (type) {
            ExtensionFilterType.MANGA -> {
                preferences.enabledLanguages to extensionManager.availableExtensionsFlow.map { list ->
                    list.filter { !it.isAnime && !it.pkgName.contains("animeextension") }
                        .flatMap { it.sources.map { s -> LocaleHelper.canonicalizeLanguageCode(s.lang) } }
                        .filter { it.isNotBlank() }
                        .distinct()
                }
            }
            ExtensionFilterType.ANIME -> {
                preferences.enabledAnimeLanguages to extensionManager.availableExtensionsFlow.map { list ->
                    list.filter {
                        it.isAnime || it.pkgName.contains("animeextension") ||
                            it.pkgName.startsWith("eu.kanade.tachiyomi.animeextension")
                    }
                        .flatMap { ext ->
                            val srcLangs = ext.sources.map { s -> s.lang }
                            if (srcLangs.isEmpty() && !ext.lang.isNullOrBlank()) listOf(ext.lang!!) else srcLangs
                        }
                        .map { LocaleHelper.canonicalizeLanguageCode(it) }
                        .filter { it.isNotBlank() }
                        .distinct()
                }
            }
            ExtensionFilterType.NOVEL -> {
                preferences.enabledNovelLanguages.getAndSet { current ->
                    current.map { LocaleHelper.canonicalizeLanguageCode(it) }.filter { it.isNotBlank() }.toSet()
                }
                preferences.enabledNovelLanguages to combine(
                    novelExtensionManager.availableExtensions,
                    novelExtensionManager.installedExtensions,
                ) { available, installed ->
                    (available.map { it.plugin.lang } + installed.map { it.plugin.lang })
                        .map { LocaleHelper.canonicalizeLanguageCode(it) }
                        .filter { it.isNotBlank() }
                        .distinct()
                }
            }
        }

        viewModelScope.launch {
            combine(
                availableLanguagesFlow,
                langPref.changes(),
            ) { availableLangs, enabledLanguages ->
                val enabledCanonical = enabledLanguages.map { LocaleHelper.canonicalizeLanguageCode(it) }.toSet()
                val sortedLangs = availableLangs
                    .map { LocaleHelper.canonicalizeLanguageCode(it) }
                    .distinct()
                    .sortedWith(
                        compareBy<String> { it !in enabledCanonical }.then(LocaleHelper.comparator),
                    )
                sortedLangs to enabledLanguages
            }
                .catch { throwable ->
                    logcat(LogPriority.ERROR, throwable)
                    _events.send(ExtensionFilterEvent.FailedFetchingLanguages)
                }
                .collectLatest { (extensionLanguages, enabledLanguages) ->
                    mutableState.update {
                        ExtensionFilterState.Success(
                            languages = extensionLanguages,
                            enabledLanguages = enabledLanguages,
                        )
                    }
                }
        }
    }

    fun toggle(language: String) {
        val pref = when (type) {
            ExtensionFilterType.MANGA -> preferences.enabledLanguages
            ExtensionFilterType.ANIME -> preferences.enabledAnimeLanguages
            ExtensionFilterType.NOVEL -> preferences.enabledNovelLanguages
        }
        val canonical = LocaleHelper.canonicalizeLanguageCode(language)
        val isEnabled = pref.get().any { LocaleHelper.canonicalizeLanguageCode(it).equals(canonical, ignoreCase = true) }
        pref.getAndSet { enabled ->
            val cleaned = enabled.filterNot { LocaleHelper.canonicalizeLanguageCode(it).equals(canonical, ignoreCase = true) }.toSet()
            if (isEnabled) cleaned else cleaned.plus(canonical)
        }
    }
}

sealed interface ExtensionFilterEvent {
    data object FailedFetchingLanguages : ExtensionFilterEvent
}

sealed interface ExtensionFilterState {

    @Immutable
    data object Loading : ExtensionFilterState

    @Immutable
    data class Success(
        val languages: List<String>,
        val enabledLanguages: Set<String> = setOf(),
    ) : ExtensionFilterState {

        val isEmpty: Boolean
            get() = languages.isEmpty()
    }
}
