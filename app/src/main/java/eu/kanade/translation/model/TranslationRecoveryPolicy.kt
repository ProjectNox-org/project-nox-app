package eu.kanade.translation.model

import kotlin.math.abs

/** Final automatic-translation gate; rejected blocks remain manual candidates. */
internal object TranslationRecoveryPolicy {

    private val watermarkRegex = Regex(
        pattern = """(?i)\b(rtmth|nexcomic|thunderscans?|hunderscans?|demonicscans?|lagoonscans?|scanlations?|martialscans|redicestudio|(?:realm|flame|asura|void|reaper|luminous|leviatans?|reset|drake|immortal|colored|thunder|demonic|lagoon)\s*[-_]?\s*(?:scans?|manga)|discord(?:\.gg)?/[a-z0-9_]+|www\.\S+\.(?:com|net|org|io|me|gg)|https?://\S+)\b""",
    )

    private val roleTagCreditRegex = Regex(
        pattern = """(?iu)^\s*(?:tl|rd|ts|pr|cl|qc|ed)\s*(?:[|:·]\s*\S.*|\b\S{2,16})$""",
    )

    private val mixedGibberishNoiseRegex = Regex(
        pattern = """^(?=.*\d)(?=.*\p{L})[\p{L}\p{N}_./()-]{4,18}$""",
    )

    private val urlPattern = Regex(
        """(?i)\b(https?://|www\.|discord\.gg/|[a-z0-9_-]+\.(com|net|org|xyz|io|to|me|gg|tv|site|online|top))\b""",
    )

    private val creditRoleLineRegex = Regex(
        pattern = """(?iu)^\s*(?:story(?:\s+by)?|story\s*(?:&|and)\s*art|art(?:ist)?(?:\s+by)?|illustration(?:s)?|illustrator|written\s+by|drawn\s+by|script|author|writer|artist|original\s+story|character\s+design|tradu[çc][aã]o|tradutor(?:a)?|revis[aã]o|revisor(?:a)?|diagrama[çc][aã]o|editor(?:a)?|edi[çc][aã]o|limpeza|typesetting|typesetter|redraw(?:er)?|cleaner|proofreader|qc|raws?|원작|글|그림|작가|각색|번역|식자|역자|原作|作画|漫画|著者|翻訳|編集)\s*[:：]\s*.+$""",
    )
    private val koreanCreditLineRegex = Regex(
        pattern = """(?iu)^\s*(?:글|그림)\s+[\p{L}\p{N}·._/-]{2,}\s*$""",
    )

    private val scanlatorKeywords = listOf(
        "translated by",
        "translated and edited",
        "proofreader",
        "typesetter",
        "cleaner & typesetter",
        "cleaner and typesetter",
        "cleaner / typesetter",
        "raw provider",
        "scanlation",
        "scanlations",
        "read first on",
        "read first at",
        "join our discord",
        "join discord",
        "credits:-",
        "credits :",
        "discord.gg/",
        "discord server",
        "to be continued",
        "end of chapter",
        "next chapter",
        "all rights reserved",
        "do not repost",
        "support the author",
        "support the creator",
        "author's note",
        "authors note",
        "credits da equipe",
        "créditos da equipe",
        "quality checker",
        "quality control",
        "verificador de qualidade",
        "read this chapter at",
        "read at ",
        "reader that does not support",
        "reader thatdoes not support",
        "for faster updates",
        "read on ",
        "support & join",
        "support& join",
        "cleaner/redrawer",
        "please support the mangaka",
        "d&c webtoon",
        "thunderscans",
        "demonicscans",
        "lagoonscans",
    )

