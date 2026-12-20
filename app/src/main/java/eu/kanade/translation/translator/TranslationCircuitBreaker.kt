package eu.kanade.translation.translator

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe per-provider circuit breaker with exponential cooldown (`15s -> 30s -> 60s`)
 * and lightweight telemetry counters so rate-limited (HTTP 429/403) or failing free endpoints
 * fail fast and cascade cleanly without stalling page rendering.
 */
object TranslationCircuitBreaker {

    data class ProviderSnapshot(
        val providerId: String,
        val activations: Long,
        val successes: Long,
        val fallbacks: Long,
        val circuitOpens: Long,
        val consecutiveFailures: Int,
        val openUntilMs: Long,
        val lastFailureReason: String?,
    ) {
        fun isOpen(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < openUntilMs
    }

    private class ProviderState {
        val activations = AtomicLong(0L)
        val successes = AtomicLong(0L)
        val fallbacks = AtomicLong(0L)
        val circuitOpens = AtomicLong(0L)
        val consecutiveFailures = AtomicInteger(0)
        @Volatile var openUntilMs: Long = 0L
        @Volatile var lastFailureReason: String? = null
    }

    private val states = ConcurrentHashMap<String, ProviderState>()

    internal var failureThreshold: Int = 2
    internal var cooldownLadderMs: LongArray = longArrayOf(15_000L, 30_000L, 60_000L)

    fun isAvailable(providerId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val st = states[providerId] ?: return true
        return nowMs >= st.openUntilMs
    }

    fun recordActivation(providerId: String) {
        states.computeIfAbsent(providerId) { ProviderState() }.activations.incrementAndGet()
    }

    fun recordSuccess(providerId: String) {
        val st = states.computeIfAbsent(providerId) { ProviderState() }
        st.successes.incrementAndGet()
        st.consecutiveFailures.set(0)
        st.openUntilMs = 0L
    }

    fun recordFallback(providerId: String) {
        states.computeIfAbsent(providerId) { ProviderState() }.fallbacks.incrementAndGet()
    }

    fun recordFailure(
        providerId: String,
        reason: String,
        openImmediately: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val st = states.computeIfAbsent(providerId) { ProviderState() }
        st.lastFailureReason = reason.take(120)
        val count = st.consecutiveFailures.incrementAndGet()
        if (openImmediately || count >= failureThreshold) {
            val step = (count - 1).coerceIn(0, cooldownLadderMs.lastIndex)
            val cooldown = cooldownLadderMs[step]
            val until = nowMs + cooldown
            if (until > st.openUntilMs) {
                st.openUntilMs = until
                st.circuitOpens.incrementAndGet()
            }
        }
    }

    fun isImmediateTripError(err: Throwable): Boolean {
        if (err is TranslationProviderException) {
            return err.statusCode == 429 || err.statusCode == 403 || err.category == TranslationFailureCategory.RATE_LIMIT
        }
        val msg = err.message.orEmpty()
        return msg.contains("429") || msg.contains("403") || msg.contains("Too Many Requests", ignoreCase = true)
    }

    fun snapshot(providerId: String): ProviderSnapshot {
        val st = states[providerId]
        return ProviderSnapshot(
            providerId = providerId,
            activations = st?.activations?.get() ?: 0L,
            successes = st?.successes?.get() ?: 0L,
            fallbacks = st?.fallbacks?.get() ?: 0L,
            circuitOpens = st?.circuitOpens?.get() ?: 0L,
            consecutiveFailures = st?.consecutiveFailures?.get() ?: 0,
            openUntilMs = st?.openUntilMs ?: 0L,
            lastFailureReason = st?.lastFailureReason,
        )
    }

    fun allSnapshots(): Map<String, ProviderSnapshot> = states.keys.associateWith(::snapshot)

    internal fun resetAll() {
        states.clear()
        failureThreshold = 2
        cooldownLadderMs = longArrayOf(15_000L, 30_000L, 60_000L)
    }
}
