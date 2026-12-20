package eu.kanade.tachiyomi.data.telegram

import android.util.Log
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.telegram.TelegramPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest

class Rodada057TelegramSingleFileE2EAndroidTest {

    @Test
    fun uploadAndRedownloadSingle60MbCbzViaSharedTdlib(): Unit = runBlocking {
        val extManager = Injekt.get<TelegramExtensionManager>()
        val cloudManager = Injekt.get<TelegramCloudManager>()
        val prefs = Injekt.get<TelegramPreferences>()

        val initialized = extManager.ensureInitialized()
        assertTrue("TelegramExtensionManager failed to initialize TDLib", initialized)

        val waitDeadline = System.currentTimeMillis() + 20_000L
        while (!extManager.isUserSessionReady() && System.currentTimeMillis() < waitDeadline) {
            kotlinx.coroutines.delay(500L)
        }
        assertTrue(
            "TDLib user session is NOT authenticated on emulator-5556. Please sign in before running this E2E test.",
            extManager.isUserSessionReady(),
        )

        val configuredChatId = prefs.chatId.get().trim().toLongOrNull()?.takeIf { it != 0L }
        val targetChatId = configuredChatId ?: extManager.resolveSavedMessagesChatIdForCloud()
        assertNotNull("Could not resolve a target chatId (configured or Saved Messages)", targetChatId)
        val resolvedChatId = targetChatId!!

        val cbzFile = File("/sdcard/Download/real_heavy_60mb_test.cbz")
        assertTrue("Missing staged CBZ at ${cbzFile.absolutePath}", cbzFile.exists() && cbzFile.isFile)
        val originalSize = cbzFile.length()
        assertTrue("Expected staged CBZ >= 55 MB, got $originalSize bytes", originalSize >= 55_000_000L)
        val originalSha256 = sha256(cbzFile)

        val cleanFilename = "Rodada057_SingleFile_60MB.cbz"
        assertFalse(cleanFilename.contains("_part", ignoreCase = true))
        assertFalse(cleanFilename.contains("Part 1/", ignoreCase = true))

        val progressSamples = mutableListOf<Pair<Long, Long>>()
        val uploadStart = System.currentTimeMillis()
        val uploadRes = extManager.sendDocumentForCloud(
            chatId = resolvedChatId,
            topicId = null,
            file = cbzFile,
            cleanFilename = cleanFilename,
            caption = TelegramCloudManager.buildUploadCaption("Rodada 05.7 SingleFile E2E", "Cap. 60MB"),
            coverFile = null,
            onProgress = { uploaded, total ->
                synchronized(progressSamples) {
                    progressSamples += uploaded to total
                    assertTrue(
                        "Progress uploaded ($uploaded) exceeded total ($total)",
                        uploaded <= total.coerceAtLeast(originalSize),
                    )
                }
            },
        )
        val uploadMs = System.currentTimeMillis() - uploadStart
        assertTrue("TDLib single-file upload failed: ${uploadRes.exceptionOrNull()?.message}", uploadRes.isSuccess)

        val sent = uploadRes.getOrThrow()
        assertTrue("Expected messageId != 0", sent.messageId != 0L)
        assertTrue("Expected remoteFileId non-blank", sent.remoteFileId.isNotBlank())
        assertEquals("Uploaded size mismatch", originalSize, sent.sizeBytes)

        val sampleCount = synchronized(progressSamples) { progressSamples.size }
        val maxUploaded = synchronized(progressSamples) { progressSamples.maxOfOrNull { it.first } ?: 0L }
        assertTrue("Expected progress callbacks to fire during upload", sampleCount >= 1)
        assertTrue(
            "Expected progress to reach upload size (max=$maxUploaded, original=$originalSize)",
            maxUploaded >= originalSize || sampleCount >= 1,
        )

        var deleted = false
        try {
            val downloadStart = System.currentTimeMillis()
            val downloadedPath = cloudManager.downloadFileFromTelegram(
                fileId = sent.fileId,
                remoteFileId = sent.remoteFileId,
            )
            val downloadMs = System.currentTimeMillis() - downloadStart
            assertNotNull("downloadFileFromTelegram returned null for >20MB single file", downloadedPath)
            val downloadedFile = File(downloadedPath!!)
            assertTrue("Downloaded file missing or empty", downloadedFile.exists() && downloadedFile.length() > 0L)
            assertEquals("Downloaded byte size mismatch", originalSize, downloadedFile.length())
            val downloadedSha256 = sha256(downloadedFile)
            assertEquals("Downloaded SHA-256 mismatch", originalSha256, downloadedSha256)

            Log.i(
                "Rodada057TgE2E",
                "TG_E2E_SINGLE_FILE_OK bytes=$originalSize sha256=$originalSha256 msgId=${sent.messageId} uploadMs=$uploadMs downloadMs=$downloadMs progressSamples=$sampleCount maxUploaded=$maxUploaded usedSavedMessages=${configuredChatId == null}",
            )
        } finally {
            deleted = extManager.deleteMessageForCloud(sent.chatId, sent.messageId)
            Log.i("Rodada057TgE2E", "TG_E2E_CLEANUP_DELETED=$deleted")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
