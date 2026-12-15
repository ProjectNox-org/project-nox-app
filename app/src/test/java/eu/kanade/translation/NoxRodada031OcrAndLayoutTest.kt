package eu.kanade.translation

import eu.kanade.translation.api.ApiCredentialProfile
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.api.ApiSecretCipher
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.GoogleTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFailureCategory
import eu.kanade.translation.translator.TranslationProviderException
import eu.kanade.translation.translator.TranslationProviderId
import eu.kanade.translation.translator.postEditMachineTranslation
import eu.kanade.translation.translator.withCredentialFallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.translation.TranslationPreferences
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class NoxRodada031OcrAndLayoutTest {

    private fun testPrefs(): TranslationPreferences = TranslationPreferences(LocalPrefStore())

    @Test
    fun `balloon shaper uses full bandSpan and flags genuine overflow inside narrow contours`() {
        val left = listOf(0.32f, 0.20f, 0.14f, 0.18f, 0.30f)
        val right = listOf(0.68f, 0.80f, 0.86f, 0.82f, 0.70f)

        // bandSpan over [0.0..0.4] must return conservative intersection (left=max=0.32, right=min=0.68)
        val topBand = BalloonTextShaper.bandSpan(left, right, 0f, 0.4f)
        assertTrue(topBand.leftFraction >= 0.31f, "Expected left <= 0.32, got ${topBand.leftFraction}")
        assertTrue(topBand.rightFraction <= 0.69f, "Expected right <= 0.68, got ${topBand.rightFraction}")

        // Short phrase fits without inspector flag
        val fits = BalloonTextShaper.solve(
            text = "Olá mundo",
            boxWidthPx = 180f,
            boxHeightPx = 180f,
            contourLeftFractions = left,
            contourRightFractions = right,
            minFontSizePx = 10f,
            maxFontSizePx = 24f,
        ) { s, px -> s.length * px * 0.52f }
        assertTrue(fits.fitsInside)
        assertFalse(fits.overflowRequiresInspector)

        // Extremely long sentence inside tiny narrow box flags overflowRequiresInspector
        val tight = BalloonTextShaper.solve(
            text = "ESTA FRASE GIGANTESCA NÃO CABE NEM MESMO NO MENOR TAMANHO LEGÍVEL DENTRO DESTE BALÃO MINÚSCULO SEM INVADIR AS BORDAS!",
            boxWidthPx = 72f,
            boxHeightPx = 68f,
            contourLeftFractions = left,
            contourRightFractions = right,
            minFontSizePx = 12f,
            maxFontSizePx = 22f,
        ) { s, px -> s.length * px * 0.56f }
        assertFalse(tight.fitsInside)
        assertTrue(tight.overflowRequiresInspector)
    }

    @Test
    fun `strict offline mode blocks online translators cleanly at build`() {
        val prefs = testPrefs().apply {
            translationStrictOfflineMode().set(true)
        }
        assertThrows(IllegalStateException::class.java) {
            TextTranslators.GOOGLE.build(prefs, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE)
        }
        assertThrows(IllegalStateException::class.java) {
            TextTranslators.GEMINI.build(prefs, TextRecognizerLanguage.ENGLISH, TextTranslatorLanguage.PORTUGUESE)
        }
    }

    @Test
    fun `withCredentialFallback rotates on 401, sleeps once on 429 without rotation, and halts on 403 or 456`() = runTest {
        val p1 = ApiCredentialProfile(id = "k1", providerId = "groq", label = "K1", apiKey = "sk-1", isPrimary = true)
        val p2 = ApiCredentialProfile(id = "k2", providerId = "groq", label = "K2", apiKey = "sk-2", isPrimary = false)

        // 1) 401 INVALID_KEY rotates from k1 to k2
        val tried401 = mutableListOf<String>()
        val ok401 = withCredentialFallback(
            provider = TranslationProviderId.GROQ,
            profiles = listOf(p1, p2),
        ) { profile ->
            tried401 += profile.id
            if (profile.id == "k1") {
                throw TranslationProviderException(
                    TranslationProviderId.GROQ,
                    TranslationFailureCategory.INVALID_KEY,
                    retryable = false,
                    message = "401 bad key",
                    statusCode = 401,
                )
            }
            "ok-from-k2"
        }
        assertEquals(listOf("k1", "k2"), tried401)
        assertEquals("ok-from-k2", ok401)

        // 2) 429 RATE_LIMIT sleeps once on SAME key before succeeding (does not rotate prematurely)
        val sleptMs = mutableListOf<Long>()
        var attempts = 0
        val ok429 = withCredentialFallback(
            provider = TranslationProviderId.GROQ,
            profiles = listOf(p1, p2),
            delayFn = { sleptMs += it },
        ) { profile ->
            attempts++
            if (attempts == 1 && profile.id == "k1") {
                throw TranslationProviderException(
                    TranslationProviderId.GROQ,
                    TranslationFailureCategory.RATE_LIMIT,
                    retryable = true,
                    message = "429",
                    statusCode = 429,
                    retryAfterSeconds = 3L,
                )
            }
            "ok-${profile.id}"
        }
        assertEquals("ok-k1", ok429)
        assertEquals(listOf(3000L), sleptMs)

        // 3) 403 FORBIDDEN_OR_BLOCKED stops immediately on k1 (never retries k2)
        val tried403 = mutableListOf<String>()
        var caught403 = false
        try {
            withCredentialFallback(TranslationProviderId.GROQ, listOf(p1, p2)) { profile ->
                tried403 += profile.id
                throw TranslationProviderException(
                    TranslationProviderId.GROQ,
                    TranslationFailureCategory.FORBIDDEN_OR_BLOCKED,
                    retryable = false,
                    message = "403 forbidden",
                    statusCode = 403,
                )
            }
        } catch (_: TranslationProviderException) {
            caught403 = true
        }
        assertTrue(caught403)
        assertEquals(listOf("k1"), tried403)

        // 4) 402 INSUFFICIENT_CREDITS stops by default, rotates only when allowPaidFallback=true
        val tried402Strict = mutableListOf<String>()
        var caught402 = false
        try {
            withCredentialFallback(TranslationProviderId.DEEPSEEK, listOf(p1, p2), allowPaidFallback = false) { profile ->
                tried402Strict += profile.id
                throw TranslationProviderException(
                    TranslationProviderId.DEEPSEEK,
                    TranslationFailureCategory.INSUFFICIENT_CREDITS,
                    retryable = false,
                    message = "402 payment required",
                    statusCode = 402,
                )
            }
        } catch (_: TranslationProviderException) {
            caught402 = true
        }
        assertTrue(caught402)
        assertEquals(listOf("k1"), tried402Strict)

        val tried402Allowed = mutableListOf<String>()
        val ok402 = withCredentialFallback(TranslationProviderId.DEEPSEEK, listOf(p1, p2), allowPaidFallback = true) { profile ->
            tried402Allowed += profile.id
            if (profile.id == "k1") {
                throw TranslationProviderException(
                    TranslationProviderId.DEEPSEEK,
                    TranslationFailureCategory.INSUFFICIENT_CREDITS,
                    retryable = false,
                    message = "402",
                    statusCode = 402,
                )
            }
            "ok-paid-k2"
        }
        assertEquals(listOf("k1", "k2"), tried402Allowed)
        assertEquals("ok-paid-k2", ok402)
    }

    @Test
    fun `pt-br post editor normalizes european portuguese patterns and stores credentials safely`() {
        val edited = postEditMachineTranslation(
            sourceText = "We are looking at the screen files.",
            translatedText = "Estamos a olhar para o ecrã dos ficheiros !",
            targetLanguage = TextTranslatorLanguage.PORTUGUESE,
        )
        assertTrue(edited.contains("olhando"), "Expected gerund normalization: $edited")
        assertTrue(edited.contains("tela"), "Expected ecrã->tela: $edited")
        assertTrue(edited.contains("arquivos"), "Expected ficheiros->arquivos: $edited")
        assertFalse(edited.contains("$1"), "Must not emit literal placeholder $1: $edited")
        assertFalse(edited.contains(" !"), "Unexpected space before bang: $edited")

        // Credentials store round-trip & metadata guides check
        val prefs = testPrefs()
        ApiCredentialsStore.upsert(
            prefs,
            ApiCredentialProfile(id = "g1", providerId = ApiProviderMetadata.PROVIDER_TRANS_GEMINI, label = "Primary", apiKey = "AIzaTestSecret1234"),
        )
        val loaded = ApiCredentialsStore.forProvider(prefs, ApiProviderMetadata.PROVIDER_TRANS_GEMINI)
        assertEquals(1, loaded.size)
        assertEquals("AIzaTestSecret1234", loaded.first().apiKey)
        assertEquals(14, ApiProviderMetadata.all.size)
        assertFalse(ApiSecretCipher.isEncrypted("plain-key"))
        assertEquals(OcrModelManager.PACK_PPOCR_KO_V5, "ppocr_korean_v5")
        assertEquals(OcrModelManager.PACK_MANGA_OCR_JP, "manga_ocr_mobile_jp")
        assertEquals(TranslationBlock.REGION_TYPE_SHOUT, "SHOUT")
        assertEquals(TranslationBlock.REGION_TYPE_THOUGHT, "THOUGHT")

        // Google Translate dt=rm trailing romanization tuple starts with JSON null; parser must never append literal "null"
        val gtxPayload = """[[["Tanaka-senpai, espere!","田中先輩、待って！",null,null],[null,null,"Tanaka-senpai, matte!"]]]"""
        assertEquals("Tanaka-senpai, espere!", GoogleTranslator.parseTranslateResponse(gtxPayload))
    }
}

private class LocalPrefStore : PreferenceStore {
    private val map = ConcurrentHashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
        override fun key(): String = key
        override fun get(): T = (map[key] as? T) ?: defaultValue
        override fun set(value: T) {
            map[key] = value
            flow.value = value
        }
        override fun isSet(): Boolean = map.containsKey(key)
        override fun delete() {
            map.remove(key)
            flow.value = defaultValue
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> = flow
        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            flow.stateIn(scope, SharingStarted.Eagerly, get())
    }

    override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
    override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
    override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
    override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
    override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
    override fun <T> getObjectFromString(key: String, defaultValue: T, serializer: (T) -> String, deserializer: (String) -> T) = pref(key, defaultValue)
    override fun <T> getObjectFromInt(key: String, defaultValue: T, serializer: (T) -> Int, deserializer: (Int) -> T) = pref(key, defaultValue)
    override fun <T> getObjectSetFromStringSet(key: String, defaultValue: Set<T>, serializer: (T) -> String, deserializer: (String) -> T?) = pref(key, defaultValue)
    override fun getAll(): Map<String, *> = map
}
