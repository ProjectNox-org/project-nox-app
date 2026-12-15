package eu.kanade.translation.model

import java.io.InputStream

/**
 * Reader-only actions for one persisted translated page.
 *
 * Both operations report the text that was actually stored so the overlay can
 * update only after the chapter JSON has been written successfully.
 */
class TranslationPageEditor(
    val saveTranslation: (blockIndex: Int, translation: String, onResult: (Result<String>) -> Unit) -> Unit,
    val retranslate: (blockIndex: Int, onResult: (Result<String>) -> Unit) -> Unit,
    val addManualTranslation: (
        position: ManualTranslationPosition,
        sourceText: String,
        translation: String,
        onResult: (Result<AddedManualTranslation>) -> Unit,
    ) -> Unit,
    val deleteTranslation: (
        blockIndex: Int,
        onResult: (Result<Unit>) -> Unit,
    ) -> Unit = { _, onResult -> onResult(Result.success(Unit)) },
    val updateBlockCustomization: (
        blockIndex: Int,
        translation: String,
        backgroundColor: Int?,
        foregroundColor: Int?,
        widthScale: Float,
        heightScale: Float,
        offsetX: Float,
        offsetY: Float,
        onResult: (Result<String>) -> Unit,
    ) -> Unit = { _, translation, _, _, _, _, _, _, onResult -> onResult(Result.success(translation)) },
    val retranslateWithOcr: (
        blockIndex: Int,
        ocrText: String,
        onResult: (Result<String>) -> Unit,
    ) -> Unit = { idx, _, cb -> retranslate(idx, cb) },
    val splitBlock: (
        blockIndex: Int,
        horizontal: Boolean,
        onResult: (Result<List<TranslationBlock>>) -> Unit,
    ) -> Unit = { _, _, cb -> cb(Result.failure(UnsupportedOperationException("Divisão de balão indisponível."))) },
    val splitAndRetranslate: (
        blockIndex: Int,
        splitAfterSourceIndex: Int,
        onResult: (Result<List<TranslationBlock>>) -> Unit,
    ) -> Unit = { _, _, cb -> cb(Result.failure(UnsupportedOperationException("Divisão por fragmento indisponível."))) },
    val rerenderPage: (
        suspend (
            pageIndex: Int,
            pageTranslation: PageTranslation,
            openSourceStream: () -> InputStream,
        ) -> (() -> InputStream)?
    )? = null,
    val onPageUpdated: (() -> Unit)? = null,
)

/**
 * Position of a long press in source-image coordinates.
 *
 * The page dimensions travel with the point because pages that ML Kit did not
 * recognize are intentionally absent from older translation files.
 */
data class ManualTranslationPosition(
    val x: Float,
    val y: Float,
    val pageWidth: Float,
    val pageHeight: Float,
)

/** Result stored by [TranslationPageEditor.addManualTranslation]. */
data class AddedManualTranslation(
    val blockIndex: Int,
    val block: TranslationBlock,
    val pageWidth: Float,
    val pageHeight: Float,
)
