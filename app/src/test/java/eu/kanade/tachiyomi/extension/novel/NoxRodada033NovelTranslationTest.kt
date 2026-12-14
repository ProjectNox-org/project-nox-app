package eu.kanade.tachiyomi.extension.novel

import eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueItem
import eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus
import eu.kanade.tachiyomi.extension.novel.translation.NovelHttpProviderConfig
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationAttemptException
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationBatchQueue
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationChunkExecutor
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationFailure
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationFailureKind
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationFragment
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationFragmentPlanner
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationPassState
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationRequestGate
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationRetryPolicy
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator
import eu.kanade.tachiyomi.extension.novel.translation.NovelTranslatorEngineCatalog
import eu.kanade.tachiyomi.extension.novel.translation.classifyNovelHttpFailure
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class NoxRodada033NovelTranslationTest {

    private fun mockClient(handler: (Request, Int) -> Response): OkHttpClient {
        val calls = AtomicInteger(0)
        return OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    handler(req, calls.incrementAndGet())
                },
            )
            .build()
    }

    private fun jsonResponse(req: Request, code: Int, body: String, headers: Map<String, String> = emptyMap()): Response {
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }

    @Test
    fun `tadami fragment planner splits safely and preserves surrogate pairs and HTML DOM tags`() {
        val segments = listOf(
            "Alpha beta gamma delta epsilon zeta eta theta.",
            "Sword strike 🗡️✨ forged inside the dragon caldera with shimmering ash.",
        )
        val fragments = NovelTranslationFragmentPlanner.plan(segments, maxFragmentChars = 32)
        assertTrue(fragments.size >= 3)
        // Ensure zero split inside surrogate pairs
        for (frag in fragments) {
            assertFalse(Character.isHighSurrogate(frag.sourceText.last()))
        }
        val completed = fragments.map { it.copy(translatedText = it.sourceText.uppercase()) }
        val assembled = NovelTranslationFragmentPlanner.assemble(completed)
        assertEquals(2, assembled.size)
        assertEquals(99, NovelTranslationFragmentPlanner.progress(completed))

        val fp1 = NovelTranslationFragmentPlanner.sourceFingerprint(segments)
        val fp2 = NovelTranslationFragmentPlanner.sourceFingerprint(segments)
        assertEquals(fp1, fp2)

        val html = """<p>Hello <strong>World</strong>!</p><img src="https://example.org/p.jpg"/>"""
        assertTrue(NovelTranslationFragmentPlanner.containsHtmlMarkup(html))
        val plan = NovelTranslationFragmentPlanner.extractHtmlPlan(html)
        assertEquals(listOf("Hello", "World", "!"), plan.segments)
        val rendered = plan.render(mapOf(0 to "Olá", 1 to "Mundo", 2 to "!"))
        assertTrue(rendered.contains("<strong>Mundo</strong>"))
        assertTrue(rendered.contains("""<img src="https://example.org/p.jpg">"""))
    }

    @Test
    fun `structural IMG marker protection roundtrips cleanly`() {
        val raw = "First paragraph.\n\n[[IMG:https://cdn.example/art.png]]\n\nSecond paragraph."
        val protected = NovelTranslationFragmentPlanner.protectStructuralTokens(raw)
        assertFalse(protected.preparedText.contains("https://cdn.example/art.png"))
        val restored = NovelTranslationFragmentPlanner.restoreStructuralTokens(
            protected.preparedText.replace("First paragraph.", "Primeiro parágrafo."),
            protected.tokens,
        )
        assertTrue(restored.contains("[[IMG:https://cdn.example/art.png]]"))
        assertTrue(restored.contains("Primeiro parágrafo."))
    }

    @Test
    fun `tadami retry policy honors Retry-After and terminates fatal auth or quota errors`() {
        val policy = NovelTranslationRetryPolicy(maxAttempts = 4, repairAttempts = 2, jitter = { 0.5 })
        val waitAdmission = NovelTranslationFailure(NovelTranslationFailureKind.WAITING, "cooling", retryAfterAt = 5_000L, attempted = false)
        assertEquals(5_000L, policy.nextAttemptAt(waitAdmission, attempts = 0, firstFailureAt = 1_000L, now = 1_000L))

        val rateLimit = NovelTranslationFailure(NovelTranslationFailureKind.RATE_LIMIT, "429", retryAfterAt = 15_000L)
        assertEquals(15_000L, policy.nextAttemptAt(rateLimit, attempts = 1, firstFailureAt = 1_000L, now = 2_000L))

        val auth = classifyNovelHttpFailure(401, """{"error":"invalid_api_key"}""")
        assertEquals(NovelTranslationFailureKind.AUTHORIZATION, auth.kind)
        assertNull(policy.nextAttemptAt(auth, attempts = 1, firstFailureAt = 1_000L, now = 2_000L))

        val quota = classifyNovelHttpFailure(456, "Quota exceeded")
        assertEquals(NovelTranslationFailureKind.QUOTA, quota.kind)
        assertNull(policy.nextAttemptAt(quota, attempts = 1, firstFailureAt = 1_000L, now = 2_000L))
    }

    @Test
    fun `request gate caps concurrency and propagates cooldown deferral`() = runBlocking {
        val gate = NovelTranslationRequestGate()
        gate.configure("provider:test", limit = 2)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)

        (1..6).map { idx ->
            async {
                gate.execute("provider:test") {
                    val cur = active.incrementAndGet()
                    maxActive.updateAndGet { prev -> maxOf(prev, cur) }
                    delay(25)
                    active.decrementAndGet()
                    idx
                }
            }
        }.awaitAll()
        assertTrue(maxActive.get() <= 2)

        gate.defer("provider:test", System.currentTimeMillis() + 5_000L)
        val ex = assertThrows(NovelTranslationAttemptException::class.java) {
            runBlocking<Unit> { gate.execute("provider:test") { "never" } }
        }
        assertEquals(NovelTranslationFailureKind.WAITING, ex.failure.kind)
        assertFalse(ex.failure.attempted)
    }

    @Test
    fun `chunk executor isolates truncated blocks and recovers cleanly`() = runBlocking {
        val frags = listOf(
            NovelTranslationFragment(id = 0, sourceIndex = 0, partIndex = 0, partCount = 1, sourceText = "One"),
            NovelTranslationFragment(id = 1, sourceIndex = 1, partIndex = 0, partCount = 1, sourceText = "Two"),
        )
        var now = 1_000L
        val executor = NovelTranslationChunkExecutor(
            retryPolicy = NovelTranslationRetryPolicy(maxAttempts = 3, repairAttempts = 2, jitter = { 0.0 }),
            clock = { now },
        )
        val pass1 = executor.execute(
            fragments = frags,
            maxBatchSize = 2,
            maxRequestChars = 1_000,
            concurrency = 1,
            request = { batch ->
                if (batch.size == 2) listOf("Um", null) else batch.map { "Dois" }
            },
        )
        assertEquals(NovelTranslationPassState.WAITING, pass1.state)

        now = pass1.nextAttemptAt!! + 1L
        val pass2 = executor.execute(
            fragments = pass1.fragments,
            maxBatchSize = 2,
            maxRequestChars = 1_000,
            concurrency = 1,
            request = { batch -> batch.map { "Dois" } },
        )
        assertEquals(NovelTranslationPassState.COMPLETE, pass2.state)
        assertEquals(mapOf(0 to "Um", 1 to "Dois"), NovelTranslationFragmentPlanner.assemble(pass2.fragments))
    }

    @Test
    fun `persistent batch queue survives reload dedupes and cancels cleanly`() = runBlocking {
        val dir = Files.createTempDirectory("nox_novel_q_test").toFile()
        try {
            val queueFile = File(dir, "queue.json")
            val q1 = NovelTranslationBatchQueue(queueFile)
            val item = NovelBatchQueueItem(
                chapterId = 101L,
                mangaId = 55L,
                chapterName = "Cap. 1",
                seriesTitle = "Ashes",
                targetLang = "pt",
                engineName = "MLKIT",
            )
            q1.enqueue(item)
            q1.enqueue(item) // dedupe identical active entry
            assertEquals(1, q1.items.value.size)

            q1.markStatus(101L, NovelBatchQueueStatus.RUNNING, progressPercent = 40)
            // Reload from disk simulates process restart: RUNNING recovers to PENDING
            val q2 = NovelTranslationBatchQueue(queueFile)
            assertEquals(NovelBatchQueueStatus.PENDING, q2.items.value.first().status)

            q2.cancel(101L)
            assertEquals(NovelBatchQueueStatus.CANCELLED, q2.items.value.first().status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `mocked HTTP tests cover all cloud API and LLM providers plus error handling`() = runBlocking {
        // 1. Google Translate
        val googleClient = mockClient { req, _ ->
            assertTrue(req.url.toString().contains("translate_a/single"))
            jsonResponse(req, 200, """[[["Olá mundo","Hello world",null,null]]]""")
        }
        assertEquals("Olá mundo", NovelTranslator.translateWithGoogle("Hello world", "en", "pt", googleClient))

        // 2. Gemini
        val geminiClient = mockClient { req, _ ->
            assertEquals("gem-test-key", req.header("x-goog-api-key"))
            jsonResponse(req, 200, """{"candidates":[{"content":{"parts":[{"text":"Tradução Gemini"}]}}]}""")
        }
        assertEquals(
            "Tradução Gemini",
            NovelTranslator.translateWithGeminiEndpoint("Hello", "pt", NovelHttpProviderConfig(apiKey = "gem-test-key"), geminiClient),
        )

        // 3. Groq (429 retry-after once -> 200 + strip <think>)
        val groqClient = mockClient { req, callNum ->
            if (callNum == 1) {
                jsonResponse(req, 429, """{"error":"rate_limit"}""", mapOf("retry-after" to "0"))
            } else {
                jsonResponse(
                    req,
                    200,
                    """{"choices":[{"message":{"content":"<think>reasoning</think>Texto Groq"}}]}""",
                )
            }
        }
        assertEquals(
            "Texto Groq",
            NovelTranslator.translateWithGroqEndpoint("Hello", "pt", NovelHttpProviderConfig(apiKey = "gsk_mock"), groqClient),
        )

        // 4. DeepL (:fx uses api-free, HTTP 456 throws QUOTA)
        val deepLClient = mockClient { req, _ ->
            assertTrue(req.url.host.contains("api-free.deepl.com"))
            jsonResponse(req, 200, """{"translations":[{"text":"Texto DeepL"}]}""")
        }
        assertEquals(
            "Texto DeepL",
            NovelTranslator.translateWithDeepLEndpoint("Hello", "en", "pt", null, NovelHttpProviderConfig(apiKey = "abc:fx"), deepLClient),
        )
        val deepLQuotaClient = mockClient { req, _ -> jsonResponse(req, 456, "Quota exceeded") }
        val quotaEx = assertThrows(NovelTranslationAttemptException::class.java) {
            NovelTranslator.translateWithDeepLEndpoint("Hello", "en", "pt", null, NovelHttpProviderConfig(apiKey = "abc:fx"), deepLQuotaClient)
        }
        assertEquals(NovelTranslationFailureKind.QUOTA, quotaEx.failure.kind)

        // 5. Azure Translator
        val azureClient = mockClient { req, _ ->
            assertEquals("az-key", req.header("Ocp-Apim-Subscription-Key"))
            jsonResponse(req, 200, """[{"translations":[{"text":"Texto Azure"}]}]""")
        }
        assertEquals(
            "Texto Azure",
            NovelTranslator.translateWithAzureEndpoint("Hello", "pt", NovelHttpProviderConfig(apiKey = "az-key", region = "brazilsouth"), azureClient),
        )

        // 6. DeepSeek & OpenAI / OpenRouter compatible (plus 401 auth failure)
        val openAiClient = mockClient { req, _ ->
            assertEquals("Bearer oa-key", req.header("Authorization"))
            jsonResponse(req, 200, """{"choices":[{"message":{"content":"Texto OpenAI/DeepSeek"}}]}""")
        }
        assertEquals(
            "Texto OpenAI/DeepSeek",
            NovelTranslator.translateWithOpenAiEndpoint(
                "Hello",
                "pt",
                NovelHttpProviderConfig(endpoint = "https://openrouter.ai/api/v1/chat/completions", apiKey = "oa-key", model = "deepseek/deepseek-chat"),
                requireKey = true,
                httpClient = openAiClient,
            ),
        )
        val authFailClient = mockClient { req, _ -> jsonResponse(req, 401, "Invalid token") }
        val authEx = assertThrows(NovelTranslationAttemptException::class.java) {
            NovelTranslator.translateWithOpenAiEndpoint("Hello", "pt", NovelHttpProviderConfig(apiKey = "bad"), true, authFailClient)
        }
        assertEquals(NovelTranslationFailureKind.AUTHORIZATION, authEx.failure.kind)

        // 7. Anthropic Claude Messages API
        val claudeClient = mockClient { req, _ ->
            assertEquals("cl-key", req.header("x-api-key"))
            assertEquals("2023-06-01", req.header("anthropic-version"))
            jsonResponse(req, 200, """{"content":[{"type":"text","text":"Texto Claude"}]}""")
        }
        assertEquals(
            "Texto Claude",
            NovelTranslator.translateWithClaudeEndpoint("Hello", "pt", NovelHttpProviderConfig(apiKey = "cl-key"), claudeClient),
        )

        // 8. LibreTranslate
        val libreClient = mockClient { req, _ ->
            jsonResponse(req, 200, """{"translatedText":"Texto Libre"}""")
        }
        assertEquals(
            "Texto Libre",
            NovelTranslator.translateWithLibreTranslateEndpoint("Hello", "en", "pt", NovelHttpProviderConfig(endpoint = "http://localhost:5000/translate"), libreClient),
        )
    }

    @Test
    fun `catalog and offline NMT study cover every supported engine`() {
        assertEquals(TextTranslators.entries.size, NovelTranslatorEngineCatalog.all.size)
        assertTrue(NovelTranslatorEngineCatalog.offlineNmtViabilityStudy.any { it.architecture.contains("OPUS-MT") })
        assertTrue(NovelTranslatorEngineCatalog.offlineNmtViabilityStudy.any { it.architecture.contains("NLLB") })
    }

    @Test
    fun `contextual HTML planner preserves whole sentences across inline tags and multi-paragraph batches fallback cleanly`() = runBlocking {
        val html = """
            <p>She whispered, <em>"Never surrender,"</em> and <a href="#note1">vanished</a><sup>1</sup>.</p>
            <p>"Wait for me!" he shouted into the fog.</p>
            [[IMG:https://cdn.example/scene.jpg]]
        """.trimIndent()
        val seenInputs = mutableListOf<String>()
        val outcome = NovelTranslator.executeDocumentTranslation(
            rawText = html,
            sourceLang = "en",
            targetLang = "pt",
            engine = TextTranslators.MEGA,
            preserveHtml = true,
            maxFragmentChars = 2_000,
            concurrency = 1,
        ) { chunk ->
            seenInputs += chunk
            // Verify batch receives both paragraphs together with NOXP0001SEP and inline sentinels inside single sentence
            if (chunk.contains("NOXP0001SEP")) {
                val parts = chunk.split(Regex("""\s*NOXP0001SEP\s*"""))
                parts[0]
                    .replace("She whispered,", "Ela sussurrou:")
                    .replace("Never surrender,", "Nunca se renda,")
                    .replace(" and ", " e ")
                    .replace("vanished", "desapareceu") +
                    "\nNOXP0001SEP\n" +
                    parts[1].replace("\"Wait for me!\" he shouted into the fog.", "— Espere por mim! — gritou ele na neblina.")
            } else {
                chunk
            }
        }
        assertTrue(outcome.complete)
        assertTrue(seenInputs.any { it.contains("NOXP0001SEP") }, "Expected multi-paragraph contextual batch: $seenInputs")
        assertTrue(outcome.text.contains("<em>“Nunca se renda,”</em>") || outcome.text.contains("<em>\"Nunca se renda,\"</em>"), outcome.text)
        assertTrue(outcome.text.contains("""<a href="#note1">desapareceu</a><sup>1</sup>"""), outcome.text)
        assertTrue(outcome.text.contains("[[IMG:https://cdn.example/scene.jpg]]"), outcome.text)

        // Fallback safety check when provider strips batch separator
        val fallbackHtml = "<p>Alpha paragraph one.</p><p>Beta paragraph two.</p>"
        val calls = mutableListOf<String>()
        val fallbackOutcome = NovelTranslator.executeDocumentTranslation(
            rawText = fallbackHtml,
            sourceLang = "en",
            targetLang = "pt",
            engine = TextTranslators.MEGA,
            preserveHtml = true,
            maxFragmentChars = 2_000,
            concurrency = 1,
        ) { chunk ->
            calls += chunk
            if (chunk.contains("NOXP0001SEP")) {
                "BROKEN ANCHOR RESPONSE"
            } else {
                chunk.replace("Alpha paragraph one.", "Parágrafo alfa um.")
                    .replace("Beta paragraph two.", "Parágrafo beta dois.")
            }
        }
        assertTrue(fallbackOutcome.complete)
        assertTrue(fallbackOutcome.text.contains("Parágrafo alfa um.") && fallbackOutcome.text.contains("Parágrafo beta dois."), fallbackOutcome.text)
        assertEquals(3, calls.size, "Expected 1 failed batch + 2 safe individual paragraph fallbacks: $calls")
    }
}
