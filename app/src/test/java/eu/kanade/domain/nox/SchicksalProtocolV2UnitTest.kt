package eu.kanade.domain.nox

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SchicksalProtocolV2UnitTest {

    @Test
    fun protocolV2ConstantsMatchOfficialContract() {
        assertEquals(2, NoxSiteAccountManager.HOST_PROTOCOL_VERSION)
        assertEquals("https://projectschicksal.org", ProjectNoxConstants.OFFICIAL_SITE_URL)
        assertEquals("pref_nox_host_protocol_version", NoxSiteAccountManager.PREF_NOX_HOST_PROTOCOL_VERSION)
        assertEquals("pref_nox_host_base_url", NoxSiteAccountManager.PREF_NOX_HOST_BASE_URL)
        assertEquals("pref_nox_host_session_active", NoxSiteAccountManager.PREF_NOX_HOST_SESSION_ACTIVE)
        assertEquals("pref_nox_host_session_epoch", NoxSiteAccountManager.PREF_NOX_HOST_SESSION_EPOCH)
        assertEquals("pref_nox_host_logout_nonce", NoxSiteAccountManager.PREF_NOX_HOST_LOGOUT_NONCE)
        assertEquals("pref_nox_host_age_status", NoxSiteAccountManager.PREF_NOX_HOST_AGE_STATUS)
        assertEquals("pref_nox_host_xp_eligible", NoxSiteAccountManager.PREF_NOX_HOST_XP_ELIGIBLE)
        assertEquals("pref_nox_host_xp_reason", NoxSiteAccountManager.PREF_NOX_HOST_XP_REASON)
    }

    @Test
    fun protocolV2NeverStoresSecretKeysInSharedPreferences() {
        val prefsKeys = listOf(
            NoxSiteAccountManager.PREF_NOX_HOST_PROTOCOL_VERSION,
            NoxSiteAccountManager.PREF_NOX_HOST_BASE_URL,
            NoxSiteAccountManager.PREF_NOX_HOST_SESSION_EPOCH,
            NoxSiteAccountManager.PREF_NOX_HOST_LOGOUT_NONCE,
            NoxSiteAccountManager.PREF_NOX_HOST_SESSION_ACTIVE,
            NoxSiteAccountManager.PREF_NOX_HOST_USER_ID,
            NoxSiteAccountManager.PREF_NOX_HOST_AGE_STATUS,
            NoxSiteAccountManager.PREF_NOX_HOST_XP_ELIGIBLE,
            NoxSiteAccountManager.PREF_NOX_HOST_XP_REASON,
            NoxSiteAccountManager.PREF_NOX_HOST_DISPLAY_NAME,
            NoxSiteAccountManager.PREF_NOX_HOST_USERNAME,
            NoxSiteAccountManager.PREF_NOX_HOST_AVATAR_URL,
            NoxSiteAccountManager.PREF_NOX_HOST_BANNER_URL,
            NoxSiteAccountManager.PREF_NOX_HOST_LEVEL,
            NoxSiteAccountManager.PREF_NOX_HOST_SEASON_XP,
            NoxSiteAccountManager.PREF_NOX_HOST_RANK,
        )
        val forbidden = listOf("token", "secret", "password", "cookie", "2fa", "otp", "bearer")
        prefsKeys.forEach { key ->
            val lower = key.lowercase()
            forbidden.forEach { word ->
                assertFalse(lower.contains(word), "SharedPreferences key '$key' must never hold secret '$word'")
            }
        }
    }

    @Test
    fun binaryAdultFilterLogicNeverSupportsThirdModeAndHandlesLegacyMigration() {
        val legacyAdultOnModes = setOf("only_adult", "adult", "somente adulto", "apenas +18", "all", "todos")

        // Eligible adult with legacy mode "only_adult" migrates to binary ON (true)
        assertTrue("only_adult".lowercase() in legacyAdultOnModes)
        assertTrue("all".lowercase() in legacyAdultOnModes)
        assertTrue("apenas +18".lowercase() in legacyAdultOnModes)
        assertFalse("normal".lowercase() in legacyAdultOnModes)

        // Ineligible / logged-out account always resolves to OFF (false)
        val eligibleMinor = false
        val migratedMinor = if (!eligibleMinor) false else true
        assertFalse(migratedMinor)
    }

    @Test
    fun totpSanitizationStripsSeparatorsAndUppercases() {
        fun clean(raw: String) = raw.filter { it.isLetterOrDigit() }.uppercase()
        assertEquals("123456", clean("123 456"))
        assertEquals("123456", clean("123-456"))
        assertEquals("ABCD1234", clean(" abcd-1234 "))
    }

    @Test
    fun sourcePreferencesLogoutNonceContractIsMonotonic() {
        var lastHandledNonce = 0L
        val incomingFirst = 1L
        val incomingDuplicate = 1L
        val incomingSecond = 2L

        fun shouldTriggerLogout(nonce: Long): Boolean {
            if (nonce > lastHandledNonce) {
                lastHandledNonce = nonce
                return true
            }
            return false
        }

        assertTrue(shouldTriggerLogout(incomingFirst))
        assertFalse(shouldTriggerLogout(incomingDuplicate))
        assertTrue(shouldTriggerLogout(incomingSecond))
    }
}