    fun isWatermarkOrCredit(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.equals("rtmth", ignoreCase = true) || trimmed.contains("rtmth", ignoreCase = true)) return true
        if (watermarkRegex.containsMatchIn(trimmed) || urlPattern.containsMatchIn(trimmed)) return true
        val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isNotEmpty() && lines.all { creditRoleLineRegex.matches(it) || koreanCreditLineRegex.matches(it) || roleTagCreditRegex.matches(it) }) return true
        if (lines.size == 1 && lines.single().lowercase() in setOf("credits", "créditos", "creditos")) return true
        val lower = trimmed.lowercase()
        if (scanlatorKeywords.any { lower.contains(it) }) return true
        return false
    }

    fun isTranslatable(block: TranslationBlock): Boolean {
        if (isWatermarkOrCredit(block.text)) return false
        val layout = block.layoutRegion ?: block.defaultLayoutRegion()
        val widthToHeight = layout.width / layout.height.coerceAtLeast(1f)
        val sourceWidthToHeight = block.width / block.height.coerceAtLeast(1f)
        val effectiveWidthToHeight = if (block.balloonDetected) maxOf(widthToHeight, sourceWidthToHeight) else widthToHeight
        val compact = block.text.filterNot(Char::isWhitespace)
        val letters = compact.count(Char::isLetter)
        val digits = compact.count(Char::isDigit)
        val words = block.text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }

        if (words.isEmpty() || words.all(::isNoiseWord) ||
            (compact.length >= 3 && compact.toSet().size == 1 && compact.first() in '\u4E00'..'\u9FFF')
        ) {
            return false
        }

        val hasSpeechPunct = block.text.any { it in ".?!\"'…!”" }
        val hasLatin = compact.any { it in 'a'..'z' || it in 'A'..'Z' }
        val hasKana = compact.any { it in '\u3040'..'\u30FF' }
        // Mixed Latin + Kana fragments (e.g. "vidv. いAん") are screentone/crowd OCR hallucinations.
        if (hasLatin && hasKana && !block.text.any { it in "?!\"" } && compact.length <= 24) return false
        // Strongly tilted small unpunctuated patches (jersey/crowd/stadium signage) are art noise,
        // even when a light jersey stripe triggered perimeter balloon heuristics.
        if (abs(block.angle) >= 10f && !hasSpeechPunct && words.size <= 3 &&
            maxOf(block.width, block.height) < 105f && minOf(block.width, block.height) < 82f
        ) {
            return false
        }

        // Suppress isolated art/screentone OCR noise outside confirmed balloons (page numbers, alnum codes, angled hatching glyphs),
        // while preserving readable loose/floating dialogue, shouts, narration, and captions over artwork.
        if (!block.balloonDetected) {
            if (compact.all(Char::isDigit)) return false
            val isSingleToken = !block.text.trim().any(Char::isWhitespace)
            val isReadableNumberUnit = Regex("(?i)^\\d{1,5}(?:st|nd|rd|th|km|kg|cm|mg|ml|mm|px|hp|mp|xp|lv|fps|k|m|x|s)$").matches(compact)
            if (digits >= 2 && letters >= 1 && isSingleToken && !isReadableNumberUnit && mixedGibberishNoiseRegex.matches(compact)) return false
            if (digits > letters && compact.length <= 10) return false
            if (abs(block.angle) >= 26f && letters <= 2 && !hasSpeechPunct) return false
            val isUnitWord = words.singleOrNull() in setOf(
                "km", "kg", "cm", "mm", "mg", "ml", "hr", "lb", "ft", "hp", "mp", "xp", "lv", "am", "pm", "no", "ok", "go",
            )
            val hasStrongSpeechPunct = block.text.any { it in "?!\"'" }
            if (digits >= 1 && words.size == 1 && letters <= 2 && !hasStrongSpeechPunct && !isUnitWord && block.backgroundColor == null) return false
            if (words.size == 1 && compact.length <= 3 && !hasSpeechPunct && digits > 0) return false
        }

        val isSoloFirstPersonEllipsisOrExclaim = letters == 1 &&
            digits == 0 &&
            compact.firstOrNull()?.let { it == 'I' || it == 'i' } == true &&
            compact.none { it.isLetter() && it !in "Ii" } &&
            (hasSpeechPunct || compact.contains("..."))
        if (isSidewaysLine(block, layout)) return true
        if (effectiveWidthToHeight >= 0.38f) {
            if (block.balloonDetected) {
                return letters >= 2 || isSoloFirstPersonEllipsisOrExclaim
            }
            if (block.backgroundColor != null) {
                return letters >= 3 || words.size >= 2 || (hasSpeechPunct && letters >= 2) || isSoloFirstPersonEllipsisOrExclaim
            }
            return letters >= 2
        }
        return hasStrongNarrowDialogueEvidence(block, layout)
    }

    fun isSidewaysLine(
        block: TranslationBlock,
        layout: TranslationRegion = block.layoutRegion ?: block.defaultLayoutRegion(),
    ): Boolean {
        if (block.balloonDetected) return false
        val letters = block.text.count(Char::isLetter)
        val words = block.text.split(' ', '\n', ',', '.').count { w -> w.any(Char::isLetter) }
        val lines = block.text.lineSequence().count { it.isNotBlank() }
        val tiltedOrSingleColumn = abs(block.angle) >= 45f || lines <= 1
        return tiltedOrSingleColumn && block.height >= 4f * block.width && layout.height >= 3f * layout.width && letters >= 12 && words >= 3
    }

    private fun hasStrongNarrowDialogueEvidence(block: TranslationBlock, layout: TranslationRegion): Boolean {
        if (isWatermarkOrCredit(block.text)) return false
        val compact = block.text.filterNot(Char::isWhitespace)
        val letters = compact.count(Char::isLetter)
        val words = block.text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        if (letters < 3 || words.isEmpty()) return false
        if (words.all(::isNoiseWord)) {
            return false
        }
        if (!block.balloonDetected || block.backgroundColor == null ||
            block.geometryVersion < CURRENT_TRANSLATION_GEOMETRY_VERSION ||
            !block.angle.isFinite() || abs(block.angle) > 12f ||
            !block.width.isFinite() || !block.height.isFinite() || block.width <= 0f || block.height <= 0f ||
            layout.width / layout.height !in 0.25f..0.38f
        ) return false
        val cleanup = block.cleanupRegion ?: return false
        val source = block.sourceRegion()
        // Containment alone accepts giant boxes; IoU also demands a close glyph eraser.
        if (source.overlapFraction(layout) < 0.98f || source.overlapFraction(cleanup) < 0.98f ||
            cleanup.overlapFraction(layout) < 0.98f || source.intersectionOverUnion(cleanup) < 0.55f
        ) return false

        val lines = block.text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return false
        val lineHeight = block.height / lines.size
        if (!block.symHeight.isFinite() || block.symHeight !in lineHeight * 0.4f..lineHeight * 1.4f ||
            !block.symWidth.isFinite() || block.symWidth <= 0f || block.symWidth > block.width * 0.6f
        ) return false

        return true
    }

    private fun isNoiseWord(word: String): Boolean =
        word in soundEffects || (word.length >= 4 && word.toSet().size <= 2)

    private val soundEffects = setOf(
        "bam", "bang", "boom", "crash", "thud", "thump", "rumble", "whoosh", "swish", "crack",
        "smash", "pow", "bzzz", "buzz", "clang", "clank", "splash", "tap", "ha", "ah",
        "burrak", "burr", "wham", "gasp", "pant", "snort", "sigh",
    )
}
