package eu.kanade.translation

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max

/**
 * Dynamically adapts local OCR/analysis/inpainting parallelism to device capabilities, live RAM
 * headroom, system trim callbacks, and API 29+ thermal state so capable phones run fast without
 * starving UI responsiveness or destabilizing low-RAM devices. External Google/HTTP translators
 * remain governed independently by their own rate limiters.
 */
internal object TranslationConcurrencyController {

    const val AUTO_PARALLEL_VALUE = 0
    const val MIN_PARALLEL_PAGES = 1
    const val MAX_PARALLEL_PAGES = 12
    private const val TRIM_PRESSURE_TTL_MS = 25_000L

    data class DevicePressureSnapshot(
        val totalMemBytes: Long,
        val availMemBytes: Long,
        val lowMemory: Boolean,
        val isLowRamDevice: Boolean,
        val heapUsedRatio: Float,
        val cpuCores: Int,
        val thermalStatus: Int,
        val lastTrimLevel: Int,
    )

    @Volatile
    private var lastTrimLevel: Int = 0

    @Volatile
    private var lastTrimTimestampMs: Long = 0L

    fun onTrimMemory(level: Int) {
        // Android sends TRIM_MEMORY_UI_HIDDEN (20) whenever the user minimizes the app;
        // do not throttle background translation for normal minimization.
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            lastTrimLevel = level
            lastTrimTimestampMs = System.currentTimeMillis()
        }
    }

    fun clearTrimPressure() {
        lastTrimLevel = 0
        lastTrimTimestampMs = 0L
    }

    fun activeTrimLevel(nowMs: Long = System.currentTimeMillis()): Int {
        val level = lastTrimLevel
        if (level == 0) return 0
        return if (nowMs - lastTrimTimestampMs > TRIM_PRESSURE_TTL_MS) {
            lastTrimLevel = 0
            0
        } else {
            level
        }
    }

    fun recommendedAutoParallelPages(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val hasMem = runCatching { am?.getMemoryInfo(info); am != null }.getOrDefault(false)
        val totalMem = if (hasMem) info.totalMem else 4_096L * 1024L * 1024L
        val isLowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return recommendedAutoParallelPages(totalMem, cores, isLowRam)
    }

    fun recommendedAutoParallelPages(
        totalMemBytes: Long,
        cpuCores: Int,
        isLowRamDevice: Boolean,
    ): Int {
        if (isLowRamDevice || totalMemBytes <= 4_200L * 1024L * 1024L || cpuCores <= 2) {
            return 3
        }
        val gb = 1024L * 1024L * 1024L
        return when {
            totalMemBytes <= 6_500L * 1024L * 1024L -> 5
            totalMemBytes <= 9 * gb -> 8
            else -> 10
        }
    }

    fun captureSnapshot(context: Context): DevicePressureSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val hasMem = runCatching {
            if (am != null) {
                am.getMemoryInfo(info)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        val runtime = Runtime.getRuntime()
        val maxHeap = runtime.maxMemory().coerceAtLeast(1L)
        val usedHeap = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        val heapRatio = (usedHeap.toFloat() / maxHeap.toFloat()).coerceIn(0f, 1f)

        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.currentThermalStatus ?: 0
            }.getOrDefault(0)
        } else {
            0
        }

        return DevicePressureSnapshot(
            totalMemBytes = if (hasMem) info.totalMem else 4_096L * 1024L * 1024L,
            availMemBytes = if (hasMem) info.availMem else Long.MAX_VALUE,
            lowMemory = hasMem && info.lowMemory,
            isLowRamDevice = runCatching { am?.isLowRamDevice == true }.getOrDefault(false),
            heapUsedRatio = heapRatio,
            cpuCores = runtime.availableProcessors().coerceAtLeast(1),
            thermalStatus = thermal,
            lastTrimLevel = activeTrimLevel(),
        )
    }

    fun computeSafePermits(
        configured: Int,
        snapshot: DevicePressureSnapshot,
    ): Int {
        val baseTarget = if (configured == AUTO_PARALLEL_VALUE) {
            recommendedAutoParallelPages(
                totalMemBytes = snapshot.totalMemBytes,
                cpuCores = snapshot.cpuCores,
                isLowRamDevice = snapshot.isLowRamDevice,
            )
        } else {
            configured.coerceIn(MIN_PARALLEL_PAGES, MAX_PARALLEL_PAGES)
        }

        val cpuCap = (snapshot.cpuCores * 2).coerceIn(2, MAX_PARALLEL_PAGES)
        val trim = snapshot.lastTrimLevel.takeIf { it != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN } ?: 0

        val memCap = when {
            snapshot.lowMemory ||
                snapshot.availMemBytes < 280L * 1024L * 1024L ||
                snapshot.heapUsedRatio >= 0.88f ||
                trim >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> 1
            snapshot.availMemBytes < 420L * 1024L * 1024L ||
                snapshot.heapUsedRatio >= 0.84f ||
                trim == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                trim >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> 2
            snapshot.availMemBytes < 650L * 1024L * 1024L ||
                snapshot.heapUsedRatio >= 0.78f ||
                trim == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> 4
            snapshot.availMemBytes < 850L * 1024L * 1024L ||
                trim == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> 6
            else -> MAX_PARALLEL_PAGES
        }

        val thermalCap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when {
                snapshot.thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL -> 1
                snapshot.thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> 2
                snapshot.thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> 4
                else -> MAX_PARALLEL_PAGES
            }
        } else {
            when {
                snapshot.thermalStatus >= 4 -> 1
                snapshot.thermalStatus >= 3 -> 2
                snapshot.thermalStatus >= 2 -> 4
                else -> MAX_PARALLEL_PAGES
            }
        }

        return minOf(baseTarget, cpuCap, memCap, thermalCap).coerceIn(MIN_PARALLEL_PAGES, MAX_PARALLEL_PAGES)
    }

    fun thermalCooldownMs(thermalStatus: Int): Long = when {
        thermalStatus >= 4 -> 500L
        thermalStatus >= 3 -> 150L
        else -> 0L
    }

    inline fun <T> withBackgroundPriority(block: () -> T): T {
        val prev = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        return try {
            block()
        } finally {
            if (prev != null) {
                runCatching { Process.setThreadPriority(prev) }
            }
        }
    }

    class AdaptivePermitPool(
        private val maxPermitsProvider: () -> Int,
    ) {
        private val lock = Mutex()
        private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
        private var inFlight = 0

        suspend fun <T> withPermit(block: suspend () -> T): T {
            acquire()
            return try {
                block()
            } finally {
                release()
            }
        }

        private suspend fun acquire() {
            while (true) {
                val acquired = lock.withLock {
                    val allowed = max(MIN_PARALLEL_PAGES, maxPermitsProvider())
                        .coerceAtMost(MAX_PARALLEL_PAGES)
                    if (inFlight < allowed) {
                        inFlight++
                        true
                    } else {
                        false
                    }
                }
                if (acquired) return
                withTimeoutOrNull(100L) { wakeSignal.receiveCatching() }
            }
        }

        private suspend fun release() {
            lock.withLock {
                if (inFlight > 0) inFlight--
            }
            wakeSignal.trySend(Unit)
        }
    }
}
