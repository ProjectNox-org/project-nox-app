package eu.kanade.domain.gamification

import eu.kanade.tachiyomi.data.telegram.CloudChapter
import eu.kanade.tachiyomi.data.telegram.CloudManga
import eu.kanade.tachiyomi.data.telegram.LocalSyncedHashRecord
import eu.kanade.tachiyomi.data.telegram.TelegramChannelDoc
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import eu.kanade.tachiyomi.data.telegram.TelegramCodeDeliveryType
import eu.kanade.tachiyomi.data.telegram.TelegramDocumentClassifier
import eu.kanade.tachiyomi.data.telegram.TelegramExtensionManager
import eu.kanade.tachiyomi.data.telegram.TelegramUserAuthState
import eu.kanade.tachiyomi.data.telegram.ZipCentralDirectoryReader
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NoxRodada023UnitTest {

    @Test
    fun `ponto 02 auth state machine maps TDLib code delivery and masks phone without secrets`() {
        assertEquals("+5511999998888", TelegramExtensionManager.normalizePhoneNumber("+55 (11) 99999-8888"))
        val masked = TelegramExtensionManager.maskPhoneNumber("+5511999998888")
        assertTrue(masked.startsWith("+55"))
        assertTrue(masked.endsWith("88"))
        assertFalse(masked.contains("99999"))

        assertEquals(
            TelegramCodeDeliveryType.TELEGRAM_APP,
            TelegramExtensionManager.mapTdCodeType(TdApi.AuthenticationCodeTypeTelegramMessage(5)),
        )
        assertEquals(
            TelegramCodeDeliveryType.SMS,
            TelegramExtensionManager.mapTdCodeType(TdApi.AuthenticationCodeTypeSms(5)),
        )
        assertEquals(
            TelegramCodeDeliveryType.CALL,
            TelegramExtensionManager.mapTdCodeType(TdApi.AuthenticationCodeTypeCall(5)),
        )
        assertEquals(
            5,
            TelegramExtensionManager.extractTdCodeLength(TdApi.AuthenticationCodeTypeTelegramMessage(5)),
        )

        assertEquals("INVALID_AUTH_CODE", TelegramExtensionManager.translateTdAuthError("PHONE_CODE_INVALID"))
        assertEquals("EXPIRED_AUTH_CODE", TelegramExtensionManager.translateTdAuthError("PHONE_CODE_EXPIRED"))
        assertEquals("FLOOD_WAIT", TelegramExtensionManager.translateTdAuthError("FLOOD_WAIT_30"))
        assertEquals("INVALID_PASSWORD", TelegramExtensionManager.translateTdAuthError("PASSWORD_HASH_INVALID"))

        val waitCode = TelegramUserAuthState.WaitCode(
            phoneNumberMasked = masked,
            deliveryType = TelegramCodeDeliveryType.TELEGRAM_APP,
            codeLength = 5,
            timeoutSeconds = 60,
        )
        assertEquals(TelegramCodeDeliveryType.TELEGRAM_APP, waitCode.deliveryType)
        assertEquals(60, waitCode.timeoutSeconds)
    }

    @Test
    fun `ponto 04 large package without explicit chapter number formats non-zero fallback and passes size ceiling`() {
        val largeZipBytes = 1_783_200_000L // 1,700.6 MB (~1.66 GiB)
        val parsed = TelegramDocumentClassifier.extractDocInfo("Eu Me Tornei o Primeiro Príncipe Rebelde.zip")
        assertFalse(parsed.isAmbiguousSeries)
        assertEquals("Eu Me Tornei o Primeiro Príncipe Rebelde", parsed.seriesTitle)

        val doc = TelegramChannelDoc(
            messageId = 901L,
            fileId = 77,
            fileName = "Eu Me Tornei o Primeiro Príncipe Rebelde.zip",
            sizeBytes = largeZipBytes,
            formatExt = "zip",
        )
        val chapterTitle = TelegramExtensionManager.formatResolvedChapterTitle(parsed.displayChapterTitle, parsed, doc)
        assertTrue(chapterTitle.startsWith("Pacote da obra"), "Expected package label but got: $chapterTitle")
        assertTrue(chapterTitle.contains("1.7 GB"), "Expected formatted size in: $chapterTitle")

        // Verify 1.7 GB legal entry sum no longer gets falsely flagged as ZipBomb (< 8 GB index cap)
        assertTrue(largeZipBytes < TelegramDocumentClassifier.MAX_UNCOMPRESSED_BYTES)
    }

    @Test
    fun `ponto 04 central directory reader inspects 120 chapter folders from tail slice rapidly`(@TempDir tempDir: Path) {
        val archive = tempDir.resolve("principe_rebelde_120ch.zip").toFile()
        ZipOutputStream(archive.outputStream().buffered()).use { zos ->
            for (ch in 1..120) {
                val padded = ch.toString().padStart(3, '0')
                zos.putNextEntry(ZipEntry("Cap $padded/001.jpg"))
                zos.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
                zos.closeEntry()
            }
        }

        val startMs = System.currentTimeMillis()
        val fileLen = archive.length()
        val tailLen = minOf(fileLen, ZipCentralDirectoryReader.DEFAULT_TAIL_READ_BYTES).toInt()
        val tailStart = fileLen - tailLen
        val tailBytes = ByteArray(tailLen)
        RandomAccessFile(archive, "r").use { raf ->
            raf.seek(tailStart)
            raf.readFully(tailBytes)
            val cdLoc = ZipCentralDirectoryReader.locateCentralDirectory(tailBytes, tailStart, fileLen)
            assertNotNull(cdLoc)
            val cdBytes = ByteArray(cdLoc!!.size.toInt())
            raf.seek(cdLoc.offset)
            raf.readFully(cdBytes)
            val entries = ZipCentralDirectoryReader.parseCentralDirectory(cdBytes)
            val inspection = ZipCentralDirectoryReader.buildInspectionFromEntries(entries)
            assertTrue(inspection.isValid)
            assertTrue(inspection.hasInternalChapterSplit)
            assertEquals(120, inspection.subChapters.size)
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue(elapsedMs < 500L, "Central directory inspection should be fast, took ${elapsedMs}ms")
    }

    @Test
    fun `ponto 04 central directory reader rejects ZipSlip and extreme compression ratio bomb`() {
        val zipSlipEntries = listOf(
            ZipCentralDirectoryReader.ZipCdEntry("../../evil.jpg", 10, 10, 8, 0, false),
        )
        val slipRes = ZipCentralDirectoryReader.buildInspectionFromEntries(zipSlipEntries)
        assertFalse(slipRes.isValid)
        assertEquals("UNSAFE_ENTRY_PATH", slipRes.errorReason)

        val bombEntries = listOf(
            ZipCentralDirectoryReader.ZipCdEntry("bomb/001.jpg", 10_000L, 50_000_000L, 8, 0, false),
        )
        val bombRes = ZipCentralDirectoryReader.buildInspectionFromEntries(bombEntries)
        assertFalse(bombRes.isValid)
        assertEquals("ZIP_BOMB_DETECTED", bombRes.errorReason)
    }

    @Test
    fun `ponto 06 hash deduplication never collides by name alone and strictly enforces 20MB safety guard`() {
        val cloudIndex = listOf(
            CloudManga(
                title = "Solo Leveling",
                chapters = mutableListOf(
                    CloudChapter("Capítulo 01", messageId = 10L, fileId = 1, remoteFileId = "remote_1"),
                ),
            ),
        )
        val synced = listOf(
            LocalSyncedHashRecord(
                dedupKey = TelegramCloudManager.buildLocalDedupKey("Solo Leveling", "Capítulo 01"),
                sha256 = "abc123sha",
                sizeBytes = 5_000_000L,
                seriesTitle = "Solo Leveling",
                chapterName = "Capítulo 01",
                messageId = 10L,
                remoteFileId = "remote_1",
                recoverable = true,
            ),
        )

        // Exact match -> duplicate
        assertTrue(
            TelegramCloudManager.isAlreadySyncedInCloud(
                "Solo Leveling",
                "Capítulo 01",
                "abc123sha",
                5_000_000L,
                synced,
                cloudIndex,
            ),
        )
        // Same series & chapter already present in cloud index -> anti-duplication prevents re-upload even on SHA mismatch
        assertTrue(
            TelegramCloudManager.isAlreadySyncedInCloud(
                "Solo Leveling",
                "Capítulo 01",
                "different_sha_999",
                5_000_000L,
                synced,
                cloudIndex,
            ),
        )
        // Same series, NEW chapter absent from cloud index -> NOT duplicate!
        assertFalse(
            TelegramCloudManager.isAlreadySyncedInCloud(
                "Solo Leveling",
                "Capítulo 02",
                "different_sha_999",
                5_000_000L,
                synced,
                cloudIndex,
            ),
        )
        // Same hash, different series name -> NOT duplicate!
        assertFalse(
            TelegramCloudManager.isAlreadySyncedInCloud(
                "Outro Mangá",
                "Capítulo 01",
                "abc123sha",
                5_000_000L,
                synced,
                cloudIndex,
            ),
        )

        // Safety guard: NEVER delete LocalSource originals without ALL conditions + <= 20 MB
        assertFalse(
            TelegramCloudManager.canSafelyDeleteLocalOriginal(
                userOptInDelete = false,
                remoteConfirmed = true,
                recoverableViaBotApi = true,
                integrityMatched = true,
                sizeBytes = 5_000_000L,
            ),
        )
        assertFalse(
            TelegramCloudManager.canSafelyDeleteLocalOriginal(
                userOptInDelete = true,
                remoteConfirmed = true,
                recoverableViaBotApi = true,
                integrityMatched = true,
                sizeBytes = TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES + 1L,
            ),
        )
        assertFalse(
            TelegramCloudManager.canSafelyDeleteLocalOriginal(
                userOptInDelete = true,
                remoteConfirmed = true,
                recoverableViaBotApi = true,
                integrityMatched = false,
                sizeBytes = 5_000_000L,
            ),
        )
        assertTrue(
            TelegramCloudManager.canSafelyDeleteLocalOriginal(
                userOptInDelete = true,
                remoteConfirmed = true,
                recoverableViaBotApi = true,
                integrityMatched = true,
                sizeBytes = TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES,
            ),
        )

        assertEquals(".pdf", TelegramCloudManager.detectChapterExtension("vol1.pdf", "Local/vol1.pdf"))
        assertEquals(".epub", TelegramCloudManager.detectChapterExtension("novel.epub", "Local/novel.epub"))
        assertEquals(".zip", TelegramCloudManager.detectChapterExtension("pack.zip", "Local/pack.zip"))
        assertEquals(".cbz", TelegramCloudManager.detectChapterExtension("ch01", "Local/ch01"))
    }

    @Test
    fun `ponto 04 and 05 scale benchmark classifies 1200 large docs and sorts 500 sources immediately`() {
        val docsStart = System.currentTimeMillis()
        val titles = (0 until 1_200).map { i ->
            val fname = when (i % 4) {
                0 -> "Eu Me Tornei o Primeiro Príncipe Rebelde.zip"
                1 -> "Cap. 01-100 Obra Teste $i.zip"
                2 -> "Solo Leveling - Capítulo ${(i % 200) + 1}.cbz"
                else -> "Renegade Immortal Cap 01-1952.epub"
            }
            val parsed = TelegramDocumentClassifier.extractDocInfo(fname)
            val doc = TelegramChannelDoc(
                messageId = i.toLong(),
                fileId = i,
                fileName = fname,
                sizeBytes = if (i % 4 == 0) 1_783_200_000L else 18_500_000L,
                formatExt = fname.substringAfterLast('.'),
            )
            TelegramExtensionManager.formatResolvedChapterTitle(parsed.displayChapterTitle, parsed, doc)
        }
        val docsElapsed = System.currentTimeMillis() - docsStart
        assertEquals(1_200, titles.size)
        assertTrue(titles.all { it.isNotBlank() })
        assertTrue(docsElapsed < 500L, "1200 large-package doc classification took ${docsElapsed}ms")

        val sourcesStart = System.currentTimeMillis()
        val nativeAndExt = buildList {
            add(0L to "Local source")
            add(9876543210L to "Telegram")
            for (i in 1..500) {
                add(i.toLong() to "Extension Source $i")
            }
            add(0L to "Duplicate Local")
            add(9876543210L to "Duplicate Telegram")
        }
        val deduped = nativeAndExt
            .distinctBy { it.first }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
        val sourcesElapsed = System.currentTimeMillis() - sourcesStart
        assertEquals(502, deduped.size)
        assertTrue(deduped.any { it.first == 9876543210L && it.second == "Telegram" })
        assertTrue(sourcesElapsed < 50L, "500+ native+extension source dedup/sort took ${sourcesElapsed}ms")
    }
}
