package eu.kanade.translation.model

import eu.kanade.translation.detection.DbnetCleanupMask
import kotlinx.serialization.Serializable

@Serializable
data class PageTranslation(
    var blocks: MutableList<TranslationBlock> = mutableListOf(),
    var imgWidth: Float = 0f,
    var imgHeight: Float = 0f,
    /** Server-erased background patches (adapted from Cronos, Thierry); cleared once materialized into blocks. */
    var serverPatches: List<ServerPatch> = emptyList(),
    var imageSha256: String? = null,
    var pipelineVersion: Int = 1,
    var pipelineSignature: String? = null,
    var mangaId: Long = 0L,
    var pageIndex: Int = -1,
) {
    companion object {
        val EMPTY = PageTranslation()
    }
}

@Serializable
data class TranslationBlock(
    var text: String,
    var translation: String = "",
    var width: Float,
    var height: Float,
    var x: Float,
    var y: Float,
    var symHeight: Float,
    var symWidth: Float,
    val angle: Float,
    var cleanupRegion: TranslationRegion? = null,
    var layoutRegion: TranslationRegion? = null,
    var backgroundColor: Int? = null,
    var foregroundColor: Int? = null,
    var balloonDetected: Boolean = false,
    var geometryVersion: Int = 1,
    // Preserve the OCR footprints when several fragments become one paragraph.
    // Empty in older files and in blocks which have never been grouped.
    val sourceRegions: List<TranslationRegion> = emptyList(),
    // Keep the OCR text aligned with sourceRegions so grouping does not erase
    // the individual speech fragments needed by the editor.
    val sourceTexts: List<String> = emptyList(),
    // Safe erasers measured for those footprints before grouping/reanalysis.
    val sourceCleanupRegions: List<TranslationRegion> = emptyList(),
    var dbnetCleanupMask: DbnetCleanupMask? = null,
    var aotPatchBase64: String? = null,
    var aotPatchRegion: TranslationRegion? = null,
    var layoutCustomized: Boolean = false,
    var regionType: String = REGION_TYPE_DIALOGUE,
    var contourLeftFractions: List<Float> = emptyList(),
    var contourRightFractions: List<Float> = emptyList(),
    var overflowRequiresInspector: Boolean = false,
    var outlineColor: Int? = null,
    var eraseOnly: Boolean = false,
    var captionOnly: Boolean = false,
    var pageFontSymHeight: Float? = null,
    var serverBalloon: Int? = null,
    var serverPanel: Int? = null,
    var readingOrder: Int? = null,
    var fontStyle: String? = null,
    var gradientTopColor: Int? = null,
    var gradientBottomColor: Int? = null,
    var outlineWidthPx: Float? = null,
    var balloonCompartmentId: Int? = null,
    var linkedGroupId: Int? = null,
    var linkedGroupOrder: Int = 0,
    var originalOcrText: String? = null,
    var autoTranslation: String? = null,
    var manuallyEdited: Boolean = false,
    var needsManualReview: Boolean = false,
    // BubblePop masks are kept separate so OCR text lines can still be grouped by balloon.
    var bubblePopCleanupMask: DbnetCleanupMask? = null,
    // Instance bounds let OCR and translation grouping keep adjacent speech balloons apart.
    var balloonInstanceRegions: List<TranslationRegion> = emptyList(),
    // Stable within one page analysis scope. Unlike instance bounds, these keys
    // distinguish two connected lobes even when their bounding rectangles overlap.
    var balloonInstanceKeys: List<String> = emptyList(),
) {
    companion object {
        const val REGION_TYPE_DIALOGUE = "DIALOGUE"
        const val REGION_TYPE_CAPTION = "CAPTION"
        const val REGION_TYPE_SFX = "SFX"
        const val REGION_TYPE_SHOUT = "SHOUT"
        const val REGION_TYPE_THOUGHT = "THOUGHT"
        const val REGION_TYPE_LABEL = "LABEL"
        const val REGION_TYPE_SYSTEM = "SYSTEM"
    }
}

@Serializable
data class ServerPatch(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val png: String,
)

fun TranslationBlock.movedBy(dy: Float): TranslationBlock {
    fun TranslationRegion.moved() = copy(y = y + dy)
    return copy(
        y = y + dy,
        cleanupRegion = cleanupRegion?.moved(),
        layoutRegion = layoutRegion?.moved(),
        sourceRegions = sourceRegions.map { it.moved() },
        sourceCleanupRegions = sourceCleanupRegions.map { it.moved() },
        dbnetCleanupMask = null,
        bubblePopCleanupMask = null,
        aotPatchRegion = aotPatchRegion?.moved(),
        balloonInstanceRegions = balloonInstanceRegions.map { it.moved() },
    )
}

/**
 * A page-space rectangle stored alongside OCR data.
 *
 * [TranslationBlock.cleanupRegion] is intentionally separate from
 * [TranslationBlock.layoutRegion]: erasing should remain close to the original
 * glyphs, while translated text can use the larger free area of the balloon.
 */
@Serializable
data class TranslationRegion(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)
