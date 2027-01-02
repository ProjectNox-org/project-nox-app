package eu.kanade.tachiyomi.r26

import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.data.extension.service.ExtensionStoreService
import okio.Buffer
import okio.BufferedSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.source.local.image.LocalCoverManager
import java.lang.reflect.Field
import java.nio.charset.StandardCharsets

class R26Phase1RegressionTest {

    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val f: Field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        f.isAccessible = true
        val unsafe = f.get(null)
        val alloc = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        @Suppress("UNCHECKED_CAST")
        return alloc.invoke(unsafe, clazz) as T
    }

    @Test
    fun localeHelperCanonicalizesEquivalentsWithoutMergingDistinctPtVariants() {
        assertEquals("pt-BR", LocaleHelper.canonicalizeLanguageCode("pt-br"))
        assertEquals("pt-BR", LocaleHelper.canonicalizeLanguageCode("pt_BR"))
        assertEquals("pt", LocaleHelper.canonicalizeLanguageCode("pt-PT"))
        assertEquals("pt", LocaleHelper.canonicalizeLanguageCode("pt"))
        assertEquals("all", LocaleHelper.canonicalizeLanguageCode("multi"))
        assertEquals("id", LocaleHelper.canonicalizeLanguageCode("in"))
        assertEquals("zh-CN", LocaleHelper.canonicalizeLanguageCode("zh-sg"))
        assertEquals("zh-TW", LocaleHelper.canonicalizeLanguageCode("zh-hk"))
        assertEquals("es-419", LocaleHelper.canonicalizeLanguageCode("es_419"))
        assertNotEquals(
            LocaleHelper.canonicalizeLanguageCode("pt-BR"),
            LocaleHelper.canonicalizeLanguageCode("pt"),
        )
    }

    @Test
    fun localCoverManagerSafeCoverKeyAvoidsUnicodeCollisions() {
        val instance = allocateWithoutConstructor(LocalCoverManager::class.java)
        val method = LocalCoverManager::class.java.getDeclaredMethod("safeCoverKey", String::class.java)
        method.isAccessible = true
        val kJa = method.invoke(instance, "日本語") as String
        val kAr = method.invoke(instance, "العربية") as String
        val kKo = method.invoke(instance, "한국어") as String
        val kAscii = method.invoke(instance, "one_piece_vol1") as String
        assertNotEquals(kJa, kAr)
        assertNotEquals(kJa, kKo)
        assertNotEquals(kAr, kKo)
        assertEquals("one_piece_vol1", kAscii)
    }

    @Test
    fun extensionStoreServiceEnforcesUrlPolicyAndSkipsBomWhitespace() {
        val service = allocateWithoutConstructor(ExtensionStoreService::class.java)
        val urlMethod = ExtensionStoreService::class.java.getDeclaredMethod("isAllowedStoreUrl", String::class.java)
        urlMethod.isAccessible = true
        assertTrue(urlMethod.invoke(service, "https://example.invalid/index.min.json") as Boolean)
        assertTrue(urlMethod.invoke(service, "http://127.0.0.1:8080/index.min.json") as Boolean)
        assertFalse(urlMethod.invoke(service, "http://remote.example.invalid/index.min.json") as Boolean)
        assertFalse(urlMethod.invoke(service, "file:///etc/passwd") as Boolean)
        assertFalse(urlMethod.invoke(service, "javascript:alert(1)") as Boolean)

        val peekMethod = ExtensionStoreService::class.java.getDeclaredMethod(
            "peekFirstNonWhitespaceByte",
            BufferedSource::class.java,
        )
        peekMethod.isAccessible = true
        val bomJson = Buffer().write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            .write("  \n[{\"pkg\":\"a\"}]".toByteArray(StandardCharsets.UTF_8))
        assertEquals('['.code.toByte(), peekMethod.invoke(service, bomJson) as Byte)

        val htmlBuf = Buffer().write(" \r\n<!doctype html>".toByteArray(StandardCharsets.UTF_8))
        assertEquals('<'.code.toByte(), peekMethod.invoke(service, htmlBuf) as Byte)

        // Verify PR #116 percent-encoded URLs remain accepted without double-encoding issues
        assertTrue(
            urlMethod.invoke(
                service,
                "https://example.invalid/My%20Repo%20pt-BR/index.min.json?lang=pt-BR",
            ) as Boolean,
        )
    }
}
