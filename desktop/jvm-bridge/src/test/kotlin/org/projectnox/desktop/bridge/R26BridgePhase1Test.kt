package org.projectnox.desktop.bridge

import android.app.Application
import android.preference.PreferenceManager
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import uy.kohesive.injekt.InjektRegistry
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class R26BridgePhase1Test {

    @Test
    fun typedSharedPreferencesRoundTripClearAndPackageIsolation() {
        val dirA = Files.createTempDirectory("r26-prefs-a").toFile()
        val dirB = Files.createTempDirectory("r26-prefs-b").toFile()
        try {
            val appA = object : Application(dirA) {
                override fun getPackageName(): String = "org.nox.ext.alpha"
            }
            val appB = object : Application(dirB) {
                override fun getPackageName(): String = "org.nox.ext.beta"
            }
            val prefsA = PreferenceManager.getDefaultSharedPreferences(appA)
            val changed = mutableListOf<String>()
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                changed.add(key)
            }
            prefsA.registerOnSharedPreferenceChangeListener(listener)

            val bigLong = 9_007_199_254_740_993L
            prefsA.edit()
                .putInt("k_int", 42)
                .putLong("k_long", bigLong)
                .putFloat("k_float", 3.5f)
                .putBoolean("k_bool", true)
                .putString("k_str", "Coração 日本語")
                .putStringSet("k_set", setOf("pt-BR", "en"))
                .commit()

            assertEquals(42, prefsA.getInt("k_int", -1))
            assertEquals(bigLong, prefsA.getLong("k_long", -1L))
            assertEquals(3.5f, prefsA.getFloat("k_float", 0f))
            assertTrue(prefsA.getBoolean("k_bool", false))
            assertEquals("Coração 日本語", prefsA.getString("k_str", ""))
            assertEquals(setOf("pt-BR", "en"), prefsA.getStringSet("k_set", emptySet()))

            // Reload from disk via a fresh context pointing to same dir (verifies atomic typed envelope)
            val prefsReload = PreferenceManager.getSharedPreferences(appA, "default_prefs_org.nox.ext.alpha")
            assertEquals(bigLong, prefsReload.getLong("k_long", -1L))
            assertEquals(42, prefsReload.getInt("k_int", -1))

            // putString(k, null) removes key
            prefsA.edit().putString("k_str", null).commit()
            assertNull(prefsA.getString("k_str", null))

            // Package isolation check
            val prefsB = PreferenceManager.getDefaultSharedPreferences(appB)
            assertEquals(-1, prefsB.getInt("k_int", -1))
            assertNotEquals(prefsA.all, prefsB.all)

            // clear() notifies listeners
            changed.clear()
            prefsA.edit().clear().commit()
            assertTrue(prefsA.all.isEmpty())
            assertTrue(changed.isNotEmpty(), "clear() must notify registered listeners")
        } finally {
            dirA.deleteRecursively()
            dirB.deleteRecursively()
        }
    }

    @Test
    fun preferenceHierarchyTracksEnabledVisibleAndDialogs() {
        val dir = Files.createTempDirectory("r26-pref-ui").toFile()
        try {
            val app = Application(dir)
            val screen = PreferenceScreen(app)
            val cat = PreferenceCategory(app)
            cat.title = "Rede"
            val item = androidx.preference.Preference(app)
            item.key = "mirror"
            item.isEnabled = false
            item.isVisible = false
            item.dialogTitle = "Espelho"
            item.dialogMessage = "URL base"
            cat.addPreference(item)
            screen.addPreference(cat)

            assertEquals(1, screen.preferenceCount)
            assertEquals(1, cat.preferenceCount)
            assertFalse(item.isEnabled)
            assertFalse(item.isVisible)
            assertEquals("Espelho", item.dialogTitle?.toString())
            assertEquals("URL base", item.dialogMessage?.toString())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun configurableAnimeSourceMigratesLegacyPreferencesOnce() {
        val dir = Files.createTempDirectory("r26-anime-pref").toFile()
        try {
            val app = Application(dir)
            InjektRegistry.registerSingleton(Application::class.java, app)
            val id = 9876543210123456L
            val legacy = app.getSharedPreferences("anime_source_$id", 0)
            legacy.edit().putString("quality", "1080p").putBoolean("dub", true).commit()

            val src = object : ConfigurableAnimeSource {
                override val id: Long = id
                override val name: String = "Lab Anime"
                override val lang: String = "pt-BR"
                override fun setupPreferenceScreen(screen: PreferenceScreen) {}
                override suspend fun getAnimeDetails(anime: SAnime): SAnime = anime
                override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = emptyList()
                override suspend fun getVideoList(episode: SEpisode): List<Video> = emptyList()
            }
            val canonical = src.getSourcePreferences()
            assertEquals("1080p", canonical.getString("quality", ""))
            assertTrue(canonical.getBoolean("dub", false))
            assertEquals("1080p", app.getSharedPreferences("source_$id", 0).getString("quality", ""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun apkConverterRejectsZipSlipBackslashNullAndDrivePrefix() {
        val dir = Files.createTempDirectory("r26-apk-slip").toFile()
        try {
            val badEntries = listOf(
                "..\\evil.dex",
                "C:\\Windows\\evil.dex",
                "C:relative.dex",
                "/etc/passwd",
            )
            for (badName in badEntries) {
                val apk = File(dir, "bad_${badEntries.indexOf(badName)}.apk")
                ZipOutputStream(apk.outputStream()).use { zos ->
                    zos.putNextEntry(ZipEntry(badName))
                    zos.write("x".toByteArray())
                    zos.closeEntry()
                }
                val outJar = File(dir, "out.jar")
                val outMeta = File(dir, "out.meta.json")
                assertFailsWith<IllegalArgumentException>("Expected ZIP Slip rejection for $badName") {
                    ApkConverter.convert(apk, outJar, outMeta)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
