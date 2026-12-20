package eu.kanade.tachiyomi.data.telegram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TelegramCloudSingleFileRoutingTest {

    @Test
    fun `heavy 67MB and 500MB chapters route through shared TDLib as a single file with zero split`() {
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.SHARED_TDLIB_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = 67L * 1024 * 1024,
                sharedTdlibReady = true,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.SHARED_TDLIB_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = 500L * 1024 * 1024,
                sharedTdlibReady = true,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
    }

    @Test
    fun `heavy chapters route through own TDLib when shared session is unavailable`() {
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.OWN_TDLIB_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = 100L * 1024 * 1024,
                sharedTdlibReady = false,
                ownTdlibReady = true,
                hasBotToken = true,
            ),
        )
    }

    @Test
    fun `over 20MB in bot-only mode blocks cleanly without silent 18MB multipart splitting`() {
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.BLOCKED_NEEDS_TDLIB,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES + 1L,
                sharedTdlibReady = false,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.BLOCKED_NEEDS_TDLIB,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = 25L * 1024 * 1024,
                sharedTdlibReady = false,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
        assertEquals(20L * 1024L * 1024L, TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES)
    }

    @Test
    fun `under or equal 20MB in bot-only mode uploads as single file`() {
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.BOT_API_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = 15L * 1024 * 1024,
                sharedTdlibReady = false,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.BOT_API_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES,
                sharedTdlibReady = false,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
    }

    @Test
    fun `legacy safety guard never deletes local files above 20MB without confirmed recoverability`() {
        assertFalse(
            TelegramCloudManager.canSafelyDeleteLocalOriginal(
                userOptInDelete = true,
                remoteConfirmed = true,
                recoverableViaBotApi = false,
                integrityMatched = false,
                sizeBytes = 67L * 1024 * 1024,
            ),
        )
        assertTrue(
            TelegramCloudManager.canSafelyDeleteLocalOriginal(
                userOptInDelete = true,
                remoteConfirmed = true,
                recoverableViaBotApi = true,
                integrityMatched = true,
                sizeBytes = 10L * 1024 * 1024,
            ),
        )
    }
}
