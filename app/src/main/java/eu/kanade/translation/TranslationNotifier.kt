package eu.kanade.translation

import android.content.Context
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.lang.chop
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.translation_error_google_busy_resumable
import tachiyomi.i18n.at.translation_notification_chapter_progress
import tachiyomi.i18n.at.translation_notification_error
import tachiyomi.i18n.at.translation_notification_group
import tachiyomi.i18n.at.translation_notification_inpaint_progress
import tachiyomi.i18n.at.translation_notification_page_progress
import tachiyomi.i18n.at.translation_notification_preparing
import tachiyomi.i18n.at.translation_notification_text_batch_progress
import tachiyomi.i18n.at.translation_notification_text_progress
import tachiyomi.i18n.at.translation_waiting_network_saved
import tachiyomi.i18n.at.translation_waiting_translator_resume_time
import uy.kohesive.injekt.injectLazy

internal class TranslationNotifier(private val context: Context) {

    private val securityPreferences: SecurityPreferences by injectLazy()

    private val progressBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_TRANSLATION_PROGRESS) {
            setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.ic_nox_large))
            setSmallIcon(R.drawable.ic_translate_24dp)
            setAutoCancel(false)
            setOnlyAlertOnce(true)
            setOngoing(true)
        }
    }

    private val errorBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_TRANSLATION_ERROR) {
            setSmallIcon(R.drawable.ic_warning_white_24dp)
            setAutoCancel(true)
        }
    }

    fun initialNotification() = context.notificationBuilder(Notifications.CHANNEL_TRANSLATION_PROGRESS) {
        setContentTitle(context.stringResource(ATMR.strings.translation_notification_group))
        setContentText(context.stringResource(ATMR.strings.translation_notification_preparing))
        setSmallIcon(R.drawable.ic_translate_24dp)
        setOnlyAlertOnce(true)
        setOngoing(true)
        setProgress(0, 0, true)
    }.build()

    fun onPreparing(manga: Manga, chapterName: String, chapterNumber: Int, chapterTotal: Int) {
        showProgress(
            manga = manga,
            chapterName = chapterName,
            progressText = context.stringResource(ATMR.strings.translation_notification_preparing),
            chapterNumber = chapterNumber,
            chapterTotal = chapterTotal,
            progress = 0,
            max = 0,
            indeterminate = true,
        )
    }

    fun onPageProgress(
        manga: Manga,
        chapterName: String,
        page: Int,
        totalPages: Int,
        chapterNumber: Int,
        chapterTotal: Int,
    ) {
        showProgress(
            manga = manga,
            chapterName = chapterName,
            progressText = context.stringResource(
                ATMR.strings.translation_notification_page_progress,
                page,
                totalPages,
            ),
            chapterNumber = chapterNumber,
            chapterTotal = chapterTotal,
            progress = page,
            max = totalPages,
            indeterminate = false,
        )
    }

    fun onTextTranslation(
        manga: Manga,
        chapterName: String,
        totalPages: Int,
        chapterNumber: Int,
        chapterTotal: Int,
    ) {
        showProgress(
            manga = manga,
            chapterName = chapterName,
            progressText = context.stringResource(
                ATMR.strings.translation_notification_text_progress,
                totalPages,
            ),
            chapterNumber = chapterNumber,
            chapterTotal = chapterTotal,
            progress = 0,
            max = 0,
            indeterminate = true,
        )
    }

    fun onTextTranslationBatchProgress(
        manga: Manga,
        chapterName: String,
        completedPages: Int,
        totalPages: Int,
        completedBatches: Int,
        totalBatches: Int,
        chapterNumber: Int,
        chapterTotal: Int,
    ) {
        val safeTotalPages = totalPages.coerceAtLeast(1)
        val safeCompletedPages = completedPages.coerceIn(0, safeTotalPages)
        val safeTotalBatches = totalBatches.coerceAtLeast(1)
        val safeCompletedBatches = completedBatches.coerceIn(0, safeTotalBatches)
        showProgress(
            manga = manga,
            chapterName = chapterName,
            progressText = context.stringResource(
                ATMR.strings.translation_notification_text_batch_progress,
                safeCompletedBatches,
                safeTotalBatches,
                safeCompletedPages,
                safeTotalPages,
            ),
            chapterNumber = chapterNumber,
            chapterTotal = chapterTotal,
            progress = safeCompletedPages,
            max = safeTotalPages,
            indeterminate = safeCompletedPages == 0,
        )
    }

    fun onInpaintingProgress(
        manga: Manga,
        chapterName: String,
        page: Int,
        totalPages: Int,
        chapterNumber: Int,
        chapterTotal: Int,
    ) {
        showProgress(
            manga = manga,
            chapterName = chapterName,
            progressText = context.stringResource(
                ATMR.strings.translation_notification_inpaint_progress,
                page,
                totalPages,
            ),
            chapterNumber = chapterNumber,
            chapterTotal = chapterTotal,
            progress = page,
            max = totalPages,
            indeterminate = false,
        )
    }

    fun onError(manga: Manga, chapterName: String, error: Throwable) {
        logcat(logcat.LogPriority.WARN, error) {
            "[TranslationNotifier] Translation error manga=${manga.title} chapter=$chapterName raw=${error.message}"
        }
        val friendlyText = formatFriendlyTranslationError(context, error)
        errorBuilder
            .setContentTitle("${manga.title} - $chapterName".chop(45))
            .setContentText(friendlyText)
            .setContentIntent(NotificationReceiver.openEntryPendingActivity(context, manga.id))
            .setStyle(NotificationCompat.BigTextStyle().bigText(friendlyText))
            .also { context.notify(Notifications.ID_TRANSLATION_ERROR, it.build()) }
    }

    fun onWaitingTranslator(manga: Manga, chapterName: String, resumeAtMs: Long) {
        val timeText = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(resumeAtMs))
        val text = context.stringResource(ATMR.strings.translation_waiting_translator_resume_time, timeText)
        errorBuilder
            .setContentTitle("${manga.title} - $chapterName".chop(45))
            .setContentText(text)
            .setContentIntent(NotificationReceiver.openEntryPendingActivity(context, manga.id))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .also { context.notify(Notifications.ID_TRANSLATION_ERROR, it.build()) }
    }

    fun onWaitingNetwork(manga: Manga, chapterName: String) {
        val text = context.stringResource(ATMR.strings.translation_waiting_network_saved)
        errorBuilder
            .setContentTitle("${manga.title} - $chapterName".chop(45))
            .setContentText(text)
            .setContentIntent(NotificationReceiver.openEntryPendingActivity(context, manga.id))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .also { context.notify(Notifications.ID_TRANSLATION_ERROR, it.build()) }
    }

    private fun formatFriendlyTranslationError(context: Context, error: Throwable): String {
        val providerException = generateSequence(error) { it.cause }
            .filterIsInstance<eu.kanade.translation.translator.TranslationProviderException>()
            .firstOrNull()
        if (providerException != null &&
            providerException.category == eu.kanade.translation.translator.TranslationFailureCategory.RATE_LIMIT &&
            providerException.provider == eu.kanade.translation.translator.TranslationProviderId.GOOGLE
        ) {
            return context.stringResource(ATMR.strings.translation_error_google_busy_resumable)
        }
        val raw = error.message.orEmpty()
        return raw.takeIf(String::isNotBlank)
            ?: context.stringResource(ATMR.strings.translation_notification_error)
    }

    fun dismissProgress() {
        context.cancelNotification(Notifications.ID_TRANSLATION_PROGRESS)
    }

    @Synchronized
    private fun showProgress(
        manga: Manga,
        chapterName: String,
        progressText: String,
        chapterNumber: Int,
        chapterTotal: Int,
        progress: Int,
        max: Int,
        indeterminate: Boolean,
    ) {
        val chapterProgress = context.stringResource(
            ATMR.strings.translation_notification_chapter_progress,
            chapterNumber.coerceAtLeast(1),
            chapterTotal.coerceAtLeast(1),
        )
        with(progressBuilder) {
            setContentIntent(NotificationReceiver.openEntryPendingActivity(context, manga.id))
            if (securityPreferences.hideNotificationContent.get()) {
                setContentTitle(progressText)
                setContentText(chapterProgress)
            } else {
                setContentTitle("${manga.title} - $chapterName".chop(45))
                setContentText("$progressText · $chapterProgress")
            }
            setProgress(max, progress, indeterminate)
            context.notify(Notifications.ID_TRANSLATION_PROGRESS, build())
        }
    }
}
