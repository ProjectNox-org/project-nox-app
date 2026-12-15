package eu.kanade.translation.live

import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.TranslationEditOperations
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationMemory
import eu.kanade.translation.model.AddedManualTranslation
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationPageEditor
import eu.kanade.translation.model.applyCustomizationGeometry
import eu.kanade.translation.model.defaultCleanupRegion
import eu.kanade.translation.model.defaultLayoutRegion
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.translation.TranslationPreferences

internal object LiveTranslationEditorHelper {

    fun createEditor(
        scope: CoroutineScope,
        preferences: TranslationPreferences,
        mangaTitle: String,
        chapterName: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        page: ReaderPage,
        commitUpdate: suspend (PageTranslation) -> Unit,
    ): TranslationPageEditor {
        fun baseline(b: TranslationBlock) {
            if (b.originalOcrText == null) b.originalOcrText = b.text
            if (b.autoTranslation == null && b.translation.isNotBlank()) b.autoTranslation = b.translation
        }

        fun remember(source: String, target: String) {
            if (source.isBlank() || target.isBlank()) return
            val ctx = ComicTranslationContext(mangaTitle, chapterName)
            TranslationMemory.rememberCorrection(ctx, source, target)
            TranslationCache.put(ctx, fromLang, toLang, source, target, engineTier = "std")
            TranslationCache.put(ctx, fromLang, toLang, source, target, engineTier = "mega")
            TranslationCache.flush()
        }

        fun launchEdit(block: suspend () -> Unit) {
            scope.launch(Dispatchers.IO) { block() }
        }

        return TranslationPageEditor(
            saveTranslation = { idx, tr, cb ->
                launchEdit {
                    val res = runCatching {
                        val clean = tr.trim()
                        require(clean.isNotEmpty()) { "A tradução não pode ficar vazia." }
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        val blk = cur.blocks.getOrNull(idx) ?: error("Balão não encontrado.")
                        baseline(blk)
                        blk.translation = clean
                        blk.manuallyEdited = true
                        remember(blk.text, clean)
                        commitUpdate(cur)
                        clean
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            retranslate = { idx, cb ->
                launchEdit {
                    val res = runCatching {
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        val blk = cur.blocks.getOrNull(idx) ?: error("Balão não encontrado.")
                        baseline(blk)
                        val translated = TranslationEditOperations.translateSingleBlock(
                            preferences, fromLang, toLang, mangaTitle, chapterName, blk,
                        )
                        blk.translation = translated
                        blk.manuallyEdited = true
                        commitUpdate(cur)
                        translated
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            addManualTranslation = { pos, src, tr, cb ->
                launchEdit {
                    val res = runCatching {
                        val cleanSrc = src.trim()
                        val cleanTr = tr.trim()
                        require(cleanTr.isNotEmpty()) { "A tradução não pode ficar vazia." }
                        val cur = page.translation ?: PageTranslation(imgWidth = pos.pageWidth, imgHeight = pos.pageHeight)
                        if (cur.imgWidth <= 0f) cur.imgWidth = pos.pageWidth
                        if (cur.imgHeight <= 0f) cur.imgHeight = pos.pageHeight
                        val pw = cur.imgWidth.coerceAtLeast(1f)
                        val ph = cur.imgHeight.coerceAtLeast(1f)
                        val bw = (pw * 0.25f).coerceAtLeast(32f)
                        val bh = (ph * 0.08f).coerceAtLeast(24f)
                        val blk = TranslationBlock(
                            text = cleanSrc,
                            translation = cleanTr,
                            width = bw,
                            height = bh,
                            x = (pos.x * pw / pos.pageWidth.coerceAtLeast(1f) - bw / 2f).coerceIn(0f, (pw - bw).coerceAtLeast(0f)),
                            y = (pos.y * ph / pos.pageHeight.coerceAtLeast(1f) - bh / 2f).coerceIn(0f, (ph - bh).coerceAtLeast(0f)),
                            symHeight = (bh * 0.35f).coerceAtLeast(12f),
                            symWidth = (bh * 0.22f).coerceAtLeast(8f),
                            angle = 0f,
                            manuallyEdited = true,
                        ).apply {
                            cleanupRegion = defaultCleanupRegion(pw, ph)
                            layoutRegion = defaultLayoutRegion(pw, ph)
                            geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION
                        }
                        cur.blocks.add(blk)
                        cur.blocks.sortWith(compareBy<TranslationBlock> { it.y }.thenBy { it.x })
                        val idx = cur.blocks.indexOfFirst { it === blk }.coerceAtLeast(0)
                        remember(cleanSrc, cleanTr)
                        commitUpdate(cur)
                        AddedManualTranslation(idx, blk, pw, ph)
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            deleteTranslation = { idx, cb ->
                launchEdit {
                    val res = runCatching {
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        if (idx in cur.blocks.indices) {
                            val blk = cur.blocks[idx]
                            if (blk.text.isNotBlank()) {
                                baseline(blk)
                                blk.translation = ""
                                TranslationMemory.forgetCorrection(ComicTranslationContext(mangaTitle, chapterName), blk.text)
                            } else {
                                cur.blocks.removeAt(idx)
                            }
                            commitUpdate(cur)
                        }
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            updateBlockCustomization = { idx, tr, bg, fg, wS, hS, ox, oy, cb ->
                launchEdit {
                    val res = runCatching {
                        val clean = tr.trim()
                        require(clean.isNotEmpty()) { "A tradução não pode ficar vazia." }
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        val blk = cur.blocks.getOrNull(idx) ?: error("Balão não encontrado.")
                        baseline(blk)
                        if (bg != blk.backgroundColor) {
                            blk.aotPatchBase64 = null
                            blk.aotPatchRegion = null
                        }
                        blk.translation = clean
                        blk.backgroundColor = bg
                        blk.foregroundColor = fg
                        blk.applyCustomizationGeometry(wS, hS, ox, oy)
                        blk.manuallyEdited = true
                        remember(blk.text, clean)
                        commitUpdate(cur)
                        clean
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            retranslateWithOcr = { idx, ocr, cb ->
                launchEdit {
                    val res = runCatching {
                        val cleanOcr = ocr.trim()
                        require(cleanOcr.isNotEmpty()) { "O texto OCR não pode ficar vazio." }
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        val blk = cur.blocks.getOrNull(idx) ?: error("Balão não encontrado.")
                        baseline(blk)
                        val prevText = blk.text
                        val translated = TranslationEditOperations.translateSingleBlock(
                            preferences, fromLang, toLang, mangaTitle, chapterName, blk.copy(text = cleanOcr), prevText,
                        )
                        blk.text = cleanOcr
                        blk.translation = translated
                        blk.manuallyEdited = true
                        commitUpdate(cur)
                        translated
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            splitBlock = { idx, horizontal, cb ->
                launchEdit {
                    val res = runCatching {
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        val blk = cur.blocks.getOrNull(idx) ?: error("Balão não encontrado.")
                        val (first, second) = TranslationEditOperations.splitAndRetranslateBlock(
                            preferences, fromLang, toLang, mangaTitle, chapterName, blk, horizontal,
                        )
                        val pair = listOf(first, second)
                        cur.blocks.removeAt(idx)
                        cur.blocks.addAll(idx, pair)
                        commitUpdate(cur)
                        pair
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
            splitAndRetranslate = { idx, splitAfterSourceIndex, cb ->
                launchEdit {
                    val res = runCatching {
                        val cur = page.translation ?: error("Página sem tradução ativa.")
                        val blk = cur.blocks.getOrNull(idx) ?: error("Balão não encontrado.")
                        val pair = TranslationEditOperations.splitAndRetranslateAtSourceFragment(
                            preferences, fromLang, toLang, mangaTitle, chapterName, blk, splitAfterSourceIndex,
                        )
                        cur.blocks.removeAt(idx)
                        cur.blocks.addAll(idx, pair)
                        commitUpdate(cur)
                        pair
                    }
                    withContext(Dispatchers.Main.immediate) { cb(res) }
                }
            },
        )
    }
}
