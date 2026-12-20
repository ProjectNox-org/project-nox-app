package eu.kanade.translation.recognizer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class OcrEngineManager(
    private val factory: (OcrEngineType, TextRecognizerLanguage) -> OcrEngine,
) {
    private val mutex = Mutex()
    private var engine: OcrEngine? = null

    suspend fun <T> withEngine(
        type: OcrEngineType,
        language: TextRecognizerLanguage,
        block: suspend (OcrEngine) -> T,
    ): T = mutex.withLock {
        val currentEngine = engine
        val selectedEngine = if (currentEngine?.type == type && currentEngine.language == language) {
            currentEngine
        } else {
            engine = null
            currentEngine?.release()
            factory(type, language).also { engine = it }
        }
        block(selectedEngine)
    }

    suspend fun prewarm(
        type: OcrEngineType,
        language: TextRecognizerLanguage,
    ) {
        withEngine(type, language) { /* instantiate and warm engine in memory */ }
    }

    suspend fun releaseRescueCaches() {
        mutex.withLock {
            engine?.releaseRescueCaches()
        }
    }

    fun releaseAsyncOnMemoryPressure(scope: CoroutineScope) {
        if (!mutex.tryLock()) return
        val current = engine
        engine = null
        mutex.unlock()
        if (current != null) {
            scope.launch {
                runCatching { current.release() }
            }
        }
    }

    suspend fun release() {
        mutex.withLock {
            val currentEngine = engine
            engine = null
            currentEngine?.release()
        }
    }
}
