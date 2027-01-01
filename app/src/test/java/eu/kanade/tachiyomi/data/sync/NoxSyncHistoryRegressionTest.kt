package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NoxSyncHistoryRegressionTest {

    // Mirrors `history.upsert`: time_read = time_read + :time_read
    private fun sync(localMs: Long, remoteMs: Long) = localMs + missingHistoryDurationMs(localMs, remoteMs)

    @Test
    fun `syncing the same duration again does not add reading time`() {
        var total = 600_000L
        repeat(5) { total = sync(total, 600_000L) }
        assertEquals(600_000L, total)
    }

    @Test
    fun `a longer remote duration only adds the difference`() {
        assertEquals(900_000L, sync(600_000L, 900_000L))
    }

    @Test
    fun `a shorter remote duration keeps the local total`() {
        assertEquals(600_000L, sync(600_000L, 100_000L))
    }
}
