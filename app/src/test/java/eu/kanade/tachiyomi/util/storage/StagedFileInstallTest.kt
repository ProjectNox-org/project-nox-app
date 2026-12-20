// Ported from Yomotsu (https://github.com/kiritsuguxs/yomotsu) StagedFileInstallTest.kt (AGPL-3.0).
package eu.kanade.tachiyomi.util.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class StagedFileInstallTest {
    @Test
    fun `empty extension preserves installed copy`(@TempDir dir: File) {
        val target = File(dir, "source.ext").apply { writeText("previous") }
        assertThrows(IllegalArgumentException::class.java) { installStagedFile(target, byteArrayOf()) }
        assertEquals("previous", target.readText())
    }

    @Test
    fun `shorter replacement leaves no stale bytes or staging files`(@TempDir dir: File) {
        val target = File(dir, "source.js").apply { writeText("previous") }
        installStagedFile(target, "new".encodeToByteArray())
        assertEquals("new", target.readText())
        assertEquals(listOf("source.js"), dir.list()?.toList())
    }

    @Test
    fun `failed move cleans staging file`(@TempDir dir: File) {
        val target = File(dir, "occupied").apply { mkdir() }
        File(target, "keep").writeText("original")
        assertThrows(java.io.IOException::class.java) { installStagedFile(target, byteArrayOf(1)) }
        assertEquals("original", File(target, "keep").readText())
        assertEquals(listOf("occupied"), dir.list()?.toList())
    }

    @Test
    fun `invalid update leaves old script untouched`(@TempDir dir: File) {
        val script = File(dir, "source.js").apply { writeText("previous") }
        val meta = File(dir, "source.json")
        assertThrows(IllegalArgumentException::class.java) { installNovelFiles(script, meta, "<html>", "{}") }
        assertEquals("previous", script.readText())
    }

    @Test
    fun `metadata failure rolls back script`(@TempDir dir: File) {
        val script = File(dir, "source.js").apply { writeText("previous") }
        val meta = File(dir, "source.json").apply { mkdir() }
        assertThrows(java.io.IOException::class.java) { installNovelFiles(script, meta, "updated", "{}") }
        assertEquals("previous", script.readText())
    }
}
