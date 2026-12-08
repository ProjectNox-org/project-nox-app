package tachiyomi.domain.category.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category.MediaType

class CategoryMediaFilterTest {

    private val manga1 = category(1, MediaType.MANGA)
    private val novel1 = category(2, MediaType.NOVEL)
    private val manga2 = category(3, MediaType.MANGA)
    private val anime1 = category(4, MediaType.ANIME)
    private val all = listOf(manga1, novel1, manga2, anime1)

    @Test
    fun `filter without media returns every category`() {
        CategoryMediaFilter.filter(all, null) shouldBe all
    }

    @Test
    fun `filter keeps only the requested media type and its global order`() {
        CategoryMediaFilter.filter(all, MediaType.MANGA) shouldBe listOf(manga1, manga2)
        CategoryMediaFilter.filter(all, MediaType.NOVEL) shouldBe listOf(novel1)
        CategoryMediaFilter.filter(all, MediaType.ANIME) shouldBe listOf(anime1)
    }

    @Test
    fun `dragging a manga up above another manga`() {
        // visible manga: [manga1, manga2]; drag manga2 to visible index 0
        val index = CategoryMediaFilter.globalIndexForMove(
            all = all,
            visibleBefore = listOf(manga1, manga2),
            moved = manga2,
            targetIndex = 0,
        )
        applyMove(all, manga2, index) shouldBe listOf(manga2, manga1, novel1, anime1)
    }

    @Test
    fun `dragging a manga down past the last manga`() {
        // visible manga: [manga1, manga2]; drag manga1 to visible index 1 (after manga2)
        val index = CategoryMediaFilter.globalIndexForMove(
            all = all,
            visibleBefore = listOf(manga1, manga2),
            moved = manga1,
            targetIndex = 1,
        )
        applyMove(all, manga1, index) shouldBe listOf(novel1, manga2, manga1, anime1)
    }

    @Test
    fun `dragging to the start of the visible list places before the first visible category`() {
        // visible manga: [manga1, manga2]; drag manga2 to visible index 0
        val index = CategoryMediaFilter.globalIndexForMove(
            all = all,
            visibleBefore = listOf(manga1, manga2),
            moved = manga2,
            targetIndex = 0,
        )
        val after = applyMove(all, manga2, index)
        CategoryMediaFilter.filter(after, MediaType.MANGA) shouldBe listOf(manga2, manga1)
    }

    @Test
    fun `dragging within the unfiltered list matches the plain global move`() {
        // visible == all: drag novel1 to index 3 (end)
        val index = CategoryMediaFilter.globalIndexForMove(
            all = all,
            visibleBefore = all,
            moved = novel1,
            targetIndex = 3,
        )
        applyMove(all, novel1, index) shouldBe listOf(manga1, manga2, anime1, novel1)
    }

    @Test
    fun `dropping a category back where it was keeps the visible order`() {
        // visible manga: [manga1, manga2]; manga1 stays at visible index 0
        val index = CategoryMediaFilter.globalIndexForMove(
            all = all,
            visibleBefore = listOf(manga1, manga2),
            moved = manga1,
            targetIndex = 0,
        )
        val after = applyMove(all, manga1, index)
        CategoryMediaFilter.filter(after, MediaType.MANGA) shouldBe listOf(manga1, manga2)
    }

    @Test
    fun `moving the only category of its type keeps the global order`() {
        val index = CategoryMediaFilter.globalIndexForMove(
            all = all,
            visibleBefore = listOf(anime1),
            moved = anime1,
            targetIndex = 0,
        )
        applyMove(all, anime1, index) shouldBe all
    }

    /** Mirrors `ReorderCategory.await`: remove the category, then insert it at [newIndex]. */
    private fun applyMove(list: List<Category>, moved: Category, newIndex: Int): List<Category> {
        val mutable = list.toMutableList()
        val current = mutable.indexOfFirst { it.id == moved.id }
        mutable.add(newIndex, mutable.removeAt(current))
        return mutable
    }

    private fun category(id: Long, media: MediaType) = Category(
        id = id,
        name = "c$id",
        order = id,
        flags = media.flag,
    )
}
