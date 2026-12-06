package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test

/**
 * The sync merge is the last line of defence against progress loss between devices: tracker
 * progress must only grow, and two different categories created at the same position must both
 * survive with the mangas pointing at the right one.
 */
class SyncServiceMergeTest {

    private val service = object : SyncService(mockk<SyncPreferences>(relaxed = true)) {
        override suspend fun doSync(local: Backup): Backup? = null

        fun merge(local: Backup, remote: Backup): Backup = mergeSyncData(local, remote)
    }

    @Test
    fun `tracker progress is unioned and never rewinds`() {
        val local = backup(manga(tracking = listOf(track(lastChapterRead = 5f))))
        val remote = backup(manga(tracking = listOf(track(lastChapterRead = 12f))))

        val merged = service.merge(local, remote)

        merged.backupManga.single().tracking.single().lastChapterRead shouldBe 12f
    }

    @Test
    fun `categories at the same order with different names both survive`() {
        val local = Backup(
            backupManga = listOf(manga(categories = listOf(0L))),
            backupCategories = listOf(BackupCategory(name = "Local", order = 0)),
        )
        val remote = Backup(
            backupManga = listOf(manga(categories = listOf(0L), url = "remote")),
            backupCategories = listOf(BackupCategory(name = "Remote", order = 0)),
        )

        val merged = service.merge(local, remote)

        merged.backupCategories.map { it.name }.toSet() shouldBe setOf("Local", "Remote")
        // The remote entry must follow its category to the remapped order, not the local one.
        val remoteOrder = merged.backupCategories.first { it.name == "Remote" }.order
        merged.backupManga.first { it.url == "remote" }.categories shouldBe listOf(remoteOrder)
        merged.backupManga.first { it.url == "local" }.categories shouldBe listOf(0L)
    }

    @Test
    fun `chapter state is unioned keeping the furthest page`() {
        val local = backup(manga(chapters = listOf(chapter(page = 40L, read = true))))
        val remote = backup(manga(chapters = listOf(chapter(page = 5L, read = false))))

        val merged = service.merge(local, remote)
        val chapter = merged.backupManga.single().chapters.single()

        chapter.lastPageRead shouldBe 40L
        chapter.read shouldBe true
    }

    private fun backup(vararg mangas: BackupManga) = Backup(backupManga = mangas.toList())

    private fun manga(
        url: String = "local",
        categories: List<Long> = emptyList(),
        chapters: List<BackupChapter> = emptyList(),
        tracking: List<BackupTracking> = emptyList(),
    ) = BackupManga(source = 1L, url = url).apply {
        this.categories = categories
        this.chapters = chapters
        this.tracking = tracking
    }

    private fun chapter(page: Long, read: Boolean) = BackupChapter(url = "chapter", name = "1").apply {
        lastPageRead = page
        this.read = read
    }

    private fun track(lastChapterRead: Float) = BackupTracking(syncId = 1, libraryId = 0).apply {
        this.lastChapterRead = lastChapterRead
    }
}
