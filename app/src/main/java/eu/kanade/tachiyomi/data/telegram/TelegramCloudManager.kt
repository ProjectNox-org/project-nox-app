package eu.kanade.tachiyomi.data.telegram

import android.content.Context
import com.hippo.unifile.UniFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.resume
import tachiyomi.domain.manga.interactor.GetLibraryManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest

enum class TopicDiscoverySource {
    USER_TDLIB_COMPLETE,
    BOT_API_PARTIAL,
    ERROR,
}

data class TopicDiscoveryResult(
    val topics: List<TelegramKnownTopic>,
    val isCompleteList: Boolean,
    val source: TopicDiscoverySource,
    val isForum: Boolean = false,
    val errorMessage: String = "",
)

data class CloudTransferRecord(
    val id: String,
    val title: String,
    val chapterName: String,
    val status: String,
    val sizeBytes: Long,
    val timestamp: Long = System.currentTimeMillis(),
    val localPreserved: Boolean = true,
    val recoverable: Boolean = false,
    val errorReason: String = "",
    val chatId: String = "",
    val topicId: Long? = null,
    val topicTitle: String = "",
    val artifactKind: String = "ORIGINAL",
)

data class BotValidationResult(
    val ok: Boolean,
    val botId: Long = 0L,
    val botUsername: String = "",
    val botName: String = "",
    val error: String = "",
)

data class CloudDetectedChat(
    val chatId: Long,
    val title: String,
    val type: String,
    val username: String = "",
    val isForum: Boolean = false,
)

data class CloudConfigDiagnostic(
    val overallOk: Boolean,
    val steps: List<Pair<String, String>>,
    val botValidation: BotValidationResult? = null,
    val resolvedChatId: String = "",
    val canSendMessage: Boolean = false,
    val canGetFile: Boolean = false,
    val canDownloadRoundTrip: Boolean = false,
    val sha256Verified: Boolean = false,
    val errorSummary: String = "",
)

data class PendingUpload(
    val file: UniFile,
    val manga: Manga? = null,
    val chapter: Chapter? = null,
    val tempFile: File? = null,
    val isNovel: Boolean = false,
    val isLocalSourceOriginal: Boolean = false,
    val expectedSha256: String = "",
    val queueItemId: String? = null,
    val topicId: Long? = null,
    val allowDeleteLocal: Boolean = true,
    val isTranslated: Boolean = false,
    val onVerifiedDeleteExtraFile: UniFile? = null,
    val chatId: Long = 0L,
    val topicTitle: String = "",
)

internal data class PendingUploadKey(
    val chatId: Long,
    val messageId: Long,
)

private data class DeferredBothState(
    val originalCompleted: Boolean = false,
    val originalFailed: Boolean = false,
    val translatedCompleted: Boolean = false,
    val pendingDeleteOriginal: UniFile? = null,
    val pendingDeleteManga: Manga? = null,
    val pendingDeleteChapter: Chapter? = null,
)

private data class DeferredTranslationUpload(
    val manga: Manga,
    val chapter: Chapter,
    val originalFile: UniFile,
    val enqueuedAtMs: Long = System.currentTimeMillis(),
)

data class LocalUploadQueueItem(
    val id: String,
    val mangaId: Long,
    val mangaTitle: String,
    val mangaUrl: String,
    val chapterId: Long,
    val chapterName: String,
    val chapterUrl: String,
    val sourceId: Long = 0L,
    val chapterScanlator: String? = null,
    val overrideTopicId: Long? = null,
    val contentHash: String = "",
    val sizeBytes: Long = 0L,
    val status: String = "PENDING", // PENDING, PACKAGING, UPLOADING, VERIFYING, COMPLETED, FAILED, SKIPPED_DUPLICATE, CANCELLED
    val recoverable: Boolean = false,
    val localPreserved: Boolean = true,
    val errorReason: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val progressPercent: Int = 0,
    val uploadedBytes: Long = 0L,
    val stageDetail: String = "",
)

data class LocalBatchPreview(
    val totalChapters: Int,
    val uploadableCount: Int,
    val duplicateCount: Int,
    val over20MbCount: Int,
    val over50MbCount: Int,
    val missingFilesCount: Int,
    val totalBytes: Long,
    val uploadableBytes: Long,
)

data class LocalScanSeries(
    val dirName: String,
    val title: String,
    val chaptersCount: Int,
    val totalBytes: Long,
    val over20MbCount: Int,
    val duplicateCount: Int,
    val mangaId: Long = 0L,
    val sourceId: Long = 0L,
    val isLibraryDownload: Boolean = false,
)

data class LocalSyncedHashRecord(
    val dedupKey: String,
    val sha256: String,
    val sizeBytes: Long,
    val seriesTitle: String,
    val chapterName: String,
    val messageId: Long = 0L,
    val remoteFileId: String = "",
    val recoverable: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
)

data class CloudChapter(
    val name: String,
    val messageId: Long,
    val fileId: Int,
    val remoteFileId: String,
    val date: Long = System.currentTimeMillis(),
    val chatId: Long = 0L,
)

internal data class TelegramDeletionBatch(
    val chatId: Long,
    val messageIds: List<Long>,
)

internal fun buildTelegramDeletionBatches(
    chapters: List<CloudChapter>,
    fallbackChatId: Long,
): List<TelegramDeletionBatch>? {
    val grouped = linkedMapOf<Long, MutableList<Long>>()
    for (chapter in chapters) {
        if (chapter.messageId == 0L) continue
        val chatId = chapter.chatId.takeIf { it != 0L } ?: fallbackChatId
        if (chatId == 0L) return null
        val messageId = if (chapter.messageId in 1..1048575L) chapter.messageId shl 20 else chapter.messageId
        grouped.getOrPut(chatId) { mutableListOf() }.add(messageId)
    }
    return grouped.map { (chatId, messageIds) -> TelegramDeletionBatch(chatId, messageIds) }
}

data class CloudManga(
    val title: String,
    val description: String = "",
    val coverUrl: String = "",
    val chapters: MutableList<CloudChapter> = mutableListOf(),
    val isNovel: Boolean = false,
)

