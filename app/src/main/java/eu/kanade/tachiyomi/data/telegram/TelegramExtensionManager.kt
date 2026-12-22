package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.telegram.TelegramPreferences
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

enum class TelegramOrganizeMode {
    AUTO,
    SINGLE_WORK,
    MULTI_WORK,
}

sealed interface TelegramReference {
    val canonicalChannelUrl: String
    val originalUrl: String

    fun displayLabel(): String
    fun channelKey(): String

    data class PublicChannel(
        val username: String,
        val messageId: Long? = null,
        val topicId: Long? = null,
        override val canonicalChannelUrl: String,
        override val originalUrl: String,
    ) : TelegramReference {
        override fun displayLabel(): String = "@$username"
        override fun channelKey(): String = "pub:${username.lowercase(Locale.ROOT)}"
    }

    data class PrivateInternal(
        val internalChannelId: Long,
        val messageId: Long? = null,
        val topicId: Long? = null,
        override val canonicalChannelUrl: String,
        override val originalUrl: String,
    ) : TelegramReference {
        val tdChatId: Long get() = "-100$internalChannelId".toLong()
        override fun displayLabel(): String = "Canal #$internalChannelId"
        override fun channelKey(): String = "priv:$internalChannelId"
    }

    data class InviteLink(
        val inviteHash: String,
        override val canonicalChannelUrl: String,
        override val originalUrl: String,
    ) : TelegramReference {
        override fun displayLabel(): String = "Convite privado"
        override fun channelKey(): String = "inv:$inviteHash"
    }
}

data class TelegramAccountChat(
    val chatId: Long,
    val title: String,
    val isChannel: Boolean,
    val isForum: Boolean = false,
    val memberCountHint: String = "",
)

@Serializable
data class TelegramForumTopicSummary(
    val forumTopicId: Int,
    val title: String,
    val isGeneral: Boolean = false,
    val isClosed: Boolean = false,
    val isHidden: Boolean = false,
    val isMenuOrAdmin: Boolean = false,
    val docCountHint: Int = 0,
    val coverPreviewPath: String = "",
)

@Serializable
data class InternalSubChapterEntry(
    val title: String,
    val chapterNumber: Float,
    val internalPath: String,
    val isNestedArchive: Boolean,
)

@Serializable
data class TelegramSyncMetrics(
    val linkResolveMs: Long = 0L,
    val topicFetchMs: Long = 0L,
    val indexingMs: Long = 0L,
    val docsIndexed: Int = 0,
    val worksOrganized: Int = 0,
)

@Serializable
data class TelegramChannelDoc(
    val messageId: Long,
    val fileId: Int,
    val fileName: String,
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val caption: String = "",
    val dateEpochMillis: Long = 0L,
    val localPath: String? = null,
    val assignedWorkId: String? = null,
    val customTitle: String? = null,
    val customChapterNumber: Float? = null,
    val excluded: Boolean = false,
    val topicId: Int? = null,
    val topicTitle: String = "",
    val isRange: Boolean = false,
    val chapterEnd: Float? = null,
    val isAmbiguousSeries: Boolean = false,
    val formatExt: String = "",
    val languageHint: String = "",
    val internalSubChapters: List<InternalSubChapterEntry> = emptyList(),
)

@Serializable
data class TelegramChannelSource(
    val id: String,
    val link: String,
    val title: String,
    val username: String = "",
    val chatId: Long = 0L,
    val organizeMode: String = TelegramOrganizeMode.AUTO.name,
    val targetMessageId: Long? = null,
    val status: String = "ADDED", // ADDED, READY, NEEDS_AUTH, ACCESS_DENIED, NOT_FOUND, NETWORK_ERROR, FLOOD_WAIT, UNAVAILABLE
    val errorDetail: String = "",
    val lastSyncAt: Long = 0L,
    val docs: List<TelegramChannelDoc> = emptyList(),
    val chatKind: String = TelegramChatKind.UNKNOWN.name,
    val isForum: Boolean = false,
    val targetTopicId: Int? = null,
    val targetTopicTitle: String = "",
    val importScope: String = TelegramImportScope.MULTI_WORK_AUTO.name,
    val selectedTopicIds: List<Int> = emptyList(),
    val discoveredTopics: List<TelegramForumTopicSummary> = emptyList(),
    val syncCursorMsgId: Long = 0L,
    val lastSyncMetrics: TelegramSyncMetrics? = null,
)

@Serializable
data class TelegramWorkEntry(
    val id: String,
    val channelId: String,
    val seriesKey: String,
    val mediaType: String = "MANGA", // MANGA or NOVEL
    val title: String,
    val description: String = "",
    val author: String = "",
    val artist: String = "",
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val status: Int = SManga.UNKNOWN,
    val customCoverPath: String = "",
    val customBannerPath: String = "",
    val userEditedFields: Set<String> = emptySet(),
    val updatedAt: Long = 0L,
    val topicId: Int? = null,
    val metadataOrigin: String = MetadataOrigin.UNKNOWN.name,
    val language: String = "",
    val expectedChapters: Int? = null,
    val isAdult: Boolean = false,
    val ignored: Boolean = false,
)

data class ResolvedWorkDoc(
    val channel: TelegramChannelSource,
    val doc: TelegramChannelDoc,
    val displayTitle: String,
    val chapterNumber: Float,
    val formatExt: String = doc.formatExt.ifBlank { doc.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) },
)

data class TelegramCatalogSnapshot(
    val channels: List<TelegramChannelSource> = emptyList(),
    val works: List<TelegramWorkEntry> = emptyList(),
    val docsByWorkId: Map<String, List<ResolvedWorkDoc>> = emptyMap(),
    val chapterCountByWorkId: Map<String, Int> = emptyMap(),
    val worksCountByChannelId: Map<String, Int> = emptyMap(),
    val ambiguousDocsByChannelId: Map<String, List<TelegramChannelDoc>> = emptyMap(),
)

data class TelegramSyncProgress(
    val channelId: String,
    val channelTitle: String,
    val stageLabel: String,
    val processedTopics: Int = 0,
    val totalTopics: Int = 0,
    val docsFound: Int = 0,
)

enum class TelegramDownloadStage {
    INDEXING,
    DOWNLOADING,
    PREPARING,
    EXTRACTING,
    OPENING_READER,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class TelegramDownloadProgress(
    val docKey: String,
    val fileId: Int,
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val isActive: Boolean = true,
    val stage: TelegramDownloadStage = TelegramDownloadStage.DOWNLOADING,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val errorMessage: String? = null,
)

data class TelegramLinkInspection(
    val reference: TelegramReference,
    val chatId: Long,
    val chatTitle: String,
    val chatKind: TelegramChatKind,
    val isForum: Boolean,
    val targetTopicId: Int? = null,
    val targetTopicTitle: String = "",
    val targetMessageId: Long? = null,
    val topics: List<TelegramForumTopicSummary> = emptyList(),
    val recommendedScope: TelegramImportScope,
    val errorStatus: String = "READY",
    val errorDetail: String = "",
)

enum class TelegramCodeDeliveryType {
    TELEGRAM_APP,
    SMS,
    CALL,
    FLASH_CALL,
    MISSED_CALL,
    FRAGMENT,
    FIREBASE_ANDROID,
    UNKNOWN,
}

sealed interface TelegramUserAuthState {
    data object Idle : TelegramUserAuthState
    data object WaitPhone : TelegramUserAuthState
    data class WaitQrCode(
        val link: String = "",
    ) : TelegramUserAuthState
    data class WaitCode(
        val phoneNumberMasked: String = "",
        val deliveryType: TelegramCodeDeliveryType = TelegramCodeDeliveryType.UNKNOWN,
        val nextDeliveryType: TelegramCodeDeliveryType? = null,
        val codeLength: Int = 0,
        val timeoutSeconds: Int = 0,
    ) : TelegramUserAuthState
    data class WaitPassword(
        val passwordHint: String = "",
        val hasRecoveryEmail: Boolean = false,
        val recoveryEmailPattern: String = "",
    ) : TelegramUserAuthState
    data class WaitEmailAddress(
        val allowAppleId: Boolean = false,
        val allowGoogleId: Boolean = false,
    ) : TelegramUserAuthState
    data class WaitEmailCode(
        val emailPattern: String = "",
    ) : TelegramUserAuthState
    data object WaitRegistration : TelegramUserAuthState
    data object LoggingOut : TelegramUserAuthState
    data object Ready : TelegramUserAuthState
    data class Error(
        val message: String,
        val recoverable: Boolean = true,
    ) : TelegramUserAuthState
}

data class TelegramConnectedAccount(
    val userId: Long,
    val displayName: String,
    val username: String? = null,
) {
    fun formattedLabel(): String {
        val cleanName = displayName.trim()
        val cleanHandle = username?.trim()?.trimStart('@')?.takeIf { it.isNotEmpty() }
        return when {
            cleanName.isNotEmpty() && cleanHandle != null -> "$cleanName (@$cleanHandle)"
            cleanName.isNotEmpty() -> cleanName
            cleanHandle != null -> "@$cleanHandle"
            userId > 0L -> "#$userId"
            else -> ""
        }
    }
}

private data class TopicPresentationBundle(
    val metadata: ExtractedTopicMetadata,
    val coverPhotoFileId: Int? = null,
)

/**
 * High-performance, thread-safe manager for Telegram Extension.
 * Never blocks main thread: all JSON deserialization, classification, and grouping execute
 * off Main Thread and publish an immutable [TelegramCatalogSnapshot] for O(1) UI reads.
 * User session lives strictly locally inside [filesDir]/tdlib_ext_user.
 */
class TelegramExtensionManager(
    private val context: Context,
    private val preferences: TelegramPreferences,
) : Client.ResultHandler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val stateMutex = Mutex()
    private val syncSemaphore = Semaphore(2)
    private val initialLoaded = AtomicBoolean(false)

    private val _authState = MutableStateFlow<TelegramUserAuthState>(TelegramUserAuthState.Idle)
    val authState: StateFlow<TelegramUserAuthState> = _authState.asStateFlow()

    private val _connectedAccount = MutableStateFlow<TelegramConnectedAccount?>(null)
    val connectedAccount: StateFlow<TelegramConnectedAccount?> = _connectedAccount.asStateFlow()

    private val _channels = MutableStateFlow<List<TelegramChannelSource>>(emptyList())
    val channels: StateFlow<List<TelegramChannelSource>> = _channels.asStateFlow()

    private val _works = MutableStateFlow<List<TelegramWorkEntry>>(emptyList())
    val works: StateFlow<List<TelegramWorkEntry>> = _works.asStateFlow()

    private val _catalogSnapshot = MutableStateFlow(TelegramCatalogSnapshot())
    val catalogSnapshot: StateFlow<TelegramCatalogSnapshot> = _catalogSnapshot.asStateFlow()

    private val _isIndexing = MutableStateFlow(false)
    val isIndexing: StateFlow<Boolean> = _isIndexing.asStateFlow()

    private val _syncProgress = MutableStateFlow<TelegramSyncProgress?>(null)
    val syncProgress: StateFlow<TelegramSyncProgress?> = _syncProgress.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, TelegramDownloadProgress>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, TelegramDownloadProgress>> = _downloadProgress.asStateFlow()

    private var tdClient: Client? = null
    private var activeSyncJob: Job? = null
    private val pendingDownloads = ConcurrentHashMap<Int, (String?) -> Unit>()
    private val pendingPartialFiles = ConcurrentHashMap<Int, (TdApi.File?) -> Unit>()
    private val pendingCloudUploadProgress = ConcurrentHashMap<Int, (Long, Long) -> Unit>()
    private val pendingCloudUploads = ConcurrentHashMap<Pair<Long, Long>, kotlinx.coroutines.CompletableDeferred<Result<CloudTdUploadResult>>>()
    private val fileIdToDocKey = ConcurrentHashMap<Int, String>()
    private val downloadSpeedSamples = ConcurrentHashMap<String, Pair<Long, Long>>() // docKey -> (timestampMs, downloadedBytes)
    private val activeDownloadLocks = ConcurrentHashMap<String, Mutex>()
    private val lastTopicSyncAt = ConcurrentHashMap<String, Long>()
    private val authResetMutex = Mutex()
    @Volatile
    private var lastSubmittedPhoneMasked: String = ""
    @Volatile
    private var authClosedSignal: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    private val apiId = 2040
    private val apiHash = "b18441a1ff607e10a989891a5462e627"

    init {
        // Hydrate persisted state asynchronously off Main Thread (Ponto 07 optimization).
        scope.launch {
            ensureCatalogLoaded()
        }
    }

    private fun sessionDir(): File = File(context.filesDir, "tdlib_ext_user")
    private fun cacheRootDir(): File = File(context.filesDir, "telegram_ext_cache").apply { mkdirs() }
    private fun mediaRootDir(): File = File(context.filesDir, "telegram_ext_media").apply { mkdirs() }

    suspend fun ensureCatalogLoaded() {
        if (initialLoaded.get()) return
        stateMutex.withLock {
            if (initialLoaded.get()) return
            _isIndexing.value = true
            try {
                val (loadedChannels, loadedWorks) = withContext(Dispatchers.IO) {
                    val rawCh = preferences.extensionChannelsJson.get()
                    val ch = if (rawCh.isBlank()) {
                        emptyList()
                    } else {
                        runCatching { json.decodeFromString<List<TelegramChannelSource>>(rawCh) }.getOrDefault(emptyList())
                    }
                    val rawW = preferences.extensionWorksJson.get()
                    val wk = if (rawW.isBlank()) {
                        emptyList()
                    } else {
                        runCatching { json.decodeFromString<List<TelegramWorkEntry>>(rawW) }.getOrDefault(emptyList())
                    }
                    ch to wk
                }

                val schemaVer = preferences.extensionSchemaVersion.get()
                val (migratedChannels, reconciledWorks) = withContext(Dispatchers.Default) {
                    if (schemaVer < CURRENT_SCHEMA_VERSION && loadedChannels.isNotEmpty()) {
                        migrateLegacyCatalogInternal(loadedChannels, loadedWorks)
                    } else if (loadedWorks.isEmpty() && loadedChannels.isNotEmpty()) {
                        loadedChannels to rebuildAllWorks(loadedChannels, emptyList())
                    } else {
                        loadedChannels to loadedWorks
                    }
                }

                if (schemaVer < CURRENT_SCHEMA_VERSION) {
                    preferences.extensionSchemaVersion.set(CURRENT_SCHEMA_VERSION)
                }

                val snapshot = withContext(Dispatchers.Default) {
                    buildSnapshot(migratedChannels, reconciledWorks)
                }
                publishStateLocked(migratedChannels, reconciledWorks, snapshot, persistToPrefs = schemaVer < CURRENT_SCHEMA_VERSION)
                initialLoaded.set(true)
            } finally {
                _isIndexing.value = false
            }
        }
    }

    private fun publishStateLocked(
        newChannels: List<TelegramChannelSource>,
        newWorks: List<TelegramWorkEntry>,
        snapshot: TelegramCatalogSnapshot,
        persistToPrefs: Boolean = true,
    ) {
        _channels.value = newChannels
        _works.value = newWorks
        _catalogSnapshot.value = snapshot
        if (persistToPrefs) {
            preferences.extensionChannelsJson.set(json.encodeToString(newChannels))
            preferences.extensionWorksJson.set(json.encodeToString(newWorks))
        }
    }

    private suspend fun updateAndPublishLocked(
        newChannels: List<TelegramChannelSource>,
        newWorks: List<TelegramWorkEntry>,
    ) {
        val snapshot = withContext(Dispatchers.Default) {
            buildSnapshot(newChannels, newWorks)
        }
        publishStateLocked(newChannels, newWorks, snapshot, persistToPrefs = true)
    }

    fun hasPersistedSession(): Boolean =
        hasPersistedSessionInDir(sessionDir())

    suspend fun ensureInitializedIfSessionExists(): Boolean = withContext(Dispatchers.IO) {
        if (tdClient != null) return@withContext true
        if (!hasPersistedSession()) return@withContext false
        ensureInitialized()
    }

    /**
     * Ensures TDLib is initialized when a persisted session exists and waits for the
     * asynchronous authorization state machine to settle (up to [timeoutMs]).
     * Prevents race conditions after Android Clear Cache or process cold start where
     * `ensureInitialized()` starts TDLib while `_authState` is still `Idle`.
     */
    suspend fun ensureReadyIfSessionExists(timeoutMs: Long = 15_000L): Boolean = withContext(Dispatchers.IO) {
        if (_authState.value == TelegramUserAuthState.Ready) return@withContext true
        if (tdClient == null && !hasPersistedSession()) return@withContext false
        if (!ensureInitialized()) return@withContext false
        awaitAuthSettledReady(timeoutMs)
    }

    internal suspend fun awaitAuthSettledReady(timeoutMs: Long = 15_000L): Boolean {
        if (_authState.value == TelegramUserAuthState.Ready) return true
        val settled = withTimeoutOrNull(timeoutMs) {
            _authState.first { state ->
                state == TelegramUserAuthState.Ready ||
                    state is TelegramUserAuthState.WaitPhone ||
                    state is TelegramUserAuthState.WaitCode ||
                    state is TelegramUserAuthState.WaitPassword ||
                    state is TelegramUserAuthState.WaitQrCode ||
                    state is TelegramUserAuthState.WaitEmailAddress ||
                    state is TelegramUserAuthState.WaitEmailCode ||
                    state is TelegramUserAuthState.WaitRegistration ||
                    state is TelegramUserAuthState.Error
            }
        }
        return settled == TelegramUserAuthState.Ready
    }

    @Synchronized
    fun ensureInitialized(): Boolean {
        if (tdClient != null) return true
        return runCatching {
            // Suppress TDLib native C++ (I DLTD) logging so api_hash, tokens, and session secrets never reach logcat.
            runCatching { Client.execute(TdApi.SetLogVerbosityLevel(0)) }
            runCatching { Client.execute(TdApi.SetLogStream(TdApi.LogStreamEmpty())) }
            tdClient = Client.create(this, null, null)
            true
        }.onFailure {
            logcat(LogPriority.ERROR, it) { "TDLib initialization failed" }
            _authState.value = TelegramUserAuthState.Error(it.message ?: "TDLib unavailable")
        }.getOrDefault(false)
    }

