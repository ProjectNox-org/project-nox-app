package eu.kanade.translation.translator

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/**
 * Process-wide rate limiter and circuit-breaker for Google Translate requests across
 * manga chapters, novels, and manual/auto queues. Eliminates parallel request bursts,
 * enforces adaptive spacing, honors `Retry-After`, and avoids CAPTCHA evasion.
 */
object GoogleTranslateRateLimiter {

    private const val BASE_MIN_INTERVAL_MS = 220L
    private const val ELEVATED_MIN_INTERVAL_MS = 750L
    private const val DEFAULT_COOLDOWN_MS = 8_000L
    private const val MAX_COOLDOWN_MS = 60_000L

    private val mutex = Mutex()
    private val nextAllowedSlotMs = AtomicLong(0L)
    private val cooldownUntilMs = AtomicLong(0L)

    @Volatile
    private var adaptiveMinIntervalMs: Long = BASE_MIN_INTERVAL_MS

    @Volatile
    private var consecutiveCleanSuccesses: Int = 0

    @Volatile
    var totalRequestsCount: Int = 0
        private set

    @Volatile
    var totalRateLimitHits: Int = 0
        private set

    private val http200Count = AtomicInteger(0)
    private val http429Count = AtomicInteger(0)
    private val sorryChallengeCount = AtomicInteger(0)
    private val otherErrorCount = AtomicInteger(0)
    private val rateLimitWaitMs = AtomicLong(0L)

    data class GoogleRateLimiterSnapshot(
        val totalRequests: Int,
        val http200: Int,
        val http429: Int,
        val http302Sorry: Int,
        val otherErrors: Int,
        val totalRateLimitHits: Int,
        val rateLimitWaitMs: Long,
    )

    fun snapshot(): GoogleRateLimiterSnapshot = GoogleRateLimiterSnapshot(
        totalRequests = totalRequestsCount,
        http200 = http200Count.get(),
        http429 = http429Count.get(),
        http302Sorry = sorryChallengeCount.get(),
        otherErrors = otherErrorCount.get(),
        totalRateLimitHits = totalRateLimitHits,
        rateLimitWaitMs = rateLimitWaitMs.get(),
    )

    data class HttpAttemptResult<T>(
        val statusCode: Int,
        val value: T? = null,
        val retryAfterSeconds: Long? = null,
        val isBlockedChallenge: Boolean = false,
        val detailMessage: String? = null,
    )

    private fun reserveWaitMs(nowMs: Long, minIntervalMs: Long): Long {
        while (true) {
            val prev = nextAllowedSlotMs.get()
            val floor = max(prev, cooldownUntilMs.get())
            val scheduledAt = max(nowMs, floor)
            val nextSlot = scheduledAt + minIntervalMs
            if (nextAllowedSlotMs.compareAndSet(prev, nextSlot)) {
                return (scheduledAt - nowMs).coerceAtLeast(0L)
            }
        }
    }

    private fun onCleanSuccess() {
        http200Count.incrementAndGet()
        consecutiveCleanSuccesses++
        if (consecutiveCleanSuccesses >= 6 && adaptiveMinIntervalMs > BASE_MIN_INTERVAL_MS) {
            adaptiveMinIntervalMs = BASE_MIN_INTERVAL_MS
        }
    }

    private fun onRateLimited(
        nowMs: Long,
        statusCode: Int,
        retryAfterSeconds: Long?,
        isBlockedChallenge: Boolean,
        detailMessage: String?,
        attempt: Int,
        maxRetries: Int,
    ): Long {
        totalRateLimitHits++
        if (isBlockedChallenge) {
            sorryChallengeCount.incrementAndGet()
        } else {
            http429Count.incrementAndGet()
        }
        consecutiveCleanSuccesses = 0
        adaptiveMinIntervalMs = ELEVATED_MIN_INTERVAL_MS

        val retryAfterMs = retryAfterSeconds
            ?.times(1000L)
            ?.coerceIn(2_000L, MAX_COOLDOWN_MS)
        val exponentialMs = when (attempt) {
            0 -> 2_000L
            1 -> 5_000L
            else -> 10_000L
        }
        val backoffMs = min(MAX_COOLDOWN_MS, retryAfterMs ?: exponentialMs)
        val cooldownMs = retryAfterMs ?: DEFAULT_COOLDOWN_MS
        updateMax(cooldownUntilMs, nowMs + backoffMs)

        logcat(LogPriority.WARN) {
            "[GoogleTranslate] HTTP $statusCode blocked=$isBlockedChallenge " +
                "attempt=${attempt + 1}/${maxRetries + 1} waitMs=$backoffMs detail=${detailMessage.orEmpty()}"
        }

        if (!isBlockedChallenge && attempt < maxRetries && backoffMs <= 12_000L) {
            rateLimitWaitMs.addAndGet(backoffMs)
            return backoffMs
        }

        updateMax(cooldownUntilMs, nowMs + cooldownMs)
        throw TranslationProviderException(
            provider = TranslationProviderId.GOOGLE,
            category = TranslationFailureCategory.RATE_LIMIT,
            retryable = true,
            message = FRIENDLY_RATE_LIMIT_MESSAGE,
            statusCode = statusCode,
            retryAfterSeconds = (cooldownMs / 1000L).coerceAtLeast(1L),
        )
    }

