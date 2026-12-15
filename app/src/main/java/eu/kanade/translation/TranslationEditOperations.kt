package eu.kanade.translation

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.translation.data.TranslatedChapterManifest
import eu.kanade.translation.data.TranslatedChapterStore
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationMemory
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockSplitHelper
import eu.kanade.translation.model.splitAtSourceFragment
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.translation.TranslationPreferences
import java.io.InputStream

/**
 * Shared single-block retranslation, balloon-splitting, and single-page WebP re-render helpers
 * reused by both Flow A (LiveReaderTranslator) and Flow B (TranslationManager).
 */
internal object TranslationEditOperations {

    suspend fun translateSingleBlock(
        preferences: TranslationPreferences,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        mangaTitle: String,
        chapterName: String,
        sourceBlock: TranslationBlock,
        previousSourceText: String? = null,
    ): String {
        val comicContext = ComicTranslationContext(mangaTitle, chapterName)
        TranslationMemory.forgetCorrection(comicContext, sourceBlock.text)
        TranslationCache.remove(comicContext, fromLang, toLang, sourceBlock.text)
        if (!previousSourceText.isNullOrBlank() && previousSourceText != sourceBlock.text) {
            TranslationMemory.forgetCorrection(comicContext, previousSourceText)
            TranslationCache.remove(comicContext, fromLang, toLang, previousSourceText)
        }

        val tempBlock = sourceBlock.copy(translation = "")
        val singlePage = PageTranslation(blocks = mutableListOf(tempBlock))
        val pages = mutableMapOf("_edit_" to singlePage)
        val translator = TextTranslators.fromPref(preferences.translationEngine())
            .build(preferences, fromLang, toLang)
        try {
            translator.translate(pages, comicContext)
        } finally {
            translator.close()
        }
        val translatedText = singlePage.blocks.firstOrNull()?.translation?.trim().orEmpty()
        check(translatedText.isNotEmpty()) { "O tradutor não retornou texto para este balão." }
        return translatedText
    }

    suspend fun splitAndRetranslateBlock(
        preferences: TranslationPreferences,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        mangaTitle: String,
        chapterName: String,
        block: TranslationBlock,
        horizontal: Boolean,
    ): Pair<TranslationBlock, TranslationBlock> {
        val (first, second) = TranslationBlockSplitHelper.splitBlockGeometrically(block, horizontal)
        val comicContext = ComicTranslationContext(mangaTitle, chapterName)
        TranslationMemory.forgetCorrection(comicContext, block.text)
        TranslationCache.remove(comicContext, fromLang, toLang, block.text)

        val candidates = listOf(first, second).filter { it.text.isNotBlank() }
        if (candidates.isNotEmpty()) {
            val fresh = candidates.map { it.copy(translation = "") }.toMutableList()
            val pageMap = mutableMapOf("_split_" to PageTranslation(blocks = fresh))
            runCatching {
                val translator = TextTranslators.fromPref(preferences.translationEngine())
                    .build(preferences, fromLang, toLang)
                try {
                    translator.translate(pageMap, comicContext)
                } finally {
                    translator.close()
                }
            }
            fresh.forEachIndexed { idx, translated ->
                if (translated.translation.isNotBlank()) {
                    candidates[idx].translation = translated.translation.trim()
                }
            }
        }
        return first to second
    }

    suspend fun splitAndRetranslateAtSourceFragment(
        preferences: TranslationPreferences,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        mangaTitle: String,
        chapterName: String,
        block: TranslationBlock,
        splitAfterSourceIndex: Int,
    ): List<TranslationBlock> {
        val separatedBlocks = block.splitAtSourceFragment(splitAfterSourceIndex)
            ?: error("Não foi possível dividir este balão com os dados de OCR disponíveis.")
        val comicContext = ComicTranslationContext(mangaTitle, chapterName)
        TranslationMemory.forgetCorrection(comicContext, block.text)
        TranslationCache.remove(comicContext, fromLang, toLang, block.text)
        separatedBlocks.forEach { part ->
            TranslationMemory.forgetCorrection(comicContext, part.text)
            TranslationCache.remove(comicContext, fromLang, toLang, part.text)
        }
        val separatedPage = PageTranslation(blocks = separatedBlocks.toMutableList())
        val pages = mutableMapOf("_split_" to separatedPage)
        runCatching {
            val translator = TextTranslators.fromPref(preferences.translationEngine())
                .build(preferences, fromLang, toLang)
            try {
                translator.translate(pages, comicContext)
            } finally {
                translator.close()
            }
        }
        val translatedBlocks = separatedPage.blocks
        if (block.translation.isNotBlank() && translatedBlocks.size == 2 && translatedBlocks.any { it.translation.isBlank() }) {
            val (headTr, tailTr) = TranslationBlockSplitHelper.splitTextAtMidpoint(block.translation)
            if (translatedBlocks[0].translation.isBlank()) translatedBlocks[0].translation = headTr
            if (translatedBlocks[1].translation.isBlank()) translatedBlocks[1].translation = tailTr
        }
        return translatedBlocks
    }

    suspend fun rerenderChapterPage(
        context: Context,
        preferences: TranslationPreferences,
        renderedStore: TranslatedChapterStore,
        chapterDir: UniFile,
        fromLangCode: String,
        toLangCode: String,
        pageKey: String,
        pageIndex: Int,
        pageTranslation: PageTranslation,
        openSourceStream: () -> InputStream,
    ): (() -> InputStream)? {
        val options = TranslatedPageRenderer.RenderOptions(
            font = TranslationFont.fromPreferenceValue(preferences.translationFont().get()),
            fontPerBalloonType = runCatching { preferences.fontPerBalloonType().get() }.getOrDefault(true),
            contourFitting = runCatching { preferences.balloonContourFitting().get() }.getOrDefault(true),
            blendLettering = runCatching { preferences.blendLetteringIntoArt().get() }.getOrDefault(false),
        )
        val renderResult = withContext(Dispatchers.Default) {
            TranslatedPageRenderer.renderPage(
                context = context,
                openSourceStream = openSourceStream,
                page = pageTranslation,
                options = options,
            )
        } ?: return null

        return try {
            val entry = renderedStore.commitRenderedBitmap(
                chapterDir = chapterDir,
                pageKey = pageKey,
                pageIndex = pageIndex,
                bitmap = renderResult.bitmap,
                blocksTotal = renderResult.blocksTotal,
                blocksRendered = renderResult.blocksRendered,
            )
            val existing = renderedStore.readManifest(chapterDir)
            val nextPages = (existing?.pages.orEmpty()).toMutableMap()
            nextPages[pageKey] = entry
            val manifest = (existing ?: TranslatedChapterManifest(
                sourceLanguage = fromLangCode,
                targetLanguage = toLangCode,
            )).copy(
                pages = nextPages,
                updatedAtMs = System.currentTimeMillis(),
            )
            renderedStore.writeManifest(chapterDir, manifest)
            val file = entry.renderedFileName?.let { chapterDir.findFile(it) } ?: return null
            renderedStore.openRenderedStream(file)
        } finally {
            renderResult.bitmap.recycle()
        }
    }
}
