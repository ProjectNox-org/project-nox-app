package eu.kanade.translation

import android.content.Context
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.translation.data.TranslationProvider
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.translation.TranslationPreferences
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class TranslatedCbzExporterTest {

    private fun createExporter(): TranslatedCbzExporter = TranslatedCbzExporter(
        context = mockk<Context>(relaxed = true),
        storageManager = mockk<StorageManager>(relaxed = true),
        downloadProvider = mockk<DownloadProvider>(relaxed = true),
        translationProvider = mockk<TranslationProvider>(relaxed = true),
        sourceManager = mockk<SourceManager>(relaxed = true),
        translationPreferences = mockk<TranslationPreferences>(relaxed = true),
    )

    private fun createSampleCbz(file: File, pages: Map<String, ByteArray>) {
        ZipOutputStream(file.outputStream().buffered()).use { zout ->
            pages.forEach { (name, bytes) ->
                zout.putNextEntry(ZipEntry(name))
                zout.write(bytes)
                zout.closeEntry()
            }
        }
    }

    private fun readZipEntries(file: File): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(file.inputStream().buffered()).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                if (!entry.isDirectory) {
                    out[entry.name] = zin.readBytes()
                }
            }
        }
        return out
    }

    @Test
    fun `validateZipArchive verifies entry count and rejects empty or corrupt archives`(@TempDir tempDir: Path) {
        val exporter = createExporter()
        val validZip = tempDir.resolve("valid.cbz").toFile()
        createSampleCbz(
            validZip,
            linkedMapOf(
                "0001.webp" to byteArrayOf(1, 2, 3, 4),
                "0002.jpg" to byteArrayOf(5, 6, 7, 8),
                "0003.webp" to byteArrayOf(9, 10, 11, 12),
            ),
        )
        assertTrue(exporter.validateZipArchive(validZip, expectedCount = 3))
        assertFalse(exporter.validateZipArchive(validZip, expectedCount = 2))

        val emptyEntryZip = tempDir.resolve("empty_entry.cbz").toFile()
        createSampleCbz(
            emptyEntryZip,
            linkedMapOf(
                "0001.webp" to byteArrayOf(1, 2, 3),
                "0002.webp" to ByteArray(0),
            ),
        )
        assertFalse(exporter.validateZipArchive(emptyEntryZip, expectedCount = 2))

        val corruptZip = tempDir.resolve("corrupt.cbz").toFile()
        corruptZip.writeText("not-a-valid-zip-payload")
        assertFalse(exporter.validateZipArchive(corruptZip, expectedCount = 1))
    }

    @Test
    fun `swapLocalFileAtomic replaces cbz cleanly and removes backup on success`(@TempDir tempDir: Path) {
        val exporter = createExporter()
        val targetCbz = tempDir.resolve("chapter_01.cbz").toFile()
        val rawPages = linkedMapOf(
            "0001.jpg" to "raw-page-1".encodeToByteArray(),
            "0002.jpg" to "raw-page-2-zero-text".encodeToByteArray(),
        )
        createSampleCbz(targetCbz, rawPages)

        val stagedCbz = tempDir.resolve("chapter_01.cbz.tmp").toFile()
        val bakedPages = linkedMapOf(
            "0001.webp" to "translated-page-1".encodeToByteArray(),
            "0002.jpg" to "raw-page-2-zero-text".encodeToByteArray(),
        )
        createSampleCbz(stagedCbz, bakedPages)

        val swapped = exporter.swapLocalFileAtomic(
            stagedZip = stagedCbz,
            targetFile = targetCbz,
            expectedCount = 2,
            simulateSwapFailure = false,
        )

        assertTrue(swapped)
        assertFalse(File(tempDir.toFile(), "${targetCbz.name}.bak").exists())

        val actualEntries = readZipEntries(targetCbz)
        assertTrue(actualEntries.keys.toList() == listOf("0001.webp", "0002.jpg"))
        assertArrayEquals(bakedPages["0001.webp"], actualEntries["0001.webp"])
        assertArrayEquals(bakedPages["0002.jpg"], actualEntries["0002.jpg"])
    }

    @Test
    fun `swapLocalFileAtomic restores original raw cbz intact when failure occurs mid-swap`(@TempDir tempDir: Path) {
        val exporter = createExporter()
        val targetCbz = tempDir.resolve("chapter_02.cbz").toFile()
        val originalPages = linkedMapOf(
            "0001.jpg" to "original-raw-1".encodeToByteArray(),
            "0002.jpg" to "original-raw-2".encodeToByteArray(),
        )
        createSampleCbz(targetCbz, originalPages)
        val originalBytes = targetCbz.readBytes()

        val stagedCbz = tempDir.resolve("chapter_02.cbz.tmp").toFile()
        createSampleCbz(
            stagedCbz,
            linkedMapOf(
                "0001.webp" to "new-translated-1".encodeToByteArray(),
                "0002.webp" to "new-translated-2".encodeToByteArray(),
            ),
        )

        val swapped = exporter.swapLocalFileAtomic(
            stagedZip = stagedCbz,
            targetFile = targetCbz,
            expectedCount = 2,
            simulateSwapFailure = true,
        )

        assertFalse(swapped)
        assertTrue(targetCbz.exists())
        assertFalse(File(tempDir.toFile(), "${targetCbz.name}.bak").exists())
        assertArrayEquals(originalBytes, targetCbz.readBytes())
    }

    @Test
    fun `replaceDirectoryFromZipAtomic swaps loose image folder atomically and rolls back on failure`(@TempDir tempDir: Path) {
        val exporter = createExporter()
        val chDir = tempDir.resolve("ch_loose").toFile().apply { mkdirs() }
        File(chDir, "0001.jpg").writeBytes("raw-loose-1".encodeToByteArray())
        File(chDir, "0002.jpg").writeBytes("raw-loose-2".encodeToByteArray())

        val stagedZip = tempDir.resolve("baked_loose.cbz").toFile()
        createSampleCbz(
            stagedZip,
            linkedMapOf(
                "0001.webp" to "baked-page-1".encodeToByteArray(),
                "0002.webp" to "baked-page-2".encodeToByteArray(),
            ),
        )
        val uniDir = com.hippo.unifile.UniFile.fromFile(chDir)!!

        // 1. Simulated swap failure rolls back raw folder intact
        assertFalse(exporter.replaceDirectoryFromZipAtomic(uniDir, stagedZip, expectedCount = 2, simulateSwapFailure = true))
        assertTrue(File(chDir, "0001.jpg").exists())
        assertArrayEquals("raw-loose-1".encodeToByteArray(), File(chDir, "0001.jpg").readBytes())

        // 2. Normal atomic swap replaces folder cleanly with zero .bak leftover
        assertTrue(exporter.replaceDirectoryFromZipAtomic(uniDir, stagedZip, expectedCount = 2, simulateSwapFailure = false))
        assertFalse(File(chDir, "0001.jpg").exists())
        assertArrayEquals("baked-page-1".encodeToByteArray(), File(chDir, "0001.webp").readBytes())
        assertArrayEquals("baked-page-2".encodeToByteArray(), File(chDir, "0002.webp").readBytes())
        assertTrue(tempDir.toFile().listFiles().orEmpty().none { it.name.contains("bake_bak_") || it.name.contains("bake_tmp_") })
    }
}
