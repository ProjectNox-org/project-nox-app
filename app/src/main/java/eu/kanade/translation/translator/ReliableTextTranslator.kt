package eu.kanade.translation.translator

import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.memory.TranslationMemory
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.CancellationException

class TranslationFallbackException(
    val primaryFailure: Throwable,
    val fallbackFailure: Throwable,
) : Exception(
    buildString {
        append(
            (primaryFailure as? TranslationProviderException)?.message
                ?: "O tradutor principal falhou.",
        )
        append(" O tradutor de reserva também falhou.")
    },
    fallbackFailure,
) {
    init {
        if (primaryFailure !== fallbackFailure) addSuppressed(primaryFailure)
    }
}

/**
 * Preserves valid block results while retrying or falling back only for the
 * unresolved subset of a translation request.
 */
class ReliableTextTranslator(
    private val delegate: TextTranslator,
    private val retryFactory: () -> TextTranslator,
    private val fallbackFactory: (() -> TextTranslator)? = null,
    private val refusalFallbackFactory: (() -> TextTranslator)? = null,
    private val deferGoogleRateLimitToAutoResume: Boolean = false,
) : TextTranslator {

    override val fromLang: TextRecognizerLanguage = delegate.fromLang
    override val toLang: TextTranslatorLanguage = delegate.toLang

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val allBlocks = pages.values.flatMap(PageTranslation::blocks)
        val onlyMangaTitleBlocks = allBlocks.all { block ->
            TranslationGlossary.exactTranslation(block.text, emptyList(), context.mangaTitle) != null
        }
        val glossaryEntries = if (onlyMangaTitleBlocks || context.mangaTitle.isBlank()) {
            emptyList()
        } else {
            runCatching { TranslationMemory.entries(context) }.getOrDefault(emptyList())
        }
        val providerPages = mutableMapOf<String, PageTranslation>()
        pages.forEach { (pageKey, page) ->
            val providerBlocks = mutableListOf<TranslationBlock>()
            page.blocks.forEach { block ->
                val exactTranslation = TranslationGlossary.exactTranslation(
                    sourceText = block.text,
                    entries = glossaryEntries,
                    mangaTitle = context.mangaTitle,
                )
                if (exactTranslation != null) {
                    block.translation = exactTranslation
                } else {
                    providerBlocks += block
                }
            }
            if (providerBlocks.isNotEmpty()) {
                providerPages[pageKey] = PageTranslation(
                    blocks = providerBlocks,
                    imgWidth = page.imgWidth,
                    imgHeight = page.imgHeight,
                )
            }
        }
        if (providerPages.isEmpty()) return

        var primaryFailure: Throwable? = try {
            delegate.translate(providerPages, context)
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            error
        }
        normalizeTranslations(providerPages)

        var failed = collectFailedBlocks(providerPages)
        if (failed.isEmpty()) return

        val providerFailure = primaryFailure as? TranslationProviderException
        if (deferGoogleRateLimitToAutoResume &&
            providerFailure?.provider == TranslationProviderId.GOOGLE &&
            providerFailure.category == TranslationFailureCategory.RATE_LIMIT
        ) {
            // Preserve OCR + cached translations and let ChapterTranslator schedule real auto-resume
            // instead of hiding a Google rate-limit behind a fallback translator or double-bursting.
            throw providerFailure
        }

        val isRefusal = TranslationRefusalDetector.isRefusalThrowable(primaryFailure) ||
            failed.any { (_, b) -> TranslationRefusalDetector.isRefusalText(b.translation) }
        // Never double-burst via retryFactory immediately after a provider rate limit or moderation refusal.
        val shouldRetryPrimary = !isRefusal && (
            primaryFailure == null ||
                (providerFailure?.retryable == true && providerFailure.category != TranslationFailureCategory.RATE_LIMIT)
            )
        if (shouldRetryPrimary) {
            clearFailedBlocks(failed, context)
            val retryPages = pagesFor(failed, providerPages)
            val retryFailure = translateWithFactory(retryFactory, retryPages, context.copy(onProgress = null))
            normalizeTranslations(retryPages)
            failed = collectFailedBlocks(providerPages)
            if (failed.isEmpty()) return
            if (primaryFailure == null && retryFailure != null) {
                primaryFailure = retryFailure
            }
        }

        var fallbackFinished = false
        val effectiveFallbackFactory = if (isRefusal) {
            fallbackFactory ?: refusalFallbackFactory
        } else {
            fallbackFactory
        }
        if (failed.isNotEmpty() && effectiveFallbackFactory != null) {
            val prevFailedCount = failed.size
            clearFailedBlocks(failed, context)
            val fallbackPages = pagesFor(failed, providerPages)
            val fallbackFailure = translateWithFactory(effectiveFallbackFactory, fallbackPages, context.copy(onProgress = null))
            normalizeTranslations(fallbackPages)
            failed = collectFailedBlocks(providerPages)
            if (failed.isEmpty()) return
            if (fallbackFailure != null && failed.size >= prevFailedCount) {
                throw TranslationFallbackException(
                    primaryFailure = primaryFailure ?: fallbackFailure,
                    fallbackFailure = fallbackFailure,
                )
            }
            fallbackFinished = true
        }

        if (primaryFailure != null && !fallbackFinished) {
            clearFailedBlocks(failed, context)
            throw primaryFailure
        }
        failed.forEach { (_, block) ->
            if (context.mangaTitle.isNotBlank()) {
                runCatching { TranslationCache.remove(context, fromLang, toLang, block.text) }
            }
            if (block.translation.isBlank()) {
                block.translation = ""
            }
        }
    }

    private suspend fun translateWithFactory(
        factory: () -> TextTranslator,
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ): Throwable? {
        var translator: TextTranslator? = null
        return try {
            translator = factory()
            translator.translate(pages, context)
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            error
        } finally {
            translator?.close()
        }
    }

    private fun normalizeTranslations(pages: Map<String, PageTranslation>) {
        pages.values.forEach { page ->
            page.blocks.forEach { block -> block.translation = normalizeTranslationText(block.translation) }
        }
    }

    private fun clearFailedBlocks(
        failed: List<Pair<String, TranslationBlock>>,
        context: ComicTranslationContext,
    ) {
        failed.forEach { (_, block) ->
            if (context.mangaTitle.isNotBlank()) {
                runCatching { TranslationCache.remove(context, fromLang, toLang, block.text) }
            }
            block.translation = ""
        }
    }

    private fun pagesFor(
        failed: List<Pair<String, TranslationBlock>>,
        originalPages: Map<String, PageTranslation>,
    ): MutableMap<String, PageTranslation> = mutableMapOf<String, PageTranslation>().apply {
        failed.groupBy({ it.first }, { it.second }).forEach { (pageKey, blocks) ->
            val originalPage = originalPages.getValue(pageKey)
            put(
                pageKey,
                PageTranslation(
                    blocks = blocks.toMutableList(),
                    imgWidth = originalPage.imgWidth,
                    imgHeight = originalPage.imgHeight,
                ),
            )
        }
    }

    private fun collectFailedBlocks(
        pages: Map<String, PageTranslation>,
    ): List<Pair<String, TranslationBlock>> = buildList {
        pages.forEach { (pageKey, page) ->
            page.blocks.forEach { block ->
                if (TranslationRefusalDetector.isRefusalText(block.translation) ||
                    TranslationQualityGuard.shouldRetry(block.text, block.translation, fromLang, toLang)
                ) {
                    add(pageKey to block)
                }
            }
        }
    }

    override fun close() {
        delegate.close()
    }
}
