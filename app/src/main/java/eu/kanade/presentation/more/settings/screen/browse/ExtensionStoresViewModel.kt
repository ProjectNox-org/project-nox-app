package eu.kanade.presentation.more.settings.screen.browse

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.core.viewmodel.StateViewModel
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.interactor.RemoveExtensionStore
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.i18n.MR
import tachiyomi.i18n.ext_store_invalid_url
import tachiyomi.i18n.ext_store_unknown_error
import tachiyomi.i18n.extensionStoresScreen_addStore_alreadyExists
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ExtensionStoresViewModel(
    private val getExtensionStores: GetExtensionStores = Injekt.get(),
    private val addExtensionStore: AddExtensionStore = Injekt.get(),
    private val removeExtensionStore: RemoveExtensionStore = Injekt.get(),
    private val updateExtensionStores: UpdateExtensionStores = Injekt.get(),
    private val extensionManager: ExtensionManager = Injekt.get(),
    private val novelExtensionManager: NovelExtensionManager = Injekt.get(),
) : StateViewModel<ExtensionStoreScreenState>(ExtensionStoreScreenState.Loading) {

    private inline fun updateSuccessState(
        func: (ExtensionStoreScreenState.Success) -> ExtensionStoreScreenState.Success,
    ) {
        mutableState.update {
            when (it) {
                ExtensionStoreScreenState.Loading -> it
                is ExtensionStoreScreenState.Success -> func(it)
            }
        }
    }

    init {
        viewModelScope.launchIO {
            getExtensionStores.subscribe()
                .collectLatest { stores ->
                    mutableState.update {
                        when (it) {
                            ExtensionStoreScreenState.Loading -> ExtensionStoreScreenState.Success(stores = stores)
                            is ExtensionStoreScreenState.Success -> it.copy(stores = stores)
                        }
                    }
                }
        }
    }

    private val repoOpMutex = Mutex()

    private fun sanitizeRepoError(throwable: Throwable?): String {
        val app = Injekt.get<Application>()
        val raw = throwable?.message?.trim().orEmpty()
        if (raw.isEmpty()) return app.stringResource(MR.strings.ext_store_unknown_error)
        val redacted = RepoUrlValidator.sanitizeError(raw)
        val low = redacted.lowercase()
        return when {
            low.contains("invalid") && low.contains("url") || low.contains("scheme") || low.contains("https") ->
                app.stringResource(MR.strings.ext_store_invalid_url)
            low.contains("exception") || low.contains("\n\tat ") ->
                app.stringResource(MR.strings.ext_store_unknown_error)
            else -> redacted.take(240)
        }
    }

    /**
     * Creates and adds a new repo to the database on Dispatchers.IO.
     *
     * @param baseUrl The baseUrl of the repo to create.
     */
    fun createRepo(baseUrl: String) {
        val app = Injekt.get<Application>()
        val existingUrls = (state.value as? ExtensionStoreScreenState.Success)
            ?.stores
            ?.map { it.indexUrl }
            .orEmpty()
        val validation = RepoUrlValidator.validate(baseUrl, existingUrls)
        if (!validation.ok) {
            val errorMsg = if (validation.errorKind == RepoUrlValidator.ErrorKind.DUPLICATE) {
                app.stringResource(MR.strings.extensionStoresScreen_addStore_alreadyExists)
            } else {
                app.stringResource(MR.strings.ext_store_invalid_url)
            }
            updateSuccessState {
                it.copy(
                    dialog = when (it.dialog) {
                        is ExtensionStoreDialog.Create -> it.dialog.copy(
                            processing = false,
                            errorMessage = errorMsg,
                        )
                        is ExtensionStoreDialog.Confirm -> it.dialog.copy(
                            processing = false,
                            errorMessage = errorMsg,
                        )
                        else -> it.dialog
                    },
                )
            }
            return
        }
        val cleaned = validation.normalized
        viewModelScope.launchIO {
            repoOpMutex.withLock {
                updateSuccessState {
                    it.copy(
                        dialog = when (it.dialog) {
                            is ExtensionStoreDialog.Create -> it.dialog.copy(processing = true, errorMessage = null)
                            is ExtensionStoreDialog.Confirm -> it.dialog.copy(processing = true, errorMessage = null)
                            else -> it.dialog
                        },
                    )
                }
                addExtensionStore(cleaned)
                    .onSuccess {
                        extensionManager.reloadUntrustedExtensions()
                        extensionManager.findAvailableExtensions()
                        novelExtensionManager.refreshAvailablePlugins()
                        dismissDialog()
                    }
                    .onFailure { throwable ->
                        val friendly = sanitizeRepoError(throwable)
                        updateSuccessState {
                            it.copy(
                                dialog = when (it.dialog) {
                                    is ExtensionStoreDialog.Create -> it.dialog.copy(
                                        processing = false,
                                        errorMessage = friendly,
                                    )
                                    is ExtensionStoreDialog.Confirm -> it.dialog.copy(
                                        processing = false,
                                        errorMessage = friendly,
                                    )
                                    else -> it.dialog
                                },
                            )
                        }
                    }
            }
        }
    }

    /**
     * Refreshes information for each repository.
     */
    fun refreshRepos() {
        val status = state.value

        if (status is ExtensionStoreScreenState.Success) {
            viewModelScope.launchIO {
                if (repoOpMutex.isLocked) return@launchIO
                repoOpMutex.withLock {
                    updateExtensionStores()
                    extensionManager.reloadUntrustedExtensions()
                    extensionManager.findAvailableExtensions()
                    novelExtensionManager.refreshAvailablePlugins()
                }
            }
        }
    }

    /**
     * Deletes the given repo from the database
     */
    fun deleteRepo(baseUrl: String) {
        viewModelScope.launchIO {
            removeExtensionStore(baseUrl)
            extensionManager.findAvailableExtensions()
            novelExtensionManager.refreshAvailablePlugins()
        }
    }

    fun addFromDeeplink(storeIndexUrl: String) {
        val normalized = RepoUrlValidator.dedupeKey(storeIndexUrl)
        updateSuccessState { state ->
            state.copy(
                dialog = ExtensionStoreDialog.Confirm(
                    url = storeIndexUrl.trim(),
                    alreadyExists = normalized.isNotEmpty() &&
                        state.stores.any { RepoUrlValidator.dedupeKey(it.indexUrl) == normalized },
                ),
            )
        }
    }

    fun showDialog(dialog: ExtensionStoreDialog) {
        updateSuccessState { state ->
            state.copy(dialog = dialog)
        }
    }

    fun dismissDialog() {
        updateSuccessState {
            it.copy(dialog = null)
        }
    }
}

sealed class ExtensionStoreDialog {
    data class Create(val processing: Boolean = false, val errorMessage: String? = null) : ExtensionStoreDialog()
    data class Delete(val store: ExtensionStore) : ExtensionStoreDialog()
    data class Confirm(
        val url: String,
        val alreadyExists: Boolean = false,
        val processing: Boolean = false,
        val errorMessage: String? = null,
    ) : ExtensionStoreDialog()
}

sealed class ExtensionStoreScreenState {

    @Immutable
    data object Loading : ExtensionStoreScreenState()

    @Immutable
    data class Success(
        val stores: List<ExtensionStore>,
        val dialog: ExtensionStoreDialog? = null,
    ) : ExtensionStoreScreenState() {

        val isEmpty: Boolean
            get() = stores.isEmpty()
    }
}
