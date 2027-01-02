package eu.kanade.presentation.util

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.day_short
import tachiyomi.i18n.hour_short
import tachiyomi.i18n.minute_short
import tachiyomi.i18n.relative_time_span_never
import tachiyomi.i18n.seconds_short
import tachiyomi.i18n.updates_last_update_info_just_now
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

fun Duration.toDurationString(context: Context, fallback: String): String {
    if (isNegative() || this == Duration.ZERO) return fallback
    return toComponents { days, hours, minutes, seconds, _ ->
        buildList(4) {
            if (days > 0L) add(context.stringResource(MR.strings.day_short, days))
            if (hours > 0) add(context.stringResource(MR.strings.hour_short, hours))
            if (minutes > 0 && (days == 0L || hours == 0)) {
                add(
                    context.stringResource(MR.strings.minute_short, minutes),
                )
            }
            if (seconds > 0 && days == 0L && hours == 0) add(context.stringResource(MR.strings.seconds_short, seconds))
        }.joinToString(" ").ifBlank { fallback }
    }
}

@Composable
@ReadOnlyComposable
fun relativeTimeSpanString(epochMillis: Long): String {
    val now = Clock.System.now().toEpochMilliseconds()
    return when {
        epochMillis <= 0L -> stringResource(MR.strings.relative_time_span_never)
        now - epochMillis < 1.minutes.inWholeMilliseconds -> stringResource(
            MR.strings.updates_last_update_info_just_now,
        )
        else -> DateUtils.getRelativeTimeSpanString(epochMillis, now, DateUtils.MINUTE_IN_MILLIS).toString()
    }
}

fun formatTime(milliseconds: Long): String {
    return if (milliseconds > 3600000L) {
        String.format(
            "%d:%02d:%02d",
            java.util.concurrent.TimeUnit.MILLISECONDS.toHours(milliseconds),
            java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(milliseconds) -
                java.util.concurrent.TimeUnit.HOURS.toMinutes(
                    java.util.concurrent.TimeUnit.MILLISECONDS.toHours(milliseconds),
                ),
            java.util.concurrent.TimeUnit.MILLISECONDS.toSeconds(milliseconds) -
                java.util.concurrent.TimeUnit.MINUTES.toSeconds(
                    java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(milliseconds),
                ),
        )
    } else {
        String.format(
            "%d:%02d",
            java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(milliseconds),
            java.util.concurrent.TimeUnit.MILLISECONDS.toSeconds(milliseconds) -
                java.util.concurrent.TimeUnit.MINUTES.toSeconds(
                    java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(milliseconds),
                ),
        )
    }
}
