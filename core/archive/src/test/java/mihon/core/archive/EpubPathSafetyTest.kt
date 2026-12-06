package mihon.core.archive

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Guards the Zip Slip protection used when an EPUB entry is written: a crafted archive must never
 * resolve outside the extraction base, and a single entry may not exhaust memory.
 */
class EpubPathSafetyTest {

    @Test
    fun `relative entry stays inside the base path`() {
        EpubReader.resolveSafeZipPath("OEBPS", "images/cover.jpg") shouldBe "OEBPS/images/cover.jpg"
    }

    @Test
    fun `traversal above the root is rejected`() {
        shouldThrow<SecurityException> {
            EpubReader.resolveSafeZipPath("", "../../etc/passwd")
        }
    }

    @Test
    fun `url encoded traversal is rejected`() {
        shouldThrow<SecurityException> {
            EpubReader.resolveSafeZipPath("", "%2e%2e/%2e%2e/etc/passwd")
        }
    }

    @Test
    fun `null byte is rejected`() {
        shouldThrow<SecurityException> {
            EpubReader.resolveSafeZipPath("OEBPS", "cover\u0000.jpg")
        }
    }

    @Test
    fun `query and fragment are stripped before resolving`() {
        EpubReader.resolveSafeZipPath("OEBPS", "images/a.jpg?x=1#frag") shouldBe "OEBPS/images/a.jpg"
    }

    @Test
    fun `windows separators are normalised`() {
        EpubReader.resolveSafeZipPath("a", "..\\b", "\\") shouldBe "b"
    }

    @Test
    fun `leading separator resolves from the root`() {
        EpubReader.resolveSafeZipPath("ignored", "/meta.xml") shouldBe "meta.xml"
    }

    @Test
    fun `entry size limit is enforced`() {
        val oversized = ByteArrayInputStream(ByteArray(32))
        shouldThrow<IOException> {
            EpubReader.readBoundedBytes(oversized, maxBytes = 16)
        }
    }

    @Test
    fun `entry under the limit is returned whole`() {
        val payload = ByteArray(8) { it.toByte() }
        EpubReader.readBoundedBytes(ByteArrayInputStream(payload), maxBytes = 16) shouldBe payload
    }
}
