package eu.kanade.translation.presentation

import android.content.Context
import android.util.AttributeSet
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.toFontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.isVisible
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.detection.DbnetCleanupMask
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.ResolvedBlockLayout
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationPageEditor
import eu.kanade.translation.model.TranslationRegion

class WebtoonTranslationsView : AbstractComposeView {

    private var translation by mutableStateOf(PageTranslation.EMPTY)
    private val font: TranslationFont
    private val fontFamily: FontFamily
    private val editor: TranslationPageEditor?
    private var refreshRevision by mutableStateOf(0)
    private var editingBlockIndexState by mutableStateOf<Int?>(null)
    var renderOverlay by mutableStateOf(true)
    var onPageBlocksMutated: (() -> Unit)? = null

    fun refreshContent(updated: PageTranslation? = null) {
        if (updated != null) {
            translation = updated
        }
        refreshRevision++
    }

    fun openBlockEditorAt(imageX: Float, imageY: Float): Boolean {
        if (editor == null || translation.blocks.isEmpty()) return false
        val layouts = TranslationLayoutCollisionResolver.computeNonOverlappingLayouts(
            translation.blocks,
            translation.imgWidth,
            translation.imgHeight,
        )
        fun TranslationRegion.containsPoint(px: Float, py: Float): Boolean =
            px in x..(x + width) && py in y..(y + height)

        val hitIndex = translation.blocks.indices.reversed().firstOrNull { index ->
            val block = translation.blocks[index]
            val layout = layouts.getOrNull(index)
                ?: block.layoutRegion
                ?: TranslationRegion(block.x, block.y, block.width, block.height)
            val source = TranslationRegion(block.x, block.y, block.width, block.height)
            layout.containsPoint(imageX, imageY) ||
                source.containsPoint(imageX, imageY) ||
                block.sourceRegions.any { it.containsPoint(imageX, imageY) }
        } ?: return false
        editingBlockIndexState = hitIndex
        return true
    }

    constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) : super(
        context,
        attrs,
        defStyleAttr,
    ) {
        translation = PageTranslation.EMPTY
        font = TranslationFont.DEFAULT
        editor = null
        fontFamily = Font(resId = font.res, weight = FontWeight.Bold).toFontFamily()
    }

    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
        translation: PageTranslation,
        font: TranslationFont? = null,
        editor: TranslationPageEditor? = null,
    ) : super(context, attrs, defStyleAttr) {
        this.translation = translation
        this.font = font ?: TranslationFont.DEFAULT
        this.editor = editor
        fontFamily = Font(resId = this.font.res, weight = FontWeight.Bold).toFontFamily()
    }

    @Composable
    override fun Content() {
        var size by remember { mutableStateOf(IntSize.Zero) }
        var contentRevision by remember { mutableStateOf(0) }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            val pageW = translation.imgWidth.takeIf { it > 0f } ?: 1f
            val pageH = translation.imgHeight.takeIf { it > 0f } ?: 1f
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged {
                        size = it
                        if (size == IntSize.Zero) hide() else show()
                    },
                contentAlignment = Alignment.TopStart,
            ) {
                if (size == IntSize.Zero || translation.imgWidth <= 0f) return@Box
                val visibleRevision = contentRevision + refreshRevision
                if (renderOverlay) {
                    // Render in canonical (1f) image pixel coordinates and apply viewport scaling strictly on GPU
                    // so resizing reader width/padding or pinching never re-runs Compose layout, masks, or shaper.
                    Box(
                        modifier = Modifier
                            .wrapContentSize(Alignment.TopStart, unbounded = true)
                            .requiredSize(pageW.pxToDp(), pageH.pxToDp())
                            .graphicsLayer {
                                val s = size.width / pageW
                                scaleX = s
                                scaleY = s
                                transformOrigin = TransformOrigin(0f, 0f)
                            },
                    ) {
                        key(visibleRevision) {
                            val resolvedLayouts = remember(visibleRevision, translation.blocks, translation.blocks.size) {
                                TranslationLayoutCollisionResolver.resolveLayoutsAndContours(
                                    translation.blocks,
                                    translation.imgWidth,
                                    translation.imgHeight,
                                )
                            }
                            TextBlockBackground(1f, resolvedLayouts)
                            TextBlockContent(
                                scaleFactor = 1f,
                                contentRevision = visibleRevision,
                                resolvedLayouts = resolvedLayouts,
                                onEdit = editor?.let {
                                    { index -> editingBlockIndexState = index }
                                },
                            )
                        }
                    }
                }
            }
        }
        val blockIndex = editingBlockIndexState
        if (blockIndex != null) {
            val block = translation.blocks.getOrNull(blockIndex)
            val activeEditor = editor
            if (block != null && activeEditor != null) {
                TranslationBlockEditorDialog(
                    blockIndex = blockIndex,
                    block = block,
                    editor = activeEditor,
                    onTranslationChanged = { translatedText ->
                        block.translation = translatedText
                        contentRevision++
                        onPageBlocksMutated?.invoke()
                        activeEditor.onPageUpdated?.invoke()
                    },
                    onBlockDeleted = {
                        val current = translation.blocks.getOrNull(blockIndex)
                        if (current === block) {
                            if (current.text.isNotBlank()) {
                                current.translation = ""
                            } else {
                                translation.blocks.removeAt(blockIndex)
                            }
                        }
                        contentRevision++
                        editingBlockIndexState = null
                        onPageBlocksMutated?.invoke()
                        activeEditor.onPageUpdated?.invoke()
                    },
                    onBlocksSplit = { splitBlocks ->
                        if (blockIndex in translation.blocks.indices && translation.blocks[blockIndex] === block) {
                            translation.blocks.removeAt(blockIndex)
                            translation.blocks.addAll(blockIndex, splitBlocks)
                        }
                        contentRevision++
                        editingBlockIndexState = null
                        onPageBlocksMutated?.invoke()
                        activeEditor.onPageUpdated?.invoke()
                    },
                    onDismissRequest = { editingBlockIndexState = null },
                )
            }
        }
    }

    @Composable
    private fun TextBlockBackground(
        scaleFactor: Float,
        resolvedLayouts: List<ResolvedBlockLayout>,
    ) {
        val experimentalMaskPageValid = DbnetCleanupMask.areValidForPage(
            translation.blocks.asSequence().mapNotNull { it.dbnetCleanupMask },
            translation.imgWidth,
            translation.imgHeight,
        )
        translation.blocks.forEachIndexed { index, block ->
            if (block.translation.isBlank()) return@forEachIndexed
            TranslationCleanupBlock(
                block = block,
                scaleFactor = scaleFactor,
                pageWidth = translation.imgWidth,
                pageHeight = translation.imgHeight,
                experimentalMaskPageValid = experimentalMaskPageValid,
                fontFamily = fontFamily,
                layoutOverride = resolvedLayouts.getOrNull(index),
            )
        }
    }

    @Composable
    private fun TextBlockContent(
        scaleFactor: Float,
        contentRevision: Int,
        resolvedLayouts: List<ResolvedBlockLayout>,
        onEdit: ((Int) -> Unit)?,
    ) {
        key(contentRevision) {
            translation.blocks.forEachIndexed { index, block ->
                val resolved = resolvedLayouts.getOrNull(index)
                SmartTranslationBlock(
                    block = block,
                    scaleFactor = scaleFactor,
                    pageWidth = translation.imgWidth,
                    pageHeight = translation.imgHeight,
                    fontFamily = fontFamily,
                    layoutRegionOverride = resolved?.region,
                    contourLeftOverride = resolved?.contourLeftFractions,
                    contourRightOverride = resolved?.contourRightFractions,
                    onLongClick = onEdit?.let { { it(index) } },
                )
            }
        }
    }

    fun show() {
        isVisible = true
    }
    fun hide() {
        isVisible = false
    }
}
