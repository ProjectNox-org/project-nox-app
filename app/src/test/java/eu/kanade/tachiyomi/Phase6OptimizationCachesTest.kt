package eu.kanade.tachiyomi

import eu.kanade.presentation.browse.components.clearInstalledExtensionIconCache
import eu.kanade.presentation.browse.components.trimInstalledExtensionIconCache
import eu.kanade.tachiyomi.data.discord.DiscordExternalAssetResolver
import eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager
import eu.kanade.tachiyomi.data.recommendations.RecommendationsRepository
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.discord.DiscordPreferences

class Phase6OptimizationCachesTest {

    @AfterEach
    fun tearDown() {
        DiscordExternalAssetResolver.clearCacheForTests()
        RecommendationsRepository.clearCache()
    }

    @Test
    fun `DiscordExternalAssetResolver cache is strictly bounded and clears cleanly`() = runBlocking {
        val fakeClient = mockk<OkHttpClient>()
        every { fakeClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            mockk<Call> {
                every { execute() } returns Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """[{"external_asset_path":"mp:external/resolved"}]"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
        }

        val resolver = DiscordExternalAssetResolver(
            applicationId = "123456",
            tokenProvider = { "token" },
            client = fakeClient,
            endpointOverride = "https://discord.example.test/external-assets",
        )

        repeat(DiscordExternalAssetResolver.MAX_CACHE_ENTRIES + 64) { i ->
            resolver.resolveAssetUris(listOf("https://cdn.example.test/cover_$i.jpg"))
        }

        DiscordExternalAssetResolver.currentCacheSizeForTests() shouldBeLessThanOrEqual
            DiscordExternalAssetResolver.MAX_CACHE_ENTRIES

        DiscordExternalAssetResolver.clearCache()
        DiscordExternalAssetResolver.currentCacheSizeForTests() shouldBe 0
    }

    @Test
    fun `trimMemory helpers clear Discord and browse caches cleanly without throwing`() {
        val manager = DiscordRichPresenceManager(
            preferences = DiscordPreferences(InMemoryPreferenceStore()),
            appContext = null,
        )
        manager.clearTransientCaches()
        trimInstalledExtensionIconCache()
        clearInstalledExtensionIconCache()
        RecommendationsRepository.clearCache()
    }
}
