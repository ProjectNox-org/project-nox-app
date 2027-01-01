package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NoxSyncRepoUrlRegressionTest {

    @Test
    fun `percent encoded path is not encoded again`() {
        val url = "https://raw.githubusercontent.com/u/My%20Repo/index.min.json"
        assertEquals(url, sanitizeRepoUrl(url))
    }

    @Test
    fun `percent encoded query is not encoded again and secrets are still removed`() {
        assertEquals(
            "https://example.com/index.json?ref=feat%2Fx",
            sanitizeRepoUrl("https://example.com/index.json?ref=feat%2Fx&token=abc#frag"),
        )
    }
}
