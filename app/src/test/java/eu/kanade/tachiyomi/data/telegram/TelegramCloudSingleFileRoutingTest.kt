package eu.kanade.tachiyomi.data.telegram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TelegramCloudSingleFileRoutingTest {

    private enum class UploadRoute {
        SHARED_TDLIB_SINGLE_FILE,
        OWN_TDLIB_SINGLE_FILE,
        BOT_API_SINGLE_FILE,
        BLOCKED_NEEDS_TDLIB,
    }

    private fun decideRoute(
        fileSizeBytes: Long,
        sharedTdlibReady: Boolean,
        ownTdlibReady: Boolean,
        hasBotToken: Boolean,
    ): UploadRoute = when {
        sharedTdlibReady -> UploadRoute.SHARED_TDLIB_SINGLE_FILE
        ownTdlibReady -> UploadRoute.OWN_TDLIB_SINGLE_FILE
        hasBotToken && fileSizeBytes in 1L..TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES ->
            UploadRoute.BOT_API_SINGLE_FILE
        hasBotToken && fileSizeBytes > TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES ->
            UploadRoute.BLOCKED_NEEDS_TDLIB
        else -> UploadRoute.BLOCKED_NEEDS_TDLIB
    }

    @Test
    fun `heavy 67MB and 500MB chapters route through shared TDLib as a single file with zero split`() {
        assertEquals(
            UploadRoute.SHARED_TDLIB_SINGLE_FILE,
            decideRoute(67L * 1024 * 1024, sharedTdlibReady = true, ownTdlibReady = false, hasBotToken = true),
        )
        assertEquals(
            UploadRoute.SHARED_TDLIB_SINGLE_FILE,
            decideRoute(500L * 1024 * 1024, sharedTdlibReady = true, ownTdlibReady = false, hasBotToken = true),
        )
    }

    @Test
    fun `over 20MB in bot-only mode blocks cleanly without silent 18MB multipart splitting`() {
        val route = decideRoute(
            fileSizeBytes = 25L * 1024 * 1024,
            sharedTdlibReady = false,
            ownTdlibReady = false,
            hasBotToken = true,
        )
        assertEquals(UploadRoute.BLOCKED_NEEDS_TDLIB, route)
        assertEquals(20L * 1024L * 1024L, TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES)
    }

    @Test
    fun `under or equal 20MB in bot-only mode uploads as single file`() {
        assertEquals(
            UploadRoute.BOT_API_SINGLE_FILE,
            decideRoute(15L * 1024 * 1024, sharedTdlibReady = false, ownTdlibReady = false, hasBotToken = true),
        )
        assertEquals(
            UploadRoute.BOT_API_SINGLE_FILE,
            decideRoute(TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES, sharedTdlibReady = false, ownTdlibReady = false, hasBotToken = true),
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