    suspend fun <T> execute(
        minIntervalOverrideMs: Long? = null,
        maxRateLimitRetries: Int = 2,
        clockMs: () -> Long = System::currentTimeMillis,
        sleepFn: suspend (Long) -> Unit = { ms -> delay(ms) },
        block: suspend () -> HttpAttemptResult<T>,
    ): T {
        return mutex.withLock {
            var attempt = 0
            while (true) {
                val interval = minIntervalOverrideMs ?: adaptiveMinIntervalMs
                val waitMs = reserveWaitMs(clockMs(), interval)
                if (waitMs > 0L) {
                    if (waitMs > interval) {
                        rateLimitWaitMs.addAndGet(waitMs - interval)
                    }
                    sleepFn(waitMs)
                }

                totalRequestsCount++
                val result = block()

                if (result.statusCode in 200..299 && !result.isBlockedChallenge && result.value != null) {
                    onCleanSuccess()
                    return@withLock result.value
                }

                if (result.statusCode == 429 || result.isBlockedChallenge) {
                    onRateLimited(
                        nowMs = clockMs(),
                        statusCode = result.statusCode,
                        retryAfterSeconds = result.retryAfterSeconds,
                        isBlockedChallenge = result.isBlockedChallenge,
                        detailMessage = result.detailMessage,
                        attempt = attempt,
                        maxRetries = maxRateLimitRetries,
                    )
                    attempt++
                    continue
                }

                otherErrorCount.incrementAndGet()
                throw TranslationProviderFailureMapper.fromHttp(
                    provider = TranslationProviderId.GOOGLE,
                    statusCode = result.statusCode,
                    responseBody = result.detailMessage.orEmpty(),
                    retryAfterHeader = result.retryAfterSeconds?.toString(),
                )
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }
    }

    fun <T> executeBlocking(
        minIntervalOverrideMs: Long? = null,
        maxRateLimitRetries: Int = 2,
        clockMs: () -> Long = System::currentTimeMillis,
        sleepBlockingFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
        block: () -> HttpAttemptResult<T>,
    ): T {
        var attempt = 0
        while (true) {
            val interval = minIntervalOverrideMs ?: adaptiveMinIntervalMs
            val waitMs = reserveWaitMs(clockMs(), interval)
            if (waitMs > 0L) {
                if (waitMs > interval) {
                    rateLimitWaitMs.addAndGet(waitMs - interval)
                }
                sleepBlockingFn(waitMs)
            }

            totalRequestsCount++
            val result = block()

            if (result.statusCode in 200..299 && !result.isBlockedChallenge && result.value != null) {
                onCleanSuccess()
                return result.value
            }

            if (result.statusCode == 429 || result.isBlockedChallenge) {
                onRateLimited(
                    nowMs = clockMs(),
                    statusCode = result.statusCode,
                    retryAfterSeconds = result.retryAfterSeconds,
                    isBlockedChallenge = result.isBlockedChallenge,
                    detailMessage = result.detailMessage,
                    attempt = attempt,
                    maxRetries = maxRateLimitRetries,
                )
                attempt++
                continue
            }

            otherErrorCount.incrementAndGet()
            throw TranslationProviderFailureMapper.fromHttp(
                provider = TranslationProviderId.GOOGLE,
                statusCode = result.statusCode,
                responseBody = result.detailMessage.orEmpty(),
                retryAfterHeader = result.retryAfterSeconds?.toString(),
            )
        }
    }

    private fun updateMax(target: AtomicLong, candidate: Long) {
        while (true) {
            val cur = target.get()
            if (candidate <= cur || target.compareAndSet(cur, candidate)) return
        }
    }

    internal fun resetForTests() {
        nextAllowedSlotMs.set(0L)
        cooldownUntilMs.set(0L)
        adaptiveMinIntervalMs = BASE_MIN_INTERVAL_MS
        consecutiveCleanSuccesses = 0
        totalRequestsCount = 0
        totalRateLimitHits = 0
        http200Count.set(0)
        http429Count.set(0)
        sorryChallengeCount.set(0)
        otherErrorCount.set(0)
        rateLimitWaitMs.set(0L)
    }

    const val FRIENDLY_RATE_LIMIT_MESSAGE =
        "O Google Translate está temporariamente ocupado. Seu progresso do OCR foi preservado para retomada automática."
}
