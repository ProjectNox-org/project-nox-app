package eu.kanade.translation.translator

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

enum class MlKitModelDownloadPhase {
    IDLE,
    QUEUED,
    DOWNLOADING,
    RETRYING,
    DOWNLOADED,
    FAILED,
}

data class MlKitModelDownloadState(
    val languageCode: String,
    val phase: MlKitModelDownloadPhase = MlKitModelDownloadPhase.IDLE,
    val attempt: Int = 0,
    val maxAttempts: Int = MlKitOfflineModelDownloader.DEFAULT_MAX_ATTEMPTS,
    val errorMessage: String? = null,
)

/**
 * Sequential ML Kit offline translation model downloader with stuck-state cleanup and backoff.
 *
 * Firing 5–11 simultaneous `RemoteModelManager.download(...)` requests causes Android's
 * `DownloadManager` to throttle retries into `WAITING_TO_RETRY`. Serializing explicit downloads
 * through a single [Mutex] and resetting stalled partial states guarantees reliable completion.
 */
object MlKitOfflineModelDownloader {

    // Exposes all verified ML Kit languages so SettingsOcrModelsScreen can queue any pair cleanly.
    const val DEFAULT_MAX_ATTEMPTS = 3
    const val DEFAULT_ATTEMPT_TIMEOUT_MS = 300_000L

    internal interface Backend {
        suspend fun getDownloadedLanguageCodes(): Set<String>
        suspend fun download(code: String)
        suspend fun delete(code: String)
    }

