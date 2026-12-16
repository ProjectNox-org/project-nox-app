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
