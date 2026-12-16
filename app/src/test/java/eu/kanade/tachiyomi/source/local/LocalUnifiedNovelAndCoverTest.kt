package eu.kanade.tachiyomi.source.local

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.File

class LocalUnifiedNovelAndCoverTest {

    @Test
    fun `unified local source exposes zero-chapter localnovel folders and chapter subfolders cleanly`() = runBlocking {
        val localDir = mockDir("local")
        val novelRoot = mockDir("localnovel")
        val emptyWork = mockDir("ZeroChapterWork")
        val hiddenWork = mockDir(".hidden")
        val chapterWork = mockDir("Example Novel")
        val ch1Dir = mockDir("Chapter 1")
        val ch1File = mockTextFile("chapter.txt", "Hello Novel Chapter 1")
        every { ch1Dir.listFiles() } returns arrayOf(ch1File)
        every { ch1Dir.findFile("chapter.txt") } returns ch1File
        every { chapterWork.listFiles() } returns arrayOf(ch1Dir)
        every { chapterWork.findFile("Chapter 1") } returns ch1Dir
        every { novelRoot.listFiles() } returns arrayOf(emptyWork, hiddenWork, chapterWork)
        every { novelRoot.findFile("ZeroChapterWork") } returns emptyWork
        every { novelRoot.findFile("Example Novel") } returns chapterWork

        val storageManager = mockk<StorageManager> {
            every { getLocalSourceDirectory() } returns localDir
            every { getLocalNovelSourceDirectory() } returns novelRoot
        }
        val fs = LocalSourceFileSystem(storageManager)
        val ctx = mockk<Context>(relaxed = true) {
            every { cacheDir } returns File(System.getProperty("java.io.tmpdir"))
        }
        val source = LocalSource(ctx, fs, LocalCoverManager(ctx, fs))

        val popular = source.getPopularManga(1).mangas
        assertEquals(listOf("Example Novel", "ZeroChapterWork"), popular.map { it.title }.sorted())
        assertTrue(popular.none { it.title.startsWith(".") })

        val exampleManga = popular.first { it.title == "Example Novel" }
        val update = source.getMangaUpdate(exampleManga, emptyList(), fetchDetails = true, fetchChapters = true)
        assertEquals(1, update.chapters.size)
        val chap = update.chapters.single()
        assertTrue(LocalSource.isLocalTextChapter(chap.url))
        assertEquals("Hello Novel Chapter 1", source.readLocalTextChapter(chap))

        val emptyManga = popular.first { it.title == "ZeroChapterWork" }
        assertEquals(0, source.getMangaUpdate(emptyManga, emptyList(), fetchDetails = true, fetchChapters = true).chapters.size)
    }

    @Test
    fun `standalone epub and text files in localnovel are exposed and preserve prefix plus novel covers work`() = runBlocking {
        val cacheDirTmp = java.nio.file.Files.createTempDirectory("localnovel-epub-cache-").toFile()
        try {
            val epubFile = mockBinaryFile(
                "SoloBook.epub",
                buildMinimalEpubBytes("Solo Test Novel", "Prologue Chapter"),
            )
            val txtFile = mockTextFile("QuickNote.txt", "Single file note text")
            val localDir = mockDir("local")
            val novelRoot = mockDir("localnovel").also {
                every { it.listFiles() } returns arrayOf(epubFile, txtFile)
                every { it.findFile("SoloBook.epub") } returns epubFile
                every { it.findFile("QuickNote.txt") } returns txtFile
                every { it.findFile(".covers") } returns null
                every { it.createDirectory(".covers") } returns null
            }
            val storageManager = mockk<StorageManager> {
                every { getLocalSourceDirectory() } returns localDir
                every { getLocalNovelSourceDirectory() } returns novelRoot
            }
            val fs = LocalSourceFileSystem(storageManager)
            val ctx = mockk<Context>(relaxed = true) {
                every { cacheDir } returns cacheDirTmp
            }
            val coverMgr = LocalCoverManager(ctx, fs)
            val source = LocalSource(ctx, fs, coverMgr)

            val entries = fs.getLocalNovelEntries().map { it.first }.sorted()
            assertEquals(listOf(".localnovel/QuickNote.txt", ".localnovel/SoloBook.epub"), entries)

            val epubManga = source.getPopularManga(1).mangas.first { it.url == ".localnovel/SoloBook.epub" }
            val update = source.getMangaUpdate(epubManga, emptyList(), fetchDetails = true, fetchChapters = true)
            assertTrue(update.chapters.isNotEmpty())
            assertTrue(update.chapters.first().url.startsWith(".localnovel/SoloBook.epub"))

            // Missing/unwritable cover dir or invalid cover bytes must throw IOException rather than failing silently
            var threw = false
            try {
                coverMgr.update(epubManga, "not-an-image".byteInputStream())
            } catch (_: java.io.IOException) {
                threw = true
            }
            assertTrue(threw, "Invalid cover bytes must throw IOException")
        } finally {
            cacheDirTmp.deleteRecursively()
        }
    }

    private fun buildMinimalEpubBytes(title: String, chapterText: String): ByteArray {
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
            zos.write(
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
                    .toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("OEBPS/content.opf"))
            zos.write(
                """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>"""
                    .toByteArray(),
            )
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("OEBPS/ch1.xhtml"))
            zos.write(
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter 1</title></head><body><h1>Chapter 1</h1><p>$chapterText</p></body></html>"""
                    .toByteArray(),
            )
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    @Test
    fun `source toString never exposes class name`() {
        val storageManager = mockk<StorageManager>(relaxed = true)
        val fs = LocalSourceFileSystem(storageManager)
        val ctx = mockk<Context>(relaxed = true)
        val source = LocalSource(ctx, fs, LocalCoverManager(ctx, fs))
        assertEquals(source.name, source.toString())
    }

    private fun mockDir(name: String): UniFile = mockk(relaxed = true) {
        every { this@mockk.name } returns name
        every { isDirectory } returns true
        every { isFile } returns false
        every { lastModified() } returns 100L
        every { listFiles() } returns emptyArray()
        every { findFile(any()) } returns null
    }

    private fun mockBinaryFile(name: String, content: ByteArray): UniFile {
        val u = mockk<Uri> { every { this@mockk.toString() } returns "file:///$name" }
        return mockk(relaxed = true) {
            every { this@mockk.name } returns name
            every { isDirectory } returns false
            every { isFile } returns true
            every { lastModified() } returns 100L
            every { uri } returns u
            every { openInputStream() } answers { content.inputStream() }
        }
    }

    private fun mockTextFile(name: String, content: String): UniFile {
        val u = mockk<Uri> { every { this@mockk.toString() } returns "file:///$name" }
        return mockk(relaxed = true) {
            every { this@mockk.name } returns name
            every { isDirectory } returns false
            every { isFile } returns true
            every { lastModified() } returns 100L
            every { uri } returns u
            every { openInputStream() } answers { content.byteInputStream() }
        }
    }
}
