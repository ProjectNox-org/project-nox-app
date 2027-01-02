package mihon.data.extension.repository

import app.cash.sqldelight.async.coroutines.awaitAsList
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne

class ExtensionStoreRepositoryImpl(
    private val service: ExtensionStoreService,
    private val database: Database,
) : ExtensionStoreRepository {
    override suspend fun insert(indexUrl: String): Result<Unit> {
        return service.fetch(indexUrl).mapCatching { upsert(it) }
    }

    override suspend fun insertFromPreference(indexUrl: String, name: String) {
        database.extension_storeQueries.upsert(
            indexUrl = indexUrl,
            name = name,
            badgeLabel = name,
            signingKey = "NO_SIGNING_KEY",
            contactWebsite = indexUrl,
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
        )
    }

    private val lastGoodExtensionsByStore = java.util.concurrent.ConcurrentHashMap<String, List<Extension.Available>>()

    override suspend fun refreshAll() {
        try {
            val activeStores = database.extension_storeQueries.getAll().awaitAsList()
            val activeUrls = activeStores.map { it.index_url }.toSet()
            lastGoodExtensionsByStore.keys.retainAll(activeUrls)
            activeStores.forEach { store ->
                service.fetch(store.index_url)
                    .mapCatching {
                        database.transaction {
                            upsert(it)
                            if (store.index_url != it.indexUrl) {
                                database.extension_storeQueries.delete(store.index_url)
                                lastGoodExtensionsByStore.remove(store.index_url)
                            }
                        }
                    }
                    .onFailure {
                        logcat(LogPriority.ERROR, it) {
                            "Failed to refresh extension store '${store.name} (${store.index_url})'"
                        }
                    }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    private suspend fun upsert(store: ExtensionStore) {
        database.extension_storeQueries.upsert(
            indexUrl = store.indexUrl,
            name = store.name,
            badgeLabel = store.badgeLabel,
            signingKey = store.signingKey,
            contactWebsite = store.contact.website,
            contactDiscord = store.contact.discord,
            isLegacy = store.isLegacy,
            extensionListUrl = store.extensionListUrl,
        )
    }

    override suspend fun fetchExtensions(): List<Extension.Available> {
        return try {
            supervisorScope {
                val stores = database.extension_storeQueries.getAll(::extensionStoreMapper).awaitAsList()
                val activeUrls = stores.map { it.indexUrl }.toSet()
                lastGoodExtensionsByStore.keys.retainAll(activeUrls)
                stores.map { store ->
                    async {
                        val res = service.getExtensions(store)
                        res.fold(
                            onSuccess = { list ->
                                if (list.isNotEmpty()) {
                                    lastGoodExtensionsByStore[store.indexUrl] = list
                                    list
                                } else {
                                    // Preserve cached catalog for this store if upstream returned empty unexpectedly
                                    lastGoodExtensionsByStore[store.indexUrl].orEmpty()
                                }
                            },
                            onFailure = { err ->
                                this@ExtensionStoreRepositoryImpl.logcat(LogPriority.ERROR, err) {
                                    "Failed to fetch extensions for store '${store.name} (${store.indexUrl})'"
                                }
                                // Keep last-known good catalog on transient network/offline errors
                                lastGoodExtensionsByStore[store.indexUrl].orEmpty()
                            },
                        )
                    }
                }
                    .awaitAll()
                    .flatten()
                    .distinctBy { Triple(it.pkgName, it.store.indexUrl, it.versionCode) }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            lastGoodExtensionsByStore.values.flatten()
                .distinctBy { Triple(it.pkgName, it.store.indexUrl, it.versionCode) }
        }
    }

    override suspend fun getAll(): List<ExtensionStore> {
        return database.extension_storeQueries.getAll(::extensionStoreMapper).awaitAsList()
    }

    override fun getAllAsFlow(): Flow<List<ExtensionStore>> {
        return database.extension_storeQueries.getAll(::extensionStoreMapper).subscribeToList()
    }

    override fun getCountAsFlow(): Flow<Long> {
        return database.extension_storeQueries
            .getCount()
            .subscribeToOne()
    }

    override suspend fun remove(indexUrl: String) {
        lastGoodExtensionsByStore.remove(indexUrl)
        database.extension_storeQueries.delete(indexUrl)
    }

    private fun extensionStoreMapper(
        indexUrl: String,
        name: String,
        badgeLabel: String,
        signingKey: String,
        contactWebsite: String,
        contactDiscord: String?,
        isLegacy: Boolean,
        extensionListUrl: String?,
    ): ExtensionStore = ExtensionStore(
        indexUrl = indexUrl,
        name = name,
        badgeLabel = badgeLabel,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(
            website = contactWebsite,
            discord = contactDiscord,
        ),
        isLegacy = isLegacy,
        extensionListUrl = extensionListUrl,
    )
}