    override fun onResult(update: TdApi.Object?) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> {
                when (val auth = update.authorizationState) {
                    is TdApi.AuthorizationStateWaitTdlibParameters -> {
                        val params = TdApi.SetTdlibParameters().apply {
                            databaseDirectory = sessionDir().absolutePath
                            filesDirectory = sessionDir().absolutePath
                            useMessageDatabase = true
                            useChatInfoDatabase = true
                            useFileDatabase = true
                            useSecretChats = false
                            apiId = this@TelegramExtensionManager.apiId
                            apiHash = this@TelegramExtensionManager.apiHash
                            systemLanguageCode = "pt"
                            deviceModel = "Android"
                            applicationVersion = "Nox-Telegram-Ext"
                        }
                        tdClient?.send(params) { res ->
                            if (res is TdApi.Error) {
                                _authState.value = TelegramUserAuthState.Error(res.message)
                            }
                        }
                    }
                    is TdApi.AuthorizationStateWaitPhoneNumber -> {
                        _connectedAccount.value = null
                        _authState.value = TelegramUserAuthState.WaitPhone
                    }
                    is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> {
                        _connectedAccount.value = null
                        _authState.value = TelegramUserAuthState.WaitQrCode(link = auth.link.orEmpty())
                    }
                    is TdApi.AuthorizationStateWaitCode -> {
                        val info = auth.codeInfo
                        val maskedPhone = info?.phoneNumber?.takeIf { it.isNotBlank() }?.let(::maskPhoneNumber)
                            ?: lastSubmittedPhoneMasked
                        _authState.value = TelegramUserAuthState.WaitCode(
                            phoneNumberMasked = maskedPhone,
                            deliveryType = mapTdCodeType(info?.type),
                            nextDeliveryType = info?.nextType?.let(::mapTdCodeType),
                            codeLength = extractTdCodeLength(info?.type),
                            timeoutSeconds = info?.timeout ?: 0,
                        )
                    }
                    is TdApi.AuthorizationStateWaitPassword -> {
                        _authState.value = TelegramUserAuthState.WaitPassword(
                            passwordHint = auth.passwordHint.orEmpty(),
                            hasRecoveryEmail = auth.hasRecoveryEmailAddress,
                            recoveryEmailPattern = auth.recoveryEmailAddressPattern.orEmpty(),
                        )
                    }
                    is TdApi.AuthorizationStateWaitEmailAddress -> {
                        _authState.value = TelegramUserAuthState.WaitEmailAddress(
                            allowAppleId = auth.allowAppleId,
                            allowGoogleId = auth.allowGoogleId,
                        )
                    }
                    is TdApi.AuthorizationStateWaitEmailCode -> {
                        _authState.value = TelegramUserAuthState.WaitEmailCode(
                            emailPattern = auth.codeInfo?.emailAddressPattern.orEmpty(),
                        )
                    }
                    is TdApi.AuthorizationStateWaitRegistration -> {
                        _authState.value = TelegramUserAuthState.WaitRegistration
                    }
                    is TdApi.AuthorizationStateReady -> {
                        lastSubmittedPhoneMasked = ""
                        _authState.value = TelegramUserAuthState.Ready
                        fetchConnectedAccountAsync()
                    }
                    is TdApi.AuthorizationStateLoggingOut,
                    is TdApi.AuthorizationStateClosing,
                    -> {
                        _connectedAccount.value = null
                        _authState.value = TelegramUserAuthState.LoggingOut
                    }
                    is TdApi.AuthorizationStateClosed -> {
                        tdClient = null
                        _connectedAccount.value = null
                        _authState.value = TelegramUserAuthState.Idle
                        authClosedSignal?.complete(Unit)
                    }
                    else -> Unit
                }
            }
            is TdApi.UpdateFile -> {
                val f = update.file
                pendingPartialFiles[f.id]?.invoke(f)
                pendingCloudUploadProgress[f.id]?.let { cb ->
                    val total = maxOf(f.expectedSize, f.size).coerceAtLeast(1L)
                    cb(f.remote.uploadedSize.coerceIn(0L, total), total)
                }
                val docKey = fileIdToDocKey[f.id]
                if (docKey != null) {
                    val total = maxOf(f.expectedSize, f.size)
                    val downloaded = f.local.downloadedSize
                    val now = System.currentTimeMillis()
                    val prevSample = downloadSpeedSamples[docKey]
                    var speedBps = _downloadProgress.value[docKey]?.speedBytesPerSec ?: 0L
                    if (prevSample == null) {
                        downloadSpeedSamples[docKey] = now to downloaded
                    } else {
                        val dtMs = now - prevSample.first
                        val dBytes = downloaded - prevSample.second
                        if (dtMs >= 400L && dBytes >= 0L) {
                            val instantBps = (dBytes * 1000L) / dtMs
                            speedBps = if (speedBps > 0L) (speedBps * 3L + instantBps) / 4L else instantBps
                            downloadSpeedSamples[docKey] = now to downloaded
                        }
                    }
                    val remaining = (total - downloaded).coerceAtLeast(0L)
                    val etaSec = if (speedBps > 0L && remaining > 0L) (remaining / speedBps) else null
                    _downloadProgress.update { current ->
                        val prevStage = current[docKey]?.stage ?: TelegramDownloadStage.DOWNLOADING
                        current + (
                            docKey to TelegramDownloadProgress(
                                docKey = docKey,
                                fileId = f.id,
                                fileName = current[docKey]?.fileName.orEmpty(),
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                isActive = !f.local.isDownloadingCompleted,
                                stage = if (f.local.isDownloadingCompleted) TelegramDownloadStage.PREPARING else prevStage,
                                speedBytesPerSec = speedBps,
                                etaSeconds = etaSec,
                            )
                            )
                    }
                }
                if (f.local.isDownloadingCompleted && f.local.path.isNotBlank()) {
                    downloadSpeedSamples.remove(docKey)
                    pendingDownloads.remove(f.id)?.invoke(f.local.path)
                }
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                val key = update.message.chatId to update.oldMessageId
                pendingCloudUploads.remove(key)?.let { deferred ->
                    val doc = (update.message.content as? TdApi.MessageDocument)?.document?.document
                    deferred.complete(
                        Result.success(
                            CloudTdUploadResult(
                                chatId = update.message.chatId,
                                messageId = update.message.id,
                                fileId = doc?.id ?: 0,
                                remoteFileId = doc?.remote?.id.orEmpty(),
                                sizeBytes = doc?.let { maxOf(it.expectedSize, it.size) } ?: 0L,
                            ),
                        ),
                    )
                }
            }
            is TdApi.UpdateMessageSendFailed -> {
                val key = update.message.chatId to update.oldMessageId
                pendingCloudUploads.remove(key)?.complete(
                    Result.failure(Exception(update.error?.message ?: "TDLib send failed")),
                )
            }
        }
    }

    suspend fun submitPhoneNumber(rawPhone: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleaned = normalizePhoneNumber(rawPhone)
        val digitsCount = cleaned.count { it.isDigit() }
        if (digitsCount < 6) {
            return@withContext Result.failure(IllegalArgumentException("INVALID_PHONE_NUMBER"))
        }
        if (!ensureInitialized()) {
            return@withContext Result.failure(IllegalStateException("TDLIB_UNAVAILABLE"))
        }
        // If TDLib was left in WaitCode/WaitPassword/Error from an abandoned flow, cleanly reset first.
        val currentState = _authState.value
        if (currentState != TelegramUserAuthState.WaitPhone && currentState != TelegramUserAuthState.Idle && currentState != TelegramUserAuthState.Ready) {
            restartAuthToPhoneNumber().getOrElse { return@withContext Result.failure(it) }
        }
        lastSubmittedPhoneMasked = maskPhoneNumber(cleaned)
        val res = sendTdResult(TdApi.SetAuthenticationPhoneNumber(cleaned, null))
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    suspend fun requestQrCodeLogin(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureInitialized()) {
            return@withContext Result.failure(IllegalStateException("TDLIB_UNAVAILABLE"))
        }
        val currentState = _authState.value
        if (currentState == TelegramUserAuthState.Ready) {
            return@withContext Result.success(Unit)
        }
        if (currentState != TelegramUserAuthState.WaitPhone && currentState != TelegramUserAuthState.Idle) {
            restartAuthToPhoneNumber().getOrElse { return@withContext Result.failure(it) }
        }
        val res = sendTdResult(TdApi.RequestQrCodeAuthentication(longArrayOf()))
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    suspend fun submitAuthCode(rawCode: String): Result<Unit> = withContext(Dispatchers.IO) {
        val code = rawCode.filter { it.isDigit() }
        if (code.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("INVALID_AUTH_CODE"))
        }
        val res = sendTdResult(TdApi.CheckAuthenticationCode(code))
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    suspend fun resendAuthCode(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureInitialized()) {
            return@withContext Result.failure(IllegalStateException("TDLIB_UNAVAILABLE"))
        }
        val res = sendTdResult(TdApi.ResendAuthenticationCode())
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    suspend fun submitEmailAddress(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        val trimmed = email.trim()
        if (trimmed.isBlank()) return@withContext Result.failure(IllegalArgumentException("INVALID_EMAIL"))
        val res = sendTdResult(TdApi.SetAuthenticationEmailAddress(trimmed))
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    suspend fun submitEmailCode(code: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleaned = code.trim()
        if (cleaned.isBlank()) return@withContext Result.failure(IllegalArgumentException("INVALID_AUTH_CODE"))
        val res = sendTdResult(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(cleaned)))
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    suspend fun submitPassword(password: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (password.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("EMPTY_PASSWORD"))
        }
        val res = sendTdResult(TdApi.CheckAuthenticationPassword(password))
        if (res.isFailure) {
            return@withContext Result.failure(Exception(translateTdAuthError(res.exceptionOrNull()?.message)))
        }
        Result.success(Unit)
    }

    /**
     * Cleanly cancels an incomplete login attempt (WaitCode / WaitPassword / Error) and returns TDLib
     * to WaitPhone without ever touching saved channels, works catalog, or downloaded files.
     */
    suspend fun restartAuthToPhoneNumber(): Result<Unit> = authResetMutex.withLock {
        withContext(Dispatchers.IO) {
            if (_authState.value == TelegramUserAuthState.Ready) {
                return@withContext Result.success(Unit)
            }
            lastSubmittedPhoneMasked = ""
            val client = tdClient
            if (client != null) {
                val closedDeferred = kotlinx.coroutines.CompletableDeferred<Unit>()
                authClosedSignal = closedDeferred
                runCatching {
                    when (_authState.value) {
                        TelegramUserAuthState.WaitPhone -> {
                            authClosedSignal = null
                            return@withContext Result.success(Unit)
                        }
                        TelegramUserAuthState.Idle -> client.send(TdApi.Close()) {}
                        else -> client.send(TdApi.LogOut()) {}
                    }
                }
                kotlinx.coroutines.withTimeoutOrNull(2_500L) { closedDeferred.await() }
                authClosedSignal = null
                if (tdClient != null) {
                    runCatching { tdClient?.send(TdApi.Close()) {} }
                    tdClient = null
                }
            }
            // Only remove unauthenticated pending TDLib session files (never channels/works/cache).
            if (_authState.value != TelegramUserAuthState.Ready) {
                runCatching { sessionDir().deleteRecursively() }
            }
            _connectedAccount.value = null
            _authState.value = TelegramUserAuthState.Idle
            if (!ensureInitialized()) {
                return@withContext Result.failure(IllegalStateException("TDLIB_UNAVAILABLE"))
            }
            val deadline = System.currentTimeMillis() + 3_000L
            while (_authState.value !is TelegramUserAuthState.WaitPhone &&
                _authState.value != TelegramUserAuthState.Ready &&
                System.currentTimeMillis() < deadline
            ) {
                delay(50L)
            }
            Result.success(Unit)
        }
    }

    private fun fetchConnectedAccountAsync() {
        val client = tdClient ?: return
        client.send(TdApi.GetMe()) { res ->
            if (res is TdApi.User) {
                val fullName = listOfNotNull(
                    res.firstName?.trim()?.takeIf { it.isNotEmpty() },
                    res.lastName?.trim()?.takeIf { it.isNotEmpty() },
                ).joinToString(" ")
                val handle = res.usernames?.editableUsername?.takeIf { it.isNotBlank() }
                    ?: res.usernames?.activeUsernames?.firstOrNull { it.isNotBlank() }
                _connectedAccount.value = TelegramConnectedAccount(
                    userId = res.id,
                    displayName = fullName,
                    username = handle,
                )
            }
        }
    }

    suspend fun logout(): Result<Unit> {
        _connectedAccount.value = null
        return sendTdResult(TdApi.LogOut())
    }

    fun defaultOrganizeMode(): TelegramOrganizeMode = parseOrganizeMode(preferences.extensionOrganizeMode.get())

    fun setDefaultOrganizeMode(mode: TelegramOrganizeMode) {
        preferences.extensionOrganizeMode.set(mode.name)
    }

    /**
     * Resolves a Telegram link via TDLib without pulling entire groups or downloading files,
     * identifying chat type, whether it is a forum, any referenced forum topic, and topic list.
     */
    suspend fun inspectLinkOrChat(rawLink: String): Result<TelegramLinkInspection> = withContext(Dispatchers.IO) {
        val ref = parseTelegramReference(rawLink)
            ?: return@withContext Result.failure(IllegalArgumentException("INVALID_LINK"))

        if (!ensureReadyIfSessionExists()) {
            val offlineScope = if (
                (ref as? TelegramReference.PublicChannel)?.topicId != null ||
                (ref as? TelegramReference.PrivateInternal)?.topicId != null
            ) {
                TelegramImportScope.SINGLE_TOPIC
            } else {
                TelegramImportScope.MULTI_WORK_AUTO
            }
            return@withContext Result.success(
                TelegramLinkInspection(
                    reference = ref,
                    chatId = (ref as? TelegramReference.PrivateInternal)?.tdChatId ?: 0L,
                    chatTitle = ref.displayLabel(),
                    chatKind = TelegramChatKind.UNKNOWN,
                    isForum = offlineScope == TelegramImportScope.SINGLE_TOPIC,
                    targetTopicId = ((ref as? TelegramReference.PublicChannel)?.topicId
                        ?: (ref as? TelegramReference.PrivateInternal)?.topicId)?.toInt(),
                    targetMessageId = (ref as? TelegramReference.PublicChannel)?.messageId
                        ?: (ref as? TelegramReference.PrivateInternal)?.messageId,
                    recommendedScope = offlineScope,
                    errorStatus = "NEEDS_AUTH",
                ),
            )
        }

        val tempChannel = TelegramChannelSource(
            id = "inspect",
            link = ref.canonicalChannelUrl,
            title = ref.displayLabel(),
            username = (ref as? TelegramReference.PublicChannel)?.username.orEmpty(),
            chatId = (ref as? TelegramReference.PrivateInternal)?.tdChatId ?: 0L,
            targetMessageId = (ref as? TelegramReference.PublicChannel)?.messageId
                ?: (ref as? TelegramReference.PrivateInternal)?.messageId,
        )
        val res = resolveChat(tempChannel, ref)
        if (res.chatId == 0L) {
            return@withContext Result.success(
                TelegramLinkInspection(
                    reference = ref,
                    chatId = 0L,
                    chatTitle = ref.displayLabel(),
                    chatKind = TelegramChatKind.UNKNOWN,
                    isForum = false,
                    recommendedScope = TelegramImportScope.MULTI_WORK_AUTO,
                    errorStatus = res.errorStatus,
                    errorDetail = res.errorDetail,
                ),
            )
        }

        var topicId = res.topicId
        var topicTitle = ""
        if (topicId != null) {
            val topicObj = sendTdObject(TdApi.GetForumTopic(res.chatId, topicId)) as? TdApi.ForumTopic
            topicTitle = topicObj?.info?.name.orEmpty()
        }

        val topics = if (res.isForum) {
            fetchForumTopics(res.chatId)
        } else {
            emptyList()
        }
        if (topicId != null && topicTitle.isBlank()) {
            topicTitle = topics.firstOrNull { it.forumTopicId == topicId }?.title.orEmpty()
        }

        val recommendedScope = when {
            res.isForum && topicId != null -> TelegramImportScope.SINGLE_TOPIC
            res.isForum -> TelegramImportScope.FULL_GROUP_TOPICS
            res.chatKind == TelegramChatKind.CHANNEL -> TelegramImportScope.MULTI_WORK_AUTO
            else -> TelegramImportScope.MULTI_WORK_AUTO
        }

        Result.success(
            TelegramLinkInspection(
                reference = ref,
                chatId = res.chatId,
                chatTitle = res.chatTitle.ifBlank { ref.displayLabel() },
                chatKind = res.chatKind,
                isForum = res.isForum,
                targetTopicId = topicId,
                targetTopicTitle = topicTitle,
                targetMessageId = res.resolvedMessageId,
                topics = topics,
                recommendedScope = recommendedScope,
                errorStatus = "READY",
            ),
        )
    }

    /**
     * Fetches discovered forum topics cleanly using [TdApi.GetForumTopics].
     */
    suspend fun fetchForumTopicsForChannel(channelId: String): Result<List<TelegramForumTopicSummary>> = withContext(Dispatchers.IO) {
        val current = _channels.value.firstOrNull { it.id == channelId }
            ?: return@withContext Result.failure(IllegalArgumentException("CHANNEL_NOT_FOUND"))
        if (!ensureReadyIfSessionExists()) {
            return@withContext Result.failure(IllegalStateException("NEEDS_AUTH"))
        }
        val chatRes = resolveChat(current)
        if (chatRes.chatId == 0L) {
            return@withContext Result.failure(IllegalStateException(chatRes.errorStatus))
        }
        val topics = if (chatRes.isForum) fetchForumTopics(chatRes.chatId) else emptyList()
        stateMutex.withLock {
            val updated = _channels.value.map { ch ->
                if (ch.id == channelId) {
                    ch.copy(
                        chatId = chatRes.chatId,
                        isForum = chatRes.isForum,
                        chatKind = chatRes.chatKind.name,
                        discoveredTopics = topics,
                    )
                } else {
                    ch
                }
            }
            updateAndPublishLocked(updated, _works.value)
        }
        Result.success(topics)
    }

    data class CloudTdUploadResult(
        val chatId: Long,
        val messageId: Long,
        val fileId: Int,
        val remoteFileId: String,
        val sizeBytes: Long,
    )

    fun isUserSessionReady(): Boolean =
        tdClient != null && _authState.value == TelegramUserAuthState.Ready

    /**
     * Uploads a single intact document (up to 2 GB / 4 GB Premium) for Telegram Cloud using
     * the shared user TDLib session (`tdClient`), avoiding duplicate TDLib instances and
     * eliminating silent multipart splitting.
     */
    suspend fun sendDocumentForCloud(
        chatId: Long,
        topicId: Long?,
        file: File,
        cleanFilename: String,
        caption: String,
        coverFile: File?,
        onProgress: (uploadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<CloudTdUploadResult> = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("EMPTY_OR_MISSING_FILE"))
        }
        if (!ensureReadyIfSessionExists()) {
            return@withContext Result.failure(IllegalStateException("NEEDS_USER_AUTH"))
        }
        val chat = resolveChatForCloud(chatId).getOrElse { return@withContext Result.failure(it) }
        sendTdObject(TdApi.OpenChat(chat.id))

        val stagedFile = if (file.name == cleanFilename) {
            file
        } else {
            val stageDir = File(context.cacheDir, "tg_single_stage_${System.nanoTime()}").apply { mkdirs() }
            val dst = File(stageDir, cleanFilename)
            runCatching {
                android.system.Os.link(file.absolutePath, dst.absolutePath)
                dst
            }.getOrElse {
                file.copyTo(dst, overwrite = true, bufferSize = 65_536)
            }
        }
        val isStagedCopy = stagedFile.absolutePath != file.absolutePath
        var trackedFileId = 0
        var pendingKey: Pair<Long, Long>? = null
        try {
            val thumbnail = if (coverFile != null && coverFile.exists()) {
                TdApi.InputThumbnail(TdApi.InputFileLocal(coverFile.absolutePath), 0, 0)
            } else {
                null
            }
            val inputFile = TdApi.InputFileLocal(stagedFile.absolutePath)
            val doc = TdApi.InputMessageDocument(
                inputFile,
                thumbnail,
                false,
                TdApi.FormattedText(caption, emptyArray()),
            )
            val tdTopic = topicId?.let { TdApi.MessageTopicForum(it.toInt()) }
            val deferred = kotlinx.coroutines.CompletableDeferred<Result<CloudTdUploadResult>>()
            val sendRes = sendTdObject(TdApi.SendMessage(chat.id, tdTopic, null, null, null, doc))
            when (sendRes) {
                is TdApi.Message -> {
                    val key = sendRes.chatId to sendRes.id
                    pendingKey = key
                    pendingCloudUploads[key] = deferred
                    val tdDoc = (sendRes.content as? TdApi.MessageDocument)?.document?.document
                    trackedFileId = tdDoc?.id ?: 0
                    if (trackedFileId != 0) {
                        pendingCloudUploadProgress[trackedFileId] = onProgress
                    }
                    when (val state = sendRes.sendingState) {
                        null -> {
                            pendingCloudUploads.remove(key)
                            Result.success(
                                CloudTdUploadResult(
                                    chatId = sendRes.chatId,
                                    messageId = sendRes.id,
                                    fileId = trackedFileId,
                                    remoteFileId = tdDoc?.remote?.id.orEmpty(),
                                    sizeBytes = tdDoc?.let { maxOf(it.expectedSize, it.size) } ?: file.length(),
                                ),
                            )
                        }
                        is TdApi.MessageSendingStateFailed -> {
                            pendingCloudUploads.remove(key)
                            Result.failure(Exception(state.error?.message ?: "TDLib send failed"))
                        }
                        else -> {
                            val timeoutMs = maxOf(10 * 60_000L, (file.length() / (64L * 1024L)) * 1_000L)
                                .coerceAtMost(90 * 60_000L)
                            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { deferred.await() }
                                ?: Result.failure(Exception("TDLib upload timed out"))
                        }
                    }
                }
                is TdApi.Error -> Result.failure(Exception(sendRes.message))
                else -> Result.failure(Exception("Unexpected TDLib send response"))
            }
        } finally {
            if (trackedFileId != 0) pendingCloudUploadProgress.remove(trackedFileId)
            pendingKey?.let { pendingCloudUploads.remove(it) }
            if (isStagedCopy) {
                runCatching { stagedFile.delete() }
                runCatching { stagedFile.parentFile?.delete() }
            }
        }
    }

    /**
     * Downloads a single intact document (including >20 MB files) for Telegram Cloud using
     * the shared user TDLib session (`tdClient`).
     */
    suspend fun downloadFileForCloud(
        fileId: Int,
        remoteFileId: String = "",
        timeoutMs: Long = 300_000L,
    ): File? = withContext(Dispatchers.IO) {
        if (!ensureReadyIfSessionExists()) {
            return@withContext null
        }

        suspend fun attemptDownload(targetFileId: Int): Pair<Boolean, File?> {
            if (targetFileId <= 0) return false to null
            var completed = false
            val downloadedPath = try {
                kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<String?> { cont ->
                        pendingDownloads[targetFileId] = { path ->
                            if (cont.isActive) cont.resume(path)
                        }
                        cont.invokeOnCancellation {
                            pendingDownloads.remove(targetFileId)
                            tdClient?.send(TdApi.CancelDownloadFile(targetFileId, false)) {}
                        }
                        tdClient?.send(TdApi.DownloadFile(targetFileId, 32, 0L, 0L, true)) { res ->
                            when {
                                res is TdApi.Error -> {
                                    pendingDownloads.remove(targetFileId)
                                    if (cont.isActive) cont.resume(null)
                                }
                                res is TdApi.File && res.local.isDownloadingCompleted && res.local.path.isNotBlank() -> {
                                    pendingDownloads.remove(targetFileId)
                                    if (cont.isActive) cont.resume(res.local.path)
                                }
                            }
                        }
                    }
                }
            } finally {
                val stillPending = pendingDownloads.remove(targetFileId) != null
                if (stillPending) {
                    tdClient?.send(TdApi.CancelDownloadFile(targetFileId, false)) {}
                }
            }
            if (downloadedPath.isNullOrBlank()) {
                return false to null
            }
            val file = File(downloadedPath)
            if (file.exists() && file.length() > 0L) {
                completed = true
                return true to file
            }
            return completed to null
        }

        val initialFileId = if (fileId > 0) {
            fileId
        } else if (remoteFileId.isNotBlank()) {
            (sendTdObject(TdApi.GetRemoteFile(remoteFileId, null)) as? TdApi.File)?.id ?: 0
        } else {
            0
        }
        if (initialFileId <= 0) return@withContext null

        val (ok, firstFile) = attemptDownload(initialFileId)
        if (ok && firstFile != null) return@withContext firstFile

        if (fileId > 0 && remoteFileId.isNotBlank()) {
            val resolvedId = (sendTdObject(TdApi.GetRemoteFile(remoteFileId, null)) as? TdApi.File)?.id ?: 0
            if (resolvedId > 0 && resolvedId != initialFileId) {
                val (retryOk, retryFile) = attemptDownload(resolvedId)
                if (retryOk && retryFile != null) return@withContext retryFile
            }
        }
        null
    }

    internal suspend fun resolveSavedMessagesChatIdForCloud(): Long? = withContext(Dispatchers.IO) {
        if (!ensureReadyIfSessionExists()) return@withContext null
        val me = sendTdObject(TdApi.GetMe()) as? TdApi.User ?: return@withContext null
        val chat = sendTdObject(TdApi.CreatePrivateChat(me.id, false)) as? TdApi.Chat ?: return@withContext null
        chat.id
    }

    internal suspend fun deleteMessageForCloud(chatId: Long, messageId: Long): Boolean = withContext(Dispatchers.IO) {
        if (!ensureReadyIfSessionExists()) return@withContext false
        if (chatId == 0L || messageId == 0L) return@withContext false
        val res = sendTdObject(TdApi.DeleteMessages(chatId, longArrayOf(messageId), true))
        res is TdApi.Ok
    }

    /**
     * Read-only forum topic discovery for Telegram Cloud using the active user TDLib session
     * when already authenticated. Bots cannot execute `GetForumTopics` on Telegram MTProto.
     */
    suspend fun discoverForumTopicsForCloud(chatId: Long): Result<List<TelegramForumTopicSummary>> =
        withContext(Dispatchers.IO) {
            if (!ensureReadyIfSessionExists()) {
                return@withContext Result.failure(IllegalStateException("NEEDS_USER_AUTH"))
            }
            val chat = resolveChatForCloud(chatId).getOrElse { err ->
                return@withContext Result.failure(err)
            }
            val isForum = when (val t = chat.type) {
                is TdApi.ChatTypeSupergroup -> {
                    val sg = sendTdObject(TdApi.GetSupergroup(t.supergroupId)) as? TdApi.Supergroup
                    sg?.isForum == true
                }
                else -> false
            }
            if (!isForum) return@withContext Result.success(emptyList())
            fetchForumTopicsResult(chat.id)
        }

    private suspend fun resolveChatForCloud(chatId: Long): Result<TdApi.Chat> {
        val direct = sendTdObject(TdApi.GetChat(chatId))
        if (direct is TdApi.Chat) return Result.success(direct)

        // Newly authorized TDLib sessions often do not have the supergroup cached locally yet.
        runCatching { sendTdObject(TdApi.LoadChats(TdApi.ChatListMain(), 100)) }
        runCatching { sendTdObject(TdApi.LoadChats(TdApi.ChatListArchive(), 100)) }
        val afterLoad = sendTdObject(TdApi.GetChat(chatId))
        if (afterLoad is TdApi.Chat) return Result.success(afterLoad)

        val sgId = supergroupIdFromTdChatId(chatId)
        if (sgId != null) {
            val sgObj = sendTdObject(TdApi.GetSupergroup(sgId))
            if (sgObj is TdApi.Supergroup) {
                val created = sendTdObject(TdApi.CreateSupergroupChat(sgId, false))
                if (created is TdApi.Chat) return Result.success(created)
                if (created is TdApi.Error) {
                    return Result.failure(IllegalStateException("CHAT_UNAVAILABLE:${created.code}:${created.message}"))
                }
            } else if (sgObj is TdApi.Error) {
                return Result.failure(IllegalStateException("CHAT_UNAVAILABLE:${sgObj.code}:${sgObj.message}"))
            }
        }
        val errSuffix = (afterLoad as? TdApi.Error)?.let { ":${it.code}:${it.message}" }.orEmpty()
        return Result.failure(IllegalStateException("CHAT_UNAVAILABLE$errSuffix"))
    }

    suspend fun addConfiguredSource(
        rawLink: String,
        importScope: TelegramImportScope,
        organizeMode: TelegramOrganizeMode = TelegramOrganizeMode.AUTO,
        selectedTopics: List<TelegramForumTopicSummary> = emptyList(),
        inspection: TelegramLinkInspection? = null,
    ): Result<TelegramChannelSource> {
        ensureCatalogLoaded()
        val ref = parseTelegramReference(rawLink)
            ?: return Result.failure(IllegalArgumentException("INVALID_LINK"))
        val targetMsg = (ref as? TelegramReference.PublicChannel)?.messageId
            ?: (ref as? TelegramReference.PrivateInternal)?.messageId
        val targetTopicId = when (importScope) {
            TelegramImportScope.SINGLE_TOPIC -> {
                selectedTopics.firstOrNull()?.forumTopicId
                    ?: inspection?.targetTopicId
                    ?: ((ref as? TelegramReference.PublicChannel)?.topicId
                        ?: (ref as? TelegramReference.PrivateInternal)?.topicId)?.toInt()
            }
            else -> null
        }

        val topicIds = when (importScope) {
            TelegramImportScope.SINGLE_TOPIC -> listOfNotNull(targetTopicId)
            TelegramImportScope.SELECTED_TOPICS -> selectedTopics.map { it.forumTopicId }.distinct()
            else -> emptyList()
        }

        // Key incorporates targetTopicId when SINGLE_TOPIC so adding two different topics from the
        // same forum produces isolated single-work entries without wiping each other out or duplicating!
        val sourceKey = if (importScope == TelegramImportScope.SINGLE_TOPIC && targetTopicId != null) {
            "${ref.channelKey()}_topic_$targetTopicId"
        } else {
            ref.channelKey()
        }

        return stateMutex.withLock {
            val existing = _channels.value
            val matched = existing.firstOrNull { ch ->
                ch.id == "tgch_${sourceKey.hashCode().toUInt()}" ||
                    (importScope != TelegramImportScope.SINGLE_TOPIC &&
                        ch.importScope != TelegramImportScope.SINGLE_TOPIC.name &&
                        parseTelegramReference(ch.link)?.channelKey() == ref.channelKey())
            }
            val effectiveTitle = when {
                importScope == TelegramImportScope.SINGLE_TOPIC && selectedTopics.firstOrNull()?.title?.isNotBlank() == true ->
                    selectedTopics.first().title
                importScope == TelegramImportScope.SINGLE_TOPIC && inspection?.targetTopicTitle?.isNotBlank() == true ->
                    inspection.targetTopicTitle
                inspection?.chatTitle?.isNotBlank() == true ->
                    inspection.chatTitle
                else -> ref.displayLabel()
            }
            val entry = if (matched != null) {
                matched.copy(
                    chatId = inspection?.chatId?.takeIf { it != 0L } ?: matched.chatId,
                    title = effectiveTitle,
                    organizeMode = organizeMode.name,
                    importScope = importScope.name,
                    isForum = inspection?.isForum ?: matched.isForum,
                    chatKind = inspection?.chatKind?.name ?: matched.chatKind,
                    targetMessageId = targetMsg ?: matched.targetMessageId,
                    targetTopicId = targetTopicId ?: matched.targetTopicId,
                    targetTopicTitle = inspection?.targetTopicTitle?.takeIf { it.isNotBlank() }
                        ?: selectedTopics.firstOrNull()?.title
                        ?: matched.targetTopicTitle,
                    selectedTopicIds = if (topicIds.isNotEmpty()) topicIds else matched.selectedTopicIds,
                    discoveredTopics = inspection?.topics?.takeIf { it.isNotEmpty() } ?: matched.discoveredTopics,
                )
            } else {
                TelegramChannelSource(
                    id = "tgch_${sourceKey.hashCode().toUInt()}",
                    link = ref.canonicalChannelUrl,
                    title = effectiveTitle,
                    username = (ref as? TelegramReference.PublicChannel)?.username.orEmpty(),
                    chatId = inspection?.chatId ?: (ref as? TelegramReference.PrivateInternal)?.tdChatId ?: 0L,
                    organizeMode = organizeMode.name,
                    importScope = importScope.name,
                    chatKind = inspection?.chatKind?.name ?: TelegramChatKind.UNKNOWN.name,
                    isForum = inspection?.isForum ?: (targetTopicId != null),
                    targetMessageId = targetMsg,
                    targetTopicId = targetTopicId,
                    targetTopicTitle = inspection?.targetTopicTitle?.takeIf { it.isNotBlank() }
                        ?: selectedTopics.firstOrNull()?.title.orEmpty(),
                    selectedTopicIds = topicIds,
                    discoveredTopics = inspection?.topics.orEmpty(),
                    status = if (_authState.value == TelegramUserAuthState.Ready) "ADDED" else "NEEDS_AUTH",
                )
            }
            val nextChannels = if (matched != null) {
                existing.map { if (it.id == matched.id) entry else it }
            } else {
                existing + entry
            }
            updateAndPublishLocked(nextChannels, _works.value)
            Result.success(entry)
        }
    }

    /**
     * Backward-compatible shortcut preserved for direct link adds and tests.
     */
    fun addChannelLink(rawLink: String): Result<TelegramChannelSource> {
        val ref = parseTelegramReference(rawLink)
            ?: return Result.failure(IllegalArgumentException("INVALID_LINK"))
        val existing = _channels.value
        val key = ref.channelKey()
        val matched = existing.firstOrNull { ch ->
            parseTelegramReference(ch.link)?.channelKey() == key ||
                ch.link.equals(ref.canonicalChannelUrl, ignoreCase = true)
        }
        val targetMsg = (ref as? TelegramReference.PublicChannel)?.messageId
            ?: (ref as? TelegramReference.PrivateInternal)?.messageId
        val targetTopicId = ((ref as? TelegramReference.PublicChannel)?.topicId
            ?: (ref as? TelegramReference.PrivateInternal)?.topicId)?.toInt()

        if (matched != null) {
            if (targetMsg != null && matched.targetMessageId != targetMsg) {
                val updated = matched.copy(targetMessageId = targetMsg, targetTopicId = targetTopicId ?: matched.targetTopicId)
                val newChannels = existing.map { if (it.id == matched.id) updated else it }
                val snapshot = buildSnapshot(newChannels, _works.value)
                publishStateLocked(newChannels, _works.value, snapshot)
                return Result.success(updated)
            }
            return Result.success(matched)
        }
        val initialScope = if (targetTopicId != null) {
            TelegramImportScope.SINGLE_TOPIC
        } else {
            when (defaultOrganizeMode()) {
                TelegramOrganizeMode.SINGLE_WORK -> TelegramImportScope.DEDICATED_SINGLE_WORK
                else -> TelegramImportScope.MULTI_WORK_AUTO
            }
        }
        val entry = TelegramChannelSource(
            id = "tgch_${key.hashCode().toUInt()}",
            link = ref.canonicalChannelUrl,
            title = ref.displayLabel(),
            username = (ref as? TelegramReference.PublicChannel)?.username.orEmpty(),
            chatId = (ref as? TelegramReference.PrivateInternal)?.tdChatId ?: 0L,
            organizeMode = defaultOrganizeMode().name,
            importScope = initialScope.name,
            targetMessageId = targetMsg,
            targetTopicId = targetTopicId,
            selectedTopicIds = listOfNotNull(targetTopicId),
            isForum = targetTopicId != null,
            status = if (_authState.value == TelegramUserAuthState.Ready) "ADDED" else "NEEDS_AUTH",
        )
        val newChannels = existing + entry
        val snapshot = buildSnapshot(newChannels, _works.value)
        publishStateLocked(newChannels, _works.value, snapshot)
        return Result.success(entry)
    }

    suspend fun addJoinedChat(accountChat: TelegramAccountChat): TelegramChannelSource {
        ensureCatalogLoaded()
        return stateMutex.withLock {
            val existing = _channels.value
            val matched = existing.firstOrNull {
                it.chatId == accountChat.chatId &&
                    accountChat.chatId != 0L &&
                    it.importScope != TelegramImportScope.SINGLE_TOPIC.name
            }
            if (matched != null) return@withLock matched
            val link = "https://t.me/c/${accountChat.chatId.toString().removePrefix("-100")}"
            val entry = TelegramChannelSource(
                id = "tgch_${accountChat.chatId}",
                link = link,
                title = accountChat.title.ifBlank { "Chat #${accountChat.chatId}" },
                chatId = accountChat.chatId,
                isForum = accountChat.isForum,
                chatKind = when {
                    accountChat.isForum -> TelegramChatKind.FORUM_GROUP.name
                    accountChat.isChannel -> TelegramChatKind.CHANNEL.name
                    else -> TelegramChatKind.SUPERGROUP.name
                },
                organizeMode = defaultOrganizeMode().name,
                importScope = if (accountChat.isForum) {
                    TelegramImportScope.FULL_GROUP_TOPICS.name
                } else {
                    TelegramImportScope.MULTI_WORK_AUTO.name
                },
                status = if (_authState.value == TelegramUserAuthState.Ready) "ADDED" else "NEEDS_AUTH",
            )
            updateAndPublishLocked(existing + entry, _works.value)
            entry
        }
    }

    suspend fun listJoinedChannels(limit: Int = 100): Result<List<TelegramAccountChat>> = withContext(Dispatchers.IO) {
        if (!ensureReadyIfSessionExists()) {
            return@withContext Result.failure(IllegalStateException("NEEDS_AUTH"))
        }
        val safeLimit = limit.coerceIn(10, 200)
        runCatching { sendTdObject(TdApi.LoadChats(TdApi.ChatListMain(), safeLimit)) }
        runCatching { sendTdObject(TdApi.LoadChats(TdApi.ChatListArchive(), safeLimit)) }
        val chatsRes = sendTdObject(TdApi.GetChats(TdApi.ChatListMain(), safeLimit))
        if (chatsRes is TdApi.Error) {
            return@withContext Result.failure(IllegalStateException(classifyTdError(chatsRes.code, chatsRes.message)))
        }
        val archiveRes = sendTdObject(TdApi.GetChats(TdApi.ChatListArchive(), safeLimit)) as? TdApi.Chats
        val mainIds = (chatsRes as? TdApi.Chats)?.chatIds?.toList().orEmpty()
        val archiveIds = archiveRes?.chatIds?.toList().orEmpty()
        val allChatIds = (mainIds + archiveIds).distinct()
        if (allChatIds.isEmpty()) return@withContext Result.success(emptyList())
        val items = mutableListOf<TelegramAccountChat>()
        for (chatId in allChatIds) {
            val chat = sendTdObject(TdApi.GetChat(chatId)) as? TdApi.Chat ?: continue
            var isForum = false
            var isChannel = false
            when (val t = chat.type) {
                is TdApi.ChatTypeSupergroup -> {
                    isChannel = t.isChannel
                    if (!t.isChannel) {
                        val sg = sendTdObject(TdApi.GetSupergroup(t.supergroupId)) as? TdApi.Supergroup
                        isForum = sg?.isForum == true
                    }
                }
                is TdApi.ChatTypeBasicGroup -> Unit
                else -> continue
            }
            items.add(
                TelegramAccountChat(
                    chatId = chat.id,
                    title = chat.title.orEmpty().ifBlank { "Chat ${chat.id}" },
                    isChannel = isChannel,
                    isForum = isForum,
                ),
            )
        }
        Result.success(items.sortedWith(compareByDescending<TelegramAccountChat> { it.isForum }.thenByDescending { it.isChannel }.thenBy { it.title }))
    }

    fun removeChannel(id: String) {
        scope.launch {
            ensureCatalogLoaded()
            stateMutex.withLock {
                val remainingChannels = _channels.value.filterNot { it.id == id }
                val removedWorks = _works.value.filter { it.channelId == id }
                removedWorks.forEach { w ->
                    w.customCoverPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
                    w.customBannerPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
                }
                updateAndPublishLocked(remainingChannels, _works.value.filterNot { it.channelId == id })
            }
        }
    }

    fun setChannelOrganizeMode(channelId: String, mode: TelegramOrganizeMode) {
        scope.launch {
            ensureCatalogLoaded()
            stateMutex.withLock {
                val newScope = when (mode) {
                    TelegramOrganizeMode.SINGLE_WORK -> TelegramImportScope.DEDICATED_SINGLE_WORK.name
                    TelegramOrganizeMode.MULTI_WORK -> TelegramImportScope.MULTI_WORK_AUTO.name
                    TelegramOrganizeMode.AUTO -> null
                }
                val updatedChannels = _channels.value.map { ch ->
                    if (ch.id == channelId) {
                        ch.copy(
                            organizeMode = mode.name,
                            importScope = newScope ?: ch.importScope,
                        )
                    } else {
                        ch
                    }
                }
                val ch = updatedChannels.firstOrNull { it.id == channelId } ?: return@withLock
                val updatedWorks = withContext(Dispatchers.Default) {
                    reconcileChannelWorks(ch, _works.value)
                }
                updateAndPublishLocked(updatedChannels, updatedWorks)
            }
        }
    }

    suspend fun updateChannelTopicSelection(
        channelId: String,
        importScope: TelegramImportScope,
        selectedTopicIds: List<Int>,
    ) {
        ensureCatalogLoaded()
        stateMutex.withLock {
            val updatedChannels = _channels.value.map { ch ->
                if (ch.id == channelId) {
                    ch.copy(
                        importScope = importScope.name,
                        selectedTopicIds = selectedTopicIds.distinct(),
                    )
                } else {
                    ch
                }
            }
            val ch = updatedChannels.firstOrNull { it.id == channelId } ?: return@withLock
            val updatedWorks = withContext(Dispatchers.Default) {
                reconcileChannelWorks(ch, _works.value)
            }
            updateAndPublishLocked(updatedChannels, updatedWorks)
        }
    }

    fun cancelActiveSync() {
        activeSyncJob?.cancel()
        activeSyncJob = null
        _syncProgress.value = null
    }

    /**
     * Syncs a single channel incrementally, respecting forum topic scoping ([SINGLE_TOPIC],
     * [SELECTED_TOPICS], [FULL_GROUP_TOPICS]) and never blocking the Main Thread.
     */
    suspend fun syncChannelWithCount(id: String): Pair<TelegramChannelSource?, Int> = withContext(Dispatchers.IO) {
        ensureCatalogLoaded()
        syncSemaphore.withPermit {
            val current = _channels.value.firstOrNull { it.id == id } ?: return@withPermit null to 0
            if (!ensureReadyIfSessionExists()) {
                val updated = current.copy(status = "NEEDS_AUTH", errorDetail = "")
                updateChannelAndReconcile(updated)
                return@withPermit updated to 0
            }

            val tStart = System.currentTimeMillis()
            _syncProgress.value = TelegramSyncProgress(
                channelId = current.id,
                channelTitle = current.title,
                stageLabel = "Resolvendo chat e tópicos...",
            )

            try {
                val resolution = resolveChat(current)
                val tResolveMs = System.currentTimeMillis() - tStart
                if (resolution.chatId == 0L) {
                    val updated = current.copy(
                        status = resolution.errorStatus,
                        errorDetail = resolution.errorDetail,
                    )
                    updateChannelAndReconcile(updated)
                    return@withPermit updated to 0
                }

                val tTopicsStart = System.currentTimeMillis()
                val discoveredTopics = if (resolution.isForum) {
                    fetchForumTopics(resolution.chatId)
                } else {
                    current.discoveredTopics
                }
                val tTopicMs = System.currentTimeMillis() - tTopicsStart

                val effectiveScope = inferEffectiveImportScope(current, resolution)
                val resolvedTopicId = resolution.topicId ?: current.targetTopicId
                val topicTitleMap = discoveredTopics.associate { it.forumTopicId to it.title }
                val existingByMsgId = current.docs.associateBy { it.messageId }

                val resolvedTitle = when {
                    effectiveScope == TelegramImportScope.SINGLE_TOPIC && resolvedTopicId != null ->
                        topicTitleMap[resolvedTopicId]?.takeIf { it.isNotBlank() }
                            ?: current.targetTopicTitle.takeIf { it.isNotBlank() }
                            ?: resolution.chatTitle
                    else -> resolution.chatTitle
                        .takeIf { it.isNotBlank() && it.toLongOrNull() == null }
                        ?: current.title
                }

                // Phase 1 (< 2s): publish all discovered work topics to catalog immediately before per-topic hydration.
                val phase1Channel = current.copy(
                    chatId = resolution.chatId,
                    title = resolvedTitle,
                    chatKind = resolution.chatKind.name,
                    isForum = resolution.isForum,
                    importScope = effectiveScope.name,
                    targetTopicId = resolvedTopicId,
                    targetTopicTitle = resolvedTopicId?.let { topicTitleMap[it] }.orEmpty().ifBlank { current.targetTopicTitle },
                    selectedTopicIds = if (effectiveScope == TelegramImportScope.SINGLE_TOPIC && resolvedTopicId != null) {
                        listOf(resolvedTopicId)
                    } else {
                        current.selectedTopicIds
                    },
                    discoveredTopics = discoveredTopics,
                    status = "READY",
                    errorDetail = "",
                    lastSyncAt = System.currentTimeMillis(),
                )
                if (resolution.isForum && discoveredTopics.isNotEmpty()) {
                    updateChannelAndReconcile(
                        updated = phase1Channel,
                        linkResolveMs = tResolveMs,
                        topicFetchMs = tTopicMs,
                        indexStartMs = System.currentTimeMillis(),
                    )
                }

                val topicMetadataMap = ConcurrentHashMap<Int, ExtractedTopicMetadata>()
                val topicCoverPaths = ConcurrentHashMap<Int, String>()
                val existingCoverByTopic = _works.value
                    .filter { it.channelId == current.id && it.topicId != null && it.customCoverPath.isNotBlank() }
                    .associate { it.topicId!! to it.customCoverPath }
                val fetchedDocs = mutableListOf<TelegramChannelDoc>()

                if (resolution.isForum && effectiveScope in setOf(
                        TelegramImportScope.SINGLE_TOPIC,
                        TelegramImportScope.SELECTED_TOPICS,
                        TelegramImportScope.FULL_GROUP_TOPICS,
                    )
                ) {
                    val targetTopics: List<Int> = when (effectiveScope) {
                        TelegramImportScope.SINGLE_TOPIC -> listOfNotNull(resolvedTopicId ?: current.selectedTopicIds.firstOrNull())
                        TelegramImportScope.SELECTED_TOPICS -> current.selectedTopicIds
                        TelegramImportScope.FULL_GROUP_TOPICS -> discoveredTopics
                            .filterNot { it.isGeneral || it.isMenuOrAdmin || TelegramDocumentClassifier.isAdminOrMenuTopicName(it.title) }
                            .map { it.forumTopicId }
                        else -> emptyList()
                    }

                    if (targetTopics.size > 3) {
                        // Phase 2 (Forum groups): menu cover backfill + bounded parallel (6) opening-post hydration.
                        val menuTopics = discoveredTopics.filter { it.isMenuOrAdmin && !it.isGeneral }
                        val menuCoverMap = if (menuTopics.isNotEmpty()) {
                            fetchMenuTopicCoverMap(resolution.chatId, menuTopics.map { it.forumTopicId })
                        } else {
                            emptyMap()
                        }
                        val hydrateLimiter = Semaphore(6)
                        val processedCounter = AtomicInteger(0)
                        val flushMutex = Mutex()
                        val docsLock = Mutex()
                        val totalCount = targetTopics.size

                        coroutineScope {
                            targetTopics.map { topicId ->
                                async(Dispatchers.IO) {
                                    hydrateLimiter.withPermit {
                                        val topicName = topicTitleMap[topicId]
                                            ?: current.targetTopicTitle.takeIf { topicId == resolvedTopicId }
                                            ?: ""
                                        val (openingDocs, presentation) = fetchForumTopicOpeningPresentation(
                                            chatId = resolution.chatId,
                                            topicId = topicId,
                                            topicTitle = topicName,
                                            existingByMsgId = existingByMsgId,
                                        )
                                        val menuHint = menuCoverMap[topicId]
                                        val resolvedMeta = if (
                                            presentation.metadata.title.isBlank() && !menuHint?.second.isNullOrBlank()
                                        ) {
                                            presentation.metadata.copy(title = menuHint!!.second)
                                        } else {
                                            presentation.metadata
                                        }
                                        topicMetadataMap[topicId] = resolvedMeta

                                        val existingCover = existingCoverByTopic[topicId]
                                            ?.takeIf { File(it).exists() }
                                        val coverFileId = presentation.coverPhotoFileId ?: menuHint?.first
                                        if (existingCover == null && coverFileId != null) {
                                            val coverPath = downloadLightweightCover(
                                                workKey = "${current.id}_topic_$topicId",
                                                fileId = coverFileId,
                                            )
                                            if (!coverPath.isNullOrBlank()) {
                                                topicCoverPaths[topicId] = coverPath
                                            }
                                        }

                                        if (openingDocs.isNotEmpty()) {
                                            docsLock.withLock { fetchedDocs.addAll(openingDocs) }
                                        }

                                        val doneCount = processedCounter.incrementAndGet()
                                        _syncProgress.value = TelegramSyncProgress(
                                            channelId = current.id,
                                            channelTitle = current.title,
                                            stageLabel = topicName.ifBlank { "Tópico #$topicId" },
                                            processedTopics = doneCount,
                                            totalTopics = totalCount,
                                            docsFound = fetchedDocs.size,
                                        )
                                        if (doneCount % 12 == 0) {
                                            flushMutex.withLock {
                                                val snapshotDocs = docsLock.withLock {
                                                    (fetchedDocs + current.docs).distinctBy { it.messageId }.sortedBy { it.messageId }
                                                }
                                                updateChannelAndReconcile(
                                                    updated = phase1Channel.copy(docs = snapshotDocs),
                                                    topicMetadataMap = topicMetadataMap.toMap(),
                                                    topicCoverPaths = topicCoverPaths.toMap(),
                                                    linkResolveMs = tResolveMs,
                                                    topicFetchMs = System.currentTimeMillis() - tTopicsStart,
                                                    indexStartMs = System.currentTimeMillis(),
                                                )
                                            }
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    } else {
                        val limiter = Semaphore(3)
                        val processedCounter = AtomicInteger(0)
                        val docsLock = Mutex()
                        coroutineScope {
                            targetTopics.map { topicId ->
                                async(Dispatchers.IO) {
                                    limiter.withPermit {
                                        val topicName = topicTitleMap[topicId]
                                            ?: current.targetTopicTitle.takeIf { topicId == resolvedTopicId }
                                            ?: (sendTdObject(TdApi.GetForumTopic(resolution.chatId, topicId)) as? TdApi.ForumTopic)?.info?.name.orEmpty()
                                        val (docs, presentation) = fetchForumTopicDocumentsAndPresentation(
                                            chatId = resolution.chatId,
                                            topicId = topicId,
                                            topicTitle = topicName,
                                            existingByMsgId = existingByMsgId,
                                        )
                                        docsLock.withLock { fetchedDocs.addAll(docs) }
                                        topicMetadataMap[topicId] = presentation.metadata

                                        val existingCover = existingCoverByTopic[topicId]
                                            ?.takeIf { File(it).exists() }
                                        val coverFileId = presentation.coverPhotoFileId
                                        if (existingCover == null && coverFileId != null) {
                                            val coverPath = downloadLightweightCover(
                                                workKey = "${current.id}_topic_$topicId",
                                                fileId = coverFileId,
                                            )
                                            if (!coverPath.isNullOrBlank()) {
                                                topicCoverPaths[topicId] = coverPath
                                            }
                                        }
                                        val doneCount = processedCounter.incrementAndGet()
                                        _syncProgress.value = TelegramSyncProgress(
                                            channelId = current.id,
                                            channelTitle = current.title,
                                            stageLabel = topicName.ifBlank { "Tópico #$topicId" },
                                            processedTopics = doneCount,
                                            totalTopics = targetTopics.size,
                                            docsFound = fetchedDocs.size,
                                        )
                                        lastTopicSyncAt["${current.id}_$topicId"] = System.currentTimeMillis()
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                } else {
                    _syncProgress.value = TelegramSyncProgress(
                        channelId = current.id,
                        channelTitle = current.title,
                        stageLabel = current.title,
                        docsFound = 0,
                    )
                    val channelDocs = fetchChannelDocuments(
                        chatId = resolution.chatId,
                        existingByMsgId = existingByMsgId,
                    )
                    fetchedDocs.addAll(channelDocs)
                }

                val tIndexStart = System.currentTimeMillis()
                val newDocsCount = fetchedDocs.count { !existingByMsgId.containsKey(it.messageId) }
                val mergedDocs = (fetchedDocs + current.docs)
                    .distinctBy { it.messageId }
                    .sortedBy { it.messageId }

                val updated = phase1Channel.copy(
                    syncCursorMsgId = mergedDocs.maxOfOrNull { it.messageId } ?: current.syncCursorMsgId,
                    status = "READY",
                    errorDetail = "",
                    lastSyncAt = System.currentTimeMillis(),
                    docs = mergedDocs,
                )

                updateChannelAndReconcile(
                    updated = updated,
                    topicMetadataMap = topicMetadataMap.toMap(),
                    topicCoverPaths = topicCoverPaths.toMap(),
                    linkResolveMs = tResolveMs,
                    topicFetchMs = System.currentTimeMillis() - tTopicsStart,
                    indexStartMs = tIndexStart,
                )
                updated to newDocsCount
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _syncProgress.value = null
            }
        }
    }

    suspend fun syncChannel(id: String): TelegramChannelSource? = syncChannelWithCount(id).first

    suspend fun syncAllChannels(): Int = withContext(Dispatchers.IO) {
        ensureCatalogLoaded()
        var totalNew = 0
        for (ch in _channels.value) {
            val (_, delta) = syncChannelWithCount(ch.id)
            totalNew += delta
        }
        totalNew
    }

    fun shouldRefreshWorkTopic(workId: String, ttlMs: Long = 3_000L): Boolean {
        val work = _works.value.firstOrNull { it.id == workId } ?: return false
        val key = "${work.channelId}_${work.topicId ?: -1}"
        val lastAt = lastTopicSyncAt[key] ?: 0L
        return System.currentTimeMillis() - lastAt > ttlMs
    }

    private val activeTopicSyncLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /**
     * Phase 3: On-demand incremental chapter & metadata sync for a single forum topic (~0.3-1.5s),
     * avoiding full-channel rescan of 100+ topics when the user opens or refreshes one series.
     * Supports non-forum channels via fast tail-history incremental fetch.
     */
    suspend fun syncSingleTopicForWork(
        workId: String,
        forceRefresh: Boolean = false,
    ): Pair<TelegramWorkEntry?, Int> = withContext(Dispatchers.IO) {
        ensureCatalogLoaded()
        val work = _works.value.firstOrNull { it.id == workId } ?: return@withContext null to 0
        val current = _channels.value.firstOrNull { it.id == work.channelId } ?: return@withContext work to 0
        if (!ensureReadyIfSessionExists()) {
            return@withContext work to 0
        }
        val topicId = work.topicId
        val lockKey = "${current.id}_${topicId ?: -1}"
        val topicMutex = activeTopicSyncLocks.getOrPut(lockKey) { Mutex() }
        topicMutex.withLock {
            if (!forceRefresh) {
                val lastAt = lastTopicSyncAt[lockKey] ?: 0L
                if (System.currentTimeMillis() - lastAt < 3_000L) {
                    return@withLock _works.value.firstOrNull { it.id == workId } to 0
                }
            }
            val resolution = resolveChat(current)
            if (resolution.chatId == 0L) return@withLock work to 0

            val existingByMsgId = current.docs.associateBy { it.messageId }
            if (topicId == null) {
                // Fast incremental tail-history fetch for non-forum channels
                val tailDocs = mutableListOf<TelegramChannelDoc>()
                val dummySnippets = mutableListOf<String>()
                var fromMsgId = 0L
                outer@ for (pageIdx in 0 until 4) {
                    val res = sendTdObject(TdApi.GetChatHistory(resolution.chatId, fromMsgId, 0, 100, false))
                    val history = res as? TdApi.Messages ?: break
                    val msgs = history.messages ?: break
                    if (msgs.isEmpty()) break
                    var newInPage = 0
                    for (msg in msgs) {
                        fromMsgId = msg.id
                        if (existingByMsgId.containsKey(msg.id)) continue
                        val (_, isNew) = extractMessagePresentationAndDoc(
                            msg = msg,
                            topicId = 0,
                            topicTitle = "",
                            existingByMsgId = existingByMsgId,
                            textSnippets = dummySnippets,
                            currentCoverFileId = null,
                            collectedDocs = tailDocs,
                        )
                        if (isNew) newInPage++
                    }
                    if (newInPage == 0 && existingByMsgId.isNotEmpty()) break@outer
                }
                lastTopicSyncAt[lockKey] = System.currentTimeMillis()
                if (tailDocs.isEmpty()) return@withLock _works.value.firstOrNull { it.id == workId } to 0
                val latestChannel = _channels.value.firstOrNull { it.id == work.channelId } ?: current
                val mergedDocs = (tailDocs + latestChannel.docs)
                    .distinctBy { it.messageId }
                    .sortedBy { it.messageId }
                updateChannelAndReconcile(
                    updated = latestChannel.copy(
                        chatId = resolution.chatId,
                        status = "READY",
                        docs = mergedDocs,
                        syncCursorMsgId = mergedDocs.maxOfOrNull { it.messageId } ?: latestChannel.syncCursorMsgId,
                    ),
                )
                return@withLock _works.value.firstOrNull { it.id == workId } to tailDocs.size
            }

            val (docs, presentation) = fetchForumTopicDocumentsAndPresentation(
                chatId = resolution.chatId,
                topicId = topicId,
                topicTitle = work.title,
                existingByMsgId = existingByMsgId,
            )
            val newDocsCount = docs.count { !existingByMsgId.containsKey(it.messageId) }
            val coverPaths = mutableMapOf<Int, String>()
            val coverNeedsDownload = work.customCoverPath.isBlank() || !File(work.customCoverPath).exists()
            val coverFileId = presentation.coverPhotoFileId
            if (coverNeedsDownload && coverFileId != null) {
                val coverPath = downloadLightweightCover("${current.id}_topic_$topicId", coverFileId)
                if (!coverPath.isNullOrBlank()) {
                    coverPaths[topicId] = coverPath
                }
            }
            val latestChannel = _channels.value.firstOrNull { it.id == work.channelId } ?: current
            val mergedDocs = (docs + latestChannel.docs)
                .distinctBy { it.messageId }
                .sortedBy { it.messageId }
            val updatedChannel = latestChannel.copy(
                chatId = resolution.chatId,
                status = "READY",
                docs = mergedDocs,
                syncCursorMsgId = mergedDocs.maxOfOrNull { it.messageId } ?: latestChannel.syncCursorMsgId,
            )
            updateChannelAndReconcile(
                updated = updatedChannel,
                topicMetadataMap = mapOf(topicId to presentation.metadata),
                topicCoverPaths = coverPaths,
            )
            lastTopicSyncAt[lockKey] = System.currentTimeMillis()
            _works.value.firstOrNull { it.id == workId } to newDocsCount
        }
    }

    suspend fun syncWorkChannelIncremental(
        workId: String,
        forceRefresh: Boolean = false,
    ): Pair<TelegramWorkEntry?, Int> {
        return syncSingleTopicForWork(workId, forceRefresh = forceRefresh)
    }

    private fun inferEffectiveImportScope(
        current: TelegramChannelSource,
        resolution: ChatResolution,
    ): TelegramImportScope {
        val declared = runCatching { TelegramImportScope.valueOf(current.importScope) }.getOrNull()
        if (resolution.isForum) {
            return when (declared) {
                TelegramImportScope.SINGLE_TOPIC,
                TelegramImportScope.SELECTED_TOPICS,
                TelegramImportScope.FULL_GROUP_TOPICS,
                TelegramImportScope.MANUAL,
                -> declared
                else -> resolveDefaultForumScope(resolution.topicId != null || current.targetTopicId != null)
            }
        }
        return declared ?: when (parseOrganizeMode(current.organizeMode)) {
            TelegramOrganizeMode.SINGLE_WORK -> TelegramImportScope.DEDICATED_SINGLE_WORK
            else -> TelegramImportScope.MULTI_WORK_AUTO
        }
    }

    private data class ChatResolution(
        val chatId: Long = 0L,
        val chatTitle: String = "",
        val chatKind: TelegramChatKind = TelegramChatKind.UNKNOWN,
        val isForum: Boolean = false,
        val topicId: Int? = null,
        val resolvedMessageId: Long? = null,
        val errorStatus: String = "UNAVAILABLE",
        val errorDetail: String = "",
    )

    private suspend fun resolveChat(
        channel: TelegramChannelSource,
        overrideRef: TelegramReference? = null,
    ): ChatResolution {
        val ref = overrideRef ?: parseTelegramReference(channel.link)
        val targetMsg = channel.targetMessageId
            ?: (ref as? TelegramReference.PublicChannel)?.messageId
            ?: (ref as? TelegramReference.PrivateInternal)?.messageId

        // 1. If we already know the message link URL (with msg/topic ID), resolve message context first
        // so we capture MessageLinkInfo.topicId accurately!
        if (targetMsg != null && ref != null) {
            val msgUrl = when (ref) {
                is TelegramReference.PublicChannel -> "${ref.canonicalChannelUrl}/$targetMsg"
                is TelegramReference.PrivateInternal -> "${ref.canonicalChannelUrl}/$targetMsg"
                is TelegramReference.InviteLink -> null
            }
            if (msgUrl != null) {
                val linkInfo = sendTdObject(TdApi.GetMessageLinkInfo(msgUrl))
                if (linkInfo is TdApi.MessageLinkInfo && linkInfo.chatId != 0L) {
                    val chatObj = sendTdObject(TdApi.GetChat(linkInfo.chatId)) as? TdApi.Chat
                    val (kind, isForum) = inspectChatStructure(chatObj)
                    val topicId = extractTopicId(linkInfo.topicId) ?: extractTopicId(linkInfo.message?.topicId)
                    return ChatResolution(
                        chatId = linkInfo.chatId,
                        chatTitle = chatObj?.title.orEmpty().ifBlank { channel.title },
                        chatKind = kind,
                        isForum = isForum,
                        topicId = topicId,
                        resolvedMessageId = linkInfo.message?.id ?: targetMsg,
                    )
                }
            }
        }

        // 2. If chatId already verified, use resolveChatForCloud (handles uncached supergroups/archives)
        if (channel.chatId != 0L) {
            val chatRes = resolveChatForCloud(channel.chatId)
            val chatObj = chatRes.getOrNull()
            if (chatObj != null) {
                val (kind, isForum) = inspectChatStructure(chatObj)
                return ChatResolution(
                    chatId = chatObj.id,
                    chatTitle = chatObj.title.orEmpty(),
                    chatKind = kind,
                    isForum = isForum,
                    topicId = channel.targetTopicId,
                )
            }
        }

        return when (ref) {
            is TelegramReference.InviteLink -> {
                val info = sendTdObject(TdApi.CheckChatInviteLink(ref.canonicalChannelUrl))
                when (info) {
                    is TdApi.ChatInviteLinkInfo -> {
                        val chatId = if (info.chatId != 0L) {
                            info.chatId
                        } else {
                            when (val joined = sendTdObject(TdApi.JoinChatByInviteLink(ref.canonicalChannelUrl))) {
                                is TdApi.Chat -> joined.id
                                is TdApi.Error -> return ChatResolution(
                                    errorStatus = classifyTdError(joined.code, joined.message),
                                    errorDetail = joined.message,
                                )
                                else -> return ChatResolution(errorStatus = "ACCESS_DENIED")
                            }
                        }
                        val chatObj = sendTdObject(TdApi.GetChat(chatId)) as? TdApi.Chat
                        val (kind, isForum) = inspectChatStructure(chatObj)
                        ChatResolution(
                            chatId = chatId,
                            chatTitle = chatObj?.title.orEmpty().ifBlank { info.title.orEmpty() },
                            chatKind = kind,
                            isForum = isForum,
                        )
                    }
                    is TdApi.Error -> ChatResolution(
                        errorStatus = classifyTdError(info.code, info.message),
                        errorDetail = info.message,
                    )
                    else -> ChatResolution(errorStatus = "UNAVAILABLE")
                }
            }
            is TelegramReference.PrivateInternal -> {
                val resolved = resolveChatForCloud(ref.tdChatId)
                val chatObj = resolved.getOrNull()
                if (chatObj != null) {
                    val (kind, isForum) = inspectChatStructure(chatObj)
                    ChatResolution(
                        chatId = chatObj.id,
                        chatTitle = chatObj.title.orEmpty(),
                        chatKind = kind,
                        isForum = isForum,
                        topicId = ref.topicId?.toInt() ?: channel.targetTopicId,
                    )
                } else {
                    val errMsg = resolved.exceptionOrNull()?.message.orEmpty()
                    val code = errMsg.split(':').getOrNull(1)?.toIntOrNull() ?: 404
                    ChatResolution(
                        errorStatus = classifyTdError(code, errMsg),
                        errorDetail = errMsg,
                    )
                }
            }
            is TelegramReference.PublicChannel -> {
                when (val chatObj = sendTdObject(TdApi.SearchPublicChat(ref.username))) {
                    is TdApi.Chat -> {
                        val (kind, isForum) = inspectChatStructure(chatObj)
                        ChatResolution(
                            chatId = chatObj.id,
                            chatTitle = chatObj.title.orEmpty(),
                            chatKind = kind,
                            isForum = isForum,
                            topicId = ref.topicId?.toInt() ?: channel.targetTopicId,
                        )
                    }
                    is TdApi.Error -> ChatResolution(
                        errorStatus = classifyTdError(chatObj.code, chatObj.message),
                        errorDetail = chatObj.message,
                    )
                    else -> ChatResolution(errorStatus = "NOT_FOUND")
                }
            }
            null -> ChatResolution(errorStatus = "INVALID_LINK")
        }
    }

    private suspend fun inspectChatStructure(chat: TdApi.Chat?): Pair<TelegramChatKind, Boolean> {
        if (chat == null) return TelegramChatKind.UNKNOWN to false
        return when (val t = chat.type) {
            is TdApi.ChatTypeBasicGroup -> TelegramChatKind.BASIC_GROUP to false
            is TdApi.ChatTypeSupergroup -> {
                if (t.isChannel) {
                    TelegramChatKind.CHANNEL to false
                } else {
                    val sg = sendTdObject(TdApi.GetSupergroup(t.supergroupId)) as? TdApi.Supergroup
                    val isForum = sg?.isForum == true
                    val kind = if (isForum) TelegramChatKind.FORUM_GROUP else TelegramChatKind.SUPERGROUP
                    kind to isForum
                }
            }
            else -> TelegramChatKind.UNKNOWN to false
        }
    }

    private fun extractTopicId(topic: TdApi.MessageTopic?): Int? {
        return when (topic) {
            is TdApi.MessageTopicForum -> topic.forumTopicId
            is TdApi.MessageTopicThread -> topic.messageThreadId.toInt()
            else -> null
        }
    }

    private suspend fun fetchForumTopics(chatId: Long): List<TelegramForumTopicSummary> =
        fetchForumTopicsResult(chatId).getOrDefault(emptyList())

    private suspend fun fetchForumTopicsResult(chatId: Long): Result<List<TelegramForumTopicSummary>> {
        val topics = mutableListOf<TelegramForumTopicSummary>()
        var offsetDate = 0
        var offsetMsgId = 0L
        var offsetTopicId = 0
        var page = 0
        while (page < MAX_FORUM_TOPIC_PAGES) {
            page++
            val res = sendTdObject(TdApi.GetForumTopics(chatId, "", offsetDate, offsetMsgId, offsetTopicId, 100))
            when (res) {
                is TdApi.ForumTopics -> {
                    val list = res.topics ?: break
                    if (list.isEmpty()) break
                    for (ft in list) {
                        val info = ft.info ?: continue
                        val title = info.name.orEmpty().ifBlank {
                            if (info.isGeneral) "General" else "Tópico #${info.forumTopicId}"
                        }
                        topics.add(
                            TelegramForumTopicSummary(
                                forumTopicId = info.forumTopicId,
                                title = title,
                                isGeneral = info.isGeneral,
                                isClosed = info.isClosed,
                                isHidden = info.isHidden,
                                isMenuOrAdmin = info.isGeneral || TelegramDocumentClassifier.isAdminOrMenuTopicName(title),
                            ),
                        )
                    }
                    val noMore = shouldStopForumTopicPagination(
                        pageCount = list.size,
                        nextOffsetDate = res.nextOffsetDate,
                        nextOffsetMsgId = res.nextOffsetMessageId,
                        nextOffsetTopicId = res.nextOffsetForumTopicId,
                        prevOffsetDate = offsetDate,
                        prevOffsetMsgId = offsetMsgId,
                        prevOffsetTopicId = offsetTopicId,
                    )
                    if (noMore) break
                    offsetDate = res.nextOffsetDate
                    offsetMsgId = res.nextOffsetMessageId
                    offsetTopicId = res.nextOffsetForumTopicId
                }
                is TdApi.Error -> {
                    return if (topics.isNotEmpty()) {
                        Result.success(topics.distinctBy { it.forumTopicId })
                    } else {
                        Result.failure(IllegalStateException("TDLIB_${res.code}:${res.message}"))
                    }
                }
                else -> {
                    return if (topics.isNotEmpty()) {
                        Result.success(topics.distinctBy { it.forumTopicId })
                    } else {
                        Result.failure(IllegalStateException("TDLIB_UNEXPECTED_RESPONSE"))
                    }
                }
            }
        }
        return Result.success(topics.distinctBy { it.forumTopicId })
    }

    private fun extractPreferredPhotoFileId(content: TdApi.MessagePhoto): Int? {
        val sizes = content.photo?.sizes ?: return null
        return sizes.firstOrNull { it.type == "x" }?.photo?.id
            ?: sizes.firstOrNull { it.type == "m" }?.photo?.id
            ?: sizes.lastOrNull()?.photo?.id
    }

    private fun extractMessagePresentationAndDoc(
        msg: TdApi.Message,
        topicId: Int,
        topicTitle: String,
        existingByMsgId: Map<Long, TelegramChannelDoc>,
        textSnippets: MutableList<String>,
        currentCoverFileId: Int?,
        collectedDocs: MutableList<TelegramChannelDoc>,
    ): Pair<Int?, Boolean> {
        var coverPhotoFileId = currentCoverFileId
        var isNewDoc = false
        when (val content = msg.content) {
            is TdApi.MessageDocument -> {
                val doc = content.document
                val name = doc.fileName.orEmpty()
                val mime = doc.mimeType.orEmpty()
                if (TelegramDocumentClassifier.isSupportedDocument(name, mime)) {
                    val prev = existingByMsgId[msg.id]
                    if (prev == null) isNewDoc = true
                    val captionText = content.caption?.text.orEmpty()
                    if (captionText.isNotBlank() && captionText.length >= 20) {
                        textSnippets.add(captionText)
                    }
                    val parsed = TelegramDocumentClassifier.extractDocInfo(
                        fileName = name.ifBlank { "document_${msg.id}" },
                        caption = captionText,
                        topicName = topicTitle,
                    )
                    collectedDocs.add(
                        TelegramChannelDoc(
                            messageId = msg.id,
                            fileId = doc.document.id,
                            fileName = name.ifBlank { "document_${msg.id}" },
                            mimeType = mime,
                            sizeBytes = doc.document.size,
                            caption = captionText,
                            dateEpochMillis = if (msg.date > 0) msg.date.toLong() * 1000L else (prev?.dateEpochMillis ?: 0L),
                            localPath = prev?.localPath,
                            assignedWorkId = prev?.assignedWorkId,
                            customTitle = prev?.customTitle,
                            customChapterNumber = prev?.customChapterNumber,
                            excluded = prev?.excluded ?: false,
                            topicId = topicId,
                            topicTitle = topicTitle,
                            isRange = parsed.isRange,
                            chapterEnd = parsed.chapterEnd,
                            isAmbiguousSeries = false,
                            formatExt = parsed.formatExt,
                            languageHint = parsed.languageHint,
                            internalSubChapters = prev?.internalSubChapters.orEmpty(),
                        ),
                    )
                }
            }
            is TdApi.MessagePhoto -> {
                val cap = content.caption?.text.orEmpty()
                if (cap.isNotBlank()) textSnippets.add(cap)
                val hasMetaCaption = cap.contains("sinopse", true) ||
                    cap.contains("gênero", true) ||
                    cap.contains("genero", true) ||
                    cap.contains("capítulo", true) ||
                    cap.contains("título", true) ||
                    cap.contains("manhwa", true) ||
                    cap.contains("manga", true) ||
                    cap.contains("novel", true) ||
                    msg.isPinned ||
                    textSnippets.size <= 4
                if (coverPhotoFileId == null && hasMetaCaption) {
                    coverPhotoFileId = extractPreferredPhotoFileId(content)
                }
            }
            is TdApi.MessageText -> {
                val txt = content.text?.text.orEmpty()
                if (txt.isNotBlank()) textSnippets.add(txt)
            }
            else -> Unit
        }
        return coverPhotoFileId to isNewDoc
    }

    /**
     * Scans Menu/Catalog topics once per sync (limit 100 messages per Menu topic) to build
     * a quick `(topicId -> Pair(photoFileId, cleanTitle))` backfill map.
     */
    private suspend fun fetchMenuTopicCoverMap(
        chatId: Long,
        menuTopicIds: List<Int>,
    ): Map<Int, Pair<Int?, String>> {
        val result = ConcurrentHashMap<Int, Pair<Int?, String>>()
        val limiter = Semaphore(4)
        coroutineScope {
            menuTopicIds.map { menuId ->
                async(Dispatchers.IO) {
                    limiter.withPermit {
                        val res = sendTdObject(TdApi.GetForumTopicHistory(chatId, menuId, 0L, 0, 100)) as? TdApi.Messages
                        val msgs = res?.messages ?: return@withPermit
                        for (msg in msgs) {
                            val photo = msg.content as? TdApi.MessagePhoto ?: continue
                            val caption = photo.caption?.text.orEmpty()
                            val parsed = TelegramDocumentClassifier.parseMenuCoverLink(caption) ?: continue
                            val photoId = extractPreferredPhotoFileId(photo)
                            result.putIfAbsent(parsed.first, photoId to parsed.second)
                        }
                    }
                }
            }.awaitAll()
        }
        return result
    }

    /**
     * Fast opening-presentation fetch (1-2 lightweight calls per topic): checks pinned messages and
     * oldest topic messages (`fromMessageId = 1L, offset = -14, limit = 15`), falling back to recent
     * messages only when opening calls return neither metadata nor cover.
     */
    private suspend fun fetchForumTopicOpeningPresentation(
        chatId: Long,
        topicId: Int,
        topicTitle: String,
        existingByMsgId: Map<Long, TelegramChannelDoc>,
    ): Pair<List<TelegramChannelDoc>, TopicPresentationBundle> {
        val collectedDocs = mutableListOf<TelegramChannelDoc>()
        val textSnippets = mutableListOf<String>()
        var coverPhotoFileId: Int? = null

        val pinnedRes = sendTdObject(
            TdApi.SearchChatMessages(
                chatId,
                TdApi.MessageTopicForum(topicId),
                "",
                null,
                0L,
                0,
                10,
                TdApi.SearchMessagesFilterPinned(),
            ),
        ) as? TdApi.FoundChatMessages
        pinnedRes?.messages?.forEach { msg ->
            val (nextCover, _) = extractMessagePresentationAndDoc(
                msg = msg,
                topicId = topicId,
                topicTitle = topicTitle,
                existingByMsgId = existingByMsgId,
                textSnippets = textSnippets,
                currentCoverFileId = coverPhotoFileId,
                collectedDocs = collectedDocs,
            )
            coverPhotoFileId = nextCover
        }

        val oldestRes = sendTdObject(TdApi.GetForumTopicHistory(chatId, topicId, 1L, -14, 15)) as? TdApi.Messages
        oldestRes?.messages?.sortedBy { it.id }?.forEach { msg ->
            val (nextCover, _) = extractMessagePresentationAndDoc(
                msg = msg,
                topicId = topicId,
                topicTitle = topicTitle,
                existingByMsgId = existingByMsgId,
                textSnippets = textSnippets,
                currentCoverFileId = coverPhotoFileId,
                collectedDocs = collectedDocs,
            )
            coverPhotoFileId = nextCover
        }

        if (textSnippets.isEmpty() && coverPhotoFileId == null) {
            val recentRes = sendTdObject(TdApi.GetForumTopicHistory(chatId, topicId, 0L, 0, 12)) as? TdApi.Messages
            recentRes?.messages?.sortedBy { it.id }?.forEach { msg ->
                val (nextCover, _) = extractMessagePresentationAndDoc(
                    msg = msg,
                    topicId = topicId,
                    topicTitle = topicTitle,
                    existingByMsgId = existingByMsgId,
                    textSnippets = textSnippets,
                    currentCoverFileId = coverPhotoFileId,
                    collectedDocs = collectedDocs,
                )
                coverPhotoFileId = nextCover
            }
        }

        val topicMeta = TelegramDocumentClassifier.parseTopicPresentation(
            messageTexts = textSnippets,
            fallbackTopicTitle = topicTitle,
        )
        return collectedDocs.distinctBy { it.messageId } to TopicPresentationBundle(topicMeta, coverPhotoFileId)
    }

    private suspend fun fetchForumTopicDocumentsAndPresentation(
        chatId: Long,
        topicId: Int,
        topicTitle: String,
        existingByMsgId: Map<Long, TelegramChannelDoc>,
    ): Pair<List<TelegramChannelDoc>, TopicPresentationBundle> {
        val collectedDocs = mutableListOf<TelegramChannelDoc>()
        val textSnippets = mutableListOf<String>()
        var coverPhotoFileId: Int? = null

        val pinnedRes = sendTdObject(
            TdApi.SearchChatMessages(
                chatId,
                TdApi.MessageTopicForum(topicId),
                "",
                null,
                0L,
                0,
                10,
                TdApi.SearchMessagesFilterPinned(),
            ),
        ) as? TdApi.FoundChatMessages
        pinnedRes?.messages?.forEach { msg ->
            val (nextCover, _) = extractMessagePresentationAndDoc(
                msg = msg,
                topicId = topicId,
                topicTitle = topicTitle,
                existingByMsgId = existingByMsgId,
                textSnippets = textSnippets,
                currentCoverFileId = coverPhotoFileId,
                collectedDocs = collectedDocs,
            )
            coverPhotoFileId = nextCover
        }

        val oldestRes = sendTdObject(TdApi.GetForumTopicHistory(chatId, topicId, 1L, -14, 15)) as? TdApi.Messages
        oldestRes?.messages?.sortedBy { it.id }?.forEach { msg ->
            val (nextCover, _) = extractMessagePresentationAndDoc(
                msg = msg,
                topicId = topicId,
                topicTitle = topicTitle,
                existingByMsgId = existingByMsgId,
                textSnippets = textSnippets,
                currentCoverFileId = coverPhotoFileId,
                collectedDocs = collectedDocs,
            )
            coverPhotoFileId = nextCover
        }

        var fromMsgId = 0L
        var consecutiveKnownPages = 0

        for (pageIdx in 0 until 12) {
            val res = sendTdObject(TdApi.GetForumTopicHistory(chatId, topicId, fromMsgId, 0, 100))
            if (res is TdApi.Error && res.code == 429) {
                delay(1500)
                continue
            }
            val history = res as? TdApi.Messages ?: break
            val msgs = history.messages ?: break
            if (msgs.isEmpty()) break

            var newDocsInPage = 0
            for (msg in msgs) {
                fromMsgId = msg.id
                val (nextCover, isNewDoc) = extractMessagePresentationAndDoc(
                    msg = msg,
                    topicId = topicId,
                    topicTitle = topicTitle,
                    existingByMsgId = existingByMsgId,
                    textSnippets = textSnippets,
                    currentCoverFileId = coverPhotoFileId,
                    collectedDocs = collectedDocs,
                )
                coverPhotoFileId = nextCover
                if (isNewDoc) newDocsInPage++
            }
            if (newDocsInPage == 0 && existingByMsgId.any { it.value.topicId == topicId }) {
                consecutiveKnownPages++
                if (consecutiveKnownPages >= 1 && pageIdx >= 0) break
            } else {
                consecutiveKnownPages = 0
            }
        }

        val topicMeta = TelegramDocumentClassifier.parseTopicPresentation(
            messageTexts = textSnippets,
            fallbackTopicTitle = topicTitle,
        )
        return collectedDocs.distinctBy { it.messageId } to TopicPresentationBundle(topicMeta, coverPhotoFileId)
    }

    private suspend fun fetchChannelDocuments(
        chatId: Long,
        existingByMsgId: Map<Long, TelegramChannelDoc>,
    ): List<TelegramChannelDoc> {
        val collected = mutableListOf<TelegramChannelDoc>()
        var fromMsgId = 0L
        var consecutiveKnownPages = 0
        repeat(15) { pageIndex ->
            val res = sendTdObject(TdApi.GetChatHistory(chatId, fromMsgId, 0, 50, false))
            if (res is TdApi.Error && res.code == 429) {
                delay(1500)
                return@repeat
            }
            val history = res as? TdApi.Messages ?: return@repeat
            val msgs = history.messages ?: return@repeat
            if (msgs.isEmpty()) return@repeat
            var newInPage = 0
            for (msg in msgs) {
                fromMsgId = msg.id
                val docContent = msg.content as? TdApi.MessageDocument ?: continue
                val doc = docContent.document
                val name = doc.fileName.orEmpty()
                val mime = doc.mimeType.orEmpty()
                if (!TelegramDocumentClassifier.isSupportedDocument(name, mime)) continue
                val prev = existingByMsgId[msg.id]
                if (prev == null) newInPage++
                val caption = docContent.caption?.text.orEmpty()
                val parsed = TelegramDocumentClassifier.extractDocInfo(
                    fileName = name.ifBlank { "document_${msg.id}" },
                    caption = caption,
                )
                collected.add(
                    TelegramChannelDoc(
                        messageId = msg.id,
                        fileId = doc.document.id,
                        fileName = name.ifBlank { "document_${msg.id}" },
                        mimeType = mime,
                        sizeBytes = doc.document.size,
                        caption = caption,
                        dateEpochMillis = if (msg.date > 0) msg.date.toLong() * 1000L else (prev?.dateEpochMillis ?: 0L),
                        localPath = prev?.localPath,
                        assignedWorkId = prev?.assignedWorkId,
                        customTitle = prev?.customTitle,
                        customChapterNumber = prev?.customChapterNumber,
                        excluded = prev?.excluded ?: false,
                        topicId = prev?.topicId,
                        topicTitle = prev?.topicTitle.orEmpty(),
                        isRange = parsed.isRange,
                        chapterEnd = parsed.chapterEnd,
                        isAmbiguousSeries = parsed.isAmbiguousSeries,
                        formatExt = parsed.formatExt,
                        languageHint = parsed.languageHint,
                        internalSubChapters = prev?.internalSubChapters.orEmpty(),
                    ),
                )
            }
            if (pageIndex >= 1 && newInPage == 0 && existingByMsgId.isNotEmpty()) {
                consecutiveKnownPages++
                if (consecutiveKnownPages >= 2) return@repeat
            } else {
                consecutiveKnownPages = 0
            }
        }
        return collected.distinctBy { it.messageId }
    }

    private suspend fun downloadLightweightCover(workKey: String, fileId: Int): String? = withContext(Dispatchers.IO) {
        val safeKey = workKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val destFile = File(mediaRootDir(), "cover_${safeKey}.jpg")
        if (destFile.exists() && destFile.length() > 0L) return@withContext destFile.absolutePath

        val path = suspendCancellableCoroutine<String?> { cont ->
            pendingDownloads[fileId] = { p -> if (cont.isActive) cont.resume(p) }
            tdClient?.send(TdApi.DownloadFile(fileId, 8, 0L, 0L, true)) { res ->
                if (res is TdApi.Error) {
                    pendingDownloads.remove(fileId)
                    if (cont.isActive) cont.resume(null)
                } else if (res is TdApi.File && res.local.isDownloadingCompleted && res.local.path.isNotBlank()) {
                    pendingDownloads.remove(fileId)
                    if (cont.isActive) cont.resume(res.local.path)
                }
            }
        } ?: return@withContext null

        val src = File(path)
        if (!src.exists() || src.length() == 0L) return@withContext null
        val header = ByteArray(16)
        val n = src.inputStream().use { it.read(header) }
        if (!TelegramDocumentClassifier.isValidImageHeader(header, n)) return@withContext null
        src.copyTo(destFile, overwrite = true)
        destFile.absolutePath
    }

    suspend fun updateWorkMetadata(
        workId: String,
        title: String,
        description: String,
        author: String,
        artist: String,
        genres: List<String>,
        tags: List<String>,
        categories: List<String>,
        status: Int,
        mediaType: String,
    ) {
        ensureCatalogLoaded()
        stateMutex.withLock {
            val updated = _works.value.map { work ->
                if (work.id != workId) {
                    work
                } else {
                    val edited = work.userEditedFields.toMutableSet().apply {
                        if (title != work.title) add("title")
                        if (description != work.description) add("description")
                        if (author != work.author) add("author")
                        if (artist != work.artist) add("artist")
                        if (genres != work.genres) add("genres")
                        if (tags != work.tags) add("tags")
                        if (categories != work.categories) add("categories")
                        if (status != work.status) add("status")
                        if (mediaType != work.mediaType) add("mediaType")
                    }
                    work.copy(
                        title = title.ifBlank { work.title },
                        description = description,
                        author = author,
                        artist = artist,
                        genres = genres,
                        tags = tags,
                        categories = categories,
                        status = status,
                        mediaType = mediaType,
                        metadataOrigin = MetadataOrigin.USER_EDITED.name,
                        userEditedFields = edited,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            }
            updateAndPublishLocked(_channels.value, updated)
        }
    }

    suspend fun restoreWorkOriginalMetadata(workId: String) {
        ensureCatalogLoaded()
        stateMutex.withLock {
            val target = _works.value.firstOrNull { it.id == workId } ?: return@withLock
            val ch = _channels.value.firstOrNull { it.id == target.channelId } ?: return@withLock
            val cleared = _works.value.map { w ->
                if (w.id == workId) w.copy(userEditedFields = emptySet()) else w
            }
            val reconciled = withContext(Dispatchers.Default) {
                reconcileChannelWorks(ch, cleared)
            }
            updateAndPublishLocked(_channels.value, reconciled)
        }
    }

    suspend fun saveWorkImage(workId: String, uri: Uri, isBanner: Boolean): String? = withContext(Dispatchers.IO) {
        ensureCatalogLoaded()
        runCatching {
            val maxW = if (isBanner) 1280 else 600
            val maxH = if (isBanner) 540 else 900
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sample = 1
            while (bounds.outWidth / sample > maxW * 2 || bounds.outHeight / sample > maxH * 2) {
                sample *= 2
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@runCatching null

            val ratio = minOf(maxW.toFloat() / decoded.width, maxH.toFloat() / decoded.height, 1f)
            val finalBitmap = if (ratio < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * ratio).toInt().coerceAtLeast(1),
                    (decoded.height * ratio).toInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== decoded) decoded.recycle() }
            } else {
                decoded
            }

            val prefix = if (isBanner) "banner" else "cover"
            val dest = File(mediaRootDir(), "${workId}_${prefix}_${System.currentTimeMillis()}.png")
            dest.outputStream().use { out ->
                finalBitmap.compress(Bitmap.CompressFormat.PNG, 92, out)
            }
            finalBitmap.recycle()

            stateMutex.withLock {
                val updated = _works.value.map { work ->
                    if (work.id != workId) {
                        work
                    } else {
                        val oldPath = if (isBanner) work.customBannerPath else work.customCoverPath
                        if (oldPath.isNotBlank() && oldPath != dest.absolutePath) {
                            runCatching { File(oldPath).delete() }
                        }
                        if (isBanner) {
                            work.copy(
                                customBannerPath = dest.absolutePath,
                                userEditedFields = work.userEditedFields + "banner",
                                updatedAt = System.currentTimeMillis(),
                            )
                        } else {
                            work.copy(
                                customCoverPath = dest.absolutePath,
                                userEditedFields = work.userEditedFields + "cover",
                                updatedAt = System.currentTimeMillis(),
                            )
                        }
                    }
                }
                updateAndPublishLocked(_channels.value, updated)
            }
            dest.absolutePath
        }.getOrNull()
    }

    suspend fun updateDocCustomization(
        channelId: String,
        messageId: Long,
        customTitle: String?,
        customChapterNumber: Float?,
        excluded: Boolean? = null,
    ) {
        ensureCatalogLoaded()
        stateMutex.withLock {
            val newChannels = _channels.value.map { ch ->
                if (ch.id != channelId) {
                    ch
                } else {
                    ch.copy(
                        docs = ch.docs.map { doc ->
                            if (doc.messageId == messageId) {
                                doc.copy(
                                    customTitle = customTitle?.takeIf { it.isNotBlank() },
                                    customChapterNumber = customChapterNumber,
                                    excluded = excluded ?: doc.excluded,
                                )
                            } else {
                                doc
                            }
                        },
                    )
                }
            }
            updateAndPublishLocked(newChannels, _works.value)
        }
    }

    suspend fun moveDocToWork(channelId: String, messageId: Long, targetWorkId: String) {
        ensureCatalogLoaded()
        stateMutex.withLock {
            val newChannels = _channels.value.map { ch ->
                if (ch.id != channelId) {
                    ch
                } else {
                    ch.copy(
                        docs = ch.docs.map { doc ->
                            if (doc.messageId == messageId) {
                                doc.copy(assignedWorkId = targetWorkId, excluded = false, isAmbiguousSeries = false)
                            } else {
                                doc
                            }
                        },
                    )
                }
            }
            updateAndPublishLocked(newChannels, _works.value)
        }
    }

    suspend fun splitDocsToNewWork(
        channelId: String,
        messageIds: Set<Long>,
        newTitle: String,
    ): TelegramWorkEntry? {
        if (messageIds.isEmpty()) return null
        ensureCatalogLoaded()
        return stateMutex.withLock {
            val workId = "tgwork_custom_${System.currentTimeMillis()}"
            val work = TelegramWorkEntry(
                id = workId,
                channelId = channelId,
                seriesKey = TelegramDocumentClassifier.normalizeSeriesKey(newTitle).ifBlank { workId },
                title = newTitle.ifBlank { "Nova Obra" },
                userEditedFields = setOf("title"),
                metadataOrigin = MetadataOrigin.USER_EDITED.name,
                updatedAt = System.currentTimeMillis(),
            )
            val newChannels = _channels.value.map { ch ->
                if (ch.id != channelId) {
                    ch
                } else {
                    ch.copy(
                        docs = ch.docs.map { doc ->
                            if (doc.messageId in messageIds) doc.copy(assignedWorkId = workId, excluded = false) else doc
                        },
                    )
                }
            }
            updateAndPublishLocked(newChannels, _works.value + work)
            work
        }
    }

    suspend fun createManualWork(channelId: String, title: String, mediaType: String = "MANGA"): TelegramWorkEntry {
        ensureCatalogLoaded()
        return stateMutex.withLock {
            val workId = "tgwork_manual_${System.currentTimeMillis()}"
            val work = TelegramWorkEntry(
                id = workId,
                channelId = channelId,
                seriesKey = TelegramDocumentClassifier.normalizeSeriesKey(title).ifBlank { workId },
                mediaType = mediaType,
                title = title.ifBlank { "Obra Manual" },
                userEditedFields = setOf("title", "mediaType"),
                metadataOrigin = MetadataOrigin.USER_EDITED.name,
                updatedAt = System.currentTimeMillis(),
            )
            updateAndPublishLocked(_channels.value, _works.value + work)
            work
        }
    }

    suspend fun mergeWorks(sourceWorkId: String, targetWorkId: String) {
        if (sourceWorkId == targetWorkId) return
        ensureCatalogLoaded()
        stateMutex.withLock {
            val sourceDocs = _catalogSnapshot.value.docsByWorkId[sourceWorkId].orEmpty()
                .map { it.doc.messageId to it.channel.id }
            val byChannel = sourceDocs.groupBy({ it.second }, { it.first }).mapValues { it.value.toSet() }
            val updatedChannels = _channels.value.map { ch ->
                val idsToMove = byChannel[ch.id]
                if (idsToMove == null) {
                    ch.copy(
                        docs = ch.docs.map { doc ->
                            if (doc.assignedWorkId == sourceWorkId) doc.copy(assignedWorkId = targetWorkId) else doc
                        },
                    )
                } else {
                    ch.copy(
                        docs = ch.docs.map { doc ->
                            if (doc.assignedWorkId == sourceWorkId || doc.messageId in idsToMove) {
                                doc.copy(assignedWorkId = targetWorkId)
                            } else {
                                doc
                            }
                        },
                    )
                }
            }
            updateAndPublishLocked(updatedChannels, _works.value.filterNot { it.id == sourceWorkId })
        }
    }

    /**
     * O(1) snapshot lookup with safe fallback by seriesKey/title normalization so works
     * with indexed documents never collapse to 0 chapters (Ponto 04 fix).
     */
    fun resolveDocsForWork(workId: String): List<ResolvedWorkDoc> {
        val snapshot = _catalogSnapshot.value
        val direct = snapshot.docsByWorkId[workId]
        if (!direct.isNullOrEmpty()) return direct

        val work = _works.value.firstOrNull { it.id == workId } ?: return emptyList()
        val ch = _channels.value.firstOrNull { it.id == work.channelId } ?: return emptyList()
        val normWorkTitle = TelegramDocumentClassifier.normalizeSeriesKey(work.title)
        val fallbackDocs = ch.docs.filterNot { it.excluded }.filter { doc ->
            if (doc.assignedWorkId == workId) return@filter true
            if (work.topicId != null && doc.topicId == work.topicId) return@filter true
            if (work.seriesKey == SINGLE_SERIES_KEY) return@filter true
            val info = TelegramDocumentClassifier.extractDocInfo(doc.fileName, doc.caption, doc.topicTitle.ifBlank { null })
            val docSeriesKey = TelegramDocumentClassifier.normalizeSeriesKey(info.seriesTitle)
            docSeriesKey.isNotBlank() && (docSeriesKey == work.seriesKey || docSeriesKey == normWorkTitle)
        }
        return fallbackDocs.map { doc ->
            val parsed = TelegramDocumentClassifier.extractDocInfo(doc.fileName, doc.caption, doc.topicTitle.ifBlank { null })
            val baseTitle = doc.customTitle?.takeIf { it.isNotBlank() } ?: parsed.displayChapterTitle
            ResolvedWorkDoc(
                channel = ch,
                doc = doc,
                displayTitle = formatResolvedChapterTitle(baseTitle, parsed, doc),
                chapterNumber = doc.customChapterNumber ?: parsed.chapterStart,
                formatExt = parsed.formatExt,
            )
        }.sortedWith(
            compareBy<ResolvedWorkDoc> {
                if (it.chapterNumber >= 0f) it.chapterNumber else Float.MAX_VALUE
            }.thenBy { it.doc.messageId },
        )
    }

    fun getDocByKey(channelId: String, messageId: Long): TelegramChannelDoc? {
        return _channels.value.firstOrNull { it.id == channelId }
            ?.docs?.firstOrNull { it.messageId == messageId }
    }

    fun updateDownloadStage(
        channelId: String,
        messageId: Long,
        stage: TelegramDownloadStage,
    ) {
        val docKey = "$channelId::$messageId"
        _downloadProgress.update { current ->
            val existing = current[docKey] ?: return@update current
            current + (docKey to existing.copy(stage = stage, isActive = stage != TelegramDownloadStage.COMPLETED && stage != TelegramDownloadStage.FAILED && stage != TelegramDownloadStage.CANCELLED))
        }
    }

    fun cancelDownload(channelId: String, messageId: Long) {
        val doc = getDocByKey(channelId, messageId) ?: return
        val docKey = "$channelId::$messageId"
        fileIdToDocKey.remove(doc.fileId)
        downloadSpeedSamples.remove(docKey)
        tdClient?.send(TdApi.CancelDownloadFile(doc.fileId, false)) {}
        pendingDownloads.remove(doc.fileId)?.invoke(null)
        pendingPartialFiles.remove(doc.fileId)?.invoke(null)
        _downloadProgress.update { it - docKey }
    }

    /**
     * Attempts to inspect a huge remote ZIP/CBZ archive using TDLib 1.8.6 byte-range partial
     * downloads (tail ~66 KB EOCD + Central Directory only) so multi-chapter 1.7 GB+ packages can
     * expose their internal chapter list without downloading the full payload first.
     */
    suspend fun prefetchRemoteZipSubChapters(
        channelId: String,
        doc: TelegramChannelDoc,
    ): List<InternalSubChapterEntry> = withContext(Dispatchers.IO) {
        if (doc.internalSubChapters.isNotEmpty()) return@withContext doc.internalSubChapters
        val ext = doc.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext != "zip" && ext != "cbz") return@withContext emptyList()
        if (doc.sizeBytes < 64L * 1024L || !ensureReadyIfSessionExists()) {
            return@withContext emptyList()
        }

        val tailLen = minOf(doc.sizeBytes, ZipCentralDirectoryReader.DEFAULT_TAIL_READ_BYTES)
        val tailOffset = (doc.sizeBytes - tailLen).coerceAtLeast(0L)
        val tailFile = downloadFileByteRange(doc.fileId, tailOffset, tailLen) ?: return@withContext emptyList()
        val fPath = tailFile.local?.path?.takeIf { it.isNotBlank() } ?: return@withContext emptyList()
        val localFile = File(fPath)
        if (!localFile.exists() || localFile.length() < tailOffset + tailLen) return@withContext emptyList()

        val tailBytes = runCatching {
            java.io.RandomAccessFile(localFile, "r").use { raf ->
                val buf = ByteArray(tailLen.toInt())
                raf.seek(tailOffset)
                raf.readFully(buf)
                buf
            }
        }.getOrNull() ?: return@withContext emptyList()

        val cdLoc = ZipCentralDirectoryReader.locateCentralDirectory(tailBytes, tailOffset, doc.sizeBytes)
            ?: return@withContext emptyList()
        if (cdLoc.size > 32L * 1024L * 1024L) return@withContext emptyList()

        val cdFile = downloadFileByteRange(doc.fileId, cdLoc.offset, cdLoc.size) ?: return@withContext emptyList()
        val cdPath = cdFile.local?.path?.takeIf { it.isNotBlank() }?.let(::File) ?: return@withContext emptyList()
        if (!cdPath.exists()) return@withContext emptyList()

        val entries = runCatching {
            java.io.RandomAccessFile(cdPath, "r").use { raf ->
                val cdBytes = ByteArray(cdLoc.size.toInt())
                raf.seek(cdLoc.offset)
                raf.readFully(cdBytes)
                ZipCentralDirectoryReader.parseCentralDirectory(cdBytes)
            }
        }.getOrNull() ?: return@withContext emptyList()

        val inspection = ZipCentralDirectoryReader.buildInspectionFromEntries(entries)
        if (!inspection.isValid || !inspection.hasInternalChapterSplit) return@withContext emptyList()

        val mappedSubs = inspection.subChapters.map {
            InternalSubChapterEntry(
                title = it.title,
                chapterNumber = it.chapterNumber,
                internalPath = it.internalPath,
                isNestedArchive = it.isNestedArchive,
            )
        }
        stateMutex.withLock {
            val newChannels = _channels.value.map { ch ->
                if (ch.id != channelId) ch else ch.copy(
                    docs = ch.docs.map { d ->
                        if (d.messageId == doc.messageId) d.copy(internalSubChapters = mappedSubs) else d
                    },
                )
            }
            updateAndPublishLocked(newChannels, _works.value)
        }
        mappedSubs
    }

    private suspend fun downloadFileByteRange(
        fileId: Int,
        offset: Long,
        limit: Long,
        timeoutMs: Long = 15_000L,
    ): TdApi.File? = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<TdApi.File?> { cont ->
            pendingPartialFiles[fileId] = { f ->
                if (f != null && f.local.path.isNotBlank() &&
                    (f.local.downloadedPrefixSize >= limit || f.local.isDownloadingCompleted)
                ) {
                    pendingPartialFiles.remove(fileId)
                    if (cont.isActive) cont.resume(f)
                }
            }
            cont.invokeOnCancellation {
                pendingPartialFiles.remove(fileId)
                tdClient?.send(TdApi.CancelDownloadFile(fileId, false)) {}
            }
            tdClient?.send(TdApi.DownloadFile(fileId, 32, offset, limit, true)) { res ->
                when (res) {
                    is TdApi.Error -> {
                        pendingPartialFiles.remove(fileId)
                        if (cont.isActive) cont.resume(null)
                    }
                    is TdApi.File -> {
                        if (res.local.path.isNotBlank() &&
                            (res.local.downloadedPrefixSize >= limit || res.local.isDownloadingCompleted)
                        ) {
                            pendingPartialFiles.remove(fileId)
                            if (cont.isActive) cont.resume(res)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    suspend fun downloadDocumentByKey(channelId: String, messageId: Long): File? {
        ensureCatalogLoaded()
        val ch = _channels.value.firstOrNull { it.id == channelId } ?: return null
        val doc = ch.docs.firstOrNull { it.messageId == messageId } ?: return null
        return downloadDocument(channelId, doc)
    }

    suspend fun downloadDocument(channelId: String, doc: TelegramChannelDoc): File? = withContext(Dispatchers.IO) {
        val docKey = "$channelId::${doc.messageId}"
        val lock = activeDownloadLocks.computeIfAbsent(docKey) { Mutex() }
        lock.withLock {
            // Fast path: reuse cached or TDLib-referenced local file directly without duplicating gigabytes.
            doc.localPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() > 0L }?.let { cached ->
                inspectArchiveAndCacheStructure(channelId, doc, cached)
                return@withLock cached
            }
            val safeName = doc.fileName.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            val destDir = File(cacheRootDir(), channelId).apply { mkdirs() }
            val destFile = File(destDir, "${doc.messageId}_$safeName")
            if (destFile.exists() && destFile.length() > 0L) {
                inspectArchiveAndCacheStructure(channelId, doc, destFile)
                return@withLock destFile
            }
            if (!ensureReadyIfSessionExists()) return@withLock null

            var effectiveFileId = doc.fileId
            var downloadedPath = if (effectiveFileId > 0) {
                downloadTdFile(effectiveFileId, docKey, doc)
            } else {
                null
            }

            // Recover from stale TDLib fileIds (e.g. after cache/file db reset) by fetching the message.
            if (downloadedPath == null && doc.messageId > 0L) {
                val refreshedFileId = refreshDocFileIdFromMessage(channelId, doc.messageId)
                if (refreshedFileId > 0 && refreshedFileId != effectiveFileId) {
                    effectiveFileId = refreshedFileId
                    downloadedPath = downloadTdFile(effectiveFileId, docKey, doc)
                }
            }

            if (downloadedPath == null) {
                _downloadProgress.update { it - docKey }
                return@withLock null
            }

            val src = File(downloadedPath)
            if (!src.exists() || src.length() == 0L) {
                _downloadProgress.update { it - docKey }
                return@withLock null
            }

            _downloadProgress.update { current ->
                current[docKey]?.let {
                    current + (docKey to it.copy(stage = TelegramDownloadStage.INDEXING, downloadedBytes = src.length(), totalBytes = maxOf(it.totalBytes, src.length())))
                } ?: current
            }

            // Avoid copying multi-gigabyte archives unnecessarily (e.g., 1.7 GB packs):
            // reuse TDLib's completed file directly when >= 32 MB or copy fast for small docs.
            val finalFile = if (src.length() >= 32L * 1024L * 1024L) {
                src
            } else {
                src.copyTo(destFile, overwrite = true)
                destFile
            }
            inspectArchiveAndCacheStructure(channelId, doc.copy(fileId = effectiveFileId), finalFile)
            _downloadProgress.update { it - docKey }
            finalFile
        }
    }

    private suspend fun downloadTdFile(
        fileId: Int,
        docKey: String,
        doc: TelegramChannelDoc,
    ): String? {
        fileIdToDocKey[fileId] = docKey
        downloadSpeedSamples[docKey] = System.currentTimeMillis() to 0L
        _downloadProgress.update {
            it + (
                docKey to TelegramDownloadProgress(
                    docKey = docKey,
                    fileId = fileId,
                    fileName = doc.fileName,
                    downloadedBytes = 0L,
                    totalBytes = doc.sizeBytes,
                    isActive = true,
                    stage = TelegramDownloadStage.DOWNLOADING,
                )
                )
        }
        return try {
            suspendCancellableCoroutine<String?> { cont ->
                pendingDownloads[fileId] = { path ->
                    if (cont.isActive) cont.resume(path)
                }
                cont.invokeOnCancellation {
                    pendingDownloads.remove(fileId)
                    downloadSpeedSamples.remove(docKey)
                    tdClient?.send(TdApi.CancelDownloadFile(fileId, false)) {}
                }
                tdClient?.send(TdApi.DownloadFile(fileId, 16, 0L, 0L, true)) { res ->
                    if (res is TdApi.Error) {
                        pendingDownloads.remove(fileId)
                        if (cont.isActive) cont.resume(null)
                    } else if (res is TdApi.File && res.local.isDownloadingCompleted && res.local.path.isNotBlank()) {
                        pendingDownloads.remove(fileId)
                        if (cont.isActive) cont.resume(res.local.path)
                    }
                }
            }
        } finally {
            fileIdToDocKey.remove(fileId)
            downloadSpeedSamples.remove(docKey)
        }
    }

    private suspend fun refreshDocFileIdFromMessage(channelId: String, messageId: Long): Int {
        val channel = _channels.value.firstOrNull { it.id == channelId } ?: return 0
        val chatId = channel.chatId.takeIf { it != 0L }
            ?: runCatching { resolveChat(channel).chatId }.getOrDefault(0L)
        if (chatId == 0L) return 0
        val msg = sendTdObject(TdApi.GetMessage(chatId, messageId)) as? TdApi.Message ?: return 0
        val freshId = (msg.content as? TdApi.MessageDocument)?.document?.document?.id ?: return 0
        if (freshId <= 0) return 0
        stateMutex.withLock {
            val newChannels = _channels.value.map { ch ->
                if (ch.id != channelId) {
                    ch
                } else {
                    ch.copy(
                        docs = ch.docs.map { d ->
                            if (d.messageId == messageId) d.copy(fileId = freshId) else d
                        },
                    )
                }
            }
            updateAndPublishLocked(newChannels, _works.value)
        }
        return freshId
    }

    private suspend fun inspectArchiveAndCacheStructure(
        channelId: String,
        doc: TelegramChannelDoc,
        file: File,
    ) {
        val ext = file.extension.lowercase(Locale.ROOT)
        if (ext != "cbz" && ext != "zip") return
        if (doc.internalSubChapters.isNotEmpty() && doc.localPath == file.absolutePath) return

        val inspection = withContext(Dispatchers.Default) {
            TelegramDocumentClassifier.inspectZipArchiveSafely(file)
        }
        if (!inspection.isValid) {
            logcat(LogPriority.WARN) { "Unsafe/corrupt Telegram archive ${doc.fileName}: ${inspection.errorReason}" }
            return
        }
        val mappedSubs = if (inspection.hasInternalChapterSplit) {
            inspection.subChapters.map {
                InternalSubChapterEntry(
                    title = it.title,
                    chapterNumber = it.chapterNumber,
                    internalPath = it.internalPath,
                    isNestedArchive = it.isNestedArchive,
                )
            }
        } else {
            emptyList()
        }

        stateMutex.withLock {
            val newChannels = _channels.value.map { ch ->
                if (ch.id != channelId) {
                    ch
                } else {
                    ch.copy(
                        docs = ch.docs.map { d ->
                            if (d.messageId == doc.messageId) {
                                d.copy(localPath = file.absolutePath, internalSubChapters = mappedSubs)
                            } else {
                                d
                            }
                        },
                    )
                }
            }
            val newWorks = if (inspection.comicSummary.isNotBlank() || inspection.comicWriter.isNotBlank()) {
                val targetWorkId = _catalogSnapshot.value.docsByWorkId.entries
                    .firstOrNull { (_, list) -> list.any { it.doc.messageId == doc.messageId && it.channel.id == channelId } }
                    ?.key
                _works.value.map { w ->
                    if (w.id != targetWorkId) {
                        w
                    } else {
                        w.copy(
                            description = if ("description" !in w.userEditedFields && w.description.isBlank()) inspection.comicSummary else w.description,
                            author = if ("author" !in w.userEditedFields && w.author.isBlank()) inspection.comicWriter else w.author,
                            artist = if ("artist" !in w.userEditedFields && w.artist.isBlank()) inspection.comicPenciller else w.artist,
                            genres = if ("genres" !in w.userEditedFields && w.genres.isEmpty()) inspection.comicGenres else w.genres,
                        )
                    }
                }
            } else {
                _works.value
            }
            updateAndPublishLocked(newChannels, newWorks)
        }
    }

    fun clearCache() {
        runCatching { cacheRootDir().deleteRecursively() }
    }

    private suspend fun updateChannelAndReconcile(
        updated: TelegramChannelSource,
        topicMetadataMap: Map<Int, ExtractedTopicMetadata> = emptyMap(),
        topicCoverPaths: Map<Int, String> = emptyMap(),
        linkResolveMs: Long = 0L,
        topicFetchMs: Long = 0L,
        indexStartMs: Long = System.currentTimeMillis(),
    ) {
        stateMutex.withLock {
            val intermediateChannels = _channels.value.map { if (it.id == updated.id) updated else it }
            val updatedWorks = withContext(Dispatchers.Default) {
                val base = reconcileChannelWorks(updated, _works.value, topicMetadataMap, topicCoverPaths)
                mergeDiscoveredForumTopicWorks(updated, base, _works.value, topicMetadataMap, topicCoverPaths)
            }
            val indexingMs = System.currentTimeMillis() - indexStartMs
            val worksCount = updatedWorks.count { it.channelId == updated.id }
            val finalChannel = updated.copy(
                lastSyncMetrics = TelegramSyncMetrics(
                    linkResolveMs = linkResolveMs,
                    topicFetchMs = topicFetchMs,
                    indexingMs = indexingMs,
                    docsIndexed = updated.docs.size,
                    worksOrganized = worksCount,
                ),
            )
            val newChannels = intermediateChannels.map { if (it.id == finalChannel.id) finalChannel else it }
            updateAndPublishLocked(newChannels, updatedWorks)
        }
    }

    /**
     * Ensures Phase 1 & Phase 2 forum topics appear immediately in catalog (with extracted metadata
     * & covers) even before chapter documents are fetched on demand (Phase 3).
     */
    private fun mergeDiscoveredForumTopicWorks(
        channel: TelegramChannelSource,
        baseWorks: List<TelegramWorkEntry>,
        previousWorks: List<TelegramWorkEntry>,
        topicMetadataMap: Map<Int, ExtractedTopicMetadata>,
        topicCoverPaths: Map<Int, String>,
    ): List<TelegramWorkEntry> {
        if (!channel.isForum || channel.discoveredTopics.isEmpty()) return baseWorks
        val scope = runCatching { TelegramImportScope.valueOf(channel.importScope) }.getOrNull()
        val allowedTopicIds: Set<Int> = when (scope) {
            TelegramImportScope.SINGLE_TOPIC -> setOfNotNull(channel.targetTopicId ?: channel.selectedTopicIds.firstOrNull())
            TelegramImportScope.SELECTED_TOPICS -> channel.selectedTopicIds.toSet()
            TelegramImportScope.FULL_GROUP_TOPICS -> channel.discoveredTopics
                .filterNot { it.isGeneral || it.isMenuOrAdmin || TelegramDocumentClassifier.isAdminOrMenuTopicName(it.title) }
                .map { it.forumTopicId }
                .toSet()
            else -> return baseWorks
        }
        if (allowedTopicIds.isEmpty()) return baseWorks

        val topicById = channel.discoveredTopics.associateBy { it.forumTopicId }
        val prevByTopicId = previousWorks
            .filter { it.channelId == channel.id && it.topicId != null }
            .associateBy { it.topicId!! }
        val emittedTopics = baseWorks
            .filter { it.channelId == channel.id && it.topicId != null }
            .map { it.topicId!! }
            .toMutableSet()

        val result = ArrayList<TelegramWorkEntry>(baseWorks.size + allowedTopicIds.size)
        for (w in baseWorks) {
            if (w.channelId == channel.id && w.topicId != null && w.topicId in allowedTopicIds) {
                val meta = topicMetadataMap[w.topicId]
                val coverPath = topicCoverPaths[w.topicId]
                val enriched = if (meta != null || coverPath != null) {
                    applyTopicMetadataToWork(w, meta, coverPath)
                } else {
                    w
                }
                result.add(enriched)
            } else {
                result.add(w)
            }
        }

        val now = System.currentTimeMillis()
        for (topicId in allowedTopicIds) {
            if (topicId in emittedTopics) continue
            val summary = topicById[topicId] ?: continue
            val meta = topicMetadataMap[topicId]
            val coverPath = topicCoverPaths[topicId]
            val prev = prevByTopicId[topicId]
            if (prev != null) {
                result.add(applyTopicMetadataToWork(prev, meta, coverPath))
            } else {
                val seriesKey = "topic_$topicId"
                result.add(
                    TelegramWorkEntry(
                        id = "tgwork_${channel.id}_${seriesKey.hashCode().toUInt()}",
                        channelId = channel.id,
                        seriesKey = seriesKey,
                        mediaType = meta?.mediaType ?: "MANGA",
                        title = meta?.title?.takeIf { it.isNotBlank() } ?: summary.title,
                        description = meta?.description.orEmpty(),
                        author = meta?.author.orEmpty(),
                        artist = meta?.artist.orEmpty(),
                        genres = meta?.genres.orEmpty(),
                        tags = meta?.genres.orEmpty(),
                        status = meta?.status ?: SManga.UNKNOWN,
                        customCoverPath = coverPath.orEmpty(),
                        topicId = topicId,
                        metadataOrigin = (meta?.origin ?: MetadataOrigin.TOPIC_MESSAGE).name,
                        language = meta?.language.orEmpty(),
                        expectedChapters = meta?.expectedChapters,
                        isAdult = meta?.isAdult == true || summary.title.contains("+18"),
                        updatedAt = now,
                    ),
                )
            }
            emittedTopics.add(topicId)
        }
        return result
    }

    private fun applyTopicMetadataToWork(
        work: TelegramWorkEntry,
        meta: ExtractedTopicMetadata?,
        coverPath: String?,
    ): TelegramWorkEntry {
        val edited = work.userEditedFields
        return work.copy(
            title = if ("title" !in edited && !meta?.title.isNullOrBlank()) meta!!.title else work.title,
            description = if ("description" !in edited && !meta?.description.isNullOrBlank()) meta!!.description else work.description,
            author = if ("author" !in edited && !meta?.author.isNullOrBlank()) meta!!.author else work.author,
            artist = if ("artist" !in edited && !meta?.artist.isNullOrBlank()) meta!!.artist else work.artist,
            genres = if ("genres" !in edited && !meta?.genres.isNullOrEmpty()) meta!!.genres else work.genres,
            tags = if ("tags" !in edited && !meta?.genres.isNullOrEmpty()) meta!!.genres else work.tags,
            status = if ("status" !in edited && meta != null && meta.status != SManga.UNKNOWN) meta.status else work.status,
            mediaType = if (meta != null) meta.mediaType else work.mediaType,
            language = if (!meta?.language.isNullOrBlank()) meta!!.language else work.language,
            expectedChapters = meta?.expectedChapters ?: work.expectedChapters,
            isAdult = work.isAdult || (meta?.isAdult == true),
            customCoverPath = if ("cover" !in edited && !coverPath.isNullOrBlank()) coverPath else work.customCoverPath,
            metadataOrigin = if (meta != null) meta.origin.name else work.metadataOrigin,
            updatedAt = System.currentTimeMillis(),
        )
    }

    private fun parseOrganizeMode(raw: String): TelegramOrganizeMode = runCatching {
        TelegramOrganizeMode.valueOf(raw)
    }.getOrDefault(TelegramOrganizeMode.AUTO)

    private fun determineChannelSeriesKeys(
        channel: TelegramChannelSource,
        docs: List<TelegramChannelDoc>,
    ): Map<Long, String> {
        if (docs.isEmpty()) return emptyMap()
        val importScope = runCatching { TelegramImportScope.valueOf(channel.importScope) }.getOrNull()
        val mode = parseOrganizeMode(channel.organizeMode)

        val result = HashMap<Long, String>(docs.size)
        if (channel.isForum && importScope in setOf(
                TelegramImportScope.SINGLE_TOPIC,
                TelegramImportScope.SELECTED_TOPICS,
                TelegramImportScope.FULL_GROUP_TOPICS,
            )
        ) {
            for (doc in docs) {
                val tId = doc.topicId ?: channel.targetTopicId
                val key = if (tId != null) {
                    "topic_$tId"
                } else {
                    val info = TelegramDocumentClassifier.extractDocInfo(doc.fileName, doc.caption, doc.topicTitle.ifBlank { null })
                    if (info.seriesTitle.isNotBlank()) {
                        TelegramDocumentClassifier.normalizeSeriesKey(info.seriesTitle)
                    } else {
                        UNASSIGNED_KEY
                    }
                }
                result[doc.messageId] = key
            }
            return result
        }

        if (mode == TelegramOrganizeMode.SINGLE_WORK || importScope == TelegramImportScope.DEDICATED_SINGLE_WORK) {
            for (doc in docs) {
                result[doc.messageId] = SINGLE_SERIES_KEY
            }
            return result
        }

        // Compute parsed series ONCE in O(D) instead of O(D^2)
        val parsedByMsg = HashMap<Long, ExtractedDocInfo>(docs.size)
        val distinctSeries = HashSet<String>()
        for (doc in docs) {
            val info = TelegramDocumentClassifier.extractDocInfo(doc.fileName, doc.caption, doc.topicTitle.ifBlank { null })
            parsedByMsg[doc.messageId] = info
            if (!info.isAmbiguousSeries && info.seriesTitle.isNotBlank()) {
                val k = TelegramDocumentClassifier.normalizeSeriesKey(info.seriesTitle)
                if (k.length >= 3) distinctSeries.add(k)
            }
        }

        val effectiveSingleWork = mode == TelegramOrganizeMode.AUTO && distinctSeries.size <= 1
        for (doc in docs) {
            val info = parsedByMsg[doc.messageId]!!
            result[doc.messageId] = when {
                effectiveSingleWork && distinctSeries.size == 1 -> distinctSeries.first()
                effectiveSingleWork -> SINGLE_SERIES_KEY
                info.isAmbiguousSeries || info.seriesTitle.isBlank() -> UNASSIGNED_KEY
                else -> TelegramDocumentClassifier.normalizeSeriesKey(info.seriesTitle).ifBlank { UNASSIGNED_KEY }
            }
        }
        return result
    }

    private fun migrateLegacyCatalogInternal(
        channels: List<TelegramChannelSource>,
        previousWorks: List<TelegramWorkEntry>,
    ): Pair<List<TelegramChannelSource>, List<TelegramWorkEntry>> {
        val editedWorkIds = previousWorks.filter { it.userEditedFields.isNotEmpty() }.map { it.id }.toSet()
        val updatedChannels = channels.map { ch ->
            ch.copy(
                docs = ch.docs.map { doc ->
                    val parsed = TelegramDocumentClassifier.extractDocInfo(doc.fileName, doc.caption, doc.topicTitle.ifBlank { null })
                    val keepAssigned = doc.assignedWorkId?.takeIf { it in editedWorkIds }
                    doc.copy(
                        assignedWorkId = keepAssigned,
                        isRange = parsed.isRange,
                        chapterEnd = parsed.chapterEnd,
                        isAmbiguousSeries = parsed.isAmbiguousSeries,
                        formatExt = parsed.formatExt,
                        languageHint = parsed.languageHint,
                    )
                },
            )
        }
        val rebuilt = rebuildAllWorks(updatedChannels, previousWorks)
        return updatedChannels to rebuilt
    }

    private fun rebuildAllWorks(
        channels: List<TelegramChannelSource>,
        previousWorks: List<TelegramWorkEntry>,
    ): List<TelegramWorkEntry> {
        var acc = previousWorks
        for (ch in channels) {
            acc = reconcileChannelWorks(ch, acc)
        }
        return acc
    }

    private fun reconcileChannelWorks(
        channel: TelegramChannelSource,
        previousWorks: List<TelegramWorkEntry>,
        topicMetadataMap: Map<Int, ExtractedTopicMetadata> = emptyMap(),
        topicCoverPaths: Map<Int, String> = emptyMap(),
    ): List<TelegramWorkEntry> {
        val otherWorks = previousWorks.filter { it.channelId != channel.id }
        val existingForChannel = previousWorks.filter { it.channelId == channel.id }

        val activeDocs = channel.docs.filterNot { it.excluded }
        if (activeDocs.isEmpty()) {
            val manualOnly = existingForChannel.filter { it.userEditedFields.isNotEmpty() }
            return otherWorks + manualOnly
        }

        val unassignedDocs = activeDocs.filter { it.assignedWorkId == null }
        val seriesKeyMap = determineChannelSeriesKeys(channel, unassignedDocs)
        val groups = linkedMapOf<String, MutableList<TelegramChannelDoc>>()
        for (doc in unassignedDocs) {
            val key = seriesKeyMap[doc.messageId] ?: UNASSIGNED_KEY
            if (key == UNASSIGNED_KEY) continue
            groups.getOrPut(key) { mutableListOf() }.add(doc)
        }

        val topicNameMap = channel.discoveredTopics.associate { it.forumTopicId to it.title }
        val reconciled = mutableListOf<TelegramWorkEntry>()

        for ((seriesKey, docs) in groups) {
            val topicId = docs.firstNotNullOfOrNull { it.topicId } ?: if (seriesKey.startsWith("topic_")) {
                seriesKey.removePrefix("topic_").toIntOrNull()
            } else {
                null
            }
            val tMeta = topicId?.let { topicMetadataMap[it] }
            val tCover = topicId?.let { topicCoverPaths[it] }.orEmpty()
            val prev = existingForChannel.firstOrNull { it.seriesKey == seriesKey || (topicId != null && it.topicId == topicId) }

            val topicTitle = topicId?.let { topicNameMap[it] }?.takeIf { it.isNotBlank() }
                ?: docs.firstNotNullOfOrNull { it.topicTitle.takeIf { t -> t.isNotBlank() } }

            val inferredTitle = when {
                tMeta != null && tMeta.title.isNotBlank() -> tMeta.title
                !topicTitle.isNullOrBlank() -> topicTitle
                seriesKey == SINGLE_SERIES_KEY -> channel.title.takeIf { it.isNotBlank() && it.toLongOrNull() == null }
                    ?: TelegramDocumentClassifier.extractDocInfo(docs.first().fileName, docs.first().caption).seriesTitle
                else -> docs.firstNotNullOfOrNull {
                    TelegramDocumentClassifier.extractDocInfo(it.fileName, it.caption).seriesTitle.takeIf { s -> s.isNotBlank() }
                } ?: channel.title
            }

            val inferredMediaType = when {
                docs.all { it.fileName.endsWith(".epub", ignoreCase = true) } -> "NOVEL"
                tMeta?.mediaType == "NOVEL" && docs.any { it.fileName.endsWith(".epub", true) || it.fileName.endsWith(".pdf", true) } -> "NOVEL"
                else -> "MANGA"
            }

            if (prev != null) {
                reconciled.add(
                    prev.copy(
                        topicId = topicId ?: prev.topicId,
                        title = if ("title" in prev.userEditedFields) prev.title else inferredTitle.ifBlank { prev.title },
                        description = if ("description" in prev.userEditedFields || prev.description.isNotBlank()) prev.description else tMeta?.description.orEmpty(),
                        author = if ("author" in prev.userEditedFields || prev.author.isNotBlank()) prev.author else tMeta?.author.orEmpty(),
                        artist = if ("artist" in prev.userEditedFields || prev.artist.isNotBlank()) prev.artist else tMeta?.artist.orEmpty(),
                        genres = if ("genres" in prev.userEditedFields || prev.genres.isNotEmpty()) prev.genres else tMeta?.genres.orEmpty(),
                        status = if ("status" in prev.userEditedFields || prev.status != SManga.UNKNOWN) prev.status else (tMeta?.status ?: SManga.UNKNOWN),
                        mediaType = if ("mediaType" in prev.userEditedFields) prev.mediaType else inferredMediaType,
                        customCoverPath = if ("cover" in prev.userEditedFields || prev.customCoverPath.isNotBlank()) prev.customCoverPath else tCover,
                        language = prev.language.ifBlank { tMeta?.language.orEmpty() },
                        expectedChapters = prev.expectedChapters ?: tMeta?.expectedChapters,
                        isAdult = prev.isAdult || (tMeta?.isAdult == true),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            } else {
                reconciled.add(
                    TelegramWorkEntry(
                        id = "tgwork_${channel.id}_${seriesKey.hashCode().toUInt()}",
                        channelId = channel.id,
                        seriesKey = seriesKey,
                        mediaType = inferredMediaType,
                        title = inferredTitle.ifBlank { "Obra Telegram" },
                        description = tMeta?.description.orEmpty(),
                        author = tMeta?.author.orEmpty(),
                        artist = tMeta?.artist.orEmpty(),
                        genres = tMeta?.genres.orEmpty(),
                        status = tMeta?.status ?: SManga.UNKNOWN,
                        customCoverPath = tCover,
                        topicId = topicId,
                        metadataOrigin = tMeta?.origin?.name ?: MetadataOrigin.FILENAME_INFERRED.name,
                        language = tMeta?.language.orEmpty(),
                        expectedChapters = tMeta?.expectedChapters,
                        isAdult = tMeta?.isAdult ?: false,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }

        val assignedWorkIds = activeDocs.mapNotNull { it.assignedWorkId }.toSet()
        for (w in existingForChannel) {
            if (reconciled.none { it.id == w.id } && (w.id in assignedWorkIds || w.userEditedFields.isNotEmpty())) {
                reconciled.add(w)
            }
        }

        return otherWorks + reconciled
    }

    /**
     * Builds the entire pre-indexed lookup snapshot in ONE linear pass O(D).
     */
    private fun buildSnapshot(
        channels: List<TelegramChannelSource>,
        works: List<TelegramWorkEntry>,
    ): TelegramCatalogSnapshot {
        val docsMap = HashMap<String, MutableList<ResolvedWorkDoc>>(works.size)
        val worksByChannelAndSeries = HashMap<String, HashMap<String, String>>()
        val worksIdSet = HashSet<String>(works.size)

        for (w in works) {
            worksIdSet.add(w.id)
            docsMap[w.id] = mutableListOf()
            worksByChannelAndSeries.getOrPut(w.channelId) { HashMap() }[w.seriesKey] = w.id
        }

        val ambiguousMap = HashMap<String, MutableList<TelegramChannelDoc>>()

        for (ch in channels) {
            val activeDocs = ch.docs.filterNot { it.excluded }
            val unassigned = activeDocs.filter { it.assignedWorkId == null }
            val assignedKeys = determineChannelSeriesKeys(ch, unassigned)
            val channelSeriesLookup = worksByChannelAndSeries[ch.id].orEmpty()

            for (doc in activeDocs) {
                val explicitId = doc.assignedWorkId?.takeIf { it in worksIdSet }
                val targetWorkId = explicitId ?: run {
                    val seriesKey = assignedKeys[doc.messageId] ?: UNASSIGNED_KEY
                    if (seriesKey == UNASSIGNED_KEY) {
                        ambiguousMap.getOrPut(ch.id) { mutableListOf() }.add(doc)
                        null
                    } else {
                        channelSeriesLookup[seriesKey] ?: channelSeriesLookup[SINGLE_SERIES_KEY]
                    }
                }

                if (targetWorkId != null) {
                    val parsed = TelegramDocumentClassifier.extractDocInfo(
                        doc.fileName,
                        doc.caption,
                        doc.topicTitle.ifBlank { null },
                    )
                    val chNum = doc.customChapterNumber ?: parsed.chapterStart
                    val baseTitle = doc.customTitle?.takeIf { it.isNotBlank() } ?: parsed.displayChapterTitle
                    val title = formatResolvedChapterTitle(baseTitle, parsed, doc)
                    docsMap.getOrPut(targetWorkId) { mutableListOf() }.add(
                        ResolvedWorkDoc(
                            channel = ch,
                            doc = doc,
                            displayTitle = title,
                            chapterNumber = chNum,
                            formatExt = parsed.formatExt,
                        ),
                    )
                }
            }
        }

        val sortedDocsMap = HashMap<String, List<ResolvedWorkDoc>>(docsMap.size)
        val countsByWork = HashMap<String, Int>(docsMap.size)
        val chapterComparator = compareBy<ResolvedWorkDoc> {
            if (it.chapterNumber >= 0f) it.chapterNumber else Float.MAX_VALUE
        }.thenBy { it.doc.messageId }

        for ((workId, list) in docsMap) {
            val sorted = list.sortedWith(chapterComparator)
            sortedDocsMap[workId] = sorted
            countsByWork[workId] = sorted.size
        }

        val worksCountByChannel = works.groupingBy { it.channelId }.eachCount()

        return TelegramCatalogSnapshot(
            channels = channels,
            works = works,
            docsByWorkId = sortedDocsMap,
            chapterCountByWorkId = countsByWork,
            worksCountByChannelId = worksCountByChannel,
            ambiguousDocsByChannelId = ambiguousMap,
        )
    }

    private suspend fun sendTdObject(fn: TdApi.Function<*>): TdApi.Object? =
        suspendCancellableCoroutine { cont ->
            val client = tdClient
            if (client == null) {
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            client.send(fn) { obj ->
                if (cont.isActive) cont.resume(obj)
            }
        }

    private suspend fun sendTdResult(fn: TdApi.Function<*>): Result<Unit> {
        val res = sendTdObject(fn)
        return if (res is TdApi.Error) {
            Result.failure(Exception(res.message))
        } else {
            Result.success(Unit)
        }
    }

    companion object {
        fun resolveDefaultForumScope(hasExplicitTopicId: Boolean): TelegramImportScope =
            if (hasExplicitTopicId) TelegramImportScope.SINGLE_TOPIC else TelegramImportScope.FULL_GROUP_TOPICS

        private const val CURRENT_SCHEMA_VERSION = 3
        private const val SINGLE_SERIES_KEY = "__channel_single__"
        private const val UNASSIGNED_KEY = "__unassigned__"

        data class ParsedDocSeries(
            val seriesTitle: String,
            val displayChapterTitle: String,
            val chapterNumber: Float,
        )

        fun isSupportedDocument(fileName: String, mimeType: String): Boolean {
            return TelegramDocumentClassifier.isSupportedDocument(fileName, mimeType)
        }

        fun normalizePhoneNumber(raw: String): String {
            val trimmed = raw.trim()
            val hasPlus = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isDigit() }
            return if (hasPlus) "+$digits" else digits
        }

        fun maskPhoneNumber(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            val digits = trimmed.filter { it.isDigit() }
            if (digits.length <= 4) return "•••${digits}"
            val prefix = if (trimmed.startsWith("+")) "+${digits.take(2)}" else digits.take(2)
            val suffix = digits.takeLast(2)
            return "$prefix ••• ••$suffix"
        }

        fun mapTdCodeType(type: TdApi.AuthenticationCodeType?): TelegramCodeDeliveryType = when (type) {
            is TdApi.AuthenticationCodeTypeTelegramMessage -> TelegramCodeDeliveryType.TELEGRAM_APP
            is TdApi.AuthenticationCodeTypeSms -> TelegramCodeDeliveryType.SMS
            is TdApi.AuthenticationCodeTypeCall -> TelegramCodeDeliveryType.CALL
            is TdApi.AuthenticationCodeTypeFlashCall -> TelegramCodeDeliveryType.FLASH_CALL
            is TdApi.AuthenticationCodeTypeMissedCall -> TelegramCodeDeliveryType.MISSED_CALL
            is TdApi.AuthenticationCodeTypeFragment -> TelegramCodeDeliveryType.FRAGMENT
            is TdApi.AuthenticationCodeTypeFirebaseAndroid -> TelegramCodeDeliveryType.FIREBASE_ANDROID
            else -> TelegramCodeDeliveryType.UNKNOWN
        }

        fun extractTdCodeLength(type: TdApi.AuthenticationCodeType?): Int = when (type) {
            is TdApi.AuthenticationCodeTypeTelegramMessage -> type.length
            is TdApi.AuthenticationCodeTypeSms -> type.length
            is TdApi.AuthenticationCodeTypeCall -> type.length
            is TdApi.AuthenticationCodeTypeMissedCall -> type.length
            is TdApi.AuthenticationCodeTypeFragment -> type.length
            is TdApi.AuthenticationCodeTypeFirebaseAndroid -> type.length
            else -> 0
        }

        fun translateTdAuthError(rawMessage: String?): String {
            val msg = rawMessage.orEmpty().trim()
            val upper = msg.uppercase(Locale.ROOT)
            return when {
                "PHONE_NUMBER_INVALID" in upper -> "INVALID_PHONE_NUMBER"
                "PHONE_NUMBER_BANNED" in upper -> "PHONE_BANNED"
                "PHONE_NUMBER_FLOOD" in upper || "FLOOD_WAIT" in upper -> "FLOOD_WAIT"
                "PHONE_CODE_INVALID" in upper -> "INVALID_AUTH_CODE"
                "PHONE_CODE_EXPIRED" in upper -> "EXPIRED_AUTH_CODE"
                "PHONE_CODE_EMPTY" in upper -> "INVALID_AUTH_CODE"
                "PASSWORD_HASH_INVALID" in upper -> "INVALID_PASSWORD"
                "RESEND_CODE_UNAVAILABLE" in upper -> "RESEND_UNAVAILABLE"
                "SESSION_PASSWORD_NEEDED" in upper -> "PASSWORD_REQUIRED"
                else -> msg.ifBlank { "AUTH_ERROR" }
            }
        }

        fun formatSizeLabel(sizeBytes: Long): String {
            if (sizeBytes <= 0L) return ""
            return when {
                sizeBytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f GB", sizeBytes / (1024.0 * 1024.0 * 1024.0))
                sizeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
                else -> "${(sizeBytes / 1024L).coerceAtLeast(1L)} KB"
            }
        }

        fun formatResolvedChapterTitle(
            baseTitle: String,
            parsed: ExtractedDocInfo,
            doc: TelegramChannelDoc,
        ): String {
            val sizeLabel = formatSizeLabel(doc.sizeBytes)
            val ext = parsed.formatExt.ifBlank { doc.formatExt }.lowercase(Locale.ROOT)
            val isArchivePack = ext == "zip" || ext == "cbz" || ext == "rar" || ext == "7z"
            return when {
                doc.customTitle?.isNotBlank() == true -> doc.customTitle
                parsed.isRange && sizeLabel.isNotBlank() -> "$baseTitle • $sizeLabel"
                parsed.chapterStart < 0f && isArchivePack && sizeLabel.isNotBlank() ->
                    "Pacote da obra — $sizeLabel"
                sizeLabel.isNotBlank() && doc.sizeBytes >= 100L * 1024L * 1024L && !baseTitle.contains(sizeLabel) ->
                    "$baseTitle — $sizeLabel"
                else -> baseTitle
            }
        }

        fun classifyTdError(code: Int, message: String?): String {
            val msg = message.orEmpty().lowercase(Locale.ROOT)
            return when {
                "too many" in msg || "flood" in msg || code == 429 -> "FLOOD_WAIT"
                "not found" in msg || "username_invalid" in msg || "chat_id_invalid" in msg || code == 404 -> "NOT_FOUND"
                "invite" in msg || "not a member" in msg || "private" in msg || "forbidden" in msg || "no access" in msg || code == 403 -> "ACCESS_DENIED"
                "timeout" in msg || "network" in msg || "unreachable" in msg || code == 408 -> "NETWORK_ERROR"
                "unauthorized" in msg || code == 401 -> "NEEDS_AUTH"
                else -> "UNAVAILABLE"
            }
        }

        fun parseTelegramReference(raw: String): TelegramReference? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null

            if (trimmed.startsWith("@")) {
                val username = trimmed.removePrefix("@").substringBefore('/').substringBefore('?').trim()
                if (username.length < 3 || username.all { it.isDigit() }) return null
                return TelegramReference.PublicChannel(
                    username = username,
                    canonicalChannelUrl = "https://t.me/$username",
                    originalUrl = trimmed,
                )
            }

            if (trimmed.startsWith("tg://", ignoreCase = true)) {
                return runCatching {
                    val uri = URI(trimmed)
                    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
                    val params = uri.rawQuery.orEmpty().split('&')
                        .mapNotNull {
                            val parts = it.split('=', limit = 2)
                            if (parts.size == 2) parts[0] to parts[1] else null
                        }.toMap()
                    when (host) {
                        "join" -> {
                            val invite = params["invite"].orEmpty().trim()
                            if (invite.isBlank()) null else TelegramReference.InviteLink(
                                inviteHash = invite,
                                canonicalChannelUrl = "https://t.me/+$invite",
                                originalUrl = trimmed,
                            )
                        }
                        "resolve" -> {
                            val domain = params["domain"].orEmpty().trim()
                            val post = params["post"]?.toLongOrNull()
                            val thread = params["thread"]?.toLongOrNull()
                            if (domain.length < 3 || domain.all { it.isDigit() }) null else TelegramReference.PublicChannel(
                                username = domain,
                                messageId = post,
                                topicId = thread,
                                canonicalChannelUrl = "https://t.me/$domain",
                                originalUrl = trimmed,
                            )
                        }
                        else -> null
                    }
                }.getOrNull()
            }

            val withScheme = when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
                trimmed.startsWith("t.me/", ignoreCase = true) || trimmed.startsWith("telegram.me/", ignoreCase = true) -> "https://$trimmed"
                trimmed.matches(Regex("^[A-Za-z0-9_]{4,}$")) -> "https://t.me/$trimmed"
                else -> return null
            }

            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
            if (host != "t.me" && host != "telegram.me" && host != "www.t.me") return null

            val segments = uri.path.orEmpty()
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (segments.isEmpty()) return null

            val queryThreadId = uri.rawQuery.orEmpty().split('&')
                .mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 } }
                .firstOrNull { it[0].equals("thread", true) || it[0].equals("topic", true) }
                ?.get(1)?.toLongOrNull()

            val first = segments[0]
            if (first.startsWith("+") && first.length > 1) {
                val hash = first.removePrefix("+")
                return TelegramReference.InviteLink(
                    inviteHash = hash,
                    canonicalChannelUrl = "https://t.me/+$hash",
                    originalUrl = trimmed,
                )
            }
            if (first.equals("joinchat", ignoreCase = true) && segments.size >= 2) {
                val hash = segments[1]
                return TelegramReference.InviteLink(
                    inviteHash = hash,
                    canonicalChannelUrl = "https://t.me/+$hash",
                    originalUrl = trimmed,
                )
            }
            if (first.equals("c", ignoreCase = true) && segments.size >= 2) {
                val internalId = segments[1].toLongOrNull() ?: return null
                val msgId = segments.lastOrNull()?.takeIf { segments.size >= 3 }?.toLongOrNull()
                val topicId = queryThreadId ?: if (segments.size >= 4) segments[2].toLongOrNull() else null
                return TelegramReference.PrivateInternal(
                    internalChannelId = internalId,
                    messageId = msgId,
                    topicId = topicId,
                    canonicalChannelUrl = "https://t.me/c/$internalId",
                    originalUrl = trimmed,
                )
            }

            val cleanSegments = if (first.equals("s", ignoreCase = true) && segments.size >= 2) {
                segments.drop(1)
            } else {
                segments
            }
            val username = cleanSegments.firstOrNull().orEmpty().removePrefix("@")
            if (username.length < 3 || username.all { it.isDigit() }) return null
            val messageId = when {
                cleanSegments.size >= 3 -> cleanSegments.last().toLongOrNull()
                cleanSegments.size == 2 -> cleanSegments[1].toLongOrNull()
                else -> null
            }
            val topicId = queryThreadId ?: if (cleanSegments.size >= 3) cleanSegments[1].toLongOrNull() else null
            return TelegramReference.PublicChannel(
                username = username,
                messageId = messageId,
                topicId = topicId,
                canonicalChannelUrl = "https://t.me/$username",
                originalUrl = trimmed,
            )
        }

        fun normalizeTelegramLink(raw: String): String? = parseTelegramReference(raw)?.canonicalChannelUrl

        fun normalizeSeriesKey(raw: String): String = TelegramDocumentClassifier.normalizeSeriesKey(raw)

        internal const val MAX_FORUM_TOPIC_PAGES = 20

        internal fun hasPersistedSessionInDir(dir: File): Boolean =
            dir.isDirectory && (File(dir, "td.binlog").exists() || File(dir, "db.sqlite").exists())

        internal fun supergroupIdFromTdChatId(chatId: Long): Long? =
            if (chatId <= -1_000_000_000_000L) -chatId - 1_000_000_000_000L else null

        internal fun shouldStopForumTopicPagination(
            pageCount: Int,
            nextOffsetDate: Int,
            nextOffsetMsgId: Long,
            nextOffsetTopicId: Int,
            prevOffsetDate: Int,
            prevOffsetMsgId: Long,
            prevOffsetTopicId: Int,
        ): Boolean = pageCount <= 0 ||
            nextOffsetTopicId == 0 ||
            (
                nextOffsetTopicId == prevOffsetTopicId &&
                    nextOffsetMsgId == prevOffsetMsgId &&
                    nextOffsetDate == prevOffsetDate
                )

        fun extractSeriesAndChapter(fileName: String, caption: String = ""): ParsedDocSeries {
            val info = TelegramDocumentClassifier.extractDocInfo(fileName, caption)
            return ParsedDocSeries(
                seriesTitle = info.seriesTitle,
                displayChapterTitle = info.displayChapterTitle,
                chapterNumber = info.chapterStart,
            )
        }
    }
}