class TelegramCloudManager(
    private val context: Context,
    private val preferences: tachiyomi.domain.telegram.TelegramPreferences = Injekt.get()
) : Client.ResultHandler {

    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tdClient: Client? = null
    private var activeBotToken: String = ""
    private var remoteIndexUploadJob: Job? = null
    val isAuthReady = MutableStateFlow(false)
    var lastDownloadError: String? = null

    /**
     * TDLib ships a large native library per ABI and release builds may exclude it to keep the
     * APK small. Every entry point must degrade gracefully instead of crashing the app (the
     * previous behaviour aborted source discovery and left the library empty).
     */
    @Volatile
    private var tdlibAvailable: Boolean? = null

    // Usando as chaves publicas do Telegram Desktop (Open Source) para evitar API_ID_INVALID
    private val apiId = 2040
    private val apiHash = "b18441a1ff607e10a989891a5462e627"

    internal val pendingUploads = ConcurrentHashMap<PendingUploadKey, PendingUpload>()

    private fun removePendingUpload(chatId: Long, messageId: Long): PendingUpload? {
        pendingUploads.remove(PendingUploadKey(chatId, messageId))?.let { return it }
        val fallbackKey = pendingUploads.keys.firstOrNull { it.messageId == messageId } ?: return null
        return pendingUploads.remove(fallbackKey)
    }
    private val deferredTranslationUploads = ConcurrentHashMap<Pair<Long, Long>, DeferredTranslationUpload>()
    private val awaitingOriginalForBoth = ConcurrentHashMap<Pair<Long, Long>, DeferredBothState>()
    private val deferredPrefs by lazy {
        context.getSharedPreferences("tg_deferred_post_translation", Context.MODE_PRIVATE)
    }
    @Volatile
    internal var botApiBaseUrlOverride: String? = null
    internal val botBaseUrl: String
        get() = (botApiBaseUrlOverride ?: "https://api.telegram.org").trimEnd('/')
    private val pendingDownloads = ConcurrentHashMap<Int, ConcurrentHashMap<Long, CompletableDeferred<String>>>()
    private val downloadRequestTokens = java.util.concurrent.atomic.AtomicLong()
    private val indexMutex = Mutex()
    private val historyMutex = Mutex()
    private val localQueueMutex = Mutex()
    private var localQueueWorkerJob: Job? = null
    private val _transferHistory = MutableStateFlow<List<CloudTransferRecord>>(emptyList())
    val transferHistory = _transferHistory
    private val _localUploadQueue = MutableStateFlow<List<LocalUploadQueueItem>>(emptyList())
    val localUploadQueue = _localUploadQueue
    private val _isLocalQueueRunning = MutableStateFlow(false)
    val isLocalQueueRunning = _isLocalQueueRunning

    @Volatile
    private var cachedCloudIndex: List<CloudManga>? = null
    private val _cloudIndexFlow = MutableStateFlow<List<CloudManga>>(emptyList())
    val cloudIndexFlow: StateFlow<List<CloudManga>> = _cloudIndexFlow.asStateFlow()

    init {
        managerScope.launch {
            _transferHistory.value = loadTransferHistory()
            _localUploadQueue.value = loadLocalUploadQueue()
            _cloudIndexFlow.value = getCloudIndex()
            if (preferences.enableTelegramCloud.get()) {
                initializeTdlib()
            }
        }
        managerScope.launch {
            eu.kanade.translation.TranslationManager.chapterCompletionEvents.collect { event ->
                runCatching {
                    handlePostTranslationUpload(event.manga, event.chapter, event.succeeded)
                }.onFailure { err ->
                    logcat(LogPriority.ERROR, err) { "Erro no upload sequencial pós-tradução" }
                }
            }
        }
        observePreferenceChanges()
    }

    private fun buildStagingFile(cleanFilename: String): File {
        val stagingRoot = File(context.cacheDir, "tg_upload_staging/${java.util.UUID.randomUUID()}")
        stagingRoot.mkdirs()
        return File(stagingRoot, cleanFilename)
    }

    private fun cleanupStagedFile(file: File?) {
        if (file == null) return
        runCatching {
            val parent = file.parentFile
            if (file.exists()) file.delete()
            if (parent != null && parent.parentFile?.name == "tg_upload_staging") {
                parent.deleteRecursively()
            }
        }
    }

    internal data class BotSendDocumentResult(
        val ok: Boolean,
        val messageId: Long = 0L,
        val fileId: Int = 0,
        val remoteFileId: String = "",
        val fileSize: Long = 0L,
        val errorMessage: String = "",
    )

    private class ProgressFileRequestBody(
        private val file: File,
        private val contentType: okhttp3.MediaType,
        private val onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)?,
    ) : okhttp3.RequestBody() {
        override fun contentType() = contentType
        override fun contentLength() = file.length()
        override fun writeTo(sink: okio.BufferedSink) {
            val total = contentLength().coerceAtLeast(1L)
            var written = 0L
            var lastReported = 0L
            val buf = ByteArray(64 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    sink.write(buf, 0, read)
                    written += read
                    if (onProgress != null && (written - lastReported >= 256 * 1024 || written >= total)) {
                        lastReported = written
                        onProgress.invoke(written, total)
                    }
                }
            }
        }
    }

    internal suspend fun sendFileViaBotApiStreaming(
        chatId: Long,
        topicId: Long?,
        file: File,
        cleanFilename: String,
        caption: String,
        botToken: String = normalizedBotToken(),
        baseUrl: String = botBaseUrl,
        onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null,
    ): BotSendDocumentResult = withContext(Dispatchers.IO) {
        val cleanTok = botToken.trim()
        if (cleanTok.isBlank()) {
            return@withContext BotSendDocumentResult(ok = false, errorMessage = "Bot Token não configurado")
        }
        if (!file.exists() || file.length() <= 0L) {
            return@withContext BotSendDocumentResult(ok = false, errorMessage = "Arquivo vazio")
        }
        try {
            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId.toString())
                .addFormDataPart("disable_notification", "true")
                .addFormDataPart("caption", caption)
            if (topicId != null && topicId > 1L) {
                bodyBuilder.addFormDataPart("message_thread_id", topicId.toString())
            }
            bodyBuilder.addFormDataPart(
                "document",
                cleanFilename,
                ProgressFileRequestBody(file, "application/octet-stream".toMediaType(), onProgress),
            )
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/bot$cleanTok/sendDocument")
                .post(bodyBuilder.build())
                .build()
            val client = Injekt.get<NetworkHelper>().client.newBuilder()
                .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(600, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(900, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            client.newCall(request).execute().use { res ->
                val raw = res.body.string()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (!res.isSuccessful || json == null || !json.optBoolean("ok")) {
                    val desc = redactSecrets(json?.optString("description").orEmpty().ifBlank { "HTTP ${res.code}" })
                    return@withContext BotSendDocumentResult(ok = false, errorMessage = desc)
                }
                val result = json.optJSONObject("result")
                val doc = result?.optJSONObject("document")
                val msgId = result?.optLong("message_id", 0L) ?: 0L
                val remoteId = doc?.optString("file_id").orEmpty()
                val docSize = doc?.optLong("file_size", file.length()) ?: file.length()
                BotSendDocumentResult(
                    ok = msgId > 0L || remoteId.isNotBlank(),
                    messageId = msgId,
                    remoteFileId = remoteId,
                    fileSize = docSize,
                )
            }
        } catch (e: Exception) {
            BotSendDocumentResult(ok = false, errorMessage = redactSecrets(e.message ?: "Falha na Bot API"))
        }
    }

    private suspend fun ensureTdlibChatPrimed(targetChatId: Long): Boolean {
        val client = tdClient ?: return false
        val getChat = suspendCancellableCoroutine<TdApi.Object?> { cont ->
            client.send(TdApi.GetChat(targetChatId)) { if (cont.isActive) cont.resume(it) }
        }
        if (getChat is TdApi.Chat) {
            client.send(TdApi.OpenChat(targetChatId)) {}
            return true
        }
        val sgStr = targetChatId.toString()
        if (sgStr.startsWith("-100")) {
            val sgId = sgStr.removePrefix("-100").toLongOrNull() ?: return false
            val createRes = suspendCancellableCoroutine<TdApi.Object?> { cont ->
                client.send(TdApi.CreateSupergroupChat(sgId, true)) { if (cont.isActive) cont.resume(it) }
            }
            if (createRes is TdApi.Chat) {
                client.send(TdApi.OpenChat(targetChatId)) {}
                return true
            }
        }
        return false
    }

    internal fun buildBotSendDocumentRequest(
        botToken: String,
        chatId: Long,
        topicId: Long?,
        fileBytes: ByteArray,
        cleanFilename: String,
        caption: String,
        contentType: String = "application/octet-stream",
        baseUrl: String = botBaseUrl,
    ): Request {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId.toString())
            .addFormDataPart("disable_notification", "true")
            .addFormDataPart("caption", caption)
        if (topicId != null && topicId > 1L) {
            bodyBuilder.addFormDataPart("message_thread_id", topicId.toString())
        }
        bodyBuilder.addFormDataPart(
            "document",
            cleanFilename,
            fileBytes.toRequestBody(contentType.toMediaType()),
        )
        return Request.Builder()
            .url("${baseUrl.trimEnd('/')}/bot${botToken.trim()}/sendDocument")
            .post(bodyBuilder.build())
            .build()
    }

    /** Whether the TDlib native library is bundled in this build. */
    val isTdlibAvailable: Boolean
        get() = ensureTdlibLoaded()

    /**
     * The single TDLib client of this process.
     *
     * Two clients over the same data directory corrupt the session, so every feature shares this
     * instance instead of opening its own.
     */
    internal val sharedClient: Client?
        get() = if (ensureTdlibLoaded()) tdClient else null

    /** Chat configured for cloud storage; 0 when the user has not set one. */
    val configuredChatId: Long
        get() = preferences.chatId.get().trim().toLongOrNull() ?: 0L

    private fun ensureTdlibLoaded(): Boolean {
        tdlibAvailable?.let { return it }
        val available = runCatching { System.loadLibrary("tdjni") }.isSuccess
        tdlibAvailable = available
        if (!available) {
            logcat(LogPriority.WARN) {
                "Biblioteca nativa do Telegram ausente neste APK; a nuvem do Telegram fica indisponível."
            }
        }
        return available
    }

    private fun normalizedBotToken(): String {
        val raw = preferences.botToken.get().trim()
        return if (raw.startsWith("bot", ignoreCase = true)) raw.substring(3).trim() else raw
    }

    private fun redactSecrets(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val rawToken = preferences.botToken.get().trim()
        val normToken = normalizedBotToken()
        var redacted = BOT_TOKEN_REGEX.replace(text, "[REDACTED_TOKEN]")
        if (rawToken.length >= 8) redacted = redacted.replace(rawToken, "[REDACTED_TOKEN]")
        if (normToken.length >= 8) redacted = redacted.replace(normToken, "[REDACTED_TOKEN]")
        return redacted
    }

    private fun observePreferenceChanges() {
        runCatching {
            managerScope.launch {
                preferences.enableTelegramCloud.changes().drop(1).collectLatest { enabled ->
                    if (enabled) {
                        initializeTdlib()
                    }
                }
            }
            managerScope.launch {
                preferences.botToken.changes().drop(1).collectLatest {
                    val newToken = normalizedBotToken()
                    if (!preferences.enableTelegramCloud.get() || newToken.isBlank()) return@collectLatest
                    if (tdClient == null) {
                        initializeTdlib()
                    } else if (!isAuthReady.value) {
                        authenticateBotToken(newToken)
                    } else if (activeBotToken.isNotBlank() && activeBotToken != newToken) {
                        isAuthReady.value = false
                        tdClient?.send(TdApi.LogOut()) {}
                    }
                }
            }
        }
    }

    private fun authenticateBotToken(token: String) {
        if (token.isBlank()) return
        activeBotToken = token
        tdClient?.send(TdApi.CheckAuthenticationBotToken(token)) { authResult ->
            if (authResult is TdApi.Error) {
                val safeMsg = redactSecrets(authResult.message)
                logcat(LogPriority.ERROR) { "Erro na autenticacao do Bot: $safeMsg" }
                showNotification("Nuvem Telegram", "Erro de Token: $safeMsg", ongoing = false)
            }
        }
    }

    @Synchronized
    fun initializeTdlib() {
        if (tdClient != null) return
        if (!ensureTdlibLoaded()) return
        // Suppress TDLib native C++ (I DLTD) info logging before client creation so bot tokens,
        // api_hash, and phone credentials are never dumped to Android logcat.
        runCatching { Client.execute(TdApi.SetLogVerbosityLevel(0)) }
        runCatching { Client.execute(TdApi.SetLogStream(TdApi.LogStreamEmpty())) }
        tdClient = runCatching { Client.create(this, null, null) }
            .onFailure { error ->
                logcat(LogPriority.ERROR, error) { "Falha ao iniciar o TDLib" }
            }
            .getOrNull()
    }

    fun releaseDownloadedFile(path: String, fileId: Int = 0) {
        if (path.isBlank()) return
        val file = File(path)
        if (file.absolutePath.startsWith(context.cacheDir.absolutePath)) {
            file.delete()
        } else if (fileId != 0) {
            tdClient?.send(TdApi.DeleteFile(fileId)) {}
        }
    }

    /**
     * Registers one waiter for a TDLib file download. Several callers may wait on the
     * same file, so waiters are keyed by a per-request token instead of by [fileId].
     */
    private fun registerPendingDownload(fileId: Int, completer: CompletableDeferred<String>): Long {
        val token = downloadRequestTokens.incrementAndGet()
        pendingDownloads.computeIfAbsent(fileId) { ConcurrentHashMap() }[token] = completer
        return token
    }

    private fun unregisterPendingDownload(fileId: Int, token: Long) {
        val waiters = pendingDownloads[fileId] ?: return
        waiters.remove(token)
        if (waiters.isEmpty()) {
            pendingDownloads.remove(fileId, waiters)
        }
    }

    /**
     * Aborts the underlying TDLib download when the last waiter gave up on it.
     */
    private fun cancelPendingTdDownload(fileId: Int) {
        if (pendingDownloads[fileId]?.isNotEmpty() == true) return
        tdClient?.send(TdApi.CancelDownloadFile(fileId, false)) { result ->
            if (result is TdApi.Error) {
                logcat(LogPriority.WARN) { "Falha ao cancelar download TDLib $fileId: ${result.message}" }
            }
        }
    }

    fun showNotification(
        title: String,
        text: String,
        progress: Int = 0,
        max: Int = 0,
        ongoing: Boolean = false,
        autoDismiss: Boolean = false
    ) {
        try {
            val notificationManager = androidx.core.app.NotificationManagerCompat.from(context)
            val builder = androidx.core.app.NotificationCompat.Builder(context, "downloader_progress_channel")
                .setContentTitle(title)
                .setContentText(redactSecrets(text))
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW)
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)

            if (max > 0) {
                builder.setProgress(max, progress, progress == 0)
            } else {
                builder.setProgress(0, 0, false)
            }

            if (autoDismiss) {
                builder.setTimeoutAfter(3000)
            }

            notificationManager.notify(889911, builder.build())
        } catch (_: SecurityException) {
            logcat(LogPriority.ERROR) { "Sem permissao de notificacao para a Nuvem Telegram" }
        } catch (_: Throwable) {
            // Headless unit test contexts may not provide a NotificationManager service.
        }
    }

    private fun finishUploadNotification(title: String, text: String) {
        showNotification(
            title = title,
            text = text,
            progress = 0,
            max = 0,
            ongoing = false,
            autoDismiss = true,
        )
    }

    override fun onResult(update: TdApi.Object?) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> {
                when (update.authorizationState) {
                    is TdApi.AuthorizationStateWaitTdlibParameters -> {
                        val parameters = TdApi.SetTdlibParameters().apply {
                            databaseDirectory = File(context.filesDir, "tdlib_v2").absolutePath
                            useMessageDatabase = true
                            useChatInfoDatabase = true
                            useFileDatabase = true
                            useSecretChats = false
                            apiId = this@TelegramCloudManager.apiId
                            apiHash = this@TelegramCloudManager.apiHash
                            systemLanguageCode = "pt"
                            deviceModel = "Android"
                            applicationVersion = "Nox-Cloud-1.0"
                        }
                        tdClient?.send(parameters) { result ->
                            if (result is TdApi.Error) {
                                logcat(LogPriority.ERROR) { "Erro SetTdlibParameters: ${redactSecrets(result.message)}" }
                            }
                        }
                    }
                    is TdApi.AuthorizationStateWaitPhoneNumber -> {
                        val botToken = normalizedBotToken()
                        if (botToken.isNotBlank()) {
                            authenticateBotToken(botToken)
                        } else {
                            logcat(LogPriority.ERROR) { "Bot Token nao configurado!" }
                        }
                    }
                    is TdApi.AuthorizationStateReady -> {
                        logcat(LogPriority.INFO) { "TDLib Ready! Autenticado com sucesso." }
                        isAuthReady.value = true

                        val chatIdString = preferences.chatId.get()
                        val targetChatId = chatIdString.toLongOrNull()
                        if (targetChatId != null) {
                            tdClient?.send(TdApi.OpenChat(targetChatId)) { openRes ->
                                logcat(LogPriority.INFO) { "Chat aberto no TDLib: $openRes" }
                            }
                        }
                    }
                    is TdApi.AuthorizationStateClosed -> {
                        synchronized(this) {
                            tdClient = null
                        }
                        isAuthReady.value = false
                        if (preferences.enableTelegramCloud.get() && normalizedBotToken().isNotBlank()) {
                            initializeTdlib()
                        }
                    }
                }
            }
            is TdApi.UpdateFile -> {
                val file = update.file
                if (file.local.isDownloadingCompleted && file.local.path.isNotBlank()) {
                    val f = File(file.local.path)
                    if (f.exists() && f.length() > 0L) {
                        // Complete every in-flight request waiting on this file.
                        pendingDownloads.remove(file.id)?.values?.forEach { completer ->
                            completer.complete(file.local.path)
                        }
                    }
                }
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                val oldMessageId = update.oldMessageId
                val realMessage = update.message
                val realMessageId = realMessage.id
                val targetChatId = realMessage.chatId
                val pending = removePendingUpload(targetChatId, oldMessageId)
                cleanupStagedFile(pending?.tempFile)
                val doc = (realMessage.content as? TdApi.MessageDocument)?.document?.document
                val realFileId = doc?.id ?: 0
                val realRemoteId = doc?.remote?.id ?: ""
                val docSize = maxOf(doc?.size ?: 0L, doc?.expectedSize ?: 0L)
                val hasValidRemoteDocument = doc != null && docSize > 0L && realRemoteId.isNotBlank()

                logcat(LogPriority.INFO) { "Upload finalizado pelo Telegram. Real ID: $realMessageId" }
                finishUploadNotification("Nuvem Telegram", "Upload concluído!")

                managerScope.launch {
                    val effectiveChapterName = if (pending?.chapter != null) {
                        if (pending.isTranslated) "${pending.chapter.name} [Traduzido]" else pending.chapter.name
                    } else {
                        "#$realMessageId"
                    }
                    if (pending?.manga != null && pending.chapter != null) {
                        registerInIndex(
                            mangaTitle = pending.manga.title,
                            description = pending.manga.description ?: "",
                            coverUrl = pending.manga.thumbnailUrl ?: "",
                            chapterName = effectiveChapterName,
                            messageId = realMessageId,
                            fileId = realFileId,
                            remoteFileId = realRemoteId,
                            isNovel = pending.isNovel,
                            chatId = targetChatId,
                        )
                    } else {
                        updateMessageIdInIndex(oldMessageId, realMessageId, realFileId, realRemoteId, targetChatId)
                    }

                    val bothKey = if (pending?.manga != null && pending.chapter != null) {
                        pending.manga.id to pending.chapter.id
                    } else null
                    val bothState = bothKey?.let { awaitingOriginalForBoth[it] }
                    val verifyShaNeeded = pending != null &&
                        pending.expectedSha256.isNotBlank() &&
                        (
                            pending.isLocalSourceOriginal ||
                                ((pending.allowDeleteLocal || bothState != null) && preferences.deleteLocalAfterUpload.get())
                            )

                    var localDeleted = false
                    var confirmedRecoverable = false
                    var integrityMatched = !pending?.isLocalSourceOriginal.orFalse()
                    if (hasValidRemoteDocument) {
                        confirmedRecoverable = verifyRemoteRecoverabilityAndIntegrity(
                            chatId = targetChatId,
                            messageId = realMessageId,
                            remoteFileId = realRemoteId,
                            expectedSize = docSize,
                        )
                        if (confirmedRecoverable && verifyShaNeeded) {
                            integrityMatched = verifyRemoteSha256Integrity(realRemoteId, pending.expectedSha256)
                        }
                    } else if (verifyShaNeeded) {
                        integrityMatched = false
                    }

                    val canTriggerImmediateDelete = if (pending != null && pending.allowDeleteLocal && preferences.deleteLocalAfterUpload.get()) {
                        if (bothState != null && pending.isTranslated) {
                            bothState.originalCompleted && !bothState.originalFailed
                        } else {
                            true
                        }
                    } else false

                    if (bothKey != null && bothState != null && pending != null) {
                        if (!pending.isTranslated) {
                            val updatedBoth = if (confirmedRecoverable && integrityMatched) {
                                bothState.copy(originalCompleted = true)
                            } else {
                                bothState.copy(originalFailed = true)
                            }
                            awaitingOriginalForBoth[bothKey] = updatedBoth
                            if (updatedBoth.originalCompleted &&
                                updatedBoth.translatedCompleted &&
                                updatedBoth.pendingDeleteOriginal != null &&
                                preferences.deleteLocalAfterUpload.get()
                            ) {
                                val deletedExtra = runCatching { updatedBoth.pendingDeleteOriginal.delete() }.getOrDefault(false)
                                if (deletedExtra) {
                                    localDeleted = true
                                    if (!pending.isNovel && updatedBoth.pendingDeleteManga != null && updatedBoth.pendingDeleteChapter != null) {
                                        runCatching {
                                            Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>()
                                                .removeChapter(updatedBoth.pendingDeleteChapter, updatedBoth.pendingDeleteManga)
                                        }.onFailure { err ->
                                            logcat(LogPriority.ERROR, err) { "Erro ao atualizar cache de download (BOTH)" }
                                        }
                                    }
                                }
                                awaitingOriginalForBoth.remove(bothKey)
                            } else if (updatedBoth.originalFailed || updatedBoth.translatedCompleted) {
                                awaitingOriginalForBoth.remove(bothKey)
                            }
                        } else {
                            if (confirmedRecoverable && integrityMatched && !bothState.originalCompleted && !bothState.originalFailed) {
                                awaitingOriginalForBoth[bothKey] = bothState.copy(
                                    translatedCompleted = true,
                                    pendingDeleteOriginal = pending.onVerifiedDeleteExtraFile,
                                    pendingDeleteManga = pending.manga,
                                    pendingDeleteChapter = pending.chapter,
                                )
                            } else {
                                awaitingOriginalForBoth.remove(bothKey)
                            }
                        }
                    }

                    if (canTriggerImmediateDelete && pending != null) {
                        if (hasValidRemoteDocument && confirmedRecoverable && integrityMatched) {
                            localDeleted = runCatching { pending.file.delete() }.getOrDefault(false)
                            val extraDeleted = pending.onVerifiedDeleteExtraFile?.let { extra ->
                                runCatching { extra.delete() }.getOrDefault(false)
                            } ?: false
                            if (extraDeleted) localDeleted = true
                            logcat(LogPriority.INFO) { "Recuperabilidade e integridade confirmadas; arquivo local removido: $localDeleted" }
                            if (localDeleted && !pending.isNovel && pending.manga != null && pending.chapter != null && !pending.isLocalSourceOriginal) {
                                try {
                                    val downloadCache = Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>()
                                    downloadCache.removeChapter(pending.chapter, pending.manga)
                                } catch (e: Exception) {
                                    logcat(LogPriority.ERROR, e) { "Erro ao atualizar cache de download" }
                                }
                            }
                        } else {
                            logcat(LogPriority.WARN) { "Arquivo local PRESERVADO por segurança: recuperabilidade/integridade não confirmadas (size=$docSize)" }
                            showNotification(
                                "Nuvem Telegram",
                                "Arquivo local mantido por segurança: recuperabilidade/integridade não confirmadas.",
                                autoDismiss = true,
                            )
                        }
                    } else if (pending != null && !pending.allowDeleteLocal) {
                        logcat(LogPriority.INFO) { "Arquivo local preservado (allowDeleteLocal=false aguardando variante complementar)" }
                    } else if (bothState != null && pending?.isTranslated == true && !bothState.originalCompleted) {
                        logcat(LogPriority.INFO) { "Original local preservado (aguardando confirmação de recuperabilidade do envio ORIGINAL no modo BOTH)" }
                    }

                    if (hasValidRemoteDocument && pending != null && pending.expectedSha256.isNotBlank()) {
                        recordLocalSyncedHash(
                            LocalSyncedHashRecord(
                                dedupKey = buildLocalDedupKey(pending.manga?.title.orEmpty(), pending.chapter?.name.orEmpty()),
                                sha256 = pending.expectedSha256,
                                sizeBytes = docSize,
                                seriesTitle = pending.manga?.title.orEmpty(),
                                chapterName = pending.chapter?.name.orEmpty(),
                                messageId = realMessageId,
                                remoteFileId = realRemoteId,
                                recoverable = confirmedRecoverable,
                            ),
                        )
                    }

                    pending?.queueItemId?.let { qId ->
                        updateLocalQueueItemStatus(
                            itemId = qId,
                            status = if (hasValidRemoteDocument) "COMPLETED" else "FAILED",
                            recoverable = confirmedRecoverable,
                            localPreserved = !localDeleted,
                            errorReason = if (hasValidRemoteDocument) "" else "Documento remoto não confirmado",
                        )
                    }

                    recordTransferHistory(
                        CloudTransferRecord(
                            id = "${targetChatId}_$realMessageId",
                            title = pending?.manga?.title ?: "Capítulo",
                            chapterName = effectiveChapterName,
                            status = if (hasValidRemoteDocument) "COMPLETED" else "FAILED",
                            sizeBytes = docSize,
                            localPreserved = !localDeleted,
                            recoverable = confirmedRecoverable,
                            errorReason = if (!confirmedRecoverable && docSize > BOT_API_MAX_GETFILE_BYTES) {
                                "Arquivo acima do limite HTTP getFile (20 MB); mantido localmente por segurança"
                            } else if (!hasValidRemoteDocument) {
                                "Documento remoto não confirmado"
                            } else {
                                ""
                            },
                            chatId = (pending?.chatId?.takeIf { it != 0L } ?: targetChatId).toString(),
                            topicId = pending?.topicId,
                            topicTitle = pending?.topicTitle.orEmpty(),
                            artifactKind = if (pending?.isTranslated == true) "TRANSLATED" else "ORIGINAL",
                        ),
                    )
                }
            }
            is TdApi.UpdateMessageSendFailed -> {
                val messageId = update.oldMessageId
                val chatId = update.message.chatId
                val pending = removePendingUpload(chatId, messageId)
                cleanupStagedFile(pending?.tempFile)
                if (pending?.manga != null && pending.chapter != null) {
                    val bKey = pending.manga.id to pending.chapter.id
                    awaitingOriginalForBoth[bKey]?.let { st ->
                        if (!pending.isTranslated) {
                            awaitingOriginalForBoth[bKey] = st.copy(originalFailed = true)
                        } else {
                            awaitingOriginalForBoth.remove(bKey)
                        }
                    }
                }
                val failReason = redactSecrets(update.error?.message).ifBlank {
                    "Falha confirmada pelo Telegram no envio"
                }.let { base ->
                    if (pending?.topicId != null) {
                        "Falha estrita no tópico #${pending.topicId}: $base (sem fallback silencioso)"
                    } else {
                        "$base (arquivo local preservado)"
                    }
                }
                logcat(LogPriority.ERROR) { "Falha confirmada pelo Telegram no envio da mensagem: $failReason" }
                finishUploadNotification("Nuvem Telegram", "Erro no upload")
                if (pending != null) {
                    managerScope.launch {
                        pending.queueItemId?.let { qId ->
                            updateLocalQueueItemStatus(
                                itemId = qId,
                                status = "FAILED",
                                localPreserved = true,
                                errorReason = failReason,
                            )
                        }
                        recordTransferHistory(
                            CloudTransferRecord(
                                id = "fail_$messageId",
                                title = pending.manga?.title ?: "Capítulo",
                                chapterName = pending.chapter?.name ?: "#$messageId",
                                status = "FAILED",
                                sizeBytes = runCatching { pending.file.length() }.getOrDefault(0L),
                                localPreserved = true,
                                recoverable = false,
                                errorReason = failReason,
                                chatId = pending.chatId.takeIf { it != 0L }?.toString().orEmpty(),
                                topicId = pending.topicId,
                                topicTitle = pending.topicTitle,
                                artifactKind = if (pending.isTranslated) "TRANSLATED" else "ORIGINAL",
                            ),
                        )
                    }
                }
            }
        }
    }

    // ==========================================
    // INDICE LOCAL DE OBRAS SALVAS NA NUVEM
    // ==========================================

    private fun getIndexDir(): File? = runCatching { context.filesDir }.getOrNull()?.takeIf { !it.path.isNullOrEmpty() }
    private fun getIndexFile(): File? = getIndexDir()?.let { File(it, INDEX_FILENAME) }
    private fun getBackupIndexFile(): File? = getIndexDir()?.let { File(it, "$INDEX_FILENAME.bak") }

    fun getCloudIndex(): List<CloudManga> {
        cachedCloudIndex?.let { return it }

        val primaryFile = getIndexFile() ?: run {
            cachedCloudIndex = emptyList()
            _cloudIndexFlow.value = emptyList()
            return emptyList()
        }
        val backupFile = getBackupIndexFile()

        val parsed = parseIndexFile(primaryFile)
        if (parsed != null) {
            cachedCloudIndex = parsed
            return parsed
        }

        if (backupFile != null && backupFile.exists()) {
            logcat(LogPriority.WARN) { "Índice primário inacessível ou corrompido; recuperando do backup .bak" }
            val backupParsed = parseIndexFile(backupFile)
            if (backupParsed != null) {
                cachedCloudIndex = backupParsed
                return backupParsed
            }
        }

        cachedCloudIndex = emptyList()
        _cloudIndexFlow.value = emptyList()
        return emptyList()
    }

    private fun parseIndexFile(file: File): List<CloudManga>? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val jsonString = file.readText()
            val array = JSONArray(jsonString)
            val list = mutableListOf<CloudManga>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val chaptersArray = obj.getJSONArray("chapters")
                val chapters = mutableListOf<CloudChapter>()
                for (j in 0 until chaptersArray.length()) {
                    val cObj = chaptersArray.getJSONObject(j)
                    chapters.add(
                        CloudChapter(
                            name = cObj.getString("name"),
                            messageId = cObj.optLong("messageId", 0L),
                            fileId = cObj.optInt("fileId", 0),
                            remoteFileId = cObj.optString("remoteFileId", ""),
                            date = cObj.optLong("date", 0L),
                            chatId = cObj.optLong("chatId", 0L),
                        ),
                    )
                }
                list.add(
                    CloudManga(
                        title = obj.getString("title"),
                        description = obj.optString("description", ""),
                        coverUrl = obj.optString("coverUrl", ""),
                        chapters = chapters,
                        isNovel = obj.optBoolean("isNovel", false),
                    ),
                )
            }
            list
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Erro ao ler arquivo de índice: ${file.name}" }
            null
        }
    }

    private fun internalSaveCloudIndex(list: List<CloudManga>, syncRemote: Boolean = true) {
        try {
            val array = JSONArray()
            for (manga in list) {
                val obj = JSONObject().apply {
                    put("title", manga.title)
                    put("description", manga.description)
                    put("coverUrl", manga.coverUrl)
                    put("isNovel", manga.isNovel)
                    val cArray = JSONArray()
                    for (chap in manga.chapters) {
                        cArray.put(
                            JSONObject().apply {
                                put("name", chap.name)
                                put("messageId", chap.messageId)
                                put("fileId", chap.fileId)
                                put("remoteFileId", chap.remoteFileId)
                                put("date", chap.date)
                                put("chatId", chap.chatId)
                            },
                        )
                    }
                    put("chapters", cArray)
                }
                array.put(obj)
            }

            val targetFile = getIndexFile() ?: return
            val backupFile = getBackupIndexFile() ?: return
            val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")

            tempFile.writeText(array.toString(2))

            if (targetFile.exists()) {
                targetFile.copyTo(backupFile, overwrite = true)
            }

            if (!tempFile.renameTo(targetFile)) {
                targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
            }
            cachedCloudIndex = list.toList()
            _cloudIndexFlow.value = list.toList()

            if (syncRemote && list.isNotEmpty()) {
                scheduleRemoteIndexUpload()
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Erro ao salvar telegram_cloud_index.json atomicamente" }
        }
    }

    private fun scheduleRemoteIndexUpload() {
        remoteIndexUploadJob?.cancel()
        remoteIndexUploadJob = managerScope.launch {
            delay(4_000L)
            uploadRemoteIndexSnapshot()
        }
    }

    internal suspend fun uploadRemoteIndexSnapshot() = withContext(Dispatchers.IO) {
        val botToken = normalizedBotToken()
        val chatId = preferences.chatId.get().trim()
        val indexFile = getIndexFile() ?: return@withContext
        if (!preferences.enableTelegramCloud.get() || botToken.isBlank() || chatId.isBlank() || !indexFile.exists() || indexFile.length() == 0L) {
            return@withContext
        }
        // On forum supergroups, sending without message_thread_id posts and pins into General (topic #1).
        // Preserve General untouched; rely on local atomic index + topic-level storage on forums.
        if (preferences.cloudChatIsForum.get()) {
            logcat(LogPriority.INFO) {
                "Grupo é fórum; snapshot remoto telegram_cloud_index.json omitido para não poluir o tópico Geral (#1)."
            }
            return@withContext
        }
        try {
            val client = Injekt.get<NetworkHelper>().client
            val mediaType = "application/json".toMediaType()
            val existingMsgId = preferences.lastIndexMessageId.get()

            if (existingMsgId > 0L) {
                val mediaJson = JSONObject()
                    .put("type", "document")
                    .put("media", "attach://index_doc")
                    .put("caption", "")
                    .toString()
                val editBody = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("chat_id", chatId)
                    .addFormDataPart("message_id", existingMsgId.toString())
                    .addFormDataPart("media", mediaJson)
                    .addFormDataPart("index_doc", INDEX_FILENAME, indexFile.asRequestBody(mediaType))
                    .build()
                    val editReq = Request.Builder()
                        .url("$botBaseUrl/bot$botToken/editMessageMedia")
                        .post(editBody)
                        .build()
                client.newCall(editReq).execute().use { res ->
                    if (res.isSuccessful) {
                        val resJson = runCatching { JSONObject(res.body.string()) }.getOrNull()
                        if (resJson?.optBoolean("ok") == true) {
                            return@withContext
                        }
                    }
                }
            }

            val sendBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId)
                .addFormDataPart("disable_notification", "true")
                .addFormDataPart("document", INDEX_FILENAME, indexFile.asRequestBody(mediaType))
                .build()
            val sendReq = Request.Builder()
                .url("$botBaseUrl/bot$botToken/sendDocument")
                .post(sendBody)
                .build()
            client.newCall(sendReq).execute().use { res ->
                if (!res.isSuccessful) return@withContext
                val resJson = JSONObject(res.body.string())
                if (!resJson.optBoolean("ok")) return@withContext
                val newMsgId = resJson.optJSONObject("result")?.optLong("message_id", 0L) ?: 0L
                if (newMsgId > 0L) {
                    preferences.lastIndexMessageId.set(newMsgId)
                    val pinReq = Request.Builder()
                        .url("$botBaseUrl/bot$botToken/pinChatMessage?chat_id=$chatId&message_id=$newMsgId&disable_notification=true")
                        .get()
                        .build()
                    runCatching { client.newCall(pinReq).execute().close() }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "Falha ao atualizar snapshot remoto do índice: ${redactSecrets(e.message)}" }
        }
    }

    private suspend fun fetchRemoteIndexSnapshot(targetChatId: Long): List<CloudManga>? = withContext(Dispatchers.IO) {
        val botToken = normalizedBotToken()
        if (botToken.isBlank() || targetChatId == 0L) return@withContext null
        try {
            val client = Injekt.get<NetworkHelper>().client
            val req = Request.Builder()
                .url("$botBaseUrl/bot$botToken/getChat?chat_id=$targetChatId")
                .get()
                .build()
            val bodyString = client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                res.body.string()
            }
            val json = JSONObject(bodyString)
            if (!json.optBoolean("ok")) return@withContext null
            val pinned = json.optJSONObject("result")?.optJSONObject("pinned_message") ?: return@withContext null
            val pinnedCaption = pinned.optString("caption", "")
            val docObj = pinned.optJSONObject("document") ?: return@withContext null
            val fileName = docObj.optString("file_name", "")
            if (!isIndexSnapshotMessage(pinnedCaption, fileName)) {
                return@withContext null
            }
            val remoteFileId = docObj.optString("file_id", "")
            if (remoteFileId.isBlank()) return@withContext null
            val pinnedMsgId = pinned.optLong("message_id", 0L)
            if (pinnedMsgId > 0L) {
                preferences.lastIndexMessageId.set(pinnedMsgId)
            }
            val tempIndex = File(context.cacheDir, "tg_remote_index_${System.currentTimeMillis()}.json")
            try {
                if (downloadViaBotApi(remoteFileId, tempIndex)) {
                    return@withContext parseIndexFile(tempIndex)?.map { manga ->
                        manga.copy(
                            chapters = manga.chapters.map { chapter ->
                                if (chapter.chatId == 0L) chapter.copy(chatId = targetChatId) else chapter
                            }.toMutableList(),
                        )
                    }
                }
            } finally {
                tempIndex.delete()
            }
            null
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "Falha ao buscar índice remoto no Telegram: ${redactSecrets(e.message)}" }
            null
        }
    }

    suspend fun saveCloudIndex(list: List<CloudManga>, syncRemote: Boolean = true) = indexMutex.withLock {
        withContext(Dispatchers.IO) {
            internalSaveCloudIndex(list, syncRemote = syncRemote)
        }
    }

    suspend fun clearCloudIndex() = indexMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val file = getIndexFile()
                if (file != null && file.exists()) {
                    file.delete()
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Erro ao limpar índice da nuvem" }
            }
        }
    }

    suspend fun removeChapterFromIndex(mangaTitle: String, chapterName: String) = indexMutex.withLock {
        withContext(Dispatchers.IO) {
            val current = getCloudIndex().toMutableList()
            val manga = current.find { it.title.equals(mangaTitle, ignoreCase = true) } ?: return@withContext
            manga.chapters.removeAll { it.name.equals(chapterName, ignoreCase = true) }
            if (manga.chapters.isEmpty()) {
                current.remove(manga)
            }
            internalSaveCloudIndex(current)
        }
    }

    suspend fun updateMessageIdInIndex(
        oldMessageId: Long,
        realMessageId: Long,
        fileId: Int,
        remoteFileId: String,
        chatId: Long = 0L,
    ) = indexMutex.withLock {
        withContext(Dispatchers.IO) {
            val current = getCloudIndex().toMutableList()
            var modified = false
            for (manga in current) {
                for (i in manga.chapters.indices) {
                    val ch = manga.chapters[i]
                    if (ch.messageId == oldMessageId && (chatId == 0L || ch.chatId == 0L || ch.chatId == chatId)) {
                        manga.chapters[i] = ch.copy(
                            messageId = realMessageId,
                            fileId = if (fileId != 0) fileId else ch.fileId,
                            remoteFileId = if (remoteFileId.isNotBlank()) remoteFileId else ch.remoteFileId,
                            date = System.currentTimeMillis(),
                            chatId = if (chatId != 0L) chatId else ch.chatId,
                        )
                        modified = true
                    }
                }
            }
            if (modified) {
                internalSaveCloudIndex(current)
            }
        }
    }

    suspend fun registerInIndex(
        mangaTitle: String,
        description: String,
        coverUrl: String,
        chapterName: String,
        messageId: Long,
        fileId: Int,
        remoteFileId: String,
        isNovel: Boolean = false,
        chatId: Long = 0L,
    ) = indexMutex.withLock {
        withContext(Dispatchers.IO) {
            val current = getCloudIndex().toMutableList()
            var manga = current.find { it.title.equals(mangaTitle, ignoreCase = true) }
            if (manga == null) {
                manga = CloudManga(
                    title = mangaTitle,
                    description = description,
                    coverUrl = coverUrl,
                    isNovel = isNovel,
                )
                current.add(manga)
            } else {
                var mIdx = current.indexOf(manga)
                if (manga.description.isBlank() && description.isNotBlank()) {
                    manga = manga.copy(description = description)
                    current[mIdx] = manga
                }
                if (manga.coverUrl.isBlank() && coverUrl.isNotBlank()) {
                    mIdx = current.indexOf(manga)
                    manga = manga.copy(coverUrl = coverUrl)
                    current[mIdx] = manga
                }
                if (!manga.isNovel && isNovel) {
                    mIdx = current.indexOf(manga)
                    manga = manga.copy(isNovel = true)
                    current[mIdx] = manga
                }
            }
            val existingIndex = manga.chapters.indexOfFirst { it.name.equals(chapterName, ignoreCase = true) }
            val chapterObj = CloudChapter(
                name = chapterName,
                messageId = messageId,
                fileId = fileId,
                remoteFileId = remoteFileId,
                date = System.currentTimeMillis(),
                chatId = chatId,
            )
            if (existingIndex >= 0) {
                val old = manga.chapters[existingIndex]
                manga.chapters[existingIndex] = CloudChapter(
                    name = chapterName,
                    messageId = if (messageId != 0L) messageId else old.messageId,
                    fileId = if (fileId != 0) fileId else old.fileId,
                    remoteFileId = if (remoteFileId.isNotBlank()) remoteFileId else old.remoteFileId,
                    date = System.currentTimeMillis(),
                    chatId = if (chatId != 0L) chatId else old.chatId,
                )
            } else {
                manga.chapters.add(chapterObj)
            }

            manga.chapters.sortBy { chap ->
                val numStr = chap.name.replace(Regex("""[^0-9.]"""), "")
                numStr.toFloatOrNull() ?: 999999f
            }

            internalSaveCloudIndex(current)
        }
    }

    private suspend fun awaitTdlibReady(timeoutMillis: Long = 15_000L): Boolean {
        if (tdClient == null) initializeTdlib()
        return withTimeoutOrNull(timeoutMillis) {
            isAuthReady.first { it }
            true
        } ?: false
    }

    private suspend fun deleteTelegramMessages(chatId: Long, messageIds: List<Long>): Boolean {
        if (chatId == 0L || messageIds.isEmpty()) return messageIds.isEmpty()
        val client = tdClient
        if (client != null && isAuthReady.value) {
            val tdOk = try {
                val result = suspendCancellableCoroutine<TdApi.Object?> { cont ->
                    client.send(TdApi.DeleteMessages(chatId, messageIds.toLongArray(), true)) { response ->
                        if (cont.isActive) cont.resume(response)
                    }
                }
                result is TdApi.Ok
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Falha ao solicitar exclusão de mensagens no Telegram" }
                false
            }
            if (tdOk) return true
        }
        val botToken = normalizedBotToken()
        if (botToken.isNotBlank()) {
            return deleteMessagesViaBotApi(chatId, messageIds, botToken)
        }
        return false
    }

    private suspend fun deleteMessagesViaBotApi(
        chatId: Long,
        messageIds: List<Long>,
        botToken: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val client = Injekt.get<NetworkHelper>().client
        for (rawId in messageIds) {
            val botMsgId = if (rawId >= (1L shl 20) && (rawId and 0xFFFFFL) == 0L) rawId ushr 20 else rawId
            val req = Request.Builder()
                .url("$botBaseUrl/bot$botToken/deleteMessage?chat_id=$chatId&message_id=$botMsgId")
                .get()
                .build()
            val deleted = runCatching {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body.string()
                    resp.isSuccessful && JSONObject(body).optBoolean("ok", false)
                }
            }.getOrDefault(false)
            if (!deleted) return@withContext false
        }
        true
    }

    suspend fun deleteChapter(mangaTitle: String, chapter: CloudChapter): Boolean = withContext(Dispatchers.IO) {
        val indexedChapter = indexMutex.withLock {
            val manga = getCloudIndex().firstOrNull { it.title.equals(mangaTitle, ignoreCase = true) } ?: return@withLock null
            manga.chapters.firstOrNull { it.name.equals(chapter.name, ignoreCase = true) }
        } ?: return@withContext false

        val fallbackChatId = TelegramCloudDestination
            .resolveDestination(preferences, mangaTitle = mangaTitle)
            ?.chatId ?: 0L
        val batches = buildTelegramDeletionBatches(listOf(indexedChapter), fallbackChatId)
            ?: return@withContext false
        val hasBot = normalizedBotToken().isNotBlank()
        if (batches.isNotEmpty() && !hasBot && !awaitTdlibReady(timeoutMillis = 15_000L)) {
            return@withContext false
        }
        for (batch in batches) {
            if (!deleteTelegramMessages(batch.chatId, batch.messageIds)) return@withContext false
        }

        indexMutex.withLock {
            val current = getCloudIndex().toMutableList()
            val manga = current.firstOrNull { it.title.equals(mangaTitle, ignoreCase = true) } ?: return@withLock true
            val chapterIndex = manga.chapters.indexOfFirst { it.name.equals(chapter.name, ignoreCase = true) }
            if (chapterIndex < 0) return@withLock true
            val latestChapter = manga.chapters[chapterIndex]
            if (latestChapter.messageId != indexedChapter.messageId || latestChapter.chatId != indexedChapter.chatId) {
                return@withLock false
            }
            manga.chapters.removeAt(chapterIndex)
            if (manga.chapters.isEmpty()) current.remove(manga)
            internalSaveCloudIndex(current)
            true
        }
    }

    suspend fun deleteManga(mangaTitle: String): Boolean = withContext(Dispatchers.IO) {
        val indexedManga = indexMutex.withLock {
            getCloudIndex().firstOrNull { it.title.equals(mangaTitle, ignoreCase = true) }
                ?.let { it.copy(chapters = it.chapters.toMutableList()) }
        } ?: return@withContext false

        val fallbackChatId = TelegramCloudDestination
            .resolveDestination(preferences, mangaTitle = mangaTitle)
            ?.chatId ?: 0L
        val batches = buildTelegramDeletionBatches(indexedManga.chapters, fallbackChatId)
            ?: return@withContext false
        val hasBot = normalizedBotToken().isNotBlank()
        if (batches.isNotEmpty() && !hasBot && !awaitTdlibReady(timeoutMillis = 15_000L)) {
            return@withContext false
        }
        for (batch in batches) {
            if (!deleteTelegramMessages(batch.chatId, batch.messageIds)) return@withContext false
        }

        indexMutex.withLock {
            val current = getCloudIndex().toMutableList()
            val latestManga = current.firstOrNull { it.title.equals(mangaTitle, ignoreCase = true) } ?: return@withLock true
            if (latestManga.chapters != indexedManga.chapters) return@withLock false
            current.remove(latestManga)
            internalSaveCloudIndex(current)
            true
        }
    }

    // ==========================================
    // UPLOAD DE CAPITULO (MANGA)
    // ==========================================

    private fun deferredKey(mangaId: Long, chapterId: Long): String = "${mangaId}_$chapterId"

    private fun computeFileSha256OrEmpty(file: File): String {
        if (!file.exists() || !file.isFile || file.length() !in 1L..BOT_API_MAX_GETFILE_BYTES) return ""
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(65_536)
            file.inputStream().use { inp ->
                var read = inp.read(buf)
                while (read > 0) {
                    digest.update(buf, 0, read)
                    read = inp.read(buf)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
    }

    private fun recoverDeferredOriginalFile(manga: Manga, chapter: Chapter, savedUri: String?): UniFile? {
        if (!savedUri.isNullOrBlank()) {
            val fromUri = runCatching { UniFile.fromUri(context, android.net.Uri.parse(savedUri)) }
                .getOrNull()
                ?.takeIf { it.exists() }
            if (fromUri != null) return fromUri
        }
        val provider = runCatching { Injekt.get<eu.kanade.tachiyomi.data.download.DownloadProvider>() }.getOrNull()
            ?: return null
        val source = runCatching { Injekt.get<tachiyomi.domain.source.service.SourceManager>().getOrStub(manga.source) }
            .getOrNull()
            ?: return null
        return provider.findChapterDir(chapter.name, chapter.scanlator, chapter.url, manga.title, source)
            ?.takeIf { it.exists() }
    }

    internal fun initBothTrackingForTest(mangaId: Long, chapterId: Long) {
        awaitingOriginalForBoth[mangaId to chapterId] = DeferredBothState()
    }

    fun getLocalDeferredPrefSizeForTest(): Int = runCatching { deferredPrefs.all.size }.getOrDefault(0)

    fun enqueueDeferredPostTranslationUpload(manga: Manga, chapter: Chapter, originalFile: UniFile) {
        if (!preferences.isWorkAutoSyncEnabled(manga.id)) return
        deferredTranslationUploads[manga.id to chapter.id] = DeferredTranslationUpload(
            manga = manga,
            chapter = chapter,
            originalFile = originalFile,
        )
        runCatching {
            deferredPrefs.edit().putString(deferredKey(manga.id, chapter.id), originalFile.uri.toString()).apply()
        }
    }

    suspend fun releaseDeferredOriginalUpload(manga: Manga, chapter: Chapter) {
        val inMemory = deferredTranslationUploads.remove(manga.id to chapter.id)
        val persistedUri = runCatching { deferredPrefs.getString(deferredKey(manga.id, chapter.id), null) }.getOrNull()
        runCatching { deferredPrefs.edit().remove(deferredKey(manga.id, chapter.id)).apply() }
        val originalFile = inMemory?.originalFile
            ?: if (persistedUri != null) recoverDeferredOriginalFile(manga, chapter, persistedUri) else null
        if (originalFile == null) return
        val pendingManga = inMemory?.manga ?: manga
        val pendingChapter = inMemory?.chapter ?: chapter
        val mode = TelegramTranslationUploadMode.fromPref(preferences.cloudTranslationUploadMode.get())
        if (mode == TelegramTranslationUploadMode.ORIGINAL ||
            mode == TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO ||
            mode == TelegramTranslationUploadMode.BOTH
        ) {
            uploadChapter(pendingManga, pendingChapter, originalFile)
        }
    }

    suspend fun buildMaterializedTranslatedCbz(manga: Manga, chapter: Chapter): File? = withContext(Dispatchers.IO) {
        val manager = runCatching { Injekt.get<eu.kanade.translation.TranslationManager>() }.getOrNull()
            ?: return@withContext null
        val (_, renderedPages) = manager.getRenderedChapterArchiveSource(manga, chapter) ?: return@withContext null
        if (renderedPages.isEmpty()) return@withContext null

        val cleanName = buildSuffixedCleanFilename(
            originalName = "${chapter.name}.cbz",
            mangaTitle = manga.title,
            chapterName = chapter.name,
            fallbackExtension = "cbz",
            suffix = " [Traduzido]",
        )
        val outFile = buildStagingFile(cleanName)
        val ok = runCatching {
            ZipOutputStream(outFile.outputStream().buffered()).use { zipOut ->
                renderedPages.forEachIndexed { idx, pageFile ->
                    val ext = pageFile.name.orEmpty().substringAfterLast('.', "webp").ifBlank { "webp" }
                    val entryName = "${(idx + 1).toString().padStart(4, '0')}.$ext"
                    zipOut.putNextEntry(ZipEntry(entryName))
                    pageFile.openInputStream().use { it.copyTo(zipOut) }
                    zipOut.closeEntry()
                }
            }
            outFile.exists() && outFile.length() > 0L
        }.getOrDefault(false)
        if (!ok) {
            cleanupStagedFile(outFile)
            return@withContext null
        }
        outFile
    }

    suspend fun handlePostTranslationUpload(
        manga: Manga,
        chapter: Chapter,
        translationSucceeded: Boolean,
    ) {
        val inMemory = deferredTranslationUploads.remove(manga.id to chapter.id)
        val persistedUri = runCatching { deferredPrefs.getString(deferredKey(manga.id, chapter.id), null) }.getOrNull()
        runCatching { deferredPrefs.edit().remove(deferredKey(manga.id, chapter.id)).apply() }
        val deferred = inMemory ?: persistedUri?.let { uriStr ->
            recoverDeferredOriginalFile(manga, chapter, uriStr)?.let { recovered ->
                DeferredTranslationUpload(manga = manga, chapter = chapter, originalFile = recovered)
            }
        } ?: return
        if (!preferences.isWorkAutoSyncEnabled(manga.id)) return
        val mode = TelegramTranslationUploadMode.fromPref(preferences.cloudTranslationUploadMode.get())
        val chapterTag = "${manga.title} - ${chapter.name}"

        when (mode) {
            TelegramTranslationUploadMode.ORIGINAL -> {
                uploadChapter(manga, chapter, deferred.originalFile, allowDeleteLocal = true, isTranslated = false)
            }
            TelegramTranslationUploadMode.TRANSLATED -> {
                if (!translationSucceeded) {
                    recordTransferHistory(
                        CloudTransferRecord(
                            id = "tr_fail_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                            title = manga.title,
                            chapterName = "${chapter.name} [Traduzido]",
                            status = "FAILED",
                            sizeBytes = 0L,
                            localPreserved = true,
                            errorReason = "Tradução não concluída; capítulo original preservado localmente.",
                            artifactKind = "TRANSLATED",
                        ),
                    )
                    return
                }
                val translatedCbz = buildMaterializedTranslatedCbz(manga, chapter)
                if (translatedCbz == null) {
                    recordTransferHistory(
                        CloudTransferRecord(
                            id = "tr_empty_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                            title = manga.title,
                            chapterName = "${chapter.name} [Traduzido]",
                            status = "FAILED",
                            sizeBytes = 0L,
                            localPreserved = true,
                            errorReason = "Imagens traduzidas pré-renderizadas indisponíveis para $chapterTag.",
                            artifactKind = "TRANSLATED",
                        ),
                    )
                    return
                }
                val uTranslated = UniFile.fromFile(translatedCbz)
                if (uTranslated == null) {
                    cleanupStagedFile(translatedCbz)
                    return
                }
                uploadChapter(
                    manga = manga,
                    chapter = chapter,
                    cbzFile = uTranslated,
                    allowDeleteLocal = true,
                    isTranslated = true,
                    stagedOwnedFile = translatedCbz,
                    onVerifiedDeleteExtraFile = deferred.originalFile,
                )
            }
            TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO,
            TelegramTranslationUploadMode.BOTH,
            -> {
                val pairKey = manga.id to chapter.id
                if (mode == TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO && !translationSucceeded) {
                    recordTransferHistory(
                        CloudTransferRecord(
                            id = "tr_fail_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                            title = manga.title,
                            chapterName = "${chapter.name} [Traduzido]",
                            status = "FAILED",
                            sizeBytes = 0L,
                            localPreserved = true,
                            errorReason = "Tradução não concluída; capítulo original preservado localmente.",
                            artifactKind = "TRANSLATED",
                        ),
                    )
                    return
                }
                if (translationSucceeded) {
                    awaitingOriginalForBoth[pairKey] = DeferredBothState()
                } else {
                    awaitingOriginalForBoth.remove(pairKey)
                }
                uploadChapter(
                    manga = manga,
                    chapter = chapter,
                    cbzFile = deferred.originalFile,
                    allowDeleteLocal = false,
                    isTranslated = false,
                )
                if (!translationSucceeded) {
                    recordTransferHistory(
                        CloudTransferRecord(
                            id = "tr_both_fail_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                            title = manga.title,
                            chapterName = "${chapter.name} [Traduzido]",
                            status = "FAILED",
                            sizeBytes = 0L,
                            localPreserved = true,
                            errorReason = "Original enviado; tradução falhou e original foi preservado.",
                            artifactKind = "TRANSLATED",
                        ),
                    )
                    return
                }
                val translatedCbz = buildMaterializedTranslatedCbz(manga, chapter)
                if (translatedCbz == null) {
                    awaitingOriginalForBoth.remove(pairKey)
                    return
                }
                val uTranslated = UniFile.fromFile(translatedCbz)
                if (uTranslated == null) {
                    awaitingOriginalForBoth.remove(pairKey)
                    cleanupStagedFile(translatedCbz)
                    return
                }
                uploadChapter(
                    manga = manga,
                    chapter = chapter,
                    cbzFile = uTranslated,
                    allowDeleteLocal = true,
                    isTranslated = true,
                    stagedOwnedFile = translatedCbz,
                    onVerifiedDeleteExtraFile = deferred.originalFile,
                )
            }
        }
    }

    private fun buildSuffixedCleanFilename(
        originalName: String?,
        mangaTitle: String,
        chapterName: String,
        fallbackExtension: String,
        suffix: String,
    ): String {
        val base = TelegramUploadNaming.buildCleanFilename(
            preferences = preferences,
            originalName = originalName,
            mangaTitle = mangaTitle,
            chapterName = chapterName,
            fallbackExtension = fallbackExtension,
        )
        if (suffix.isBlank()) return base
        val dot = base.lastIndexOf('.')
        return if (dot > 0) {
            base.substring(0, dot) + suffix + base.substring(dot)
        } else {
            base + suffix
        }
    }

    suspend fun resolveOrEnsureDestinationForUpload(
        manga: Manga,
        isNovel: Boolean,
        isTranslated: Boolean,
        overrideTopicId: Long? = null,
    ): ResolvedTelegramDestination? {
        val rawBase = TelegramCloudDestination.resolveDestination(preferences, manga.id, manga.title) ?: return null
        val base = if (overrideTopicId != null && overrideTopicId > 0L) {
            rawBase.copy(
                topicId = overrideTopicId,
                topicTitle = TelegramCloudDestination.loadKnownTopicsForChat(preferences, rawBase.chatId.toString())
                    .firstOrNull { it.topicId == overrideTopicId }
                    ?.title ?: rawBase.topicTitle,
                isWorkOverride = true,
            )
        } else {
            rawBase
        }
        val chatStr = base.chatId.toString()
        if (base.topicId != null || base.isWorkOverride) {
            if (TelegramCloudDestination.isTopicClosed(preferences, chatStr, base.topicId)) {
                logcat(LogPriority.WARN) {
                    "Tópico #${base.topicId} de '${manga.title}' está fechado; upload suspenso sem fallback para Geral."
                }
                return null
            }
            return base
        }

        val mode = TelegramTopicOrganizeMode.fromPref(preferences.cloudTopicOrganizeMode.get())
        if (!preferences.cloudChatIsForum.get()) {
            return base
        }
        if (mode == TelegramTopicOrganizeMode.MANUAL) {
            logcat(LogPriority.WARN) {
                "Grupo fórum requer tópico associado para '${manga.title}' no modo manual; envio suspenso sem fallback para Geral."
            }
            return null
        }

        val desiredTitle = when (mode) {
            TelegramTopicOrganizeMode.AUTO_BY_WORK -> manga.title.trim().take(128).ifBlank { "Obras" }
            TelegramTopicOrganizeMode.AUTO_BY_MEDIA -> TelegramCloudDestination.mediaTopicName(
                isNovel = isNovel,
                isTranslated = isTranslated,
            )
            TelegramTopicOrganizeMode.MANUAL -> return base
        }

        when (val match = TelegramCloudDestination.findUniqueTopicByNormalizedTitle(preferences, chatStr, desiredTitle)) {
            is TelegramCloudDestination.TopicTitleMatchResult.Matched -> {
                if (match.topic.isClosed) {
                    logcat(LogPriority.WARN) {
                        "Tópico '${match.topic.title}' (#${match.topic.topicId}) está fechado; envio suspenso sem fallback."
                    }
                    return null
                }
                return base.copy(topicId = match.topic.topicId, topicTitle = match.topic.title)
            }
            is TelegramCloudDestination.TopicTitleMatchResult.Ambiguous -> {
                logcat(LogPriority.WARN) {
                    "Associação automática ambígua para '$desiredTitle' (${match.candidates.size} tópicos candidatos); pause sem fallback para Geral."
                }
                return null
            }
            is TelegramCloudDestination.TopicTitleMatchResult.NotFound -> Unit
        }

        // Before creating a duplicate topic, check ready user TDLib session for existing forum topics.
        val tdTopics = runCatching {
            Injekt.get<TelegramExtensionManager>().discoverForumTopicsForCloud(base.chatId).getOrNull()
        }.getOrNull()
        if (!tdTopics.isNullOrEmpty()) {
            tdTopics.forEach { ft ->
                TelegramCloudDestination.recordKnownTopic(
                    preferences = preferences,
                    chatId = chatStr,
                    topicId = ft.forumTopicId.toLong(),
                    title = ft.title.ifBlank { if (ft.isGeneral) "Geral" else "Tópico #${ft.forumTopicId}" },
                    isClosed = ft.isClosed,
                )
            }
            when (val match = TelegramCloudDestination.findUniqueTopicByNormalizedTitle(preferences, chatStr, desiredTitle)) {
                is TelegramCloudDestination.TopicTitleMatchResult.Matched -> {
                    if (match.topic.isClosed) {
                        logcat(LogPriority.WARN) {
                            "Tópico '${match.topic.title}' (#${match.topic.topicId}) está fechado; envio suspenso sem fallback."
                        }
                        return null
                    }
                    return base.copy(topicId = match.topic.topicId, topicTitle = match.topic.title)
                }
                is TelegramCloudDestination.TopicTitleMatchResult.Ambiguous -> {
                    logcat(LogPriority.WARN) {
                        "Associação automática ambígua após atualizar tópicos para '$desiredTitle'; pause sem fallback."
                    }
                    return null
                }
                is TelegramCloudDestination.TopicTitleMatchResult.NotFound -> Unit
            }
        }

        val token = normalizedBotToken()
        if (token.isNotBlank()) {
            val client = runCatching { Injekt.get<NetworkHelper>().client }.getOrNull()
            if (client != null) {
                val created = TelegramCloudDestination.createForumTopicViaBotApi(
                    client = client,
                    botToken = token,
                    chatId = base.chatId,
                    name = desiredTitle,
                    preferences = preferences,
                    baseUrl = botBaseUrl,
                ).getOrNull()
                if (created != null) {
                    return base.copy(topicId = created.topicId, topicTitle = created.title)
                }
            }
        }
        // Auto-organization on a forum MUST NOT silently dump chapters into General if no valid topic resolved.
        logcat(LogPriority.WARN) {
            "Organização automática em fórum não resolveu tópico para '${manga.title}'; envio suspenso sem fallback para Geral."
        }
        return null
    }

    suspend fun uploadChapter(
        manga: Manga,
        chapter: Chapter,
        cbzFile: UniFile,
        allowDeleteLocal: Boolean = true,
        isTranslated: Boolean = false,
        stagedOwnedFile: File? = null,
        onVerifiedDeleteExtraFile: UniFile? = null,
        manualOverride: Boolean = false,
        overrideTopicId: Long? = null,
    ) {
        withContext(Dispatchers.IO) {
            if (!manualOverride && !preferences.isWorkAutoSyncEnabled(manga.id)) {
                cleanupStagedFile(stagedOwnedFile)
                return@withContext
            }

            val destination = resolveOrEnsureDestinationForUpload(
                manga = manga,
                isNovel = false,
                isTranslated = isTranslated,
                overrideTopicId = overrideTopicId,
            )
            if (destination == null) {
                logcat(LogPriority.ERROR) { "Chat ID vazio." }
                cleanupStagedFile(stagedOwnedFile)
                return@withContext
            }
            val targetChatId = destination.chatId
            val targetTopicId = destination.topicId
            val botToken = normalizedBotToken()

            uploadMutex.withLock {
                var fileToUpload: File? = null
                var isTemp = false
                var dispatched = false
                try {
                    val fallbackExt = if (cbzFile.isDirectory) {
                        "cbz"
                    } else {
                        detectChapterExtension(cbzFile.name.orEmpty(), chapter.url).trimStart('.')
                    }
                    val suffix = if (isTranslated) " [Traduzido]" else ""
                    val cleanFilename = buildSuffixedCleanFilename(
                        originalName = cbzFile.name,
                        mangaTitle = manga.title,
                        chapterName = chapter.name,
                        fallbackExtension = fallbackExt,
                        suffix = suffix,
                    )
                    fileToUpload = if (stagedOwnedFile != null && stagedOwnedFile.exists()) {
                        isTemp = true
                        stagedOwnedFile
                    } else if (cbzFile.isDirectory) {
                        val tempZip = buildStagingFile(cleanFilename)
                        val sortedFiles = cbzFile.listFiles()
                            ?.filter { it.isFile && !it.name.orEmpty().startsWith('.') }
                            ?.sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                            .orEmpty()
                        ZipOutputStream(tempZip.outputStream().buffered()).use { zipOut ->
                            sortedFiles.forEach { file ->
                                zipOut.putNextEntry(ZipEntry(file.name.orEmpty()))
                                file.openInputStream().use { it.copyTo(zipOut) }
                                zipOut.closeEntry()
                            }
                        }
                        tempZip
                    } else if (cbzFile.uri.scheme == "file" && cbzFile.uri.path != null) {
                        val rawFile = File(cbzFile.uri.path!!)
                        if (rawFile.name == cleanFilename) {
                            rawFile
                        } else {
                            val staged = buildStagingFile(cleanFilename)
                            rawFile.copyTo(staged, overwrite = true)
                            staged
                        }
                    } else {
                        val temp = buildStagingFile(cleanFilename)
                        cbzFile.openInputStream().use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                        temp
                    }

                    isTemp = isTemp || fileToUpload.absolutePath.startsWith(context.cacheDir.absolutePath)
                    val fileSizeMb = fileToUpload.length() / (1024 * 1024)
                    if (fileSizeMb > 4_000L) {
                        logcat(LogPriority.WARN) { "Arquivo excede 4 GB!" }
                        return@withLock
                    }

                    val notifTitle = runCatching { context.ctxStringResource(MR.strings.tg_cloud_notif_title) }
                        .getOrDefault("Telegram Cloud")
                    showNotification(notifTitle, "${manga.title} - ${chapter.name}$suffix...", progress = 0, max = 100, ongoing = true)
                    val textCaption = buildUploadCaption(manga.title, chapter.name + suffix)
                    val expectedSha = computeFileSha256OrEmpty(fileToUpload)
                    val effectiveChapterName = if (isTranslated) "${chapter.name} [Traduzido]" else chapter.name
                    val queueId = "chap_${manga.id}_${chapter.id}"
                    val totalChapterBytes = fileToUpload.length().coerceAtLeast(1L)

                    // Priority 1: ALWAYS send 1 single intact file via shared user TDLib session (up to 2 GB / 4 GB Premium).
                    val sharedExtManager = runCatching { Injekt.get<TelegramExtensionManager>() }.getOrNull()
                    if (sharedExtManager?.isUserSessionReady() == true) {
                        upsertChapterQueueProgress(
                            itemId = queueId,
                            manga = manga,
                            chapter = chapter,
                            status = "UPLOADING",
                            contentHash = expectedSha,
                            sizeBytes = totalChapterBytes,
                            progressPercent = 0,
                            uploadedBytes = 0L,
                            stageDetail = "TDLib • 0.0 / ${String.format(java.util.Locale.US, "%.1f", totalChapterBytes / 1_048_576.0)} MB (0%)",
                        )
                        val coverFile = runCatching {
                            Injekt.get<eu.kanade.tachiyomi.data.cache.CoverCache>().getCoverFile(manga.thumbnailUrl)
                        }.getOrNull()
                        var lastPct = -1
                        val tdRes = sharedExtManager.sendDocumentForCloud(
                            chatId = targetChatId,
                            topicId = targetTopicId,
                            file = fileToUpload,
                            cleanFilename = cleanFilename,
                            caption = textCaption,
                            coverFile = coverFile,
                            onProgress = { uploaded, total ->
                                val pct = ((uploaded * 100L) / total.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
                                if (pct != lastPct && (pct - lastPct >= 2 || pct == 100)) {
                                    lastPct = pct
                                    val wMb = String.format(java.util.Locale.US, "%.1f", uploaded / 1_048_576.0)
                                    val tMb = String.format(java.util.Locale.US, "%.1f", total / 1_048_576.0)
                                    upsertChapterQueueProgress(
                                        itemId = queueId,
                                        manga = manga,
                                        chapter = chapter,
                                        status = "UPLOADING",
                                        contentHash = expectedSha,
                                        sizeBytes = total,
                                        progressPercent = pct,
                                        uploadedBytes = uploaded,
                                        stageDetail = "TDLib • $wMb / $tMb MB ($pct%)",
                                    )
                                    showNotification(
                                        notifTitle,
                                        "${manga.title} - ${chapter.name}$suffix ($pct% • $wMb/$tMb MB)",
                                        progress = pct,
                                        max = 100,
                                        ongoing = true,
                                    )
                                }
                            },
                        )
                        if (tdRes.isSuccess) {
                            val sent = tdRes.getOrThrow()
                            val docSize = sent.sizeBytes.takeIf { it > 0L } ?: totalChapterBytes
                            registerInIndex(
                                mangaTitle = manga.title,
                                description = manga.description ?: "",
                                coverUrl = manga.thumbnailUrl ?: "",
                                chapterName = effectiveChapterName,
                                messageId = sent.messageId,
                                fileId = sent.fileId,
                                remoteFileId = sent.remoteFileId,
                                chatId = sent.chatId,
                            )
                            recordLocalSyncedHash(
                                LocalSyncedHashRecord(
                                    dedupKey = buildLocalDedupKey(manga.title, effectiveChapterName),
                                    sha256 = expectedSha,
                                    sizeBytes = docSize,
                                    seriesTitle = manga.title,
                                    chapterName = effectiveChapterName,
                                    messageId = sent.messageId,
                                    remoteFileId = sent.remoteFileId,
                                    recoverable = true,
                                ),
                            )
                            upsertChapterQueueProgress(
                                itemId = queueId,
                                manga = manga,
                                chapter = chapter,
                                status = "COMPLETED",
                                contentHash = expectedSha,
                                sizeBytes = docSize,
                                progressPercent = 100,
                                uploadedBytes = docSize,
                                stageDetail = "100%",
                            )
                            var localDeleted = false
                            val bothKey = manga.id to chapter.id
                            val bothState = awaitingOriginalForBoth[bothKey]
                            if (bothState != null) {
                                if (!isTranslated) {
                                    val updatedBoth = bothState.copy(originalCompleted = true)
                                    awaitingOriginalForBoth[bothKey] = updatedBoth
                                    if (updatedBoth.originalCompleted &&
                                        updatedBoth.translatedCompleted &&
                                        updatedBoth.pendingDeleteOriginal != null &&
                                        preferences.deleteLocalAfterUpload.get()
                                    ) {
                                        val deletedExtra = runCatching { updatedBoth.pendingDeleteOriginal.delete() }.getOrDefault(false)
                                        if (deletedExtra) {
                                            localDeleted = true
                                            runCatching {
                                                Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>()
                                                    .removeChapter(updatedBoth.pendingDeleteChapter ?: chapter, updatedBoth.pendingDeleteManga ?: manga)
                                            }
                                        }
                                        awaitingOriginalForBoth.remove(bothKey)
                                    }
                                } else {
                                    awaitingOriginalForBoth[bothKey] = bothState.copy(
                                        translatedCompleted = true,
                                        pendingDeleteOriginal = onVerifiedDeleteExtraFile,
                                        pendingDeleteManga = manga,
                                        pendingDeleteChapter = chapter,
                                    )
                                }
                            } else if (allowDeleteLocal && preferences.deleteLocalAfterUpload.get() && expectedSha.isNotBlank()) {
                                val primaryDeleted = runCatching { cbzFile.delete() }.getOrDefault(false)
                                val extraDeleted = onVerifiedDeleteExtraFile?.let { runCatching { it.delete() }.getOrDefault(false) } ?: false
                                if (primaryDeleted || extraDeleted) {
                                    localDeleted = true
                                    runCatching {
                                        Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>()
                                            .removeChapter(chapter, manga)
                                    }
                                }
                            }
                            recordTransferHistory(
                                CloudTransferRecord(
                                    id = "td_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                                    title = manga.title,
                                    chapterName = effectiveChapterName,
                                    status = "COMPLETED",
                                    sizeBytes = docSize,
                                    recoverable = true,
                                    localPreserved = !localDeleted,
                                    topicId = targetTopicId,
                                    chatId = sent.chatId.toString(),
                                    topicTitle = destination.topicTitle.orEmpty(),
                                    artifactKind = if (isTranslated) "TRANSLATED" else "ORIGINAL",
                                ),
                            )
                            if (isTemp) cleanupStagedFile(fileToUpload)
                            dispatched = true
                            showNotification(notifTitle, "${manga.title} - $effectiveChapterName", autoDismiss = true)
                            return@withLock
                        } else {
                            val errMsg = redactSecrets(tdRes.exceptionOrNull()?.message ?: "TDLib upload failed")
                            upsertChapterQueueProgress(
                                itemId = queueId,
                                manga = manga,
                                chapter = chapter,
                                status = "FAILED",
                                contentHash = expectedSha,
                                sizeBytes = totalChapterBytes,
                                progressPercent = 0,
                                uploadedBytes = 0L,
                                stageDetail = errMsg,
                            )
                            recordTransferHistory(
                                CloudTransferRecord(
                                    id = "td_fail_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                                    title = manga.title,
                                    chapterName = effectiveChapterName,
                                    status = "FAILED",
                                    sizeBytes = totalChapterBytes,
                                    recoverable = false,
                                    localPreserved = true,
                                    errorReason = errMsg,
                                    topicId = targetTopicId,
                                    chatId = targetChatId.toString(),
                                    topicTitle = destination.topicTitle.orEmpty(),
                                    artifactKind = if (isTranslated) "TRANSLATED" else "ORIGINAL",
                                ),
                            )
                            if (isTemp) cleanupStagedFile(fileToUpload)
                            showNotification(notifTitle, errMsg, autoDismiss = true)
                            return@withLock
                        }
                    }

                    // Priority 2/3: No silent 18 MB multipart split.
                    // If only Bot API is configured and file exceeds 20 MB getFile limit, block cleanly & preserve local copy.
                    val ownTdlibReady = tdClient != null && isAuthReady.value
                    if (botToken.isNotBlank() && !ownTdlibReady && fileToUpload.length() > BOT_API_MAX_GETFILE_BYTES) {
                        val sizeMbStr = String.format(java.util.Locale.US, "%.1f", fileToUpload.length() / 1_048_576.0)
                        val needTdlibMsg = runCatching {
                            context.ctxStringResource(MR.strings.tg_cloud_single_file_requires_tdlib)
                        }.getOrDefault(
                            "Arquivo de $sizeMbStr MB requer conta Telegram (TDLib) conectada para envio único (sem dividir em partes). Arquivo local mantido intacto.",
                        )
                        upsertChapterQueueProgress(
                            itemId = queueId,
                            manga = manga,
                            chapter = chapter,
                            status = "FAILED",
                            contentHash = expectedSha,
                            sizeBytes = totalChapterBytes,
                            progressPercent = 0,
                            uploadedBytes = 0L,
                            stageDetail = needTdlibMsg,
                        )
                        recordTransferHistory(
                            CloudTransferRecord(
                                id = "bot_oversize_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                                title = manga.title,
                                chapterName = effectiveChapterName,
                                status = "FAILED",
                                sizeBytes = totalChapterBytes,
                                recoverable = false,
                                localPreserved = true,
                                errorReason = needTdlibMsg,
                                topicId = targetTopicId,
                                chatId = targetChatId.toString(),
                                topicTitle = destination.topicTitle.orEmpty(),
                                artifactKind = if (isTranslated) "TRANSLATED" else "ORIGINAL",
                            ),
                        )
                        if (isTemp) cleanupStagedFile(fileToUpload)
                        showNotification(notifTitle, needTdlibMsg, autoDismiss = true)
                        return@withLock
                    }

                    // Bot API single-file path (strictly <= 20 MB, zero splitting).
                    val uploadParts = listOf(fileToUpload)
                    if (botToken.isNotBlank() && !ownTdlibReady && uploadParts.all { it.length() in 1L..BOT_API_MAX_GETFILE_BYTES }) {
                        val totalParts = 1
                        upsertChapterQueueProgress(
                            itemId = queueId,
                            manga = manga,
                            chapter = chapter,
                            status = "UPLOADING",
                            contentHash = expectedSha,
                            sizeBytes = totalChapterBytes,
                            progressPercent = 0,
                            uploadedBytes = 0L,
                            stageDetail = "0.0 / ${String.format(java.util.Locale.US, "%.1f", totalChapterBytes / 1_048_576.0)} MB (0%)",
                        )
                        var priorBytes = 0L
                        var lastNotifPct = -1
                        var allPartsOk = true
                        var allPartsConfirmed = true
                        var lastBotRes = BotSendDocumentResult(ok = false, errorMessage = "Upload aborted")
                        var firstMsgId = 0L
                        var firstFileId = 0
                        var firstRemoteId = ""
                        try {
                            for ((partIdx, partFile) in uploadParts.withIndex()) {
                                val partFilename = if (totalParts == 1) {
                                    cleanFilename
                                } else {
                                    val base = cleanFilename.substringBeforeLast('.')
                                    val ext = cleanFilename.substringAfterLast('.', "cbz")
                                    "${base}_part${partIdx + 1}of$totalParts.$ext"
                                }
                                val partChapterName = if (totalParts == 1) {
                                    effectiveChapterName
                                } else {
                                    "$effectiveChapterName (Part ${partIdx + 1}/$totalParts)"
                                }
                                val partPrefix = if (totalParts > 1) "Part ${partIdx + 1}/$totalParts • " else ""
                                val partCaption = if (totalParts == 1) textCaption else buildUploadCaption(manga.title, partChapterName)
                                val botRes = sendFileViaBotApiStreaming(
                                    chatId = targetChatId,
                                    topicId = targetTopicId,
                                    file = partFile,
                                    cleanFilename = partFilename,
                                    caption = partCaption,
                                    botToken = botToken,
                                    onProgress = { written, _ ->
                                        val cumulative = (priorBytes + written).coerceAtMost(totalChapterBytes)
                                        val pct = ((cumulative * 100L) / totalChapterBytes).toInt().coerceIn(0, 100)
                                        if (pct != lastNotifPct && (pct - lastNotifPct >= 2 || pct == 100)) {
                                            lastNotifPct = pct
                                            val wMb = String.format(java.util.Locale.US, "%.1f", cumulative / 1_048_576.0)
                                            val tMb = String.format(java.util.Locale.US, "%.1f", totalChapterBytes / 1_048_576.0)
                                            val stageStr = "$partPrefix$wMb / $tMb MB ($pct%)"
                                            upsertChapterQueueProgress(
                                                itemId = queueId,
                                                manga = manga,
                                                chapter = chapter,
                                                status = "UPLOADING",
                                                contentHash = expectedSha,
                                                sizeBytes = totalChapterBytes,
                                                progressPercent = pct,
                                                uploadedBytes = cumulative,
                                                stageDetail = stageStr,
                                            )
                                            showNotification(
                                                notifTitle,
                                                "${manga.title} - ${chapter.name}$suffix ($partPrefix$pct% • $wMb/$tMb MB)",
                                                progress = pct,
                                                max = 100,
                                                ongoing = true,
                                            )
                                        }
                                    },
                                )
                                lastBotRes = botRes
                                if (!botRes.ok) {
                                    allPartsOk = false
                                    allPartsConfirmed = false
                                    break
                                }
                                val partSize = partFile.length()
                                val partConfirmed = botRes.remoteFileId.isNotBlank() &&
                                    partSize <= BOT_API_MAX_GETFILE_BYTES &&
                                    verifyRemoteRecoverabilityAndIntegrity(
                                        chatId = targetChatId,
                                        messageId = botRes.messageId,
                                        remoteFileId = botRes.remoteFileId,
                                        expectedSize = partSize,
                                    )
                                if (!partConfirmed) allPartsConfirmed = false
                                if (partIdx == 0) {
                                    firstMsgId = botRes.messageId
                                    firstFileId = botRes.fileId
                                    firstRemoteId = botRes.remoteFileId
                                }
                                registerInIndex(
                                    mangaTitle = manga.title,
                                    description = manga.description ?: "",
                                    coverUrl = manga.thumbnailUrl ?: "",
                                    chapterName = partChapterName,
                                    messageId = botRes.messageId,
                                    fileId = botRes.fileId,
                                    remoteFileId = botRes.remoteFileId,
                                    chatId = targetChatId,
                                )
                                val partSha = computeFileSha256OrEmpty(partFile).ifBlank { expectedSha }
                                recordLocalSyncedHash(
                                    LocalSyncedHashRecord(
                                        dedupKey = buildLocalDedupKey(manga.title, partChapterName),
                                        sha256 = partSha,
                                        sizeBytes = partSize,
                                        seriesTitle = manga.title,
                                        chapterName = partChapterName,
                                        messageId = botRes.messageId,
                                        remoteFileId = botRes.remoteFileId,
                                        recoverable = partConfirmed,
                                    ),
                                )
                                priorBytes += partSize
                            }
                        } finally {
                            if (uploadParts.size > 1) {
                                uploadParts.forEach { part ->
                                    if (part != fileToUpload && part.absolutePath.startsWith(context.cacheDir.absolutePath)) {
                                        cleanupStagedFile(part)
                                    }
                                }
                            }
                        }
                        if (allPartsOk) {
                            val docSize = totalChapterBytes
                            val confirmedRecoverable = allPartsConfirmed
                            val botRes = BotSendDocumentResult(
                                ok = true,
                                messageId = firstMsgId,
                                fileId = firstFileId,
                                remoteFileId = firstRemoteId,
                            )
                            upsertChapterQueueProgress(
                                itemId = queueId,
                                manga = manga,
                                chapter = chapter,
                                status = "COMPLETED",
                                contentHash = expectedSha,
                                sizeBytes = docSize,
                                progressPercent = 100,
                                uploadedBytes = docSize,
                                stageDetail = "100%",
                            )

                            val bothKey = manga.id to chapter.id
                            val bothState = awaitingOriginalForBoth[bothKey]
                            val canTriggerImmediateDelete = if (allowDeleteLocal && preferences.deleteLocalAfterUpload.get()) {
                                if (bothState != null && isTranslated) {
                                    bothState.originalCompleted && !bothState.originalFailed
                                } else {
                                    true
                                }
                            } else {
                                false
                            }

                            var localDeleted = false
                            if (bothState != null) {
                                if (!isTranslated) {
                                    val updatedBoth = if (confirmedRecoverable) {
                                        bothState.copy(originalCompleted = true)
                                    } else {
                                        bothState.copy(originalFailed = true)
                                    }
                                    awaitingOriginalForBoth[bothKey] = updatedBoth
                                    if (updatedBoth.originalCompleted &&
                                        updatedBoth.translatedCompleted &&
                                        updatedBoth.pendingDeleteOriginal != null &&
                                        preferences.deleteLocalAfterUpload.get()
                                    ) {
                                        val deletedExtra = runCatching { updatedBoth.pendingDeleteOriginal.delete() }.getOrDefault(false)
                                        if (deletedExtra) {
                                            localDeleted = true
                                            val delManga = updatedBoth.pendingDeleteManga ?: manga
                                            val delChapter = updatedBoth.pendingDeleteChapter ?: chapter
                                            runCatching {
                                                Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>()
                                                    .removeChapter(delChapter, delManga)
                                            }.onFailure { err ->
                                                logcat(LogPriority.ERROR, err) { "Erro ao atualizar cache de download (BOTH)" }
                                            }
                                        }
                                        awaitingOriginalForBoth.remove(bothKey)
                                    } else if (updatedBoth.originalFailed || updatedBoth.translatedCompleted) {
                                        awaitingOriginalForBoth.remove(bothKey)
                                    }
                                } else {
                                    if (confirmedRecoverable && !bothState.originalCompleted && !bothState.originalFailed) {
                                        awaitingOriginalForBoth[bothKey] = bothState.copy(
                                            translatedCompleted = true,
                                            pendingDeleteOriginal = onVerifiedDeleteExtraFile,
                                            pendingDeleteManga = manga,
                                            pendingDeleteChapter = chapter,
                                        )
                                    } else {
                                        awaitingOriginalForBoth.remove(bothKey)
                                    }
                                }
                            }

                            if (canTriggerImmediateDelete &&
                                canSafelyDeleteLocalOriginal(
                                    userOptInDelete = allowDeleteLocal && preferences.deleteLocalAfterUpload.get(),
                                    remoteConfirmed = true,
                                    recoverableViaBotApi = confirmedRecoverable,
                                    integrityMatched = confirmedRecoverable,
                                    sizeBytes = docSize,
                                )
                            ) {
                                val primaryDeleted = runCatching { cbzFile.delete() }.getOrDefault(false)
                                val extraDeleted = onVerifiedDeleteExtraFile?.let { extra ->
                                    runCatching { extra.delete() }.getOrDefault(false)
                                } ?: false
                                if (primaryDeleted || extraDeleted) {
                                    localDeleted = true
                                    runCatching {
                                        Injekt.get<eu.kanade.tachiyomi.data.download.DownloadCache>()
                                            .removeChapter(chapter, manga)
                                    }.onFailure { err ->
                                        logcat(LogPriority.ERROR, err) { "Erro ao atualizar cache de download" }
                                    }
                                }
                            }

                            recordTransferHistory(
                                CloudTransferRecord(
                                    id = "bot_${manga.id}_${chapter.id}_${System.currentTimeMillis()}",
                                    title = manga.title,
                                    chapterName = effectiveChapterName,
                                    status = "COMPLETED",
                                    sizeBytes = docSize,
                                    recoverable = confirmedRecoverable,
                                    localPreserved = !localDeleted,
                                    errorReason = if (!confirmedRecoverable && docSize > BOT_API_MAX_GETFILE_BYTES) {
                                        "Arquivo acima do limite HTTP getFile (20 MB); mantido localmente por segurança"
                                    } else {
                                        ""
                                    },
                                    topicId = targetTopicId,
                                    chatId = targetChatId.toString(),
                                    topicTitle = destination.topicTitle.orEmpty(),
                                    artifactKind = if (isTranslated) "TRANSLATED" else "ORIGINAL",
                                ),
                            )
                            if (isTemp) cleanupStagedFile(fileToUpload)
                            dispatched = true
                            showNotification(notifTitle, "${manga.title} - $effectiveChapterName", autoDismiss = true)
                            return@withLock
                        } else if (targetTopicId != null && (tdClient == null || !isAuthReady.value)) {
                            if (isTemp) cleanupStagedFile(fileToUpload)
                            upsertChapterQueueProgress(
                                itemId = queueId,
                                manga = manga,
                                chapter = chapter,
                                status = "FAILED",
                                contentHash = expectedSha,
                                sizeBytes = totalChapterBytes,
                                progressPercent = 0,
                                uploadedBytes = 0L,
                                stageDetail = lastBotRes.errorMessage,
                            )
                            showNotification(notifTitle, "${lastBotRes.errorMessage} (#$targetTopicId)", autoDismiss = true)
                            return@withLock
                        } else if (targetTopicId == null && (tdClient == null || !isAuthReady.value)) {
                            upsertChapterQueueProgress(
                                itemId = queueId,
                                manga = manga,
                                chapter = chapter,
                                status = "FAILED",
                                contentHash = expectedSha,
                                sizeBytes = totalChapterBytes,
                                progressPercent = 0,
                                uploadedBytes = 0L,
                                stageDetail = lastBotRes.errorMessage,
                            )
                        }
                    }

                    if (tdClient == null) initializeTdlib()
                    val ready = withTimeoutOrNull(10000) {
                        isAuthReady.first { it }
                        true
                    } ?: false
                    if (!ready) {
                        logcat(LogPriority.ERROR) { "TDLib nao inicializou a tempo para o upload." }
                        showNotification("Nuvem Telegram", "Erro: Cliente nao inicializado", ongoing = false)
                        return@withLock
                    }
                    ensureTdlibChatPrimed(targetChatId)

                    val caption = TdApi.FormattedText(textCaption, emptyArray())
                    val coverCache = Injekt.get<eu.kanade.tachiyomi.data.cache.CoverCache>()
                    val coverFile = coverCache.getCoverFile(manga.thumbnailUrl)
                    val thumbnail = if (coverFile != null && coverFile.exists()) {
                        TdApi.InputThumbnail(TdApi.InputFileLocal(coverFile.absolutePath), 0, 0)
                    } else {
                        null
                    }
                    val inputFile = TdApi.InputFileLocal(fileToUpload.absolutePath)
                    val document = TdApi.InputMessageDocument(inputFile, thumbnail, false, caption)
                    val tdTopic = targetTopicId?.let { TdApi.MessageTopicForum(it.toInt()) }
                    val sendMessageRequest = TdApi.SendMessage(targetChatId, tdTopic, null, null, null, document)

                    tdClient?.send(sendMessageRequest) { result ->
                        if (result is TdApi.Message) {
                            pendingUploads[PendingUploadKey(result.chatId, result.id)] = PendingUpload(
                                file = cbzFile,
                                manga = manga,
                                chapter = chapter,
                                tempFile = if (isTemp) fileToUpload else null,
                                expectedSha256 = expectedSha,
                                topicId = targetTopicId,
                                allowDeleteLocal = allowDeleteLocal,
                                isTranslated = isTranslated,
                                onVerifiedDeleteExtraFile = onVerifiedDeleteExtraFile,
                                chatId = result.chatId,
                                topicTitle = destination.topicTitle.orEmpty(),
                            )
                            val doc = (result.content as? TdApi.MessageDocument)?.document?.document
                            val fileId = doc?.id ?: 0
                            val remoteId = doc?.remote?.id ?: ""
                            managerScope.launch {
                                registerInIndex(
                                    mangaTitle = manga.title,
                                    description = manga.description ?: "",
                                    coverUrl = manga.thumbnailUrl ?: "",
                                    chapterName = effectiveChapterName,
                                    messageId = result.id,
                                    fileId = fileId,
                                    remoteFileId = remoteId,
                                    chatId = result.chatId,
                                )
                            }
                            logcat(LogPriority.INFO) { "Mensagem despachada pro TDLib. ID = ${result.id}" }
                        } else if (result is TdApi.Error) {
                            if (isTemp) cleanupStagedFile(fileToUpload)
                            val safeMsg = redactSecrets(result.message)
                            val topicErr = if (targetTopicId != null) {
                                "Falha estrita no tópico #$targetTopicId: $safeMsg (sem fallback silencioso)"
                            } else {
                                "Erro: $safeMsg"
                            }
                            logcat(LogPriority.ERROR) { "Erro ao empurrar pra TDLib: $topicErr" }
                            showNotification("Nuvem Telegram", topicErr, autoDismiss = true)
                        }
                    }
                    dispatched = true
                    delay(3000)
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR) { "Erro no fluxo de preparo do upload: ${redactSecrets(e.message)}" }
                    showNotification("Nuvem Telegram", "Falha interna no upload", autoDismiss = true)
                } finally {
                    if (!dispatched && isTemp) {
                        cleanupStagedFile(fileToUpload)
                    }
                }
            }
        }
    }

    // ==========================================
    // DOWNLOAD VIA TELEGRAM BOT API (HTTP DIRETO)
    // ==========================================

    private suspend fun downloadViaBotApi(remoteFileId: String, destFile: File): Boolean = withContext(Dispatchers.IO) {
        val botToken = normalizedBotToken()
        if (botToken.isBlank() || remoteFileId.isBlank()) return@withContext false

        try {
            val client = Injekt.get<NetworkHelper>().client
            val getFileUrl = "$botBaseUrl/bot$botToken/getFile?file_id=$remoteFileId"
            val req1 = Request.Builder().url(getFileUrl).get().build()
            val bodyString = client.newCall(req1).execute().use { res1 ->
                val rawBody = res1.body.string()
                if (!res1.isSuccessful) {
                    logcat(LogPriority.WARN) { "Bot API getFile HTTP falhou (${res1.code}): ${redactSecrets(rawBody)}" }
                    return@withContext false
                }
                rawBody
            }

            val json = JSONObject(bodyString)
            if (!json.optBoolean("ok")) {
                val desc = redactSecrets(json.optString("description", ""))
                logcat(LogPriority.WARN) { "Bot API getFile retorno ok=false: $desc" }
                return@withContext false
            }

            val resultObj = json.optJSONObject("result") ?: return@withContext false
            val filePath = resultObj.optString("file_path")
            if (filePath.isBlank()) return@withContext false

            val downloadUrl = "$botBaseUrl/file/bot$botToken/$filePath"
            val req2 = Request.Builder().url(downloadUrl).get().build()
            client.newCall(req2).execute().use { res2 ->
                if (!res2.isSuccessful) {
                    logcat(LogPriority.WARN) { "Bot API download HTTP falhou (${res2.code})" }
                    return@withContext false
                }
                res2.body.byteStream().use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
            return@withContext destFile.exists() && destFile.length() > 0L
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "Excecao no download via Bot API HTTP: ${redactSecrets(e.message)}" }
            false
        }
    }

    private fun extractCoverFromChapter(chapterFile: UniFile, mangaDir: UniFile): Boolean {
        val existingCover = mangaDir.findFile("cover.jpg") ?: mangaDir.findFile("cover.png")
        if (existingCover != null && existingCover.length() > 0L) return true
        return try {
            chapterFile.openInputStream().use { inputStream ->
                ZipInputStream(inputStream).use { zipInput ->
                    var entry = zipInput.nextEntry
                    while (entry != null) {
                        val name = entry.name.lowercase()
                        if (!entry.isDirectory && !name.contains("__macosx") &&
                            (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp"))
                        ) {
                            val target = mangaDir.createFile("cover.jpg") ?: return false
                            target.openOutputStream().use { out ->
                                zipInput.copyTo(out)
                            }
                            logcat(LogPriority.INFO) { "Capa extraida com sucesso do capitulo ${chapterFile.name}" }
                            return true
                        }
                        entry = zipInput.nextEntry
                    }
                }
            }
            false
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Erro ao extrair capa do capitulo ${chapterFile.name}" }
            false
        }
    }

    // ==========================================
    // DOWNLOAD DE ARQUIVO DA TDLIB / BOT API
    // ==========================================

    suspend fun downloadFileFromTelegram(fileId: Int, remoteFileId: String = ""): String? {
        if (remoteFileId.isNotBlank()) {
            val cacheDir = File(context.cacheDir, "tg_downloads").apply { mkdirs() }
            val tempFile = File(cacheDir, "${System.currentTimeMillis()}_$fileId.tmp")
            val httpSuccess = downloadViaBotApi(remoteFileId, tempFile)
            if (httpSuccess && tempFile.exists() && tempFile.length() > 0L) {
                return tempFile.absolutePath
            } else {
                tempFile.delete()
            }
        }

        if (tdClient == null) initializeTdlib()
        val ready = withTimeoutOrNull(15000) { isAuthReady.first { it }; true } ?: false
        if (!ready || fileId == 0) return null

        val completer = CompletableDeferred<String>()
        val requestToken = registerPendingDownload(fileId, completer)

        tdClient?.send(TdApi.DownloadFile(fileId, 32, 0, 0, false)) { res ->
            if (res is TdApi.File && res.local.isDownloadingCompleted && res.local.path.isNotBlank()) {
                val f = File(res.local.path)
                if (f.exists() && f.length() > 0L) {
                    completer.complete(res.local.path)
                }
            } else if (res is TdApi.Error) {
                logcat(LogPriority.ERROR) { "Erro DownloadFile: ${res.message}" }
                completer.completeExceptionally(Exception(res.message))
            }
        }

        return try {
            withTimeoutOrNull(180_000) { completer.await() }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Excecao aguardando download do Telegram" }
            null
        } finally {
            unregisterPendingDownload(fileId, requestToken)
            if (!completer.isCompleted) cancelPendingTdDownload(fileId)
        }
    }

    suspend fun findMessageInChat(chatId: Long, mangaTitle: String, chapterName: String): TdApi.Message? {
        var fromMessageId = 0L
        var iterations = 0
        val cleanChapterName = chapterName.removeSuffix(".cbz").removeSuffix(".zip").trim()
        val chapterNumOnly = cleanChapterName.replace(Regex("""(?i)cap[íi]tulo\s*"""), "").trim()

        while (iterations < 50) {
            val messages = suspendCancellableCoroutine<Array<TdApi.Message>> { cont ->
                tdClient?.send(TdApi.GetChatHistory(chatId, fromMessageId, 0, 100, false)) { result ->
                    if (result is TdApi.Messages) cont.resume(result.messages)
                    else cont.resume(emptyArray())
                }
            }
            if (messages.isEmpty()) break

            val found = messages.firstOrNull { msg ->
                val content = msg.content
                if (content is TdApi.MessageDocument) {
                    val caption = content.caption.text
                    val fn = content.document.fileName ?: ""
                    val combined = "$caption $fn"
                    val matchesTitle = combined.contains(mangaTitle, ignoreCase = true)
                    val matchesCap = combined.contains(cleanChapterName, ignoreCase = true) ||
                        (chapterNumOnly.isNotBlank() && Regex("""(?i)\bcap(?:[íi]tulo)?\s*0*$chapterNumOnly\b""").containsMatchIn(combined))
                    matchesTitle && matchesCap
                } else false
            }
            if (found != null) return found
            val lastId = messages.last().id
            if (lastId == fromMessageId) break
            fromMessageId = lastId
            iterations++
        }
        return null
    }

    suspend fun downloadChapterFile(
        mangaTitle: String,
        chapter: CloudChapter,
        chatId: Long
    ): String? {
        lastDownloadError = null

        // 1. Estrategia Bot API HTTP direto (rapido, confiavel, sem dependencia de sessao MTProto)
        if (chapter.remoteFileId.isNotBlank()) {
            val cacheDir = File(context.cacheDir, "tg_downloads").apply { mkdirs() }
            val tempFile = File(cacheDir, "${System.currentTimeMillis()}_${DiskUtil.buildValidFilename(chapter.name)}.cbz")
            val httpSuccess = downloadViaBotApi(chapter.remoteFileId, tempFile)
            if (httpSuccess && tempFile.exists() && tempFile.length() > 0L) {
                logcat(LogPriority.INFO) { "Capitulo baixado via Bot API HTTP: ${tempFile.length()} bytes" }
                return tempFile.absolutePath
            } else {
                tempFile.delete()
            }
        }

        // 2. Estrategia TDLib (MTProto) para arquivos grandes (> 20MB) ou fallback
        if (tdClient == null) initializeTdlib()
        val ready = withTimeoutOrNull(15000) {
            isAuthReady.first { it }
            true
        } ?: false

        if (!ready) {
            lastDownloadError = "Conexão com Telegram não autenticada."
            logcat(LogPriority.ERROR) { "TDLib nao autenticado para download" }
            return null
        }

        var message: TdApi.Message? = null

        val targetMessageId = if (chapter.messageId in 1..1048575L) {
            chapter.messageId shl 20
        } else {
            chapter.messageId
        }

        // Tenta obter mensagem via GetMessages (busca ativa do servidor do Telegram)
        if (targetMessageId != 0L && chatId != 0L) {
            message = suspendCancellableCoroutine { cont ->
                tdClient?.send(TdApi.GetMessages(chatId, longArrayOf(targetMessageId))) { res ->
                    if (res is TdApi.Messages && res.messages.isNotEmpty() && res.messages[0] != null) {
                        cont.resume(res.messages[0])
                    } else {
                        tdClient?.send(TdApi.GetMessage(chatId, targetMessageId)) { res2 ->
                            if (res2 is TdApi.Message) cont.resume(res2)
                            else cont.resume(null)
                        }
                    }
                }
            }
        }

        // Se falhar ou messageId for 0, varre o historico recente do canal
        if (message == null && chatId != 0L) {
            message = findMessageInChat(chatId, mangaTitle, chapter.name)
            if (message != null) {
                val foundDoc = (message.content as? TdApi.MessageDocument)?.document?.document
                val foundFileId = foundDoc?.id ?: 0
                val foundRemoteId = foundDoc?.remote?.id ?: ""
                CoroutineScope(Dispatchers.IO).launch {
                    val current = getCloudIndex().toMutableList()
                    val m = current.find { it.title.equals(mangaTitle, ignoreCase = true) }
                    val ch = m?.chapters?.find { it.name.equals(chapter.name, ignoreCase = true) }
                    if (ch != null) {
                        val updated = ch.copy(
                            messageId = message.id,
                            fileId = if (foundFileId != 0) foundFileId else ch.fileId,
                            remoteFileId = if (foundRemoteId.isNotBlank()) foundRemoteId else ch.remoteFileId
                        )
                        val idx = m.chapters.indexOf(ch)
                        m.chapters[idx] = updated
                        saveCloudIndex(current)
                    }
                }
            }
        }

        var fileToDownload: TdApi.File? = null
        val doc = (message?.content as? TdApi.MessageDocument)?.document
        if (doc != null) {
            fileToDownload = doc.document
        } else if (chapter.remoteFileId.isNotBlank()) {
            fileToDownload = suspendCancellableCoroutine { cont ->
                tdClient?.send(TdApi.GetRemoteFile(chapter.remoteFileId, TdApi.FileTypeDocument())) { res ->
                    if (res is TdApi.File) cont.resume(res)
                    else cont.resume(null)
                }
            }
        }

        if (fileToDownload == null) {
            lastDownloadError = "Capítulo indisponível no canal no momento (registro preservado no índice)."
            logcat(LogPriority.WARN) { "Capítulo $mangaTitle - ${chapter.name} indisponível no canal; índice preservado." }
            return null
        }

        // Se ja baixado e valido no cache local do TDLib
        if (fileToDownload.local.isDownloadingCompleted && fileToDownload.local.path.isNotBlank()) {
            val f = File(fileToDownload.local.path)
            if (f.exists() && f.length() > 0L) {
                return fileToDownload.local.path
            }
        }

        // Solicita download com prioridade maxima na sessao atual
        val completer = CompletableDeferred<String>()
        val requestToken = registerPendingDownload(fileToDownload.id, completer)

        tdClient?.send(TdApi.DownloadFile(fileToDownload.id, 32, 0, 0, false)) { res ->
            if (res is TdApi.File && res.local.isDownloadingCompleted && res.local.path.isNotBlank()) {
                val f = File(res.local.path)
                if (f.exists() && f.length() > 0L) {
                    completer.complete(res.local.path)
                }
            } else if (res is TdApi.Error) {
                logcat(LogPriority.ERROR) { "Erro DownloadFile: ${res.message}" }
                completer.completeExceptionally(Exception(res.message))
            }
        }

        return try {
            withTimeoutOrNull(180_000) { completer.await() }
        } catch (e: Exception) {
            lastDownloadError = "Timeout ou erro no download: ${redactSecrets(e.message)}"
            logcat(LogPriority.ERROR, e) { "Excecao aguardando download do Telegram" }
            null
        } finally {
            unregisterPendingDownload(fileToDownload.id, requestToken)
            if (!completer.isCompleted) cancelPendingTdDownload(fileToDownload.id)
        }
    }

    // ==========================================
    // METADADOS E CAPA DA FONTE LOCAL
    // ==========================================

    private fun String.escapeXml(): String {
        return this.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private suspend fun setupLocalSourceMetadata(
        mangaDir: UniFile,
        mangaTitle: String,
        cloudManga: CloudManga
    ) {
        try {
            val libraryManga = try {
                Injekt.get<GetLibraryManga>().await()
                    .find { it.manga.title.equals(mangaTitle, ignoreCase = true) }?.manga
            } catch (e: Throwable) {
                null
            }

            // 1. Salvar Capa (cover.jpg)
            val coverFile = mangaDir.findFile("cover.jpg") ?: mangaDir.findFile("cover.png")
            if (coverFile == null || coverFile.length() == 0L) {
                var coverSaved = false

                // Tenta extrair a capa de qualquer capitulo ja presente na pasta
                val existingChapterFile = mangaDir.listFiles()?.firstOrNull { file ->
                    val fn = file.name ?: ""
                    file.isFile && (fn.endsWith(".cbz", ignoreCase = true) || fn.endsWith(".zip", ignoreCase = true))
                }
                if (existingChapterFile != null) {
                    coverSaved = extractCoverFromChapter(existingChapterFile, mangaDir)
                }

                if (!coverSaved) {
                    val coverCache = Injekt.get<CoverCache>()
                    val thumbUrl = libraryManga?.thumbnailUrl ?: cloudManga.coverUrl
                    if (!thumbUrl.isNullOrBlank()) {
                        val cached = coverCache.getCoverFile(thumbUrl)
                        if (cached != null && cached.exists() && cached.length() > 0L) {
                            coverFile?.delete()
                            val target = mangaDir.createFile("cover.jpg")
                            if (target != null) {
                                cached.inputStream().use { inp ->
                                    target.openOutputStream().use { out -> inp.copyTo(out) }
                                }
                                coverSaved = true
                            }
                        }
                    }
                }

                if (!coverSaved) {
                    val chatId = preferences.chatId.get().toLongOrNull() ?: 0L
                    val firstChap = cloudManga.chapters.firstOrNull()
                    if (chatId != 0L && firstChap != null && firstChap.messageId != 0L) {
                        val msg = suspendCancellableCoroutine<TdApi.Message?> { cont ->
                            tdClient?.send(TdApi.GetMessages(chatId, longArrayOf(firstChap.messageId))) { res ->
                                if (res is TdApi.Messages && res.messages.isNotEmpty() && res.messages[0] != null) {
                                    cont.resume(res.messages[0])
                                } else {
                                    tdClient?.send(TdApi.GetMessage(chatId, firstChap.messageId)) { res2 ->
                                        if (res2 is TdApi.Message) cont.resume(res2)
                                        else cont.resume(null)
                                    }
                                }
                            }
                        }
                        val thumb = (msg?.content as? TdApi.MessageDocument)?.document?.thumbnail?.file
                        if (thumb != null) {
                            val thumbPath = if (thumb.local.isDownloadingCompleted && thumb.local.path.isNotBlank()) {
                                thumb.local.path
                            } else {
                                val c = CompletableDeferred<String>()
                                val thumbToken = registerPendingDownload(thumb.id, c)
                                tdClient?.send(TdApi.DownloadFile(thumb.id, 32, 0, 0, false)) { res ->
                                    if (res is TdApi.File && res.local.isDownloadingCompleted && res.local.path.isNotBlank()) {
                                        c.complete(res.local.path)
                                    }
                                }
                                val p = try {
                                    withTimeoutOrNull(10000) { c.await() }
                                } finally {
                                    unregisterPendingDownload(thumb.id, thumbToken)
                                    if (!c.isCompleted) cancelPendingTdDownload(thumb.id)
                                }
                                p
                            }
                            if (thumbPath != null) {
                                val tf = File(thumbPath)
                                if (tf.exists() && tf.length() > 0L) {
                                    val target = mangaDir.createFile("cover.jpg")
                                    if (target != null) {
                                        tf.inputStream().use { inp ->
                                            target.openOutputStream().use { out -> inp.copyTo(out) }
                                        }
                                        coverSaved = true
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Salvar Metadados (ComicInfo.xml)
            val comicInfoFile = mangaDir.findFile("ComicInfo.xml")
            val shouldWriteXml = if (comicInfoFile == null || comicInfoFile.length() == 0L) {
                true
            } else {
                val existingText = try {
                    comicInfoFile.openInputStream().bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    ""
                }
                !existingText.contains("<Series>") ||
                    (existingText.contains("<Summary></Summary>") && cloudManga.description.isNotBlank()) ||
                    (!existingText.contains("<Summary>") && cloudManga.description.isNotBlank())
            }

            if (shouldWriteXml) {
                val title = libraryManga?.title ?: cloudManga.title
                val desc = libraryManga?.description ?: cloudManga.description
                val author = libraryManga?.author ?: ""
                val artist = libraryManga?.artist ?: ""
                val genre = libraryManga?.genre?.joinToString(", ") ?: ""

                val xmlContent = buildString {
                    appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
                    appendLine("<ComicInfo>")
                    appendLine("    <Series>${title.escapeXml()}</Series>")
                    appendLine("    <Title>${title.escapeXml()}</Title>")
                    if (desc.isNotBlank()) appendLine("    <Summary>${desc.escapeXml()}</Summary>")
                    if (author.isNotBlank()) appendLine("    <Writer>${author.escapeXml()}</Writer>")
                    if (artist.isNotBlank()) appendLine("    <Penciller>${artist.escapeXml()}</Penciller>")
                    if (genre.isNotBlank()) appendLine("    <Genre>${genre.escapeXml()}</Genre>")
                    appendLine("</ComicInfo>")
                }

                comicInfoFile?.delete()
                val targetXml = mangaDir.createFile("ComicInfo.xml")
                targetXml?.openOutputStream()?.use { it.write(xmlContent.toByteArray()) }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Erro ao configurar metadados da Fonte Local" }
        }
    }

    // ==========================================
    // PUXAR PARA A FONTE LOCAL (POR OBRA)
    // ==========================================

    suspend fun downloadSingleChapterToLocalSource(mangaTitle: String, chapter: CloudChapter): Boolean = withContext(Dispatchers.IO) {
        val storageManager = Injekt.get<StorageManager>()
        val localSourceDir = storageManager.getLocalSourceDirectory() ?: return@withContext false

        val sanitizedTitle = DiskUtil.buildValidFilename(mangaTitle)
        val mangaDir = localSourceDir.findFile(sanitizedTitle) ?: localSourceDir.createDirectory(sanitizedTitle) ?: return@withContext false

        val chatIdString = preferences.chatId.get()
        val targetChatId = chatIdString.toLongOrNull() ?: 0L

        val cloudManga = getCloudIndex().find { it.title.equals(mangaTitle, ignoreCase = true) }
            ?: CloudManga(title = mangaTitle)
        setupLocalSourceMetadata(mangaDir, mangaTitle, cloudManga)

        val isZipOrCbz = !(chapter.name.endsWith(".pdf", true) || chapter.name.endsWith(".epub", true))
        val targetExt = when {
            chapter.name.endsWith(".pdf", true) -> ".pdf"
            chapter.name.endsWith(".epub", true) -> ".epub"
            chapter.name.endsWith(".zip", true) -> ".zip"
            else -> ".cbz"
        }
        val cleanName = chapter.name.removeSuffix(".cbz").removeSuffix(".zip").removeSuffix(".pdf").removeSuffix(".epub")
        val chapterFilename = DiskUtil.buildValidFilename(cleanName) + targetExt

        val downloadedPath = downloadChapterFile(mangaTitle, chapter, targetChatId)
        if (downloadedPath.isNullOrBlank()) return@withContext false

        val sourceFile = File(downloadedPath)
        if (sourceFile.exists() && sourceFile.length() > 0L) {
            val existing = mangaDir.findFile(chapterFilename)
            existing?.delete()
            val targetFile = mangaDir.createFile(chapterFilename) ?: return@withContext false
            sourceFile.inputStream().use { input ->
                targetFile.openOutputStream().use { output ->
                    input.copyTo(output)
                }
            }
            releaseDownloadedFile(downloadedPath, chapter.fileId)
            // Extrai capa do capitulo baixado para que cover.jpg exista imediatamente
            if (isZipOrCbz) {
                extractCoverFromChapter(targetFile, mangaDir)
            }
            DiskUtil.createNoMediaFile(mangaDir, context)
            return@withContext true
        }
        false
    }

    suspend fun downloadMangaToLocalSource(
        mangaTitle: String,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): Boolean = withContext(Dispatchers.IO) {
        val storageManager = Injekt.get<StorageManager>()
        val localSourceDir = storageManager.getLocalSourceDirectory() ?: return@withContext false

        val sanitizedTitle = DiskUtil.buildValidFilename(mangaTitle)
        val mangaDir = localSourceDir.findFile(sanitizedTitle) ?: localSourceDir.createDirectory(sanitizedTitle) ?: return@withContext false

        val chatIdString = preferences.chatId.get()
        val targetChatId = chatIdString.toLongOrNull() ?: 0L

        var cloudManga = getCloudIndex().find { it.title.equals(mangaTitle, ignoreCase = true) }
        if (cloudManga == null || cloudManga.chapters.isEmpty()) {
            val synced = syncFromTelegram()
            cloudManga = synced.find { it.title.equals(mangaTitle, ignoreCase = true) }
        }

        val chapters = cloudManga?.chapters ?: return@withContext false
        if (chapters.isEmpty()) return@withContext false

        showNotification("Nuvem Telegram", "Baixando $mangaTitle para Fonte Local...", ongoing = true)

        var downloadedCount = 0
        try {
            setupLocalSourceMetadata(mangaDir, mangaTitle, cloudManga)

            for ((index, chapter) in chapters.withIndex()) {
                onProgress(index + 1, chapters.size)
                val isArchiveChapter = !(chapter.name.endsWith(".pdf", true) || chapter.name.endsWith(".epub", true))
                val targetExt = when {
                    chapter.name.endsWith(".pdf", true) -> ".pdf"
                    chapter.name.endsWith(".epub", true) -> ".epub"
                    chapter.name.endsWith(".zip", true) -> ".zip"
                    else -> ".cbz"
                }
                val cleanName = chapter.name.removeSuffix(".cbz").removeSuffix(".zip").removeSuffix(".pdf").removeSuffix(".epub")
                val chapterFilename = DiskUtil.buildValidFilename(cleanName) + targetExt
                val existingFile = mangaDir.findFile(chapterFilename)
                if (existingFile != null && existingFile.length() > 0L) {
                    downloadedCount++
                    continue
                }

                val downloadedPath = downloadChapterFile(mangaTitle, chapter, targetChatId) ?: continue
                val sourceFile = File(downloadedPath)
                if (sourceFile.exists() && sourceFile.length() > 0L) {
                    existingFile?.delete()
                    val targetFile = mangaDir.createFile(chapterFilename)
                    if (targetFile != null) {
                        sourceFile.inputStream().use { input ->
                            targetFile.openOutputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        releaseDownloadedFile(downloadedPath, chapter.fileId)
                        downloadedCount++
                        // Extrai capa do capitulo baixado se ainda nao tiver
                        if (isArchiveChapter) {
                            extractCoverFromChapter(targetFile, mangaDir)
                        }
                    }
                }
            }

            // Garante que a capa existe
            val coverFile = mangaDir.findFile("cover.jpg") ?: mangaDir.findFile("cover.png")
            if (coverFile == null || coverFile.length() == 0L) {
                val firstChapterFile = mangaDir.listFiles()?.firstOrNull { file ->
                    val fn = file.name ?: ""
                    file.isFile && (fn.endsWith(".cbz", ignoreCase = true) || fn.endsWith(".zip", ignoreCase = true))
                }
                if (firstChapterFile != null) {
                    extractCoverFromChapter(firstChapterFile, mangaDir)
                }
            }

            DiskUtil.createNoMediaFile(mangaDir, context)

            showNotification("Nuvem Telegram", "$mangaTitle salvo na Fonte Local! ($downloadedCount/${chapters.size})", autoDismiss = true)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Erro ao baixar manga $mangaTitle" }
            showNotification("Nuvem Telegram", "Erro ao baixar: $mangaTitle", autoDismiss = true)
        } finally {
            val notificationManager = androidx.core.app.NotificationManagerCompat.from(context)
            notificationManager.cancel(889911)
        }

        downloadedCount > 0
    }

    // ==========================================
    // RESTORE DE CAPITULO PARA DOWNLOADER
    // ==========================================

    suspend fun restoreChapterFromTelegram(
        mangaTitle: String,
        chapterName: String,
        chapterDirname: String = "",
        localSourceMangaDir: UniFile
    ): Boolean {
        if (!preferences.enableTelegramCloud.get()) return false

        return withContext(Dispatchers.IO) {
            val chatIdString = preferences.chatId.get()
            val targetChatId = chatIdString.toLongOrNull() ?: return@withContext false

            val cloudManga = getCloudIndex().find { it.title.equals(mangaTitle, ignoreCase = true) }
            val cloudChapter = cloudManga?.chapters?.find {
                it.name.equals(chapterName, ignoreCase = true) ||
                it.name.equals(chapterDirname, ignoreCase = true)
            } ?: CloudChapter(name = chapterName, messageId = 0L, fileId = 0, remoteFileId = "")

            showNotification("Nuvem Telegram", "Restaurando da Nuvem: $mangaTitle - $chapterName", ongoing = true)
            var success = false
            try {
                val downloadedPath = downloadChapterFile(mangaTitle, cloudChapter, targetChatId)
                if (downloadedPath.isNullOrBlank()) {
                    showNotification("Nuvem Telegram", "Falha ao restaurar: $mangaTitle - $chapterName", autoDismiss = true)
                    return@withContext false
                }

                val sourceFile = File(downloadedPath)
                if (!sourceFile.exists() || sourceFile.length() == 0L) {
                    showNotification("Nuvem Telegram", "Arquivo inválido ou vazio: $chapterName", autoDismiss = true)
                    return@withContext false
                }

                val cleanName = (if (chapterDirname.isNotBlank()) chapterDirname else chapterName)
                    .removeSuffix(".cbz").removeSuffix(".zip")
                val targetFileName = DiskUtil.buildValidFilename(cleanName) + ".cbz"

                val existing = localSourceMangaDir.findFile(targetFileName)
                existing?.delete()

                val targetFile = localSourceMangaDir.createFile(targetFileName)
                val notifTitle = context.ctxStringResource(MR.strings.pref_telegram_cloud)
                if (targetFile == null) {
                    showNotification(notifTitle, context.ctxStringResource(MR.strings.tg_cloud_notif_file_error, chapterName), autoDismiss = true)
                    return@withContext false
                }

                sourceFile.inputStream().use { input ->
                    targetFile.openOutputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                releaseDownloadedFile(downloadedPath, cloudChapter.fileId)

                extractCoverFromChapter(targetFile, localSourceMangaDir)
                DiskUtil.createNoMediaFile(localSourceMangaDir, context)
                showNotification(notifTitle, context.ctxStringResource(MR.strings.tg_cloud_notif_chapter_restored, chapterName), autoDismiss = true)
                success = true
                true
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Error restoring chapter $chapterName" }
                showNotification(context.ctxStringResource(MR.strings.pref_telegram_cloud), context.ctxStringResource(MR.strings.tg_cloud_notif_restore_error, chapterName), autoDismiss = true)
                false
            } finally {
                if (!success) {
                    val notificationManager = androidx.core.app.NotificationManagerCompat.from(context)
                    notificationManager.cancel(889911)
                }
            }
        }
    }

    // ==========================================
    // SINCRONIZAR TUDO DO CANAL TELEGRAM PRO INDICE
    // ==========================================

    suspend fun syncFromTelegram(): List<CloudManga> = withContext(Dispatchers.IO) {
        val chatIdString = preferences.chatId.get()
        val targetChatId = chatIdString.toLongOrNull() ?: return@withContext getCloudIndex()

        val currentIndex = getCloudIndex().map { it.copy(chapters = it.chapters.toMutableList()) }.toMutableList()

        // 0. RECUPERAR SNAPSHOT REMOTO DO ÍNDICE (essencial em instalações novas, pois Bots não recebem histórico antigo via GetChatHistory)
        fetchRemoteIndexSnapshot(targetChatId)?.forEach { remoteManga ->
            var localManga = currentIndex.find { it.title.equals(remoteManga.title, ignoreCase = true) }
            if (localManga == null) {
                localManga = remoteManga.copy(chapters = remoteManga.chapters.toMutableList())
                currentIndex.add(localManga)
            } else {
                val mIdx = currentIndex.indexOf(localManga)
                val mergedManga = localManga.copy(
                    description = localManga.description.ifBlank { remoteManga.description },
                    coverUrl = localManga.coverUrl.ifBlank { remoteManga.coverUrl },
                    isNovel = localManga.isNovel || remoteManga.isNovel,
                )
                currentIndex[mIdx] = mergedManga
                localManga = mergedManga
                for (remoteChap in remoteManga.chapters) {
                    val existingIdx = localManga.chapters.indexOfFirst { it.name.equals(remoteChap.name, ignoreCase = true) }
                    if (existingIdx < 0) {
                        localManga.chapters.add(remoteChap)
                    } else {
                        val existing = localManga.chapters[existingIdx]
                        if (existing.remoteFileId.isBlank() && remoteChap.remoteFileId.isNotBlank()) {
                            localManga.chapters[existingIdx] = existing.copy(
                                messageId = if (existing.messageId != 0L) existing.messageId else remoteChap.messageId,
                                remoteFileId = remoteChap.remoteFileId,
                            )
                        }
                    }
                }
            }
        }

        if (tdClient == null) initializeTdlib()
        val ready = withTimeoutOrNull(15000) {
            isAuthReady.first { it }
            true
        } ?: false

        if (!ready) {
            logcat(LogPriority.ERROR) { "TDLib nao autenticado para syncFromTelegram; salvando índice recuperado via Bot API" }
            if (currentIndex.isNotEmpty()) {
                saveCloudIndex(currentIndex, syncRemote = false)
            }
            return@withContext currentIndex
        }

        // Garante que o chat está carregado e aberto no TDLib
        suspendCancellableCoroutine<Unit> { cont ->
            tdClient?.send(TdApi.GetChat(targetChatId)) { _ ->
                tdClient?.send(TdApi.OpenChat(targetChatId)) { _ ->
                    cont.resume(Unit)
                }
            }
        }

        // 1. VERIFICAR CAPÍTULOS EXISTENTES NO ÍNDICE CONTRA O TELEGRAM
        // Se a mensagem foi confirmada como apagada no Telegram, removemos do índice ("sumir só o que não estiver mais lá")
        val chaptersToCheck = mutableListOf<Pair<CloudManga, CloudChapter>>()
        for (manga in currentIndex) {
            for (chapter in manga.chapters) {
                if (chapter.messageId != 0L) {
                    chaptersToCheck.add(manga to chapter)
                }
            }
        }

        // As mensagens podem estar em chats diferentes quando uma obra tem destino próprio.
        val deadChapters = mutableSetOf<Pair<String, String>>()
        val chaptersByChat = chaptersToCheck.groupBy { (_, chapter) ->
            chapter.chatId.takeIf { it != 0L } ?: targetChatId
        }
        for ((chatId, chaptersInChat) in chaptersByChat) {
            if (chatId != targetChatId) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val client = tdClient
                    if (client == null) {
                        if (cont.isActive) cont.resume(Unit)
                    } else {
                        client.send(TdApi.GetChat(chatId)) { _ ->
                            client.send(TdApi.OpenChat(chatId)) { _ ->
                                if (cont.isActive) cont.resume(Unit)
                            }
                        }
                    }
                }
            }
            for (chunk in chaptersInChat.chunked(100)) {
                val ids = chunk.map { (_, chap) ->
                    if (chap.messageId in 1..1048575L) chap.messageId shl 20 else chap.messageId
                }.toLongArray()

                val res = suspendCancellableCoroutine<TdApi.Messages?> { cont ->
                    val client = tdClient
                    if (client == null) {
                        if (cont.isActive) cont.resume(null)
                    } else {
                        client.send(TdApi.GetMessages(chatId, ids)) { result ->
                            if (cont.isActive) cont.resume(result as? TdApi.Messages)
                        }
                    }
                }

                if (res != null) {
                    for ((index, msg) in res.messages.withIndex()) {
                        if (index < chunk.size) {
                            val (manga, chap) = chunk[index]
                            if (msg == null || msg.id == 0L || msg.content !is TdApi.MessageDocument) {
                                deadChapters.add(manga.title to chap.name)
                                logcat(LogPriority.INFO) { "Capítulo confirmado como apagado no Telegram: ${manga.title} - ${chap.name}" }
                            } else {
                                val doc = (msg.content as TdApi.MessageDocument).document.document
                                val updatedChap = chap.copy(
                                    messageId = msg.id,
                                    fileId = if (doc.id != 0) doc.id else chap.fileId,
                                    remoteFileId = if (doc.remote.id.isNotBlank()) doc.remote.id else chap.remoteFileId,
                                    chatId = msg.chatId,
                                )
                                val cIdx = manga.chapters.indexOf(chap)
                                if (cIdx >= 0) {
                                    manga.chapters[cIdx] = updatedChap
                                }
                            }
                        }
                    }
                }
            }
        }

        // Remove os capítulos mortos
        for ((mTitle, cName) in deadChapters) {
            val m = currentIndex.find { it.title.equals(mTitle, ignoreCase = true) }
            m?.chapters?.removeAll { it.name.equals(cName, ignoreCase = true) }
        }
        // Remove obras que ficaram sem capítulos
        currentIndex.removeAll { it.chapters.isEmpty() }

        // 2. ESCANEAR HISTÓRICO DO TELEGRAM PARA DESCOBRIR NOVOS CAPÍTULOS
        val existingCovers = currentIndex.associate { it.title.lowercase() to it.coverUrl }
        val existingDescs = currentIndex.associate { it.title.lowercase() to it.description }
        val libraryMangas = try {
            Injekt.get<GetLibraryManga>().await().associate { it.manga.title.lowercase() to (it.manga.thumbnailUrl ?: "") }
        } catch (e: Exception) {
            emptyMap()
        }

        val obraRegex = """(?i)(?:📖\s*)?(?:Obra|Título|Manga|Manhwa|Novel)\s*:\s*(.+)""".toRegex()
        val capRegex = """(?i)(?:📄\s*)?(?:Cap[íi]tulo|Cap|Ep|Episode)\s*:\s*(.+)""".toRegex()
        val sinopseRegex = """(?i)(?:📝\s*)?(?:Sinopse|Description|Desc)\s*:\s*(.+)""".toRegex()

        var fromMessageId = 0L
        var iterations = 0

        while (iterations < 100) {
            val messages = suspendCancellableCoroutine<Array<TdApi.Message>> { cont ->
                tdClient?.send(TdApi.GetChatHistory(targetChatId, fromMessageId, 0, 100, false)) { result ->
                    if (result is TdApi.Messages) cont.resume(result.messages)
                    else {
                        logcat(LogPriority.WARN) { "GetChatHistory retornou: $result" }
                        cont.resume(emptyArray())
                    }
                }
            }
            if (messages.isEmpty()) break

            for (msg in messages) {
                if (msg.id == fromMessageId && iterations > 0) continue
                val content = msg.content
                if (content is TdApi.MessageDocument) {
                    val caption = content.caption.text
                    val docName = content.document.fileName ?: ""
                    if (isIndexSnapshotMessage(caption, docName)) {
                        continue
                    }
                    val isNovelMsg = isLegacyOrCurrentNovelMessage(caption, docName)

                    var titleMatch: String? = null
                    var capMatch: String? = null
                    var sinopseMatch: String? = null

                    val oMatch = obraRegex.find(caption)?.groupValues?.get(1)?.trim()
                    val cMatch = capRegex.find(caption)?.groupValues?.get(1)?.trim()
                    val sMatch = sinopseRegex.find(caption)?.groupValues?.get(1)?.trim()

                    if (!oMatch.isNullOrBlank()) titleMatch = oMatch
                    if (!cMatch.isNullOrBlank()) capMatch = cMatch
                    if (!sMatch.isNullOrBlank()) sinopseMatch = sMatch

                    if (titleMatch.isNullOrBlank() || capMatch.isNullOrBlank()) {
                        val lines = caption.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }
                        if (lines.size >= 2) {
                            if (titleMatch.isNullOrBlank()) titleMatch = lines[0].removePrefix("📖").trim()
                            if (capMatch.isNullOrBlank()) capMatch = lines[1].removePrefix("📄").trim()
                        }
                    }

                    if (titleMatch.isNullOrBlank() || capMatch.isNullOrBlank()) {
                        if (docName.endsWith(".cbz", ignoreCase = true) || docName.endsWith(".zip", ignoreCase = true)) {
                            val cleanDocName = docName.removeSuffix(".cbz").removeSuffix(".zip")
                            if (cleanDocName.contains(" - ")) {
                                val parts = cleanDocName.split(" - ", limit = 2)
                                if (titleMatch.isNullOrBlank()) titleMatch = parts[0].trim()
                                if (capMatch.isNullOrBlank()) capMatch = parts[1].trim()
                            }
                        }
                    }

                    if (!titleMatch.isNullOrBlank() && !capMatch.isNullOrBlank()) {
                        var manga = currentIndex.find { it.title.equals(titleMatch, ignoreCase = true) }
                        if (manga == null) {
                            val fallbackCover = existingCovers[titleMatch.lowercase()] ?: libraryMangas[titleMatch.lowercase()] ?: ""
                            val fallbackDesc = sinopseMatch ?: existingDescs[titleMatch.lowercase()] ?: ""
                            manga = CloudManga(
                                title = titleMatch,
                                description = fallbackDesc,
                                coverUrl = fallbackCover,
                                isNovel = isNovelMsg,
                            )
                            currentIndex.add(manga)
                        } else if (manga.description.isBlank() && !sinopseMatch.isNullOrBlank()) {
                            val updatedManga = manga.copy(
                                description = sinopseMatch,
                                isNovel = manga.isNovel || isNovelMsg,
                            )
                            val mIdx = currentIndex.indexOf(manga)
                            currentIndex[mIdx] = updatedManga
                            manga = updatedManga
                        }

                        val existingCapIndex = manga.chapters.indexOfFirst { it.name.equals(capMatch, ignoreCase = true) }
                        val cloudCap = CloudChapter(
                            name = capMatch,
                            messageId = msg.id,
                            fileId = content.document.document.id,
                            remoteFileId = content.document.document.remote.id,
                            chatId = msg.chatId,
                        )
                        if (existingCapIndex >= 0) {
                            manga.chapters[existingCapIndex] = cloudCap
                        } else {
                            manga.chapters.add(cloudCap)
                        }
                    }
                }
            }
            val lastId = messages.last().id
            if (lastId == fromMessageId) break
            fromMessageId = lastId
            iterations++
        }

        // Ordena capítulos numericamente
        currentIndex.forEach { manga ->
            manga.chapters.sortBy { chap ->
                val numStr = chap.name.replace(Regex("""[^0-9.]"""), "")
                numStr.toFloatOrNull() ?: 999999f
            }
        }

        saveCloudIndex(currentIndex)
        currentIndex
    }

    // ==========================================
    // NOVELS
    // ==========================================

    suspend fun uploadNovelChapter(
        manga: Manga,
        chapter: Chapter,
        txtFile: File,
        allowDeleteLocal: Boolean = true,
        isTranslated: Boolean = false,
        onVerifiedDeleteExtraFile: UniFile? = null,
        manualOverride: Boolean = false,
        overrideTopicId: Long? = null,
    ) {
        withContext(Dispatchers.IO) {
            if ((!manualOverride && !preferences.enableTelegramCloud.get()) || txtFile.length() == 0L) return@withContext
            if (tdClient == null) initializeTdlib()

            val ready = withTimeoutOrNull(10000) {
                isAuthReady.first { it }
                true
            } ?: false

            if (!ready) {
                showNotification("Nuvem Telegram", "Novel salva no aparelho. Verifique a conexão com o Telegram.", autoDismiss = true)
                return@withContext
            }

            val destination = resolveOrEnsureDestinationForUpload(
                manga = manga,
                isNovel = true,
                isTranslated = isTranslated,
                overrideTopicId = overrideTopicId,
            )
            if (destination == null) {
                showNotification("Nuvem Telegram", "Novel salva no aparelho. Configure o destino no Telegram.", autoDismiss = true)
                return@withContext
            }
            val targetChatId = destination.chatId
            val targetTopicId = destination.topicId

            uploadMutex.withLock {
                var stagedNovelFile: File? = null
                var dispatched = false
                try {
                    val suffix = if (isTranslated) " [Traduzido]" else ""
                    val cleanFilename = buildSuffixedCleanFilename(
                        originalName = txtFile.name,
                        mangaTitle = manga.title,
                        chapterName = chapter.name,
                        fallbackExtension = txtFile.extension.ifBlank { "txt" },
                        suffix = suffix,
                    )
                    val uploadFile = if (txtFile.name == cleanFilename) {
                        txtFile
                    } else {
                        buildStagingFile(cleanFilename).also { dst ->
                            txtFile.copyTo(dst, overwrite = true)
                            stagedNovelFile = dst
                        }
                    }

                    val textCaption = buildUploadCaption(manga.title, chapter.name + suffix)
                    val caption = TdApi.FormattedText(textCaption, emptyArray())

                    val coverCache = Injekt.get<eu.kanade.tachiyomi.data.cache.CoverCache>()
                    val coverFile = coverCache.getCoverFile(manga.thumbnailUrl)
                    val thumbnail = if (coverFile != null && coverFile.exists()) {
                        TdApi.InputThumbnail(TdApi.InputFileLocal(coverFile.absolutePath), 0, 0)
                    } else null

                    val inputFile = TdApi.InputFileLocal(uploadFile.absolutePath)
                    val document = TdApi.InputMessageDocument(inputFile, thumbnail, false, caption)
                    val tdTopic = targetTopicId?.let { TdApi.MessageTopicForum(it.toInt()) }
                    val sendMessageRequest = TdApi.SendMessage(targetChatId, tdTopic, null, null, null, document)

                    showNotification("Nuvem Telegram", "Enviando Novel: ${manga.title}...", progress = 0, max = 100, ongoing = true)

                    tdClient?.send(sendMessageRequest) { result ->
                        if (result is TdApi.Message) {
                            val uFile = UniFile.fromFile(txtFile)
                            if (uFile != null) {
                                pendingUploads[PendingUploadKey(result.chatId, result.id)] = PendingUpload(
                                    file = uFile,
                                    manga = manga,
                                    chapter = chapter,
                                    tempFile = stagedNovelFile,
                                    isNovel = true,
                                    topicId = targetTopicId,
                                    allowDeleteLocal = allowDeleteLocal,
                                    isTranslated = isTranslated,
                                    onVerifiedDeleteExtraFile = onVerifiedDeleteExtraFile,
                                    chatId = result.chatId,
                                    topicTitle = destination.topicTitle.orEmpty(),
                                )
                            } else {
                                cleanupStagedFile(stagedNovelFile)
                            }
                            val doc = (result.content as? TdApi.MessageDocument)?.document?.document
                            val fileId = doc?.id ?: 0
                            val remoteId = doc?.remote?.id ?: ""
                            managerScope.launch {
                                registerInIndex(
                                    mangaTitle = manga.title,
                                    description = manga.description ?: "",
                                    coverUrl = manga.thumbnailUrl ?: "",
                                    chapterName = if (isTranslated) "${chapter.name} [Traduzido]" else chapter.name,
                                    messageId = result.id,
                                    fileId = fileId,
                                    remoteFileId = remoteId,
                                    isNovel = true,
                                    chatId = result.chatId,
                                )
                            }
                        } else if (result is TdApi.Error) {
                            cleanupStagedFile(stagedNovelFile)
                            val safeMsg = redactSecrets(result.message)
                            val topicErr = if (targetTopicId != null) {
                                "Falha estrita no tópico #$targetTopicId: $safeMsg (sem fallback silencioso)"
                            } else {
                                "Erro: $safeMsg"
                            }
                            logcat(LogPriority.ERROR) { "Erro ao empurrar novel pra TDLib: $topicErr" }
                            showNotification("Nuvem Telegram", topicErr, autoDismiss = true)
                        }
                    }
                    dispatched = true
                    delay(3000)
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR) { "Erro ao enviar novel: ${redactSecrets(e.message)}" }
                    showNotification("Nuvem Telegram", "Erro fatal ao enviar novel", autoDismiss = true)
                } finally {
                    if (!dispatched) cleanupStagedFile(stagedNovelFile)
                }
            }
        }
    }

    /**
     * Fetches one page of chat history, cancellable from the caller's coroutine.
     *
     * Returns an empty array when TDLib is unavailable or the request failed, which ends
     * the scan loop.
     */
    private suspend fun getChatHistoryPage(chatId: Long, fromMessageId: Long): Array<TdApi.Message> =
        suspendCancellableCoroutine { cont ->
            val client = tdClient
            if (client == null) {
                cont.resume(emptyArray())
                return@suspendCancellableCoroutine
            }
            client.send(TdApi.GetChatHistory(chatId, fromMessageId, 0, HISTORY_PAGE_SIZE, false)) { result ->
                if (result is TdApi.Messages) {
                    if (cont.isActive) cont.resume(result.messages)
                } else {
                    if (result is TdApi.Error) {
                        logcat(LogPriority.WARN) { "GetChatHistory falhou: ${result.message}" }
                    }
                    if (cont.isActive) cont.resume(emptyArray())
                }
            }
        }

    suspend fun restoreNovelChapter(mangaTitle: String, chapterName: String, localTargetFile: File): Boolean {
        if (!preferences.enableTelegramCloud.get()) return false
        return withContext(Dispatchers.IO) {
            if (tdClient == null) initializeTdlib()
            val ready = withTimeoutOrNull(10000) { isAuthReady.first { it }; true } ?: false
            if (!ready) return@withContext false

            val chatIdString = preferences.chatId.get()
            val targetChatId = chatIdString.toLongOrNull() ?: return@withContext false

            // 1. Tenta localizar instantaneamente via índice local em cache
            val indexedChapter = getCloudIndex()
                .firstOrNull { it.title.equals(mangaTitle, ignoreCase = true) }
                ?.chapters
                ?.firstOrNull { it.name.equals(chapterName, ignoreCase = true) }

            if (indexedChapter != null && (indexedChapter.fileId != 0 || indexedChapter.remoteFileId.isNotBlank())) {
                val indexedPath = downloadFileFromTelegram(indexedChapter.fileId, indexedChapter.remoteFileId)
                if (indexedPath != null) {
                    val sFile = File(indexedPath)
                    if (sFile.exists()) {
                        sFile.copyTo(localTargetFile, overwrite = true)
                        releaseDownloadedFile(indexedPath, indexedChapter.fileId)
                        return@withContext true
                    }
                }
            }

            // 2. Fallback: escaneia o histórico recente do canal se não estiver no índice
            var fromMessageId = 0L
            var iterations = 0
            var foundMsg: TdApi.Message? = null

            while (iterations < MAX_RESTORE_SCAN_PAGES) {
                // Cooperative cancellation between pages.
                coroutineContext.ensureActive()
                val messages = getChatHistoryPage(targetChatId, fromMessageId)
                if (messages.isEmpty()) break
                foundMsg = messages.firstOrNull { msg ->
                    val c = msg.content
                    if (c is TdApi.MessageDocument) {
                        val cap = c.caption.text
                        cap.contains(mangaTitle, ignoreCase = true) && cap.contains(chapterName, ignoreCase = true)
                    } else false
                }
                if (foundMsg != null) break
                val oldestId = messages.last().id
                if (oldestId == fromMessageId) break
                fromMessageId = oldestId
                iterations++
            }

            if (foundMsg == null) return@withContext false
            val c = foundMsg.content as? TdApi.MessageDocument ?: return@withContext false
            val fileId = c.document.document.id
            val downloadedPath = downloadFileFromTelegram(fileId, c.document.document.remote.id) ?: return@withContext false
            val sFile = File(downloadedPath)
            if (sFile.exists()) {
                sFile.copyTo(localTargetFile, overwrite = true)
                releaseDownloadedFile(downloadedPath, fileId)
                return@withContext true
            }
            false
        }
    }

    // ==========================================
    // SEGURANCA, HISTORICO E DIAGNOSTICO DO BOT
    // ==========================================

    private fun loadTransferHistory(): List<CloudTransferRecord> {
        val raw = runCatching { preferences.cloudHistoryJson.get() }.getOrDefault("")
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        CloudTransferRecord(
                            id = obj.optString("id"),
                            title = obj.optString("title"),
                            chapterName = obj.optString("chapterName"),
                            status = obj.optString("status", "UNKNOWN"),
                            sizeBytes = obj.optLong("sizeBytes", 0L),
                            timestamp = obj.optLong("timestamp", 0L),
                            localPreserved = obj.optBoolean("localPreserved", true),
                            recoverable = obj.optBoolean("recoverable", false),
                            errorReason = obj.optString("errorReason"),
                            chatId = obj.optString("chatId"),
                            topicId = obj.optLong("topicId", -1L).takeIf { it > 0L },
                            topicTitle = obj.optString("topicTitle"),
                            artifactKind = obj.optString("artifactKind", "ORIGINAL").ifBlank { "ORIGINAL" },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private suspend fun recordTransferHistory(record: CloudTransferRecord) {
        historyMutex.withLock {
            val updated = buildList {
                add(record)
                addAll(_transferHistory.value.filterNot { it.id == record.id && it.id.isNotBlank() })
            }.take(120)
            _transferHistory.value = updated
            val arr = JSONArray()
            updated.forEach { r ->
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("title", r.title)
                        .put("chapterName", r.chapterName)
                        .put("status", r.status)
                        .put("sizeBytes", r.sizeBytes)
                        .put("timestamp", r.timestamp)
                        .put("localPreserved", r.localPreserved)
                        .put("recoverable", r.recoverable)
                        .put("errorReason", redactSecrets(r.errorReason))
                        .put("chatId", r.chatId)
                        .put("topicId", r.topicId ?: -1L)
                        .put("topicTitle", r.topicTitle)
                        .put("artifactKind", r.artifactKind),
                )
            }
            preferences.cloudHistoryJson.set(arr.toString())
        }
    }

    suspend fun clearTransferHistory() {
        historyMutex.withLock {
            _transferHistory.value = emptyList()
            preferences.cloudHistoryJson.set("")
        }
    }

    fun isRecoverableWithinBotApiLimit(sizeBytes: Long): Boolean {
        return sizeBytes > 0L && sizeBytes <= BOT_API_MAX_GETFILE_BYTES
    }

    suspend fun verifyRemoteRecoverabilityAndIntegrity(
        chatId: Long,
        messageId: Long,
        remoteFileId: String,
        expectedSize: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        if (remoteFileId.isBlank() || expectedSize <= 0L) return@withContext false
        // Bot API HTTP getFile fails for files > 20 MB; preserve local copy unless confirmed under safe HTTP limit.
        if (!isRecoverableWithinBotApiLimit(expectedSize)) return@withContext false
        val botToken = normalizedBotToken()
        if (botToken.isBlank()) return@withContext false
        return@withContext runCatching {
            val client = Injekt.get<NetworkHelper>().client
            val req = Request.Builder()
                .url("$botBaseUrl/bot$botToken/getFile?file_id=$remoteFileId")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use false
                val json = JSONObject(res.body.string())
                if (!json.optBoolean("ok")) return@use false
                val result = json.optJSONObject("result") ?: return@use false
                val filePath = result.optString("file_path")
                val reportedSize = result.optLong("file_size", expectedSize)
                filePath.isNotBlank() && reportedSize > 0L && reportedSize <= BOT_API_MAX_GETFILE_BYTES
            }
        }.getOrDefault(false)
    }

    suspend fun validateBotToken(rawToken: String = preferences.botToken.get()): BotValidationResult =
        withContext(Dispatchers.IO) {
            val clean = rawToken.trim().let {
                if (it.startsWith("bot", ignoreCase = true)) it.substring(3).trim() else it
            }
            if (clean.isBlank() || !clean.contains(':')) {
                return@withContext BotValidationResult(
                    ok = false,
                    error = context.ctxStringResource(MR.strings.tg_cloud_invalid_token_format),
                )
            }
            return@withContext try {
                val client = Injekt.get<NetworkHelper>().client
                val req = Request.Builder()
                    .url("$botBaseUrl/bot$clean/getMe")
                    .get()
                    .build()
                client.newCall(req).execute().use { res ->
                    val raw = res.body.string()
                    val json = runCatching { JSONObject(raw) }.getOrNull()
                    if (!res.isSuccessful || json?.optBoolean("ok") != true) {
                        val desc = redactSecrets(json?.optString("description") ?: "HTTP ${res.code}")
                        return@withContext BotValidationResult(ok = false, error = desc)
                    }
                    val botObj = json.optJSONObject("result")
                    val username = botObj?.optString("username").orEmpty()
                    val firstName = botObj?.optString("first_name").orEmpty()
                    val botId = botObj?.optLong("id", 0L) ?: 0L
                    if (username.isNotBlank()) {
                        preferences.cloudVerifiedBotUsername.set(username)
                    }
                    BotValidationResult(
                        ok = true,
                        botId = botId,
                        botUsername = username,
                        botName = firstName,
                    )
                }
            } catch (e: Exception) {
                BotValidationResult(ok = false, error = redactSecrets(e.message ?: "Erro de rede"))
            }
        }

    suspend fun detectBotAccessibleChats(rawToken: String = preferences.botToken.get()): List<CloudDetectedChat> =
        withContext(Dispatchers.IO) {
            val clean = rawToken.trim().let {
                if (it.startsWith("bot", ignoreCase = true)) it.substring(3).trim() else it
            }
            if (clean.isBlank() || !clean.contains(':')) return@withContext emptyList()
            val found = LinkedHashMap<Long, CloudDetectedChat>()
            val client = Injekt.get<NetworkHelper>().client

            fun collectChat(chatObj: JSONObject?) {
                if (chatObj == null) return
                val id = chatObj.optLong("id", 0L)
                if (id == 0L) return
                val type = chatObj.optString("type", "unknown")
                val title = chatObj.optString("title")
                    .ifBlank { listOf(chatObj.optString("first_name"), chatObj.optString("last_name")).filter { it.isNotBlank() }.joinToString(" ") }
                    .ifBlank { "Chat $id" }
                val username = chatObj.optString("username", "")
                val isForum = chatObj.optBoolean("is_forum", false)
                found[id] = CloudDetectedChat(chatId = id, title = title, type = type, username = username, isForum = isForum)
            }

            runCatching {
                val updatesReq = Request.Builder()
                    .url("$botBaseUrl/bot$clean/getUpdates?limit=100")
                    .get()
                    .build()
                client.newCall(updatesReq).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val rawBody = res.body.string()
                    val json = JSONObject(rawBody)
                    if (!json.optBoolean("ok")) return@use
                    val results = json.optJSONArray("result") ?: return@use
                    for (i in 0 until results.length()) {
                        val upd = results.optJSONObject(i) ?: continue
                        collectChat(upd.optJSONObject("message")?.optJSONObject("chat"))
                        collectChat(upd.optJSONObject("edited_message")?.optJSONObject("chat"))
                        collectChat(upd.optJSONObject("channel_post")?.optJSONObject("chat"))
                        collectChat(upd.optJSONObject("my_chat_member")?.optJSONObject("chat"))
                    }
                    TelegramCloudDestination.discoverTopicsFromUpdatesJson(
                        chatIdFilter = null,
                        updatesJson = rawBody,
                        preferences = preferences,
                    )
                }
            }

            val configuredChat = preferences.chatId.get().trim()
            if (configuredChat.isNotBlank()) {
                runCatching {
                    val chatReq = Request.Builder()
                        .url("$botBaseUrl/bot$clean/getChat?chat_id=$configuredChat")
                        .get()
                        .build()
                    client.newCall(chatReq).execute().use { res ->
                        if (res.isSuccessful) {
                            val json = JSONObject(res.body.string())
                            if (json.optBoolean("ok")) {
                                collectChat(json.optJSONObject("result"))
                            }
                        }
                    }
                }
            }

            found.values.toList()
        }

    /**
     * Discovers forum topics in [rawChatId] using authenticated user TDLib session when ready
     * (full paginated list), falling back honestly to Bot API `getUpdates` partial discovery
     * and local persisted topics without falsely claiming a forum is empty.
     */
    suspend fun discoverForumTopicsWithStatus(
        rawChatId: String = preferences.chatId.get(),
        rawToken: String = preferences.botToken.get(),
    ): TopicDiscoveryResult = withContext(Dispatchers.IO) {
        val cleanChat = rawChatId.trim()
        val numericChat = cleanChat.toLongOrNull() ?: return@withContext TopicDiscoveryResult(
            topics = emptyList(),
            isCompleteList = false,
            source = TopicDiscoverySource.ERROR,
            errorMessage = "Chat ID inválido para descoberta de tópicos.",
        )
        val cleanToken = rawToken.trim().let {
            if (it.startsWith("bot", ignoreCase = true)) it.substring(3).trim() else it
        }
        val client = Injekt.get<NetworkHelper>().client
        var isForumDetected = preferences.cloudChatIsForum.get()

        if (cleanToken.isNotBlank()) {
            runCatching {
                val chatReq = Request.Builder()
                    .url("$botBaseUrl/bot$cleanToken/getChat?chat_id=$cleanChat")
                    .get()
                    .build()
                client.newCall(chatReq).execute().use { res ->
                    if (res.isSuccessful) {
                        val json = JSONObject(res.body.string())
                        if (json.optBoolean("ok")) {
                            val obj = json.optJSONObject("result")
                            isForumDetected = obj?.optBoolean("is_forum", false) ?: false
                            val title = obj?.optString("title")?.ifBlank { obj.optString("username") }.orEmpty()
                            preferences.cloudChatIsForum.set(isForumDetected)
                            if (title.isNotBlank()) preferences.cloudChatTitle.set(title)
                        }
                    }
                }
            }
            runCatching {
                val updatesReq = Request.Builder()
                    .url("$botBaseUrl/bot$cleanToken/getUpdates?limit=100")
                    .get()
                    .build()
                client.newCall(updatesReq).execute().use { res ->
                    if (res.isSuccessful) {
                        TelegramCloudDestination.discoverTopicsFromUpdatesJson(
                            chatIdFilter = numericChat,
                            updatesJson = res.body.string(),
                            preferences = preferences,
                        )
                    }
                }
            }
        }

        // User TDLib session (via TelegramExtensionManager) is the only official Telegram client
        // able to call GetForumTopics and return the full topic list. Bots receive BOT_METHOD_INVALID.
        val userTdTopics = runCatching {
            Injekt.get<TelegramExtensionManager>().discoverForumTopicsForCloud(numericChat)
        }.getOrElse { Result.failure(it) }

        if (userTdTopics.isSuccess) {
            val summaries = userTdTopics.getOrNull().orEmpty()
            if (summaries.isNotEmpty()) {
                isForumDetected = true
                preferences.cloudChatIsForum.set(true)
            }
            val now = System.currentTimeMillis()
            val mapped = summaries.map { ft ->
                val topicId = ft.forumTopicId.toLong()
                val title = ft.title.ifBlank { if (ft.isGeneral) "General" else "Tópico #$topicId" }
                TelegramKnownTopic(
                    chatId = numericChat.toString(),
                    topicId = topicId,
                    title = title,
                    lastUsedEpochMs = now,
                    isClosed = ft.isClosed,
                )
            }.toMutableList()
            if (isForumDetected && mapped.none { it.topicId == 1L }) {
                mapped.add(
                    0,
                    TelegramKnownTopic(
                        chatId = numericChat.toString(),
                        topicId = 1L,
                        title = "General",
                        lastUsedEpochMs = now,
                        isClosed = false,
                    ),
                )
            }
            TelegramCloudDestination.reconcileKnownTopicsFromTdlib(
                preferences = preferences,
                chatId = numericChat.toString(),
                authoritativeTopics = mapped,
            )
            val knownForChat = TelegramCloudDestination.loadKnownTopicsForChat(preferences, numericChat.toString())
            return@withContext TopicDiscoveryResult(
                topics = knownForChat,
                isCompleteList = true,
                source = TopicDiscoverySource.USER_TDLIB_COMPLETE,
                isForum = isForumDetected,
            )
        }

        val knownRaw = TelegramCloudDestination.loadKnownTopicsForChat(preferences, numericChat.toString())
        val knownForChat = if (isForumDetected && knownRaw.none { it.topicId == 1L }) {
            val generalTopic = TelegramKnownTopic(
                chatId = numericChat.toString(),
                topicId = 1L,
                title = "General",
                lastUsedEpochMs = System.currentTimeMillis(),
                isClosed = false,
            )
            listOf(generalTopic) + knownRaw
        } else {
            knownRaw
        }
        val tdErr = userTdTopics.exceptionOrNull()?.message.orEmpty()
        val authHint = if (tdErr.startsWith("CHAT_UNAVAILABLE") || tdErr.startsWith("TDLIB_")) {
            "Sessão TDLib autenticada, mas o grupo/fórum não pôde ser acessado ($tdErr). Verifique se a conta integra o grupo."
        } else {
            "A Bot API não lista tópicos antigos automaticamente; exibindo apenas tópicos de eventos recentes e links importados."
        }
        return@withContext TopicDiscoveryResult(
            topics = knownForChat,
            isCompleteList = false,
            source = TopicDiscoverySource.BOT_API_PARTIAL,
            isForum = isForumDetected,
            errorMessage = authHint,
        )
    }

    suspend fun discoverForumTopics(
        rawChatId: String = preferences.chatId.get(),
        rawToken: String = preferences.botToken.get(),
    ): List<TelegramKnownTopic> = discoverForumTopicsWithStatus(rawChatId, rawToken).topics

    /**
     * Read-only connectivity and permission verification (`getMe` + `getChat` + `getChatMember`).
     * Never posts or uploads any message to the group or General topic.
     */
    suspend fun runReadOnlyConnectivityTest(
        rawToken: String = preferences.botToken.get(),
        rawChatId: String = preferences.chatId.get(),
    ): CloudConfigDiagnostic = withContext(Dispatchers.IO) {
        val steps = mutableListOf<Pair<String, String>>()
        val cleanToken = rawToken.trim().let {
            if (it.startsWith("bot", ignoreCase = true)) it.substring(3).trim() else it
        }
        val cleanChatId = rawChatId.trim()
        val client = Injekt.get<NetworkHelper>().client

        val botRes = validateBotToken(cleanToken)
        if (!botRes.ok) {
            steps += "getMe" to "Falha: ${botRes.error}"
            return@withContext CloudConfigDiagnostic(
                overallOk = false,
                steps = steps,
                botValidation = botRes,
                errorSummary = botRes.error,
            )
        }
        steps += "getMe" to "OK (@${botRes.botUsername.ifBlank { botRes.botName }})"

        if (cleanChatId.isBlank()) {
            steps += "getChat" to "Chat ID não informado"
            return@withContext CloudConfigDiagnostic(
                overallOk = false,
                steps = steps,
                botValidation = botRes,
                errorSummary = "Informe ou detecte um Chat ID.",
            )
        }

        var numericChatId = cleanChatId
        val chatOk = runCatching {
            val req = Request.Builder()
                .url("$botBaseUrl/bot$cleanToken/getChat?chat_id=$cleanChatId")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                val json = JSONObject(res.body.string())
                if (res.isSuccessful && json.optBoolean("ok")) {
                    val chatObj = json.optJSONObject("result")
                    val resolvedId = chatObj?.optLong("id", 0L) ?: 0L
                    if (resolvedId != 0L) numericChatId = resolvedId.toString()
                    val title = chatObj?.optString("title")?.ifBlank { chatObj.optString("username") }.orEmpty()
                    val isForum = chatObj?.optBoolean("is_forum", false) ?: false
                    preferences.cloudChatIsForum.set(isForum)
                    if (title.isNotBlank()) preferences.cloudChatTitle.set(title)
                    steps += "getChat" to "OK ($numericChatId${if (title.isNotBlank()) " - $title" else ""}${if (isForum) " · Fórum" else ""})"
                    true
                } else {
                    val err = redactSecrets(json.optString("description", "HTTP ${res.code}"))
                    steps += "getChat" to "Falha: $err"
                    false
                }
            }
        }.getOrElse { e ->
            steps += "getChat" to "Falha: ${redactSecrets(e.message)}"
            false
        }

        var memberOk = false
        if (chatOk && botRes.botId > 0L) {
            memberOk = runCatching {
                val req = Request.Builder()
                    .url("$botBaseUrl/bot$cleanToken/getChatMember?chat_id=$numericChatId&user_id=${botRes.botId}")
                    .get()
                    .build()
                client.newCall(req).execute().use { res ->
                    val json = JSONObject(res.body.string())
                    if (res.isSuccessful && json.optBoolean("ok")) {
                        val m = json.optJSONObject("result")
                        val status = m?.optString("status").orEmpty()
                        val allowed = status in setOf("administrator", "creator", "member")
                        val canPost = m == null || !m.has("can_post_messages") || m.optBoolean("can_post_messages", true)
                        val canTopics = m?.optBoolean("can_manage_topics", status == "creator") ?: false
                        steps += "getChatMember" to if (allowed && canPost) {
                            "OK ($status${if (canTopics) ", can_manage_topics" else ""})"
                        } else {
                            "Falha: status=$status, can_post_messages=$canPost"
                        }
                        allowed && canPost
                    } else {
                        val err = redactSecrets(json.optString("description", "HTTP ${res.code}"))
                        steps += "getChatMember" to "Falha: $err"
                        false
                    }
                }
            }.getOrElse { e ->
                steps += "getChatMember" to "Falha: ${redactSecrets(e.message)}"
                false
            }
        } else if (chatOk) {
            memberOk = true
        }

        val overallOk = botRes.ok && chatOk && memberOk
        CloudConfigDiagnostic(
            overallOk = overallOk,
            steps = steps,
            botValidation = botRes,
            resolvedChatId = numericChatId,
            errorSummary = if (overallOk) "" else steps.lastOrNull { it.second.startsWith("Falha") }?.second.orEmpty(),
        )
    }

    suspend fun runFullConfigurationDiagnostic(
        rawToken: String = preferences.botToken.get(),
        rawChatId: String = preferences.chatId.get(),
        targetTopicId: Long? = null,
        allowGeneralTopic: Boolean = false,
    ): CloudConfigDiagnostic = withContext(Dispatchers.IO) {
        val steps = mutableListOf<Pair<String, String>>()
        val cleanToken = rawToken.trim().let {
            if (it.startsWith("bot", ignoreCase = true)) it.substring(3).trim() else it
        }
        val cleanChatId = rawChatId.trim()
        val client = Injekt.get<NetworkHelper>().client

        val botRes = validateBotToken(cleanToken)
        if (!botRes.ok) {
            steps += "getMe" to "Falha: ${botRes.error}"
            preferences.cloudSetupVerified.set(false)
            return@withContext CloudConfigDiagnostic(
                overallOk = false,
                steps = steps,
                botValidation = botRes,
                errorSummary = botRes.error,
            )
        }
        steps += "getMe" to "OK (@${botRes.botUsername.ifBlank { botRes.botName }})"

        if (cleanChatId.isBlank()) {
            steps += "getChat" to "Chat ID não informado"
            preferences.cloudSetupVerified.set(false)
            return@withContext CloudConfigDiagnostic(
                overallOk = false,
                steps = steps,
                botValidation = botRes,
                errorSummary = "Informe ou detecte um Chat ID para testar envio e leitura.",
            )
        }

        var numericChatId = cleanChatId
        var isForum = false
        val chatOk = runCatching {
            val req = Request.Builder()
                .url("$botBaseUrl/bot$cleanToken/getChat?chat_id=$cleanChatId")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                val json = JSONObject(res.body.string())
                if (res.isSuccessful && json.optBoolean("ok")) {
                    val chatObj = json.optJSONObject("result")
                    val resolvedId = chatObj?.optLong("id", 0L) ?: 0L
                    if (resolvedId != 0L) numericChatId = resolvedId.toString()
                    val title = chatObj?.optString("title")?.ifBlank { chatObj.optString("username") }.orEmpty()
                    isForum = chatObj?.optBoolean("is_forum", false) ?: false
                    preferences.cloudChatIsForum.set(isForum)
                    if (title.isNotBlank()) preferences.cloudChatTitle.set(title)
                    steps += "getChat" to "OK ($numericChatId${if (title.isNotBlank()) " - $title" else ""}${if (isForum) " · Fórum" else ""})"
                    true
                } else {
                    val err = redactSecrets(json.optString("description", "HTTP ${res.code}"))
                    steps += "getChat" to "Falha: $err"
                    false
                }
            }
        }.getOrElse { e ->
            steps += "getChat" to "Falha: ${redactSecrets(e.message)}"
            false
        }

        if (!chatOk) {
            preferences.cloudSetupVerified.set(false)
            return@withContext CloudConfigDiagnostic(
                overallOk = false,
                steps = steps,
                botValidation = botRes,
                resolvedChatId = numericChatId,
                errorSummary = steps.last().second,
            )
        }

        val effectiveTopicId = if (isForum) {
            targetTopicId ?: TelegramCloudDestination.resolveDestination(preferences)?.topicId?.takeIf { it > 0L }
        } else {
            null
        }
        if (isForum && (effectiveTopicId == null || (effectiveTopicId == 1L && !allowGeneralTopic))) {
            val err = "Fórum detectado sem tópico específico selecionado; envie apenas para um tópico escolhido ou confirme Geral explicitamente."
            steps += "topicGuard" to "Falha: $err"
            return@withContext CloudConfigDiagnostic(
                overallOk = false,
                steps = steps,
                botValidation = botRes,
                resolvedChatId = numericChatId,
                errorSummary = err,
            )
        }
        if (isForum && effectiveTopicId != null) {
            if (TelegramCloudDestination.isTopicClosed(preferences, numericChatId, effectiveTopicId)) {
                val err = "Tópico #$effectiveTopicId está fechado; escolha outro tópico (envio suspenso sem fallback para Geral)."
                steps += "topicGuard" to "Falha: $err"
                return@withContext CloudConfigDiagnostic(
                    overallOk = false,
                    steps = steps,
                    botValidation = botRes,
                    resolvedChatId = numericChatId,
                    errorSummary = err,
                )
            }
            steps += "topicGuard" to "OK (tópico alvo #$effectiveTopicId)"
        }

        val payloadBytes = "NOX_CLOUD_DIAGNOSTIC_${System.currentTimeMillis()}_OK".encodeToByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(payloadBytes)
            .joinToString("") { "%02x".format(it) }

        var sentMessageId = 0L
        var remoteFileId = ""
        val sendOk = runCatching {
            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", numericChatId)
                .addFormDataPart("disable_notification", "true")
                .addFormDataPart("caption", "Nox Cloud Check ($expectedSha)")
            if (isForum && effectiveTopicId != null && effectiveTopicId > 1L) {
                bodyBuilder.addFormDataPart("message_thread_id", effectiveTopicId.toString())
            }
            val body = bodyBuilder
                .addFormDataPart(
                    "document",
                    "nox_cloud_check.txt",
                    payloadBytes.toRequestBody("text/plain".toMediaType()),
                )
                .build()
            val req = Request.Builder()
                .url("$botBaseUrl/bot$cleanToken/sendDocument")
                .post(body)
                .build()
            client.newCall(req).execute().use { res ->
                val json = JSONObject(res.body.string())
                if (res.isSuccessful && json.optBoolean("ok")) {
                    val msgObj = json.optJSONObject("result")
                    sentMessageId = msgObj?.optLong("message_id", 0L) ?: 0L
                    remoteFileId = msgObj?.optJSONObject("document")?.optString("file_id").orEmpty()
                    val observedThread = msgObj?.optLong("message_thread_id", 1L) ?: 1L
                    if (isForum && effectiveTopicId != null && effectiveTopicId > 1L && observedThread != effectiveTopicId) {
                        steps += "sendDocument" to "Falha estrita: esperado tópico #$effectiveTopicId, recebido #$observedThread"
                        false
                    } else {
                        steps += "sendDocument" to "OK (msg=$sentMessageId${if (effectiveTopicId != null) ", tópico=#$effectiveTopicId" else ""})"
                        remoteFileId.isNotBlank()
                    }
                } else {
                    val err = redactSecrets(json.optString("description", "HTTP ${res.code}"))
                    if (isForum && effectiveTopicId != null && err.contains("TOPIC_CLOSED", ignoreCase = true)) {
                        TelegramCloudDestination.recordKnownTopic(
                            preferences = preferences,
                            chatId = numericChatId,
                            topicId = effectiveTopicId,
                            title = "",
                            isClosed = true,
                        )
                    }
                    steps += "sendDocument" to "Falha: $err"
                    false
                }
            }
        }.getOrElse { e ->
            steps += "sendDocument" to "Falha: ${redactSecrets(e.message)}"
            false
        }

        var filePath = ""
        val getFileOk = if (sendOk) {
            runCatching {
                val req = Request.Builder()
                    .url("$botBaseUrl/bot$cleanToken/getFile?file_id=$remoteFileId")
                    .get()
                    .build()
                client.newCall(req).execute().use { res ->
                    val json = JSONObject(res.body.string())
                    if (res.isSuccessful && json.optBoolean("ok")) {
                        filePath = json.optJSONObject("result")?.optString("file_path").orEmpty()
                        steps += "getFile" to if (filePath.isNotBlank()) "OK" else "Caminho vazio"
                        filePath.isNotBlank()
                    } else {
                        val err = redactSecrets(json.optString("description", "HTTP ${res.code}"))
                        steps += "getFile" to "Falha: $err"
                        false
                    }
                }
            }.getOrElse { e ->
                steps += "getFile" to "Falha: ${redactSecrets(e.message)}"
                false
            }
        } else false

        val shaOk = if (getFileOk) {
            runCatching {
                val req = Request.Builder()
                    .url("$botBaseUrl/file/bot$cleanToken/$filePath")
                    .get()
                    .build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        steps += "roundTripSha256" to "Falha download HTTP ${res.code}"
                        false
                    } else {
                        val downloaded = res.body.bytes()
                        val actualSha = MessageDigest.getInstance("SHA-256")
                            .digest(downloaded)
                            .joinToString("") { "%02x".format(it) }
                        val matched = actualSha == expectedSha
                        steps += "roundTripSha256" to if (matched) "OK (SHA-256 idêntico)" else "Divergência de hash"
                        matched
                    }
                }
            }.getOrElse { e ->
                steps += "roundTripSha256" to "Falha: ${redactSecrets(e.message)}"
                false
            }
        } else false

        if (sentMessageId > 0L) {
            runCatching {
                val delReq = Request.Builder()
                    .url("$botBaseUrl/bot$cleanToken/deleteMessage?chat_id=$numericChatId&message_id=$sentMessageId")
                    .get()
                    .build()
                client.newCall(delReq).execute().close()
            }
        }

        val overallOk = botRes.ok && chatOk && sendOk && getFileOk && shaOk
        preferences.cloudSetupVerified.set(overallOk)
        val resolvedTopicTitle = effectiveTopicId?.let { tid ->
            TelegramCloudDestination.loadKnownTopicsForChat(preferences, numericChatId)
                .firstOrNull { it.topicId == tid }
                ?.title
                ?: if (tid == 1L) "Geral" else "Tópico #$tid"
        }.orEmpty()
        recordTransferHistory(
            CloudTransferRecord(
                id = "diag_${System.currentTimeMillis()}",
                title = "Diagnóstico Nuvem",
                chapterName = if (overallOk) "Envio + SHA-256 OK" else "Falha na verificação",
                status = if (overallOk) "VERIFIED" else "FAILED",
                sizeBytes = payloadBytes.size.toLong(),
                localPreserved = true,
                recoverable = overallOk,
                errorReason = if (overallOk) "" else steps.lastOrNull()?.second.orEmpty(),
                chatId = numericChatId,
                topicId = effectiveTopicId,
                topicTitle = resolvedTopicTitle,
                artifactKind = "DIAGNOSTIC",
            ),
        )

        CloudConfigDiagnostic(
            overallOk = overallOk,
            steps = steps,
            botValidation = botRes,
            resolvedChatId = numericChatId,
            canSendMessage = sendOk,
            canGetFile = getFileOk,
            canDownloadRoundTrip = shaOk,
            sha256Verified = shaOk,
            errorSummary = if (overallOk) "" else steps.lastOrNull { it.second.startsWith("Falha") }?.second.orEmpty(),
        )
    }

    // ==========================================
    // PONTO 06 — INTEGRAÇÃO COMPLETA FONTE LOCAL <-> NUVEM TELEGRAM
    // ==========================================

    private fun Boolean?.orFalse(): Boolean = this == true

    private fun loadLocalUploadQueue(): List<LocalUploadQueueItem> = runCatching {
        val raw = preferences.localCloudUploadQueueJson.get()
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        List(arr.length()) { idx ->
            val o = arr.getJSONObject(idx)
            LocalUploadQueueItem(
                id = o.optString("id"),
                mangaId = o.optLong("mangaId", 0L),
                mangaTitle = o.optString("mangaTitle"),
                mangaUrl = o.optString("mangaUrl"),
                chapterId = o.optLong("chapterId", 0L),
                chapterName = o.optString("chapterName"),
                chapterUrl = o.optString("chapterUrl"),
                sourceId = o.optLong("sourceId", 0L),
                chapterScanlator = o.optString("chapterScanlator").takeIf { it.isNotBlank() },
                overrideTopicId = o.optLong("overrideTopicId", -1L).takeIf { it > 0L },
                contentHash = o.optString("contentHash"),
                sizeBytes = o.optLong("sizeBytes", 0L),
                status = o.optString("status", "PENDING").let {
                    if (it == "UPLOADING" || it == "PACKAGING" || it == "VERIFYING") "PENDING" else it
                },
                recoverable = o.optBoolean("recoverable", false),
                localPreserved = o.optBoolean("localPreserved", true),
                errorReason = o.optString("errorReason"),
                timestamp = o.optLong("timestamp", System.currentTimeMillis()),
            )
        }
    }.getOrDefault(emptyList())

    private fun saveLocalUploadQueue(list: List<LocalUploadQueueItem>) {
        runCatching {
            val arr = JSONArray()
            list.takeLast(200).forEach { item ->
                arr.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("mangaId", item.mangaId)
                        put("mangaTitle", item.mangaTitle)
                        put("mangaUrl", item.mangaUrl)
                        put("chapterId", item.chapterId)
                        put("chapterName", item.chapterName)
                        put("chapterUrl", item.chapterUrl)
                        put("sourceId", item.sourceId)
                        item.chapterScanlator?.let { put("chapterScanlator", it) }
                        item.overrideTopicId?.let { put("overrideTopicId", it) }
                        put("contentHash", item.contentHash)
                        put("sizeBytes", item.sizeBytes)
                        put("status", item.status)
                        put("recoverable", item.recoverable)
                        put("localPreserved", item.localPreserved)
                        put("errorReason", item.errorReason)
                        put("timestamp", item.timestamp)
                    },
                )
            }
            preferences.localCloudUploadQueueJson.set(arr.toString())
        }
    }

    internal fun loadLocalSyncedHashes(): MutableList<LocalSyncedHashRecord> = runCatching {
        val raw = preferences.localCloudSyncedHashesJson.get()
        if (raw.isBlank()) return mutableListOf()
        val arr = JSONArray(raw)
        MutableList(arr.length()) { idx ->
            val o = arr.getJSONObject(idx)
            LocalSyncedHashRecord(
                dedupKey = o.optString("dedupKey"),
                sha256 = o.optString("sha256"),
                sizeBytes = o.optLong("sizeBytes", 0L),
                seriesTitle = o.optString("seriesTitle"),
                chapterName = o.optString("chapterName"),
                messageId = o.optLong("messageId", 0L),
                remoteFileId = o.optString("remoteFileId"),
                recoverable = o.optBoolean("recoverable", false),
                timestamp = o.optLong("timestamp", System.currentTimeMillis()),
            )
        }
    }.getOrDefault(mutableListOf())

    private suspend fun recordLocalSyncedHash(record: LocalSyncedHashRecord) = localQueueMutex.withLock {
        val current = loadLocalSyncedHashes()
        current.removeAll { it.dedupKey == record.dedupKey && it.sha256 == record.sha256 && it.sizeBytes == record.sizeBytes }
        current.add(record)
        runCatching {
            val arr = JSONArray()
            current.takeLast(1_000).forEach { r ->
                arr.put(
                    JSONObject().apply {
                        put("dedupKey", r.dedupKey)
                        put("sha256", r.sha256)
                        put("sizeBytes", r.sizeBytes)
                        put("seriesTitle", r.seriesTitle)
                        put("chapterName", r.chapterName)
                        put("messageId", r.messageId)
                        put("remoteFileId", r.remoteFileId)
                        put("recoverable", r.recoverable)
                        put("timestamp", r.timestamp)
                    },
                )
            }
            preferences.localCloudSyncedHashesJson.set(arr.toString())
        }
    }

    private suspend fun updateLocalQueueItemStatus(
        itemId: String,
        status: String,
        recoverable: Boolean? = null,
        localPreserved: Boolean? = null,
        errorReason: String? = null,
        contentHash: String? = null,
        sizeBytes: Long? = null,
        progressPercent: Int? = null,
        uploadedBytes: Long? = null,
        stageDetail: String? = null,
    ) = localQueueMutex.withLock {
        val updated = _localUploadQueue.value.map { item ->
            if (item.id != itemId) {
                item
            } else {
                item.copy(
                    status = status,
                    recoverable = recoverable ?: item.recoverable,
                    localPreserved = localPreserved ?: item.localPreserved,
                    errorReason = errorReason ?: item.errorReason,
                    contentHash = contentHash ?: item.contentHash,
                    sizeBytes = sizeBytes ?: item.sizeBytes,
                    progressPercent = progressPercent ?: item.progressPercent,
                    uploadedBytes = uploadedBytes ?: item.uploadedBytes,
                    stageDetail = stageDetail ?: item.stageDetail,
                )
            }
        }
        _localUploadQueue.value = updated
        saveLocalUploadQueue(updated)
    }

    private fun updateLocalQueueItemProgress(
        itemId: String,
        progressPercent: Int,
        uploadedBytes: Long,
        stageDetail: String,
    ) {
        _localUploadQueue.value = _localUploadQueue.value.map { item ->
            if (item.id != itemId) {
                item
            } else {
                item.copy(
                    progressPercent = progressPercent,
                    uploadedBytes = uploadedBytes,
                    stageDetail = stageDetail,
                )
            }
        }
    }

    private suspend fun verifyRemoteSha256Integrity(remoteFileId: String, expectedSha256: String): Boolean {
        val cleanToken = normalizedBotToken()
        if (cleanToken.isBlank() || remoteFileId.isBlank() || expectedSha256.isBlank()) return false
        return withContext(Dispatchers.IO) {
            val tmp = File(context.cacheDir, "tg_verify_${System.currentTimeMillis()}.tmp")
            try {
                if (!downloadViaBotApi(remoteFileId, tmp) || !tmp.exists() || tmp.length() == 0L) return@withContext false
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(65_536)
                tmp.inputStream().use { inp ->
                    var read = inp.read(buf)
                    while (read > 0) {
                        digest.update(buf, 0, read)
                        read = inp.read(buf)
                    }
                }
                val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
                actualHex.equals(expectedSha256, ignoreCase = true)
            } catch (_: Throwable) {
                false
            } finally {
                tmp.delete()
            }
        }
    }

    fun resolveLocalChapterUniFile(mangaUrl: String, chapterUrl: String): UniFile? {
        val storageManager = Injekt.get<StorageManager>()
        val baseDir = storageManager.getLocalSourceDirectory() ?: return null
        val cleanChapter = chapterUrl.substringBefore("#epub_ch=")
        if (cleanChapter == mangaUrl) {
            return baseDir.findFile(mangaUrl)
        }
        val rootDir = baseDir.findFile(mangaUrl)
        if (rootDir == null) {
            return baseDir.findFile(cleanChapter)
        }
        if (!rootDir.isDirectory) return rootDir
        val rel = cleanChapter.removePrefix("$mangaUrl/").trim('/')
        if (rel.isBlank()) return rootDir
        var current: UniFile? = rootDir
        for (segment in rel.split('/')) {
            if (segment.isBlank()) continue
            current = current?.findFile(segment) ?: return null
        }
        return current
    }

    fun resolveChapterUniFileForManualUpload(
        mangaId: Long,
        mangaTitle: String,
        mangaUrl: String,
        sourceId: Long,
        chapterId: Long,
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
    ): UniFile? {
        resolveLocalChapterUniFile(mangaUrl, chapterUrl)?.let { if (it.exists()) return it }
        if (sourceId != 0L) {
            runCatching {
                val novelFile = Injekt.get<eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager>()
                    .getChapterFile(mangaId, chapterId)
                if (novelFile.isFile && novelFile.length() > 0L) {
                    return UniFile.fromFile(novelFile)
                }
            }
            runCatching {
                val provider = Injekt.get<eu.kanade.tachiyomi.data.download.DownloadProvider>()
                val source = Injekt.get<tachiyomi.domain.source.service.SourceManager>().getOrStub(sourceId)
                provider.findChapterDir(chapterName, chapterScanlator, chapterUrl, mangaTitle, source)
                    ?.let { if (it.exists()) return it }
            }
        }
        return null
    }

    fun computeUniFileSha256(target: UniFile): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65_536)
        var totalSize = 0L
        if (target.isDirectory) {
            val files = target.listFiles()
                ?.filter { it.isFile && !it.name.orEmpty().startsWith('.') }
                ?.sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                .orEmpty()
            for (f in files) {
                val nameBytes = f.name.orEmpty().toByteArray(Charsets.UTF_8)
                digest.update(nameBytes)
                f.openInputStream().use { inp ->
                    var read = inp.read(buf)
                    while (read > 0) {
                        digest.update(buf, 0, read)
                        totalSize += read
                        read = inp.read(buf)
                    }
                }
            }
        } else if (target.isFile) {
            target.openInputStream().use { inp ->
                var read = inp.read(buf)
                while (read > 0) {
                    digest.update(buf, 0, read)
                    totalSize += read
                    read = inp.read(buf)
                }
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return hex to totalSize
    }

    suspend fun scanLocalSourceSeries(): List<LocalScanSeries> = withContext(Dispatchers.IO) {
        val storageManager = Injekt.get<StorageManager>()
        val syncedHashes = loadLocalSyncedHashes()
        val cloudIndex = getCloudIndex()
        val results = ArrayList<LocalScanSeries>()

        val baseDir = storageManager.getLocalSourceDirectory()
        val entries = baseDir?.listFiles()
            ?.filter { !it.name.orEmpty().startsWith('.') }
            .orEmpty()

        entries.mapNotNullTo(results) { entry ->
            val dirName = entry.name.orEmpty()
            if (dirName.isBlank()) return@mapNotNullTo null
            val chapters = if (entry.isDirectory) {
                entry.listFiles()
                    ?.filter { ch ->
                        val fn = ch.name.orEmpty()
                        !fn.startsWith('.') &&
                            !fn.equals("cover.jpg", true) &&
                            !fn.equals("cover.png", true) &&
                            !fn.equals("ComicInfo.xml", true) &&
                            (ch.isDirectory || fn.endsWith(".cbz", true) || fn.endsWith(".zip", true) || fn.endsWith(".pdf", true) || fn.endsWith(".epub", true))
                    }
                    .orEmpty()
            } else {
                val fn = entry.name.orEmpty()
                if (fn.endsWith(".cbz", true) || fn.endsWith(".zip", true) || fn.endsWith(".pdf", true) || fn.endsWith(".epub", true)) {
                    listOf(entry)
                } else {
                    emptyList()
                }
            }
            if (chapters.isEmpty()) return@mapNotNullTo null
            var totalBytes = 0L
            var over20 = 0
            var dupCount = 0
            for (ch in chapters) {
                val (sha, bytes) = runCatching { computeUniFileSha256(ch) }.getOrDefault("" to 0L)
                totalBytes += bytes
                if (bytes > BOT_API_MAX_GETFILE_BYTES) over20++
                val chTitle = ch.name.orEmpty().substringBeforeLast('.')
                if (isAlreadySyncedInCloud(dirName, chTitle, sha, bytes, syncedHashes, cloudIndex)) {
                    dupCount++
                }
            }
            LocalScanSeries(
                dirName = dirName,
                title = dirName.substringBeforeLast('.').ifBlank { dirName },
                chaptersCount = chapters.size,
                totalBytes = totalBytes,
                over20MbCount = over20,
                duplicateCount = dupCount,
            )
        }

        // Also include library works that have downloaded chapters from online sources.
        val libraryWorks = runCatching { Injekt.get<GetLibraryManga>().await() }.getOrDefault(emptyList())
        val getChaptersByMangaId = runCatching { Injekt.get<GetChaptersByMangaId>() }.getOrNull()
        val seenTitles = results.mapTo(HashSet()) { TelegramDocumentClassifier.normalizeSeriesKey(it.title) }
        if (getChaptersByMangaId != null) {
            for (lib in libraryWorks) {
                val manga = lib.manga
                val normTitle = TelegramDocumentClassifier.normalizeSeriesKey(manga.title)
                if (normTitle in seenTitles) continue
                val chapters = runCatching { getChaptersByMangaId.await(manga.id) }.getOrDefault(emptyList())
                var downloadedCount = 0
                var totalBytes = 0L
                var over20 = 0
                var dupCount = 0
                for (ch in chapters) {
                    val uFile = resolveChapterUniFileForManualUpload(
                        mangaId = manga.id,
                        mangaTitle = manga.title,
                        mangaUrl = manga.url,
                        sourceId = manga.source,
                        chapterId = ch.id,
                        chapterName = ch.name,
                        chapterScanlator = ch.scanlator,
                        chapterUrl = ch.url,
                    ) ?: continue
                    if (!uFile.exists()) continue
                    downloadedCount++
                    val (sha, bytes) = runCatching { computeUniFileSha256(uFile) }.getOrDefault("" to 0L)
                    totalBytes += bytes
                    if (bytes > BOT_API_MAX_GETFILE_BYTES) over20++
                    if (isAlreadySyncedInCloud(manga.title, ch.name, sha, bytes, syncedHashes, cloudIndex)) {
                        dupCount++
                    }
                }
                if (downloadedCount > 0) {
                    seenTitles += normTitle
                    results += LocalScanSeries(
                        dirName = "lib_${manga.id}",
                        title = manga.title,
                        chaptersCount = downloadedCount,
                        totalBytes = totalBytes,
                        over20MbCount = over20,
                        duplicateCount = dupCount,
                        mangaId = manga.id,
                        sourceId = manga.source,
                        isLibraryDownload = true,
                    )
                }
            }
        }
        results.sortedWith { a, b -> a.title.compareToCaseInsensitiveNaturalOrder(b.title) }
    }

    suspend fun previewLocalChaptersUpload(
        manga: Manga,
        chapters: List<Chapter>,
    ): LocalBatchPreview = withContext(Dispatchers.IO) {
        val syncedHashes = loadLocalSyncedHashes()
        val cloudIndex = getCloudIndex()
        var uploadable = 0
        var duplicates = 0
        var over20 = 0
        var over50 = 0
        var missing = 0
        var totalBytes = 0L
        var uploadableBytes = 0L

        for (ch in chapters) {
            val uFile = resolveChapterUniFileForManualUpload(
                mangaId = manga.id,
                mangaTitle = manga.title,
                mangaUrl = manga.url,
                sourceId = manga.source,
                chapterId = ch.id,
                chapterName = ch.name,
                chapterScanlator = ch.scanlator,
                chapterUrl = ch.url,
            )
            if (uFile == null || !uFile.exists()) {
                missing++
                continue
            }
            val (sha, bytes) = runCatching { computeUniFileSha256(uFile) }.getOrDefault("" to 0L)
            totalBytes += bytes
            if (isAlreadySyncedInCloud(manga.title, ch.name, sha, bytes, syncedHashes, cloudIndex)) {
                duplicates++
            } else {
                uploadable++
                uploadableBytes += bytes
                if (bytes > BOT_API_MAX_GETFILE_BYTES) over20++
                if (bytes > BOT_API_MAX_SEND_BYTES) over50++
            }
        }
        LocalBatchPreview(
            totalChapters = chapters.size,
            uploadableCount = uploadable,
            duplicateCount = duplicates,
            over20MbCount = over20,
            over50MbCount = over50,
            missingFilesCount = missing,
            totalBytes = totalBytes,
            uploadableBytes = uploadableBytes,
        )
    }

    suspend fun enqueueLocalChaptersUpload(
        manga: Manga,
        chapters: List<Chapter>,
        skipDuplicates: Boolean = true,
        overrideTopicId: Long? = null,
    ): List<LocalUploadQueueItem> = withContext(Dispatchers.IO) {
        val syncedHashes = loadLocalSyncedHashes()
        val cloudIndex = getCloudIndex()
        val newItems = mutableListOf<LocalUploadQueueItem>()
        for (ch in chapters) {
            val uFile = resolveChapterUniFileForManualUpload(
                mangaId = manga.id,
                mangaTitle = manga.title,
                mangaUrl = manga.url,
                sourceId = manga.source,
                chapterId = ch.id,
                chapterName = ch.name,
                chapterScanlator = ch.scanlator,
                chapterUrl = ch.url,
            )
            if (uFile == null || !uFile.exists()) continue
            val (sha, bytes) = runCatching { computeUniFileSha256(uFile) }.getOrDefault("" to 0L)
            val isDup = skipDuplicates && isAlreadySyncedInCloud(manga.title, ch.name, sha, bytes, syncedHashes, cloudIndex)
            newItems.add(
                LocalUploadQueueItem(
                    id = "localq_${manga.id}_${ch.id}_${System.nanoTime()}",
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    mangaUrl = manga.url,
                    chapterId = ch.id,
                    chapterName = ch.name,
                    chapterUrl = ch.url,
                    sourceId = manga.source,
                    chapterScanlator = ch.scanlator,
                    overrideTopicId = overrideTopicId,
                    contentHash = sha,
                    sizeBytes = bytes,
                    status = if (isDup) "SKIPPED_DUPLICATE" else "PENDING",
                    localPreserved = true,
                ),
            )
        }
        localQueueMutex.withLock {
            val updated = _localUploadQueue.value + newItems
            _localUploadQueue.value = updated
            saveLocalUploadQueue(updated)
        }
        startLocalQueueWorker()
        newItems
    }

    suspend fun enqueueLocalScanSeries(series: LocalScanSeries): Int = withContext(Dispatchers.IO) {
        if (series.isLibraryDownload && series.mangaId > 0L) {
            val lib = runCatching {
                Injekt.get<GetLibraryManga>().await().firstOrNull { it.manga.id == series.mangaId }
            }.getOrNull() ?: return@withContext 0
            val chapters = runCatching {
                Injekt.get<GetChaptersByMangaId>().await(series.mangaId)
            }.getOrDefault(emptyList())
            val queued = enqueueLocalChaptersUpload(lib.manga, chapters, skipDuplicates = true)
            return@withContext queued.count { it.status == "PENDING" }
        }
        val storageManager = Injekt.get<StorageManager>()
        val baseDir = storageManager.getLocalSourceDirectory() ?: return@withContext 0
        val entry = baseDir.findFile(series.dirName) ?: return@withContext 0
        val chapterFiles = if (entry.isDirectory) {
            entry.listFiles()
                ?.filter { ch ->
                    val fn = ch.name.orEmpty()
                    !fn.startsWith('.') &&
                        !fn.equals("cover.jpg", true) &&
                        !fn.equals("cover.png", true) &&
                        !fn.equals("ComicInfo.xml", true) &&
                        (ch.isDirectory || fn.endsWith(".cbz", true) || fn.endsWith(".zip", true) || fn.endsWith(".pdf", true) || fn.endsWith(".epub", true))
                }
                ?.sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                .orEmpty()
        } else {
            listOf(entry)
        }
        val syntheticManga = Manga.create().copy(id = 0L, title = series.title, url = series.dirName)
        val syntheticChapters = chapterFiles.mapIndexed { idx, file ->
            val relUrl = if (entry.isDirectory) "${series.dirName}/${file.name}" else series.dirName
            Chapter.create().copy(
                id = (idx + 1).toLong(),
                name = file.name.orEmpty().substringBeforeLast('.').ifBlank { file.name.orEmpty() },
                url = relUrl,
            )
        }
        val queued = enqueueLocalChaptersUpload(syntheticManga, syntheticChapters, skipDuplicates = true)
        queued.count { it.status == "PENDING" }
    }

    fun startLocalQueueWorker() {
        if (localQueueWorkerJob?.isActive == true) return
        localQueueWorkerJob = managerScope.launch {
            _isLocalQueueRunning.value = true
            val notifTitle = runCatching { context.ctxStringResource(MR.strings.tg_cloud_notif_title) }
                .getOrDefault("Telegram Cloud")
            try {
                while (true) {
                    val next = _localUploadQueue.value.firstOrNull { it.status == "PENDING" } ?: break
                    processSingleLocalQueueItem(next)
                }
            } finally {
                _isLocalQueueRunning.value = false
                val q = _localUploadQueue.value
                val stillActive = q.any {
                    it.status == "PENDING" || it.status == "TRANSLATING" || it.status == "PACKAGING" || it.status == "UPLOADING" || it.status == "VERIFYING"
                }
                if (!stillActive) {
                    val done = q.count { it.status == "COMPLETED" }
                    val skipped = q.count { it.status == "SKIPPED_DUPLICATE" }
                    val failed = q.count { it.status == "FAILED" }
                    val summary = when {
                        failed > 0 && done == 0 -> "Falha no envio ($failed erro(s))"
                        skipped > 0 && done == 0 -> "Nenhuma novidade ($skipped já na nuvem)"
                        failed > 0 -> "Envio finalizado: $done enviados, $failed falharam"
                        skipped > 0 -> "Envio concluído: $done enviados, $skipped duplicados ignorados"
                        done > 0 -> "Envio concluído ($done capítulo(s))"
                        else -> "Envio finalizado"
                    }
                    finishUploadNotification(notifTitle, summary)
                }
            }
        }
    }

    fun cancelLocalUploadQueue() {
        localQueueWorkerJob?.cancel()
        localQueueWorkerJob = null
        _isLocalQueueRunning.value = false
        finishUploadNotification("Nuvem Telegram", "Envio cancelado")
        managerScope.launch {
            localQueueMutex.withLock {
                val updated = _localUploadQueue.value.map {
                    if (it.status == "PENDING" || it.status == "TRANSLATING" || it.status == "PACKAGING" || it.status == "UPLOADING") {
                        it.copy(status = "CANCELLED")
                    } else {
                        it
                    }
                }
                _localUploadQueue.value = updated
                saveLocalUploadQueue(updated)
            }
        }
    }

    fun retryFailedLocalUploads() {
        managerScope.launch {
            localQueueMutex.withLock {
                val updated = _localUploadQueue.value.map {
                    if (it.status == "FAILED" || it.status == "CANCELLED") {
                        it.copy(status = "PENDING", errorReason = "")
                    } else {
                        it
                    }
                }
                _localUploadQueue.value = updated
                saveLocalUploadQueue(updated)
            }
            startLocalQueueWorker()
        }
    }

    fun clearCompletedLocalQueue() {
        managerScope.launch {
            localQueueMutex.withLock {
                val updated = _localUploadQueue.value.filter {
                    it.status == "PENDING" ||
                        it.status == "TRANSLATING" ||
                        it.status == "PACKAGING" ||
                        it.status == "UPLOADING" ||
                        it.status == "VERIFYING"
                }
                _localUploadQueue.value = updated
                saveLocalUploadQueue(updated)
            }
        }
    }

    private suspend fun ensureMaterializedTranslatedCbz(
        item: LocalUploadQueueItem,
        manga: Manga,
        chapter: Chapter,
        notifTitle: String,
    ): File? {
        buildMaterializedTranslatedCbz(manga, chapter)?.let { return it }
        val manager = runCatching { Injekt.get<eu.kanade.translation.TranslationManager>() }.getOrNull()
            ?: return null
        updateLocalQueueItemStatus(
            item.id,
            "TRANSLATING",
            progressPercent = 0,
            stageDetail = "Traduzindo páginas...",
        )
        showNotification(
            notifTitle,
            "${item.mangaTitle} — ${item.chapterName} • Traduzindo páginas...",
            progress = 0,
            max = 100,
            ongoing = true,
        )
        manager.translateChapter(
            manga,
            chapter,
            eu.kanade.translation.TranslationRequestOrigin.USER_ACTION,
        )
        val deadline = System.currentTimeMillis() + 180_000L
        var lastPct = -1
        while (System.currentTimeMillis() < deadline) {
            val status = manager.getChapterTranslationStatus(
                chapter.id,
                chapter.name,
                chapter.scanlator,
                manga.title,
                manga.source,
            )
            val prog = manager.queueState.value.firstOrNull { it.chapter.id == chapter.id }?.progress
            if (prog != null && prog.totalPages > 0) {
                val pct = ((prog.completedPages * 100L) / prog.totalPages).toInt().coerceIn(0, 99)
                if (pct != lastPct) {
                    lastPct = pct
                    val detail = "Traduzindo páginas (pág. ${prog.completedPages}/${prog.totalPages} • $pct%)"
                    updateLocalQueueItemProgress(item.id, pct, 0L, detail)
                    showNotification(
                        notifTitle,
                        "${item.mangaTitle} — ${item.chapterName} ($detail)",
                        progress = pct,
                        max = 100,
                        ongoing = true,
                    )
                }
            }
            if (status == eu.kanade.translation.model.Translation.State.TRANSLATED && !manager.isRunning) {
                break
            }
            if (status == eu.kanade.translation.model.Translation.State.ERROR && !manager.isRunning) {
                return null
            }
            kotlinx.coroutines.delay(350L)
        }
        return buildMaterializedTranslatedCbz(manga, chapter)
    }

    private suspend fun processSingleLocalQueueItem(item: LocalUploadQueueItem) {
        val notifTitle = runCatching { context.ctxStringResource(MR.strings.tg_cloud_notif_title) }
            .getOrDefault("Telegram Cloud")
        val botToken = normalizedBotToken()
        val hasGlobalChat = preferences.chatId.get().isNotBlank()
        if (botToken.isBlank() && (tdClient == null || !isAuthReady.value)) {
            updateLocalQueueItemStatus(item.id, "FAILED", errorReason = "Bot Token do Telegram não configurado")
            return
        }
        if (!hasGlobalChat) {
            val hasWorkDest = TelegramCloudDestination.findWorkDestination(preferences, item.mangaId, item.mangaTitle) != null
            if (!hasWorkDest && item.overrideTopicId == null) {
                updateLocalQueueItemStatus(item.id, "FAILED", errorReason = "Chat/Grupo Telegram não configurado")
                return
            }
        }
        val uFile = resolveChapterUniFileForManualUpload(
            mangaId = item.mangaId,
            mangaTitle = item.mangaTitle,
            mangaUrl = item.mangaUrl,
            sourceId = item.sourceId,
            chapterId = item.chapterId,
            chapterName = item.chapterName,
            chapterScanlator = item.chapterScanlator,
            chapterUrl = item.chapterUrl,
        )
        if (uFile == null || !uFile.exists()) {
            updateLocalQueueItemStatus(item.id, "FAILED", errorReason = "Arquivo local ausente")
            return
        }
        val syntheticManga = Manga.create().copy(
            id = item.mangaId,
            source = item.sourceId,
            title = item.mangaTitle,
            url = item.mangaUrl,
        )
        val syntheticChapter = Chapter.create().copy(
            id = item.chapterId,
            mangaId = item.mangaId,
            name = item.chapterName,
            url = item.chapterUrl,
            scanlator = item.chapterScanlator,
        )
        val fallbackExtHint = if (uFile.isDirectory) {
            "cbz"
        } else {
            detectChapterExtension(uFile.name.orEmpty(), item.chapterUrl).trimStart('.')
        }
        val initialIsNovel = fallbackExtHint.equals("epub", true) || fallbackExtHint.equals("txt", true)
        val uploadMode = TelegramTranslationUploadMode.fromPref(preferences.cloudTranslationUploadMode.get())
        val wantTranslated = !initialIsNovel && (
            uploadMode == TelegramTranslationUploadMode.TRANSLATED ||
                uploadMode == TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO ||
                uploadMode == TelegramTranslationUploadMode.BOTH
            )
        val builtTranslatedFile = if (wantTranslated) {
            if (uploadMode == TelegramTranslationUploadMode.TRANSLATED || uploadMode == TelegramTranslationUploadMode.BOTH) {
                ensureMaterializedTranslatedCbz(item, syntheticManga, syntheticChapter, notifTitle)
            } else {
                buildMaterializedTranslatedCbz(syntheticManga, syntheticChapter)
            }
        } else {
            null
        }
        val shouldSendTranslated = builtTranslatedFile != null && (
            uploadMode == TelegramTranslationUploadMode.TRANSLATED ||
                uploadMode == TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO ||
                uploadMode == TelegramTranslationUploadMode.BOTH
            )
        val shouldSendOriginal = uploadMode == TelegramTranslationUploadMode.ORIGINAL ||
            uploadMode == TelegramTranslationUploadMode.BOTH ||
            uploadMode == TelegramTranslationUploadMode.TRANSLATED_WHEN_AUTO
        if (uploadMode == TelegramTranslationUploadMode.TRANSLATED && builtTranslatedFile == null) {
            updateLocalQueueItemStatus(
                item.id,
                "FAILED",
                errorReason = "Não foi possível traduzir e empacotar as páginas do capítulo.",
            )
            return
        }

        val variantsToSend = buildList<Pair<Boolean, File?>> {
            if (shouldSendOriginal) add(false to null)
            if (shouldSendTranslated) add(true to builtTranslatedFile)
        }.ifEmpty { listOf(false to null) }
        val pairedOriginalAndTranslated = variantsToSend.size >= 2

        val syncedHashes = loadLocalSyncedHashes()
        val prefetchChatId = TelegramCloudDestination
            .resolveDestination(preferences, syntheticManga.id, syntheticManga.title)
            ?.chatId ?: 0L
        val cloudIndex = getCloudIndex().ifEmpty {
            if (botToken.isNotBlank() && prefetchChatId != 0L) fetchRemoteIndexSnapshot(prefetchChatId).orEmpty() else emptyList()
        }
        var sentVariantsCount = 0
        var skippedVariantsCount = 0

        for ((isTranslatedVariant, prebuiltFile) in variantsToSend) {
            val destination = resolveOrEnsureDestinationForUpload(
                manga = syntheticManga,
                isNovel = initialIsNovel,
                isTranslated = isTranslatedVariant,
                overrideTopicId = item.overrideTopicId,
            )
            if (destination == null || destination.chatId == 0L) {
                cleanupStagedFile(prebuiltFile)
                updateLocalQueueItemStatus(
                    item.id,
                    "FAILED",
                    errorReason = "Destino/tópico inválido ou ambíguo — selecione manualmente sem fallback silencioso",
                )
                return
            }
            val targetChatId = destination.chatId
            val targetTopicId = destination.topicId
            val effectiveChapterName = if (isTranslatedVariant) "${item.chapterName} [Traduzido]" else item.chapterName
            val suffix = when {
                isTranslatedVariant -> " [Traduzido]"
                pairedOriginalAndTranslated -> " [Original]"
                else -> ""
            }
            val captionChapterName = if (!isTranslatedVariant && pairedOriginalAndTranslated) {
                "${item.chapterName} [Original]"
            } else {
                effectiveChapterName
            }

            val (baseSha, baseSize) = runCatching {
                if (prebuiltFile != null) computeFileSha256OrEmpty(prebuiltFile) to prebuiltFile.length()
                else computeUniFileSha256(uFile)
            }.getOrDefault(item.contentHash to item.sizeBytes)

            val alreadyExistsRemoteOrSynced = isAlreadySyncedInCloud(
                item.mangaTitle,
                effectiveChapterName,
                baseSha,
                baseSize,
                syncedHashes,
                cloudIndex,
                targetChatId,
            )
            if (alreadyExistsRemoteOrSynced) {
                cleanupStagedFile(prebuiltFile)
                skippedVariantsCount++
                continue
            }

            updateLocalQueueItemStatus(
                item.id,
                "PACKAGING",
                contentHash = baseSha,
                sizeBytes = baseSize,
                stageDetail = "Empacotando arquivo...",
            )
            showNotification(
                notifTitle,
                "${item.mangaTitle} — $captionChapterName • Empacotando...",
                progress = 0,
                max = 100,
                ongoing = true,
            )

            var fileToUpload: File? = null
            var isTemp = false
            try {
                val fallbackExt = if (uFile.isDirectory || isTranslatedVariant) {
                    "cbz"
                } else {
                    detectChapterExtension(uFile.name.orEmpty(), item.chapterUrl).trimStart('.')
                }
                val cleanFilename = buildSuffixedCleanFilename(
                    originalName = if (isTranslatedVariant) "${item.chapterName}.cbz" else uFile.name,
                    mangaTitle = item.mangaTitle,
                    chapterName = item.chapterName,
                    fallbackExtension = fallbackExt,
                    suffix = suffix,
                )
                fileToUpload = when {
                    prebuiltFile != null -> prebuiltFile
                    uFile.isDirectory -> {
                        val tempZip = buildStagingFile(cleanFilename)
                        val sortedFiles = uFile.listFiles()
                            ?.filter { it.isFile && !it.name.orEmpty().startsWith('.') }
                            ?.sortedWith { a, b -> a.name.orEmpty().compareToCaseInsensitiveNaturalOrder(b.name.orEmpty()) }
                            .orEmpty()
                        if (sortedFiles.isEmpty()) {
                            cleanupStagedFile(tempZip)
                            updateLocalQueueItemStatus(item.id, "FAILED", errorReason = "Pasta sem arquivos suportados")
                            return
                        }
                        ZipOutputStream(tempZip.outputStream().buffered()).use { zipOut ->
                            sortedFiles.forEach { file ->
                                zipOut.putNextEntry(ZipEntry(file.name.orEmpty()))
                                file.openInputStream().use { it.copyTo(zipOut) }
                                zipOut.closeEntry()
                            }
                        }
                        tempZip
                    }
                    uFile.uri.scheme == "file" && uFile.uri.path != null -> {
                        val rawFile = File(uFile.uri.path!!)
                        if (rawFile.name == cleanFilename) rawFile else buildStagingFile(cleanFilename).also { rawFile.copyTo(it, overwrite = true) }
                    }
                    else -> buildStagingFile(cleanFilename).also { temp ->
                        uFile.openInputStream().use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                    }
                }
                val uploadParts = partitionCbzIfNeeded(fileToUpload, cleanFilename, botToken)
                val totalParts = uploadParts.size
                val totalChapterBytes = uploadParts.sumOf { it.length() }.coerceAtLeast(1L)
                var priorBytes = 0L
                for ((partIdx, partFile) in uploadParts.withIndex()) {
                    val partFilename = if (totalParts == 1) {
                        cleanFilename
                    } else {
                        val base = cleanFilename.substringBeforeLast('.')
                        val ext = cleanFilename.substringAfterLast('.', "cbz")
                        "${base}_part${partIdx + 1}of$totalParts.$ext"
                    }
                    val partChapterName = if (totalParts == 1) {
                        effectiveChapterName
                    } else {
                        "$effectiveChapterName (Part ${partIdx + 1}/$totalParts)"
                    }
                    val partCaptionName = if (totalParts == 1) {
                        captionChapterName
                    } else {
                        "$captionChapterName (Part ${partIdx + 1}/$totalParts)"
                    }
                    val delivered = dispatchLocalQueueFile(
                        item = item,
                        uFile = uFile,
                        syntheticManga = syntheticManga,
                        syntheticChapter = syntheticChapter,
                        fileToUpload = partFile,
                        cleanFilename = partFilename,
                        effectiveChapterName = partChapterName,
                        captionChapterName = partCaptionName,
                        isTranslatedVariant = isTranslatedVariant,
                        targetChatId = targetChatId,
                        targetTopicId = targetTopicId,
                        topicTitle = destination.topicTitle.orEmpty(),
                        baseSha = baseSha,
                        botToken = botToken,
                        partIndex = partIdx,
                        totalParts = totalParts,
                        priorBytes = priorBytes,
                        totalChapterBytes = totalChapterBytes,
                    )
                    priorBytes += partFile.length()
                    if (!delivered) {
                        uploadParts.drop(partIdx + 1).forEach { leftover ->
                            if (leftover != fileToUpload && leftover.absolutePath.startsWith(context.cacheDir.absolutePath)) {
                                cleanupStagedFile(leftover)
                            }
                        }
                        if (uploadParts.size > 1 && fileToUpload.absolutePath.startsWith(context.cacheDir.absolutePath)) {
                            cleanupStagedFile(fileToUpload)
                        }
                        return
                    }
                }
                sentVariantsCount++
                if (uploadParts.size > 1 && fileToUpload.absolutePath.startsWith(context.cacheDir.absolutePath)) {
                    cleanupStagedFile(fileToUpload)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                if (fileToUpload?.absolutePath?.startsWith(context.cacheDir.absolutePath) == true) cleanupStagedFile(fileToUpload)
                updateLocalQueueItemStatus(item.id, "CANCELLED")
                throw ce
            } catch (e: Exception) {
                if (fileToUpload?.absolutePath?.startsWith(context.cacheDir.absolutePath) == true) cleanupStagedFile(fileToUpload)
                updateLocalQueueItemStatus(item.id, "FAILED", errorReason = redactSecrets(e.message))
                return
            }
        }
        val finalState = _localUploadQueue.value.firstOrNull { it.id == item.id }?.status
        if (sentVariantsCount == 0 && skippedVariantsCount > 0 && finalState != "FAILED" && finalState != "CANCELLED") {
            updateLocalQueueItemStatus(
                item.id,
                "SKIPPED_DUPLICATE",
                recoverable = true,
                localPreserved = true,
                stageDetail = "Já existe na nuvem (ignorado)",
            )
        } else if (finalState != "VERIFYING" && finalState != "FAILED" && finalState != "CANCELLED") {
            updateLocalQueueItemStatus(item.id, "COMPLETED", recoverable = true, localPreserved = true)
        }
    }

    private fun partitionCbzIfNeeded(
        sourceFile: File,
        cleanFilename: String,
        botToken: String,
    ): List<File> {
        val splitLimit = BOT_API_MAX_GETFILE_BYTES - 512_000L
        val isZipArchive = cleanFilename.endsWith(".cbz", ignoreCase = true) ||
            cleanFilename.endsWith(".zip", ignoreCase = true) ||
            sourceFile.extension.equals("cbz", ignoreCase = true) ||
            sourceFile.extension.equals("zip", ignoreCase = true)
        return if (botToken.isNotBlank() && sourceFile.length() > splitLimit && isZipArchive) {
            prepareCbzPartsForBotApi(sourceFile, splitLimit)
        } else {
            listOf(sourceFile)
        }
    }

    private fun upsertChapterQueueProgress(
        itemId: String,
        manga: Manga,
        chapter: Chapter,
        status: String,
        contentHash: String,
        sizeBytes: Long,
        progressPercent: Int,
        uploadedBytes: Long,
        stageDetail: String,
    ) {
        val current = _localUploadQueue.value
        val existingIdx = current.indexOfFirst { it.id == itemId }
        val updated = if (existingIdx >= 0) {
            current.mapIndexed { idx, item ->
                if (idx != existingIdx) item else item.copy(
                    status = status,
                    contentHash = contentHash.ifBlank { item.contentHash },
                    sizeBytes = sizeBytes.coerceAtLeast(item.sizeBytes),
                    progressPercent = progressPercent,
                    uploadedBytes = uploadedBytes,
                    stageDetail = stageDetail,
                    errorReason = if (status == "FAILED") stageDetail else "",
                )
            }
        } else {
            current + LocalUploadQueueItem(
                id = itemId,
                mangaId = manga.id,
                mangaTitle = manga.title,
                mangaUrl = manga.url,
                chapterId = chapter.id,
                chapterName = chapter.name,
                chapterUrl = chapter.url,
                sourceId = manga.source,
                chapterScanlator = chapter.scanlator,
                contentHash = contentHash,
                sizeBytes = sizeBytes,
                status = status,
                progressPercent = progressPercent,
                uploadedBytes = uploadedBytes,
                stageDetail = stageDetail,
            )
        }
        _localUploadQueue.value = updated
    }

    internal fun prepareCbzPartsForBotApi(
        sourceFile: File,
        maxPartBytes: Long = BOT_API_MAX_GETFILE_BYTES - 512_000L,
    ): List<File> {
        if (!sourceFile.exists() || sourceFile.length() <= maxPartBytes) return listOf(sourceFile)
        return runCatching {
            val parts = mutableListOf<File>()
            var partIndex = 1
            var currentFile = buildStagingFile("tg_part_${System.currentTimeMillis()}_$partIndex.cbz")
            var currentOut = ZipOutputStream(currentFile.outputStream().buffered())
            var currentBytes = 0L
            var entriesInPart = 0

            java.util.zip.ZipFile(sourceFile).use { zip ->
                val entries = zip.entries().toList().filterNot { it.isDirectory }.sortedBy { it.name }
                for (entry in entries) {
                    val data = zip.getInputStream(entry).use { it.readBytes() }
                    val estSize = data.size.toLong() + 256L
                    if (entriesInPart > 0 && currentBytes + estSize > maxPartBytes) {
                        currentOut.close()
                        parts += currentFile
                        partIndex++
                        currentFile = buildStagingFile("tg_part_${System.currentTimeMillis()}_$partIndex.cbz")
                        currentOut = ZipOutputStream(currentFile.outputStream().buffered())
                        currentBytes = 0L
                        entriesInPart = 0
                    }
                    currentOut.putNextEntry(ZipEntry(entry.name))
                    currentOut.write(data)
                    currentOut.closeEntry()
                    currentBytes += estSize
                    entriesInPart++
                }
            }
            currentOut.close()
            if (entriesInPart > 0) {
                parts += currentFile
            } else {
                cleanupStagedFile(currentFile)
            }
            if (parts.isEmpty()) listOf(sourceFile) else parts
        }.getOrElse { listOf(sourceFile) }
    }

    private suspend fun dispatchLocalQueueFile(
        item: LocalUploadQueueItem,
        uFile: UniFile,
        syntheticManga: Manga,
        syntheticChapter: Chapter,
        fileToUpload: File,
        cleanFilename: String,
        effectiveChapterName: String,
        captionChapterName: String = effectiveChapterName,
        isTranslatedVariant: Boolean,
        targetChatId: Long,
        targetTopicId: Long?,
        topicTitle: String,
        baseSha: String,
        botToken: String,
        partIndex: Int = 0,
        totalParts: Int = 1,
        priorBytes: Long = 0L,
        totalChapterBytes: Long = fileToUpload.length().coerceAtLeast(1L),
    ): Boolean {
        val isTemp = fileToUpload.absolutePath.startsWith(context.cacheDir.absolutePath)
        if (fileToUpload.length() <= 0L) {
            if (isTemp) cleanupStagedFile(fileToUpload)
            updateLocalQueueItemStatus(item.id, "FAILED", errorReason = "Empty file")
            return false
        }
        val sha = computeFileSha256OrEmpty(fileToUpload).ifBlank { baseSha }
        updateLocalQueueItemStatus(item.id, "UPLOADING", contentHash = sha, sizeBytes = totalChapterBytes)
        val isNovelFile = fileToUpload.extension.equals("epub", true) || fileToUpload.extension.equals("txt", true)
        val textCaption = buildUploadCaption(item.mangaTitle, captionChapterName)
        val notifTitle = runCatching { context.ctxStringResource(MR.strings.tg_cloud_notif_title) }
            .getOrDefault("Telegram Cloud")
        val partPrefix = if (totalParts > 1) "Part ${partIndex + 1}/$totalParts • " else ""

        if (botToken.isNotBlank() && fileToUpload.length() <= 49_500_000L) {
            var lastUiPct = -1
            val safeTotal = totalChapterBytes.coerceAtLeast(1L)
            val botRes = sendFileViaBotApiStreaming(
                chatId = targetChatId,
                topicId = targetTopicId,
                file = fileToUpload,
                cleanFilename = cleanFilename,
                caption = textCaption,
                botToken = botToken,
                onProgress = { written, _ ->
                    val cumulative = (priorBytes + written).coerceAtMost(safeTotal)
                    val pct = ((cumulative * 100L) / safeTotal).toInt().coerceIn(0, 100)
                    if (pct != lastUiPct && (pct - lastUiPct >= 2 || pct == 100)) {
                        lastUiPct = pct
                        val wMb = String.format(java.util.Locale.US, "%.1f", cumulative / 1_048_576.0)
                        val tMb = String.format(java.util.Locale.US, "%.1f", safeTotal / 1_048_576.0)
                        updateLocalQueueItemProgress(item.id, pct, cumulative, "$partPrefix$wMb / $tMb MB ($pct%)")
                        showNotification(
                            notifTitle,
                            "${item.mangaTitle} — $captionChapterName ($partPrefix$pct% • $wMb/$tMb MB)",
                            progress = pct,
                            max = 100,
                            ongoing = true,
                        )
                    }
                },
            )
            if (botRes.ok) {
                registerInIndex(
                    mangaTitle = item.mangaTitle,
                    description = "",
                    coverUrl = "",
                    chapterName = effectiveChapterName,
                    messageId = botRes.messageId,
                    fileId = botRes.fileId,
                    remoteFileId = botRes.remoteFileId,
                    isNovel = isNovelFile,
                    chatId = targetChatId,
                )
                recordLocalSyncedHash(
                    LocalSyncedHashRecord(
                        dedupKey = buildLocalDedupKey(item.mangaTitle, effectiveChapterName),
                        sha256 = sha,
                        sizeBytes = fileToUpload.length(),
                        seriesTitle = item.mangaTitle,
                        chapterName = effectiveChapterName,
                        messageId = botRes.messageId,
                        remoteFileId = botRes.remoteFileId,
                        recoverable = true,
                    ),
                )
                recordTransferHistory(
                    CloudTransferRecord(
                        id = "q_${item.id}_${if (isTranslatedVariant) "tr" else "orig"}",
                        title = item.mangaTitle,
                        chapterName = effectiveChapterName,
                        status = "COMPLETED",
                        sizeBytes = fileToUpload.length(),
                        recoverable = true,
                        localPreserved = true,
                        topicId = targetTopicId,
                        chatId = targetChatId.toString(),
                        topicTitle = topicTitle,
                        artifactKind = if (isTranslatedVariant) "TRANSLATED" else "ORIGINAL",
                    ),
                )
                if (isTemp) cleanupStagedFile(fileToUpload)
                return true
            } else if (tdClient == null || !isAuthReady.value) {
                if (isTemp) cleanupStagedFile(fileToUpload)
                val msg = if (targetTopicId != null) {
                    "Falha estrita no tópico #$targetTopicId: ${botRes.errorMessage}"
                } else {
                    botRes.errorMessage
                }
                updateLocalQueueItemStatus(item.id, "FAILED", errorReason = msg)
                return false
            }
        }

        if (tdClient == null) initializeTdlib()
        val ready = withTimeoutOrNull(15_000L) { isAuthReady.first { it }; true } ?: false
        if (!ready) {
            if (isTemp) cleanupStagedFile(fileToUpload)
            updateLocalQueueItemStatus(item.id, "FAILED", errorReason = "Cliente Telegram Cloud não autenticado")
            return false
        }
        ensureTdlibChatPrimed(targetChatId)

        val docInput = TdApi.InputMessageDocument(
            TdApi.InputFileLocal(fileToUpload.absolutePath),
            null,
            false,
            TdApi.FormattedText(textCaption, emptyArray()),
        )
        val tdTopic = targetTopicId?.let { TdApi.MessageTopicForum(it.toInt()) }
        val sendReq = TdApi.SendMessage(targetChatId, tdTopic, null, null, null, docInput)
        val sendRes = suspendCancellableCoroutine<TdApi.Object?> { cont ->
            val client = tdClient
            if (client == null) {
                if (cont.isActive) cont.resume(null)
            } else {
                client.send(sendReq) { obj -> if (cont.isActive) cont.resume(obj) }
            }
        }

        if (sendRes is TdApi.Message) {
            pendingUploads[PendingUploadKey(sendRes.chatId, sendRes.id)] = PendingUpload(
                file = uFile,
                manga = syntheticManga,
                chapter = syntheticChapter,
                tempFile = if (isTemp) fileToUpload else null,
                isNovel = isNovelFile,
                isTranslated = isTranslatedVariant,
                isLocalSourceOriginal = !isTranslatedVariant,
                expectedSha256 = sha,
                queueItemId = item.id,
                topicId = targetTopicId,
                chatId = sendRes.chatId,
                topicTitle = topicTitle,
            )
            updateLocalQueueItemStatus(item.id, "VERIFYING")
            delay(1_200L)
            return true
        } else {
            if (isTemp) cleanupStagedFile(fileToUpload)
            val baseErr = redactSecrets((sendRes as? TdApi.Error)?.message ?: "TDLib send failed")
            val errMsg = if (targetTopicId != null) {
                "Falha estrita no tópico #$targetTopicId ($baseErr) — sem fallback silencioso"
            } else {
                baseErr
            }
            updateLocalQueueItemStatus(item.id, "FAILED", errorReason = errMsg)
            return false
        }
    }

    suspend fun syncLocalSourceLibraryToCloud(): Int = withContext(Dispatchers.IO) {
        if (!preferences.enableTelegramCloud.get() || !preferences.autoSyncLocalSourceToCloud.get()) {
            return@withContext 0
        }
        val seriesList = scanLocalSourceSeries()
        var queued = 0
        for (series in seriesList) {
            queued += enqueueLocalScanSeries(series)
        }
        queued
    }

    companion object {
        private const val MAX_RESTORE_SCAN_PAGES = 30
        private const val HISTORY_PAGE_SIZE = 100
        private val uploadMutex = Mutex()
        private val BOT_TOKEN_REGEX = Regex("""\b\d{6,12}:[A-Za-z0-9_-]{30,}\b""")
        private const val INDEX_TAG = "#NoxIndex"
        private const val LEGACY_INDEX_TAG = "#YomotsuIndex"
        private const val MANGA_TAG = "#Nox"
        private const val NOVEL_TAG = "#NoxNovel"
        private const val LEGACY_NOVEL_TAG = "#YomotsuNovel"
        private const val INDEX_FILENAME = "telegram_cloud_index.json"

        fun buildUploadCaption(mangaTitle: String, chapterName: String): String {
            return "📖 Obra: ${mangaTitle.trim()}\n📄 Capítulo: ${chapterName.trim()}"
        }

        fun isLegacyOrCurrentNovelMessage(caption: String, fileName: String): Boolean {
            return caption.contains(NOVEL_TAG, ignoreCase = true) ||
                caption.contains(LEGACY_NOVEL_TAG, ignoreCase = true) ||
                fileName.endsWith(".txt", ignoreCase = true) ||
                fileName.endsWith(".epub", ignoreCase = true)
        }

        fun isIndexSnapshotMessage(caption: String, fileName: String): Boolean {
            return fileName.equals(INDEX_FILENAME, ignoreCase = true) ||
                caption.contains(INDEX_TAG, ignoreCase = true) ||
                caption.contains(LEGACY_INDEX_TAG, ignoreCase = true)
        }
        const val BOT_API_MAX_GETFILE_BYTES = 20L * 1024L * 1024L // Official Bot API HTTP getFile 20 MB limit
        const val BOT_API_MAX_SEND_BYTES = 50L * 1024L * 1024L

        fun buildLocalDedupKey(seriesTitle: String, chapterName: String): String {
            val s = TelegramDocumentClassifier.normalizeSeriesKey(seriesTitle)
            val c = TelegramDocumentClassifier.normalizeSearchKey(chapterName)
            return "$s::$c"
        }

        fun detectChapterExtension(fileName: String, chapterUrl: String): String {
            val src = fileName.ifBlank { chapterUrl }.lowercase()
            return when {
                src.endsWith(".pdf") -> ".pdf"
                src.endsWith(".epub") -> ".epub"
                src.endsWith(".zip") -> ".zip"
                else -> ".cbz"
            }
        }

        fun isAlreadySyncedInCloud(
            seriesTitle: String,
            chapterName: String,
            sha256: String,
            sizeBytes: Long,
            syncedHashes: List<LocalSyncedHashRecord>,
            cloudIndex: List<CloudManga>,
            targetChatId: Long = 0L,
        ): Boolean {
            val normSeries = TelegramDocumentClassifier.normalizeSeriesKey(seriesTitle)
            val normChap = TelegramDocumentClassifier.normalizeSearchKey(chapterName)
            val cloudSeries = cloudIndex.firstOrNull {
                TelegramDocumentClassifier.normalizeSeriesKey(it.title) == normSeries
            }
            if (cloudSeries != null && cloudSeries.chapters.any {
                    TelegramDocumentClassifier.normalizeSearchKey(it.name) == normChap &&
                        (targetChatId == 0L || it.chatId == 0L || it.chatId == targetChatId) &&
                        (it.messageId != 0L || it.remoteFileId.isNotBlank())
                }
            ) {
                return true
            }
            val key = buildLocalDedupKey(seriesTitle, chapterName)
            if (sha256.isNotBlank() && sizeBytes > 0L) {
                val matchedRecord = syncedHashes.firstOrNull {
                    it.dedupKey == key && it.sha256 == sha256 && it.sizeBytes == sizeBytes
                }
                if (matchedRecord != null && cloudSeries != null && cloudSeries.chapters.any {
                        TelegramDocumentClassifier.normalizeSearchKey(it.name) == normChap ||
                            it.remoteFileId == matchedRecord.remoteFileId
                    }
                ) {
                    return true
                }
            }
            return false
        }

        fun canSafelyDeleteLocalOriginal(
            userOptInDelete: Boolean,
            remoteConfirmed: Boolean,
            recoverableViaBotApi: Boolean,
            integrityMatched: Boolean,
            sizeBytes: Long,
        ): Boolean {
            return userOptInDelete &&
                remoteConfirmed &&
                recoverableViaBotApi &&
                integrityMatched &&
                sizeBytes in 1L..BOT_API_MAX_GETFILE_BYTES
        }
    }
}
