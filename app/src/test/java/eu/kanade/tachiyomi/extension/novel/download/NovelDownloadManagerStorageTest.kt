package eu.kanade.tachiyomi.extension.novel.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class NovelDownloadManagerStorageTest {

    @Test
    fun `selectWritableCacheDir creates nox cache without concurrent mkdirs race`(@TempDir tempDir: File) {
        val externalRoot = File(tempDir, "Project Nox/novels").apply { mkdirs() }
        val internalFallback = File(tempDir, "internal/novel_downloads")
        val warnings = mutableListOf<String>()

        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (1..16).map {
                pool.submit(
                    Callable {
                        NovelDownloadManager.selectWritableCacheDir(
                            novelsRootPath = externalRoot.absolutePath,
                            internalFallback = internalFallback,
                            onExternalFallback = { synchronized(warnings) { warnings.add(it) } },
                        )
                    },
                )
            }
            val resolved = futures.map { it.get() }.distinct()
            assertEquals(1, resolved.size)
            assertEquals(File(externalRoot, ".nox_cache").canonicalPath, resolved.first().canonicalPath)
            assertTrue(resolved.first().isDirectory)
            assertTrue(warnings.isEmpty())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `selectWritableCacheDir falls back to internal storage when external path is blocked`(@TempDir tempDir: File) {
        // Place a regular file where the directory would be created so mkdirs() cannot succeed
        val blockingFile = File(tempDir, "blocked_novels_root").apply { writeText("locked") }
        val internalFallback = File(tempDir, "internal/novel_downloads")
        val warnings = mutableListOf<String>()

        val resolved = NovelDownloadManager.selectWritableCacheDir(
            novelsRootPath = blockingFile.absolutePath,
            internalFallback = internalFallback,
            onExternalFallback = { warnings.add(it) },
        )

        assertEquals(internalFallback.canonicalPath, resolved.canonicalPath)
        assertTrue(resolved.isDirectory)
        assertEquals(1, warnings.size)
    }

    @Test
    fun `ThemeStep must not nest verticalScroll inside InfoScreen verticalScroll`() {
        val candidates = listOf(
            File("src/main/java/eu/kanade/presentation/more/onboarding/ThemeStep.kt"),
            File("app/src/main/java/eu/kanade/presentation/more/onboarding/ThemeStep.kt"),
        )
        val themeStep = candidates.first { it.isFile }.readText()
        assertFalse(
            themeStep.contains(".verticalScroll("),
            "ThemeStep sits inside InfoScreen's verticalScroll Column; nesting verticalScroll causes IllegalStateException on clean start.",
        )
    }
}
