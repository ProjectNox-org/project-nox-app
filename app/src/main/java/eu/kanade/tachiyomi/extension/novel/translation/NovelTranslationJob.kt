package eu.kanade.tachiyomi.extension.novel.translation

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.novel.NovelSourceWrapper
import eu.kanade.tachiyomi.extension.novel.download.NovelDownloadManager
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.delay
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit
import tachiyomi.i18n.novel_translating_background

/**
 * Durable WorkManager + ForegroundService (dataSync) worker processing queued Novel chapters in the
 * background so translations keep running across app minimization, screen lock, and process recovery.
 */
class NovelTranslationJob(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    private val getManga: GetManga = Injekt.get()
    private val getChapter: GetChapter = Injekt.get()
    private val sourceManager: SourceManager = Injekt.get()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = applicationContext.notificationBuilder(Notifications.CHANNEL_TRANSLATION_PROGRESS) {
            setSmallIcon(android.R.drawable.ic_menu_edit)
            setContentTitle("Project Nox")
            setContentText(applicationContext.stringResource(MR.strings.novel_translating_background))
            setOngoing(true)
            setOnlyAlertOnce(true)
            setProgress(0, 0, true)
            priority = NotificationCompat.PRIORITY_LOW
        }.build()
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    override suspend fun doWork(): Result {
        setForegroundSafely()

        val wakeLock = runCatching {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }.getOrNull()

        var needsNetworkRetry = false
        try {
            val queue = NovelTranslator.batchQueue
            while (!isStopped) {
                val pending = queue.items.value.firstOrNull {
                    it.status == NovelBatchQueueStatus.PENDING ||
                        it.status == NovelBatchQueueStatus.RUNNING
                } ?: break

                if (wakeLock?.isHeld == false) {
                    runCatching { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
                }

                val chapter = getChapter.await(pending.chapterId)
                val manga = getManga.await(pending.mangaId)
                if (chapter == null || manga == null) {
                    queue.markStatus(pending.chapterId, NovelBatchQueueStatus.CANCELLED)
                    continue
                }

                queue.markStatus(pending.chapterId, NovelBatchQueueStatus.RUNNING, progressPercent = pending.progressPercent)

                val novelSource = sourceManager.get(manga.source) as? NovelSourceWrapper
                val rawContent = NovelDownloadManager.readDownloadedChapterRaw(manga.id, chapter.id)
                    ?: if (novelSource != null) {
                        runCatching { novelSource.getChapterText(manga.url, chapter.url) }.getOrNull()
                    } else {
                        null
                    }

                if (rawContent.isNullOrBlank()) {
                    if (!applicationContext.activeNetworkState().isOnline) {
                        needsNetworkRetry = true
                        queue.markStatus(pending.chapterId, NovelBatchQueueStatus.PENDING, errorMessage = "Waiting for network")
                        break
                    }
                    queue.markStatus(pending.chapterId, NovelBatchQueueStatus.FAILED, errorMessage = "Chapter text unavailable")
                    continue
                }

                try {
                    val translated = NovelTranslator.translate(
                        chapterId = chapter.id,
                        text = rawContent,
                        sourceLang = NovelTranslator.resolveSourceLanguageCode("auto"),
                        targetLang = pending.targetLang.ifBlank {
                            NovelTranslator.resolveTargetLanguageCode("pt", applicationContext)
                        },
                        seriesTitle = manga.title,
                        sourceLangHint = novelSource?.lang,
                        onProgress = { pct -> queue.updateProgress(chapter.id, pct) },
                    )
                    if (translated.isNotBlank()) {
                        if (novelSource != null) {
                            NovelDownloadManager.saveToNoxFolder(
                                source = novelSource,
                                manga = manga,
                                chapter = chapter,
                                cleanText = NovelDownloadManager.cleanHtmlToPlainTextPublic(rawContent),
                                translatedText = translated,
                            )
                        }
                        queue.markStatus(chapter.id, NovelBatchQueueStatus.COMPLETED, progressPercent = 100)
                    } else {
                        queue.markStatus(chapter.id, NovelBatchQueueStatus.FAILED, errorMessage = "Empty translation")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (err: Throwable) {
                    val online = applicationContext.activeNetworkState().isOnline
                    val isRateLimit = err is NovelTranslationAttemptException &&
                        (err.failure.kind == NovelTranslationFailureKind.RATE_LIMIT ||
                            err.failure.kind == NovelTranslationFailureKind.TRANSIENT)
                    if (!online) {
                        needsNetworkRetry = true
                        queue.markStatus(chapter.id, NovelBatchQueueStatus.PENDING, errorMessage = err.message)
                        break
                    } else if (isRateLimit) {
                        queue.markStatus(chapter.id, NovelBatchQueueStatus.PENDING, errorMessage = err.message)
                        delay(15_000L)
                    } else {
                        logcat(LogPriority.WARN, err) { "[NovelTranslationJob] Failed chapter ${chapter.id}" }
                        queue.markStatus(chapter.id, NovelBatchQueueStatus.FAILED, errorMessage = err.message)
                    }
                }
            }

            val stillPending = queue.items.value.any {
                it.status == NovelBatchQueueStatus.PENDING || it.status == NovelBatchQueueStatus.RUNNING
            }
            if (stillPending && (isStopped || needsNetworkRetry)) {
                scheduleDelayedResume(applicationContext, delayMs = 3_000L, requireNetwork = needsNetworkRetry)
            }
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "NovelTranslationJob"
        private const val RESUME_TAG = "NovelTranslationJobResume"
        private const val WAKE_LOCK_TAG = "Nox:NovelTranslationJob"
        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val NOTIFICATION_ID = Notifications.ID_TRANSLATION_PROGRESS + 1

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<NovelTranslationJob>()
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
        }

        fun scheduleDelayedResume(
            context: Context,
            delayMs: Long,
            requireNetwork: Boolean = false,
        ) {
            val builder = OneTimeWorkRequestBuilder<NovelTranslationJob>()
                .addTag(RESUME_TAG)
                .setInitialDelay(delayMs.coerceAtLeast(2_000L), TimeUnit.MILLISECONDS)
            if (requireNetwork) {
                builder.setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
            }
            WorkManager.getInstance(context)
                .enqueueUniqueWork(RESUME_TAG, ExistingWorkPolicy.REPLACE, builder.build())
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(TAG)
            WorkManager.getInstance(context).cancelUniqueWork(RESUME_TAG)
        }
    }
}
