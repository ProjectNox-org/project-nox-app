package eu.kanade.tachiyomi.r22

import eu.kanade.presentation.more.settings.screen.browse.RepoUrlValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class R22RepoUrlAndErrorSanitizationTest {

    @Test
    fun `validate covers all 14 URL contract cases and preserves PR 116 percent-encoding`() {
        // 1. Valid HTTPS
        val okSimple = RepoUrlValidator.validate("https://example.org/repo/index.pb")
        assertTrue(okSimple.ok)
        assertEquals("https://example.org/repo/index.pb", okSimple.normalized)

        // 2. Empty
        assertEquals(RepoUrlValidator.ErrorKind.EMPTY, RepoUrlValidator.validate("   ").errorKind)

        // 3. Missing host
        assertEquals(RepoUrlValidator.ErrorKind.MISSING_HOST, RepoUrlValidator.validate("https://").errorKind)
        assertEquals(RepoUrlValidator.ErrorKind.MISSING_HOST, RepoUrlValidator.validate("https:///index.pb").errorKind)

        // 4. Raw space
        assertEquals(
            RepoUrlValidator.ErrorKind.WHITESPACE_OR_CONTROL,
            RepoUrlValidator.validate("https://example.org/repo name/index.pb").errorKind,
        )

        // 5. Tab
        assertEquals(
            RepoUrlValidator.ErrorKind.WHITESPACE_OR_CONTROL,
            RepoUrlValidator.validate("https://example.org/repo\tname/index.pb").errorKind,
        )

        // 6. Newline / control chars
        assertEquals(
            RepoUrlValidator.ErrorKind.WHITESPACE_OR_CONTROL,
            RepoUrlValidator.validate("https://example.org/repo\n/index.pb").errorKind,
        )
        assertEquals(
            RepoUrlValidator.ErrorKind.WHITESPACE_OR_CONTROL,
            RepoUrlValidator.validate("https://example.org/repo\u0007/index.pb").errorKind,
        )

        // 7. Embedded credentials
        assertEquals(
            RepoUrlValidator.ErrorKind.EMBEDDED_CREDENTIALS,
            RepoUrlValidator.validate("https://alice:synthpass@example.org/index.pb").errorKind,
        )
        assertEquals(
            RepoUrlValidator.ErrorKind.EMBEDDED_CREDENTIALS,
            RepoUrlValidator.validate("https://alice@example.org/index.pb").errorKind,
        )

        // 8. %20 preserved verbatim (no double encode)
        val pct20 = RepoUrlValidator.validate("https://example.org/my%20repo/index.min.json")
        assertTrue(pct20.ok)
        assertEquals("https://example.org/my%20repo/index.min.json", pct20.normalized)
        assertFalse(pct20.normalized.contains("%2520"))

        // 9. %C3%A9 preserved verbatim (no double encode/decode)
        val pctE = RepoUrlValidator.validate("https://example.org/caf%C3%A9/index.min.json")
        assertTrue(pctE.ok)
        assertEquals("https://example.org/caf%C3%A9/index.min.json", pctE.normalized)
        assertFalse(pctE.normalized.contains("%25C3"))

        // 10. Unicode path
        val uni = RepoUrlValidator.validate("https://example.org/catálogo/extensões/index.pb")
        assertTrue(uni.ok)
        assertEquals("https://example.org/catálogo/extensões/index.pb", uni.normalized)

        // 11. Legitimate query string preserved
        val query = RepoUrlValidator.validate("https://example.org/index.min.json?v=2&lang=pt-BR")
        assertTrue(query.ok)
        assertEquals("https://example.org/index.min.json?v=2&lang=pt-BR", query.normalized)

        // 12. Already normalized percent-encoded URL preserved
        val norm = RepoUrlValidator.validate("https://example.org/v1/caf%C3%A9%20pt/index.pb?tag=%E6%97%A5%E6%9C%AC")
        assertTrue(norm.ok)
        assertEquals("https://example.org/v1/caf%C3%A9%20pt/index.pb?tag=%E6%97%A5%E6%9C%AC", norm.normalized)

        // 13. Non-HTTPS / incompatible scheme
        assertEquals(RepoUrlValidator.ErrorKind.NON_HTTPS, RepoUrlValidator.validate("http://example.org/index.pb").errorKind)
        assertEquals(RepoUrlValidator.ErrorKind.INVALID_URL, RepoUrlValidator.validate("javascript:alert(1)").errorKind)

        // 14. Duplicate check (trailing slash + host case + ignoreUrl)
        val existing = listOf("https://Example.ORG/caf%C3%A9/index.min.json/?v=1")
        assertEquals(
            RepoUrlValidator.ErrorKind.DUPLICATE,
            RepoUrlValidator.validate("https://example.org/caf%C3%A9/index.min.json?v=1", existing).errorKind,
        )
        assertTrue(
            RepoUrlValidator.validate(
                "https://example.org/caf%C3%A9/index.min.json?v=1",
                existing,
                ignoreUrl = existing.first(),
            ).ok,
        )
    }

    @Test
    fun `sanitizeError redacts all 11 sensitive categories without losing diagnostics`() {
        val sample = """
            HTTP 403 calling https://demo_user:synthPass99@api.example.org/repo?secret=S1&sig=G2&auth=A3&token=T4&api_key=K5&api_hash=H6&password=P7&senha=SN8&cookie=C9&empty=
            Authorization: Bearer eyJ_SYNTH_JWT_10
            Set-Cookie: session=SESS_SYNTH_11; HttpOnly
            Caused by: {"api-key":"HYPHEN_KEY_12","api-hash":"HYPHEN_HASH_13","secret":"","token":"TOK_14"}
                at eu.kanade.tachiyomi.network.Demo.call(Demo.kt:42)
        """.trimIndent()

        val out = RepoUrlValidator.sanitizeError(sample)

        val leaked = listOf(
            "demo_user", "synthPass99", "S1", "G2", "A3", "T4", "K5", "H6",
            "P7", "SN8", "C9", "eyJ_SYNTH_JWT_10", "SESS_SYNTH_11",
            "HYPHEN_KEY_12", "HYPHEN_HASH_13", "TOK_14", "Demo.kt:42",
        )
        for (needle in leaked) {
            assertFalse(out.contains(needle), "Sensitive value leaked ($needle) in: $out")
        }
        assertTrue(out.contains("HTTP 403"), "Must retain useful non-sensitive diagnostic: $out")
        assertTrue(out.contains("[redacted]"), "Must clearly mark redacted values: $out")
    }
}
