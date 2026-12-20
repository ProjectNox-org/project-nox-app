package eu.kanade.tachiyomi.source

import android.content.Context
import android.text.TextUtils
import com.hippo.unifile.UniFile
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.File
import java.io.IOException
import java.nio.file.Path

class LocalSourceNovelDeleteTest {

    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    fun setUp() {
        mockkStatic(TextUtils::class)
        every { TextUtils.isEmpty(any()) } answers {
            val s = firstArg<CharSequence?>()
            s == null || s.isEmpty()
        }
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(TextUtils::class)
    }

    private fun buildSource(): Pair<File, LocalSource> {
        val mangaDir = tempDir.resolve("MyNovel").toFile().apply { mkdirs() }
        val mangaUrl = "${LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX}MyNovel"
        val context = mockk<Context>(relaxed = true)
        val fs = mockk<LocalSourceFileSystem>()
        every { fs.getMangaDirectory(mangaUrl) } returns UniFile.fromFile(mangaDir)
        val coverManager = mockk<LocalCoverManager>(relaxed = true)
        return mangaDir to LocalSource(context, fs, coverManager)
    }

    @Test
    fun `deletes txt html and folder novel chapters`() {
        val (mangaDir, localSource) = buildSource()
        val mangaUrl = "${LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX}MyNovel"
        val txt = File(mangaDir, "ch1.txt").apply { writeText("Hello") }
        val html = File(mangaDir, "ch2.html").apply { writeText("<p>Hello</p>") }
        val folder = File(mangaDir, "ch3").apply { mkdirs() }
        val nestedTxt = File(folder, "index.txt").apply { writeText("Nested") }

        localSource.deleteNovelChapter(mangaUrl, "$mangaUrl/ch1.txt")
        localSource.deleteNovelChapter(mangaUrl, "$mangaUrl/ch2.html")
        localSource.deleteNovelChapter(mangaUrl, "$mangaUrl/ch3/index.txt")

        assertFalse(txt.exists())
        assertFalse(html.exists())
        assertFalse(nestedTxt.exists())
        assertFalse(folder.exists())
    }

    @Test
    fun `refuses deleting individual epub chapter`() {
        val (mangaDir, localSource) = buildSource()
        val mangaUrl = "${LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX}MyNovel"
        val epub = File(mangaDir, "vol1.epub").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }
        var thrown = false
        try {
            localSource.deleteNovelChapter(mangaUrl, "$mangaUrl/vol1.epub${LocalSource.EPUB_CHAPTER_ANCHOR}0")
        } catch (e: IOException) {
            thrown = true
            assertTrue(e.message.orEmpty().contains("EPUB", ignoreCase = true))
        }
        assertTrue(thrown)
        assertTrue(epub.exists())
    }

    @Test
    fun `refuses deleting path outside work directory`() {
        val (_, localSource) = buildSource()
        val mangaUrl = "${LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX}MyNovel"
        var thrown = false
        try {
            localSource.deleteNovelChapter(mangaUrl, "${LocalSourceFileSystem.LOCAL_NOVEL_URL_PREFIX}OtherNovel/ch1.txt")
        } catch (e: IOException) {
            thrown = true
        }
        assertTrue(thrown)
    }
}