    private val defaultBackend: Backend by lazy {
        object : Backend {
            private val manager get() = RemoteModelManager.getInstance()
            private val conditions = DownloadConditions.Builder().build()

            override suspend fun getDownloadedLanguageCodes(): Set<String> =
                manager.getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .mapTo(hashSetOf()) { it.language }

            override suspend fun download(code: String) {
                manager.download(TranslateRemoteModel.Builder(code).build(), conditions).await()
            }

            override suspend fun delete(code: String) {
                manager.deleteDownloadedModel(TranslateRemoteModel.Builder(code).build()).await()
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val _states = MutableStateFlow<Map<String, MlKitModelDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, MlKitModelDownloadState>> = _states.asStateFlow()

    suspend fun refreshDownloadedStates(
        codes: Collection<String>,
    ): Set<String> = refreshDownloadedStates(codes, defaultBackend)

    internal suspend fun refreshDownloadedStates(
        codes: Collection<String>,
        backend: Backend,
    ): Set<String> {
        val downloaded = runCatching { backend.getDownloadedLanguageCodes() }.getOrDefault(emptySet())
        _states.update { current ->
            val next = current.toMutableMap()
            for (code in codes) {
                val existing = next[code]
                if (code in downloaded) {
                    next[code] = MlKitModelDownloadState(code, MlKitModelDownloadPhase.DOWNLOADED)
                } else if (existing?.phase == MlKitModelDownloadPhase.DOWNLOADED || existing == null) {
                    next[code] = MlKitModelDownloadState(code, MlKitModelDownloadPhase.IDLE)
                }
            }
            next
        }
        return downloaded
    }

    fun enqueue(code: String): Job {
        activeJobs[code]?.takeIf { it.isActive }?.let { return it }
        _states.update { it + (code to MlKitModelDownloadState(code, MlKitModelDownloadPhase.QUEUED)) }
        val job = scope.launch {
            try {
                downloadSequential(code, defaultBackend)
            } finally {
                activeJobs.remove(code)
            }
        }
        activeJobs[code] = job
        return job
    }

    fun enqueueAll(codes: Collection<String>): List<Job> = codes.distinct().map(::enqueue)

    fun cancel(code: String) {
        activeJobs.remove(code)?.cancel()
        _states.update { current ->
            val cur = current[code]
            if (cur != null && (cur.phase == MlKitModelDownloadPhase.QUEUED ||
                    cur.phase == MlKitModelDownloadPhase.DOWNLOADING ||
                    cur.phase == MlKitModelDownloadPhase.RETRYING)
            ) {
                current + (code to MlKitModelDownloadState(code, MlKitModelDownloadPhase.IDLE))
            } else {
                current
            }
        }
    }

    fun cancelAll() {
        val keys = activeJobs.keys.toList()
        keys.forEach(::cancel)
    }

    suspend fun remove(code: String): Result<Unit> = remove(code, defaultBackend)

    internal suspend fun remove(code: String, backend: Backend): Result<Unit> {
        cancel(code)
        return queueMutex.withLock {
            runCatching { backend.delete(code) }.onSuccess {
                _states.update { it + (code to MlKitModelDownloadState(code, MlKitModelDownloadPhase.IDLE)) }
            }.onFailure { err ->
                _states.update {
                    it + (code to MlKitModelDownloadState(code, MlKitModelDownloadPhase.FAILED, errorMessage = err.localizedMessage))
                }
            }
        }
    }

    suspend fun downloadNow(
        code: String,
        attemptTimeoutMs: Long = DEFAULT_ATTEMPT_TIMEOUT_MS,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        baseBackoffMs: Long = 3_000L,
    ): Boolean = downloadSequential(
        code = code,
        backend = defaultBackend,
        attemptTimeoutMs = attemptTimeoutMs,
        maxAttempts = maxAttempts,
        baseBackoffMs = baseBackoffMs,
    )

    internal suspend fun downloadSequential(
        code: String,
        backend: Backend,
        attemptTimeoutMs: Long = DEFAULT_ATTEMPT_TIMEOUT_MS,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        baseBackoffMs: Long = 3_000L,
    ): Boolean = queueMutex.withLock {
        val already = runCatching { backend.getDownloadedLanguageCodes() }.getOrDefault(emptySet())
        if (code in already) {
            _states.update { it + (code to MlKitModelDownloadState(code, MlKitModelDownloadPhase.DOWNLOADED)) }
            return@withLock true
        }

        var lastError: String? = null
        for (attempt in 1..maxAttempts) {
            _states.update {
                it + (
                    code to MlKitModelDownloadState(
                        languageCode = code,
                        phase = if (attempt == 1) MlKitModelDownloadPhase.DOWNLOADING else MlKitModelDownloadPhase.RETRYING,
                        attempt = attempt,
                        maxAttempts = maxAttempts,
                    )
                    )
            }
            val attemptResult = try {
                val finished = withTimeoutOrNull(attemptTimeoutMs) {
                    backend.download(code)
                    true
                }
                if (finished == true) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("Download timeout (${attemptTimeoutMs / 1000}s / WAITING_TO_RETRY)"))
                }
            } catch (ce: CancellationException) {
                _states.update { it + (code to MlKitModelDownloadState(code, MlKitModelDownloadPhase.IDLE)) }
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            if (attemptResult.isSuccess) {
                val verified = runCatching { code in backend.getDownloadedLanguageCodes() }.getOrDefault(true)
                if (verified) {
                    _states.update {
                        it + (
                            code to MlKitModelDownloadState(
                                languageCode = code,
                                phase = MlKitModelDownloadPhase.DOWNLOADED,
                                attempt = attempt,
                                maxAttempts = maxAttempts,
                            )
                            )
                    }
                    return@withLock true
                }
            }

            lastError = attemptResult.exceptionOrNull()?.localizedMessage ?: "Falha ao baixar pacote ML Kit ($code)"
            if (attempt < maxAttempts) {
                // Clear stalled partial DownloadManager state before retrying with clean backoff.
                runCatching { backend.delete(code) }
                delay(baseBackoffMs * attempt)
            }
        }

        _states.update {
            it + (
                code to MlKitModelDownloadState(
                    languageCode = code,
                    phase = MlKitModelDownloadPhase.FAILED,
                    attempt = maxAttempts,
                    maxAttempts = maxAttempts,
                    errorMessage = lastError,
                )
                )
        }
        false
    }
}
