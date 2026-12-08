package tachiyomi.domain.category.model

/**
 * Helpers for the category editor, which can show categories of one media type at a time.
 *
 * The persisted order is global (one `sort` across every media type). When the editor shows a
 * filtered subset, a drag inside that subset has to be translated back to a global index.
 */
object CategoryMediaFilter {

    /** Categories of [media], or every category when [media] is null (no filter). */
    fun filter(categories: List<Category>, media: Category.MediaType?): List<Category> {
        return if (media == null) categories else categories.filter { it.mediaType == media }
    }

    /**
     * Global index to pass to `ReorderCategory` so that [moved] lands at [targetIndex] within
     * [visibleBefore], the filtered list as it was before the drag.
     *
     * [all] must be the same list and order the repository uses for global ordering
     * (non-system categories sorted by `sort`).
     *
     * The moved category is placed right before the one that will follow it in the visible list,
     * or right after the last visible category when it is dropped at the end. Categories of other
     * media types keep their relative places.
     */
    fun globalIndexForMove(
        all: List<Category>,
        visibleBefore: List<Category>,
        moved: Category,
        targetIndex: Int,
    ): Int {
        val withoutMoved = all.filterNot { it.id == moved.id }
        val othersVisible = visibleBefore.filterNot { it.id == moved.id }

        return if (othersVisible.isEmpty()) {
            // Nothing else to order against: keep the category where it is globally.
            all.indexOfFirst { it.id == moved.id }
        } else if (targetIndex < othersVisible.size) {
            val anchorId = othersVisible[targetIndex].id
            withoutMoved.indexOfFirst { it.id == anchorId }
        } else {
            val lastId = othersVisible.lastOrNull()?.id
            if (lastId == null) {
                0
            } else {
                withoutMoved.indexOfFirst { it.id == lastId } + 1
            }
        }
    }
}
