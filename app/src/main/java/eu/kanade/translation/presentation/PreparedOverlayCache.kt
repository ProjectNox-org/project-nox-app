package eu.kanade.translation.presentation

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.LruCache
import java.util.concurrent.atomic.AtomicLong

/**
 * Memory-aware LRU cache for off-UI-prepared [PreparedTranslationOverlay] instances.
 *
 * Keeps fast back/forward scrolls instant without causing GC churn or OOM on low-RAM devices,
 * and exposes lightweight telemetry counters for scroll/fling stress verification.
 */
object PreparedOverlayCache : ComponentCallbacks2 {

    private const val LOW_RAM_MAX_BYTES = 16 * 1024 * 1024 // 16 MB
    private const val STANDARD_MAX_BYTES = 48 * 1024 * 1024 // 48 MB

    private val lock = Any()
    @Volatile
    private var initialized = false
    private var cache: LruCache<String, PreparedTranslationOverlay>? = null

    val hits = AtomicLong(0L)
    val misses = AtomicLong(0L)
    val deferredDuringFling = AtomicLong(0L)
    val cancelledOnRecycle = AtomicLong(0L)
    val overlayCompositionsDuringScroll = AtomicLong(0L)

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memClassMb = am?.memoryClass ?: 256
            val isLowRam = am?.isLowRamDevice == true || memClassMb <= 192
            val heapCapBytes = (Runtime.getRuntime().maxMemory() / 10L)
                .coerceIn(8L * 1024L * 1024L, STANDARD_MAX_BYTES.toLong())
                .toInt()
            val maxBytes = minOf(
                if (isLowRam) LOW_RAM_MAX_BYTES else STANDARD_MAX_BYTES,
                heapCapBytes,
            )
            cache = object : LruCache<String, PreparedTranslationOverlay>(maxBytes) {
                override fun sizeOf(key: String, value: PreparedTranslationOverlay): Int {
                    var bytes = 4096 // metadata floor
                    val patches = value.patches
                    for (i in 0 until patches.size) {
                        val bmp = patches[i].bitmap
                        if (!bmp.isRecycled) {
                            bytes += bmp.allocationByteCount
                        }
                    }
                    return bytes.coerceAtLeast(4096)
                }
            }
            appCtx.registerComponentCallbacks(this)
            initialized = true
        }
    }

    fun get(context: Context, key: String): PreparedTranslationOverlay? {
        ensureInitialized(context)
        val hit = synchronized(lock) { cache?.get(key) }
        if (hit != null) {
            // Validate bitmaps haven't been recycled externally before serving.
            val allAlive = hit.patches.all { !it.bitmap.isRecycled }
            if (allAlive) {
                hits.incrementAndGet()
                return hit
            }
            synchronized(lock) { cache?.remove(key) }
        }
        misses.incrementAndGet()
        return null
    }

    fun put(context: Context, key: String, overlay: PreparedTranslationOverlay) {
        ensureInitialized(context)
        synchronized(lock) {
            cache?.put(key, overlay)
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            cache?.remove(key)
        }
    }

    fun clear() {
        synchronized(lock) {
            cache?.evictAll()
        }
    }

    fun resetTelemetry() {
        hits.set(0L)
        misses.set(0L)
        deferredDuringFling.set(0L)
        cancelledOnRecycle.set(0L)
        overlayCompositionsDuringScroll.set(0L)
    }

    fun recordOverlayComposition() {
        overlayCompositionsDuringScroll.incrementAndGet()
    }

    fun recordDeferredDuringFling() {
        deferredDuringFling.incrementAndGet()
    }

    fun recordCancelledOnRecycle() {
        cancelledOnRecycle.incrementAndGet()
    }

    fun currentMaxBytes(): Int = synchronized(lock) { cache?.maxSize() ?: 0 }

    fun currentSizeBytes(): Int = synchronized(lock) { cache?.size() ?: 0 }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        clear()
    }

    override fun onTrimMemory(level: Int) {
        synchronized(lock) {
            val lru = cache ?: return
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                    lru.evictAll()
                }
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                    level == ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                    lru.trimToSize(lru.size() / 2)
                }
            }
        }
    }
}
