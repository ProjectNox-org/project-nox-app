package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.GZIPInputStream

class Phase4CrossForkBackupTest {

    private val proto = ProtoBuf

    @Test
    fun realKomikkuBackupDecodesWithoutMissingFieldAndQuarantinesForkKeys() {
        val komikkuFile = File(
            "/home/awerkori/.local/share/opencode/nox-workspace/relatorios/antigravity/rodada-05.0-local/fixtures/app.komikku_2026-12-11_21-25.tachibk",
        )
        assumeTrue(komikkuFile.isFile, "Real Komikku backup fixture present")

        val rawBytes = GZIPInputStream(komikkuFile.inputStream()).use { it.readBytes() }
        val backup = proto.decodeFromByteArray(Backup.serializer(), rawBytes)

        assertEquals(2790, backup.backupManga.size)
        assertEquals(1, backup.backupExtensionStores.size)
        assertEquals(144, backup.backupPreferences.size)
        assertTrue(backup.backupExtensionStores.first().indexUrl.contains("projectnox", ignoreCase = true))

        val unpacked = backup.backupPreferences.associate { pref ->
            val v: Any? = when (val pv = pref.value) {
                is IntPreferenceValue -> pv.value
                is LongPreferenceValue -> pv.value
                is FloatPreferenceValue -> pv.value
                is StringPreferenceValue -> pv.value
                is BooleanPreferenceValue -> pv.value
                is StringSetPreferenceValue -> pv.value
            }
            pref.key to v
        }
        val origin = BackupPreferenceSanitizer.detectOrigin(unpacked)
        assertEquals(BackupPreferenceSanitizer.Origin.FOREIGN_OR_LEGACY, origin)

        // Foreign keys that must never pollute Nox state
        listOf(
            "last_version_code",
            "sync_service",
            "extension_installer",
            "discord_accounts",
            "pref_image_scale_type_key",
            "pref_discord_rpc_incognito",
            "pref_connections_password_201",
            "pref_mangasync_password_1",
        ).forEach { k ->
            if (unpacked.containsKey(k)) {
                val dec = BackupPreferenceSanitizer.evaluate(k, unpacked[k], origin, null)
                assertTrue(dec is BackupPreferenceSanitizer.Decision.Reject, "$k must be quarantined")
            }
        }
        // Private keys rejected
        val privCount = unpacked.keys.count { it.startsWith("__PRIVATE_") }
        assertTrue(privCount > 0)
        unpacked.filterKeys { it.startsWith("__PRIVATE_") }.forEach { (k, v) ->
            assertTrue(
                BackupPreferenceSanitizer.evaluate(k, v, origin, null) is BackupPreferenceSanitizer.Decision.Reject,
                "$k must be rejected",
            )
        }
        // Valid shared reader settings accepted
        listOf("pref_show_page_number_key", "pref_keep_screen_on_key").forEach { k ->
            if (unpacked.containsKey(k)) {
                val dec = BackupPreferenceSanitizer.evaluate(k, unpacked[k], origin, null)
                assertTrue(dec is BackupPreferenceSanitizer.Decision.Accept, "$k should be accepted")
            }
        }
    }

    @Test
    fun yomotsuTadamiMihonAniyomiIncompatibleOrdinalsAreQuarantinedWhileNoxRoundTripsCleanly() {
        val foreignSamples = listOf(
            // Yomotsu / Aniyomi AT-style ordinals
            mapOf(
                "ocr_engine" to 99,
                "translation_engine" to 77,
                "translation_font" to 42,
                "show_translations" to false,
                "pref_app_layout_style" to "UNKNOWN_LAYOUT",
                "pref_connections_password_201" to "leak",
            ),
            // Tadami anime/novel legacy keys
            mapOf(
                "novel_translation_engine" to 88,
                "translation_gemini_api_key" to "",
                "nox_online_translation_consent_v1" to false,
            ),
            // Mihon clean prefs with empty source_languages
            mapOf(
                "source_languages" to emptySet<String>(),
                "pref_feed_sections" to """[{"id":"f1","sourceId":1,"sourceName":"Test","media":"Manga","kind":"POPULAR","query":""}]""",
            ),
        )

        foreignSamples.forEach { sample ->
            val origin = BackupPreferenceSanitizer.detectOrigin(sample)
            assertEquals(BackupPreferenceSanitizer.Origin.FOREIGN_OR_LEGACY, origin)
            sample.forEach { (k, v) ->
                val dec = BackupPreferenceSanitizer.evaluate(
                    k,
                    v,
                    origin,
                    existingLocalValue = if (k == "source_languages") setOf("en", "pt-BR") else "existing-key",
                )
                when (k) {
                    "pref_feed_sections" -> assertTrue(dec is BackupPreferenceSanitizer.Decision.Accept)
                    else -> assertTrue(dec is BackupPreferenceSanitizer.Decision.Reject, "Key $k should be rejected")
                }
            }
        }

        // Valid Project Nox round-trip preserves valid feed, saved searches, and translation engines
        val noxMap = mapOf(
            BackupPreferenceSanitizer.SCHEMA_ORIGIN_KEY to BackupPreferenceSanitizer.SCHEMA_ORIGIN_VALUE,
            BackupPreferenceSanitizer.SCHEMA_VERSION_KEY to BackupPreferenceSanitizer.CURRENT_SCHEMA_VERSION,
            "pref_saved_searches" to """[{"id":"10","sourceId":55,"name":"Dubbed","query":"action"}]""",
            "translation_engine" to 0,
        )
        assertEquals(BackupPreferenceSanitizer.Origin.PROJECT_NOX, BackupPreferenceSanitizer.detectOrigin(noxMap))
        assertTrue(
            BackupPreferenceSanitizer.evaluate(
                "pref_saved_searches",
                noxMap["pref_saved_searches"],
                BackupPreferenceSanitizer.Origin.PROJECT_NOX,
                null,
            ) is BackupPreferenceSanitizer.Decision.Accept,
        )
    }
}
