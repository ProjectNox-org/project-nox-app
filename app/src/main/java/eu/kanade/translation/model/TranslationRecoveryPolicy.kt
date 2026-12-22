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
        pattern = """(?iu)^\s*(?:story(?:\s+by)?|story\s*(?:&|and)\s*art|art(?:ist)?(?:\s+by)?|illustration(?:s)?|illustrator|written\s+by|drawn\s+by|script(?:\s+by)?|author|writer|artist|original\s+story|original\s+character\s+design|character\s+design|manga|tradu[çc][aã]o|tradutor(?:a)?|revis[aã]o|revisor(?:a)?|diagrama[çc][aã]o|editor(?:a)?|edi[çc][aã]o|limpeza|typesetting|typesetter|redraw(?:er)?|cleaner|proofreader|qc|raws?|원작|글|그림|작가|각색|번역|식자|역자|原作|作画|漫画|著者|翻訳|編集)\s*[:：]\s*.+$""",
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
        "work of fiction",
        "no relation to any real people",
        "any resemblance to",
        "original story:",
        "original character design:",
        "character design:",
        "art by:",
        "story by:",
        "script by:",
        "manga:",
        "fictitious",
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

    private val noiseSymbolSet = setOf(
        '*', '+', '↑', '↓', '←', '→', '$', '=', '<', '>', '^', '|', '#', '@', '¥', '£', '€', '§', '¤', '°', '•', '十', 'ト', '小', '为',
    )

    private val cleanRpgStatRegex = Regex(
        pattern = """(?i)^\s*(?:hp|mp|sp|xp|exp|str|agi|vit|int|dex|luk|def|atk|lv|lvl|level|stat|dmg|crit|stam|stamina|mana|health|attack|defense|speed|power)\b[.:]?\s*[+-]?\d+(?:[.,/]\d+)?%?\s*$""",
    )

    private val standalonePunctRegex = Regex("""^[\s—–\-_|•·*+]+$""")

    private val validSingleLetterWords = setOf("i", "a", "e", "o", "u", "y")

    private val suspiciousConsonantDumpRegex = Regex("""^[A-Za-z]{3,}$""")
    private val impossibleUpperOnsetRegex = Regex("""^(?:JZ|ZB|ZX|XQ|QX|VQ|QJ|VJ|WJ|XJ|ZJ|KJ|BZ|DZ|FZ|GZ|HZ|MZ|NZ|PZ|RZ|VZ|WZ)[A-Z]+$""")

    private val commonYWords = setOf(
        "myth", "myths", "rhythm", "rhythms", "crypt", "crypts", "glyph", "glyphs",
        "lynch", "nymph", "psych", "synth", "tryst", "fly", "sky", "cry", "try", "dry",
        "spy", "shy", "why", "gym", "hymn", "sync", "by", "my",
    )

    private val longVowelClusterRegex = Regex("""[aeiouy]{4,}""")
    private val validFourVowelWords = listOf("queue", "beautiful", "aqueous", "sequoia", "onomatopoeia", "bureau", "miau", "guai")

    private val validTwoLetterRuneSafeWords = setOf(
        "i", "a", "e", "o", "u", "y",
        "in", "on", "to", "of", "is", "it", "at", "by", "or", "an", "as", "be", "do", "go",
        "he", "if", "me", "my", "no", "so", "up", "us", "we", "oh", "ah", "ha", "ok", "hi",
        "de", "da", "em", "os", "um", "se", "te", "na", "ou", "ao", "ja", "eu",
        "en", "el", "la", "un", "le", "du", "au", "et", "im", "am", "zu", "es", "er", "di", "il",
        "si", "ni", "ne", "ma", "ta", "sa", "ce", "tu", "je", "lo", "vi", "ci", "oi", "eh", "ya",
    )

    private val mixedAlnumSymbolTokenRegex = Regex("""^(?=.*[A-Za-z])(?=.*[\d*+↑↓←→$=<>\^~|#@¥£€§¤°])[\p{L}\d*+↑↓←→$=<>\^~|#@¥£€§¤°'.\-]+$""")

    private val validShortAlphaNumTokens = Regex("""(?i)^(?:\d{1,5}(?:st|nd|rd|th|km|kg|cm|mg|ml|mm|px|hp|mp|xp|lv|fps|k|m|x|s)|(?:u-?\d+|v\d+(?:\.\d+)?|s\d+|g\d+|f\d+|a\d+|b\d+|c\d+|p\d+|ch\d+|ep\d+))$""")

    private fun hasExtendedUnicodeScript(text: String): Boolean = text.any { ch ->
        ch in '\u0370'..'\u03FF' || // Greek
            ch in '\u0400'..'\u052F' || // Cyrillic
            ch in '\u0530'..'\u058F' || // Armenian
            ch in '\u0590'..'\u05FF' || // Hebrew
            ch in '\u0600'..'\u06FF' || // Arabic / Persian / Urdu
            ch in '\u0750'..'\u077F' ||
            ch in '\u08A0'..'\u08FF' ||
            ch in '\u0900'..'\u0DFF' || // Indic (Devanagari, Bengali, Tamil, etc.)
            ch in '\u0E00'..'\u0EFF' || // Thai & Lao
            ch in '\u1000'..'\u10FF' || // Myanmar & Georgian
            ch in '\u1200'..'\u137F' || // Ethiopic
            ch in '\u1780'..'\u17FF' || // Khmer
            ch in '\u1E00'..'\u1EFF' || // Vietnamese extended Latin
            ch in '\uAC00'..'\uD7AF' // Korean Hangul
    }

    /**
     * Rejects OCR hallucinations on fictional arcane runes, translucent RPG system windows,
     * and noisy graphic textures — executed for BOTH `!balloonDetected` and `balloonDetected`
     * because blue/framed system windows often trigger balloon heuristics (e.g. Overgeared 353 p.7).
     */
    internal fun isGibberishOrArcaneRuneNoise(text: String, balloonDetected: Boolean = false): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        if (standalonePunctRegex.matches(trimmed)) return true
        if (linesMatchRpgStats(trimmed)) return false

        val compact = trimmed.filterNot(Char::isWhitespace)
        if (compact.isEmpty()) return true

        // Multi-script shield: legitimate Cyrillic, Arabic/Persian/Urdu, Hebrew, Greek, Thai, Indic,
        // Hangul, Georgian, Armenian, and Vietnamese dialogue must never be falsely dropped as runes.
        val noiseSymbolCount = compact.count { it in noiseSymbolSet }
        val noiseRatio = noiseSymbolCount.toFloat() / compact.length.coerceAtLeast(1)
        if (hasExtendedUnicodeScript(compact) && noiseSymbolCount == 0 && compact.count(Char::isLetter) >= 2) {
            return false
        }
        if (noiseSymbolCount >= 3 && noiseRatio >= 0.12f) return true
        // Reject corrupted tilde runs (e.g. "~~~*+034") while keeping expressive dialogue tildes ("CHAIRMAN~!!").
        if (compact.contains("~~~") || (compact.count { it == '~' } >= 2 && compact.any(Char::isDigit))) return true
        // Reject asterisk-run / corrupted spreadsheet rune leaks (e.g. "034+*+?@**", "**P2")
        if (compact.contains("**") || (noiseSymbolCount >= 2 && compact.any(Char::isDigit) && compact.count(Char::isLetter) <= 3)) {
            return true
        }

        val rawTokens = trimmed.split(Regex("""[\s\-]+""")).filter { it.isNotBlank() }

        // 2. Mixed Latin + CJK/Katakana rune fragments (no length cap!)
        val hasLatin = compact.any { it in 'a'..'z' || it in 'A'..'Z' }
        val hasCjkOrKana = compact.any {
            it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF'
        }
        if (hasLatin && hasCjkOrKana) {
            val cjkCount = compact.count { it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF' }
            val hasJapaneseGrammarOrPunct = compact.any {
                it in "のはがをにでとへもやだよねか。！？「」『』、…"
            }
            val hasCleanLoanwordTokens = rawTokens.all { raw ->
                val t = raw.trim(',', '.', ';', ':', '!', '?', '"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']', '。', '！', '？', '「', '」')
                t.isEmpty() || t.any { it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF' } ||
                    Regex("""^[A-Za-z0-9'\-]{1,12}$""").matches(t)
            }
            val looksLikeNaturalBilingualDialogue = noiseSymbolCount == 0 &&
                hasCleanLoanwordTokens &&
                (hasJapaneseGrammarOrPunct || (cjkCount >= 2 && trimmed.any { it in ".?!\"。！？" }))
            if (!looksLikeNaturalBilingualDialogue) {
                val latinCount = compact.count { it in 'a'..'z' || it in 'A'..'Z' }
                if (noiseSymbolCount >= 1 || cjkCount <= 6 || !trimmed.any { it in ".?!\"" } || latinCount >= 4) {
                    return true
                }
            }
        }

        var embeddedNoiseTokens = 0
        var implausibleTokens = 0
        var erraticCaseTokens = 0

        for (raw in rawTokens) {
            val tok = raw.trim(',', '.', ';', ':', '!', '?', '~', '"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']')
            if (tok.isEmpty()) continue
            if (cleanRpgStatRegex.matches(tok) || validShortAlphaNumTokens.matches(tok)) continue

            val tokNoise = tok.count { it in noiseSymbolSet }
            val tokLetters = tok.count { it in 'a'..'z' || it in 'A'..'Z' }
            val tokDigits = tok.count(Char::isDigit)

            if (tokNoise >= 1 && (tokLetters >= 1 || tokDigits >= 1)) {
                embeddedNoiseTokens++
                implausibleTokens++
                continue
            }
            if (tokDigits >= 1 && tokLetters >= 2 && mixedAlnumSymbolTokenRegex.matches(tok)) {
                // Catches "6P423282ST02", "T6701887", "8R2DT2YR", "PIYY9RBLSPBSLPB9AY40S", "ests4", "114N", "2StN"
                val hasInternalDigit = Regex("""[A-Za-z]\d+[A-Za-z]|[A-Za-z]\d{2,}|\d[A-Za-z]+\d""").containsMatchIn(tok)
                val hasMixedCaseWithDigit = tok.any(Char::isUpperCase) && tok.any(Char::isLowerCase)
                if (hasInternalDigit || hasMixedCaseWithDigit || tokDigits >= 2 || tok.length >= 5 || tokLetters >= 3) {
                    implausibleTokens++
                    continue
                }
            }
            if (tokLetters == 1 && tokDigits == 0 && tok.length == 1) {
                if (tok.lowercase() !in validSingleLetterWords) {
                    implausibleTokens++
                    continue
                }
            }
            if (suspiciousConsonantDumpRegex.matches(tok)) {
                val lower = tok.lowercase()
                val vowels = lower.count { it in "aeiouy" }
                val strictVowels = lower.count { it in "aeiou" }
                val vowelRatio = vowels.toFloat() / lower.length
                val hasLongConsonantRun = Regex("""[bcdfghjklmnpqrstvwxz]{6,}""").containsMatchIn(lower)
                val hasBadConsonantRun5 = lower.length >= 5 && strictVowels <= 1 &&
                    (Regex("""[bcdfghjklmnpqrstvwxz]{4,}""").containsMatchIn(lower) ||
                        (lower.length >= 6 && strictVowels.toFloat() / lower.length < 0.22f) ||
                        Regex("""(?:hth|tht|psp|ptt|bts|slt|dhr)$""").containsMatchIn(lower)) &&
                    lower !in commonYWords &&
                    !lower.endsWith("ly") && !lower.endsWith("ty") && !lower.endsWith("ry") && !lower.endsWith("ny")
                val hasImplausibleVowelCluster = longVowelClusterRegex.containsMatchIn(lower) &&
                    validFourVowelWords.none { lower.contains(it) }
                val isExtremelyLongNoise = lower.length >= 13 &&
                    !lower.contains("supercalifragilistic") &&
                    !Regex("""(?:tion|sion|ment|ness|able|ible|ally|ship|hood|less|ical|eous|ious|ing|ed|es|er|ly|ity|mento|dade|cao|sao|mente)$""").containsMatchIn(lower)
                val hasTripleSame = Regex("""([a-z])\1\1""").containsMatchIn(lower)
                // Exempt expressive shouts like "YEAAAH", "GRRRR", "BZZZZ", "SHHHH"
                val isExpressiveShout = raw.endsWith("!") || raw.endsWith("?") || lower.startsWith("yeah") ||
                    lower.startsWith("aaah") || lower.startsWith("whaa") || lower.startsWith("nooo") ||
                    lower.startsWith("shh") || lower.startsWith("grr") || lower.startsWith("hmm")
                if (!isExpressiveShout && (vowels == 0 || (lower.length >= 5 && vowelRatio < 0.19f) || hasLongConsonantRun || hasBadConsonantRun5 || hasImplausibleVowelCluster || isExtremelyLongNoise || (hasTripleSame && lower.length >= 7))) {
                    implausibleTokens++
                    continue
                }
                // Erratic intra-word mixed case like "BrEarirtarab", "PrePIN", "TEhB", "DhR"
                var transitions = 0
                for (i in 1 until tok.length) {
                    if (tok[i - 1].isLowerCase() && tok[i].isUpperCase()) transitions++
                }
                val hasCamelException = tok.startsWith("Mc") || tok.startsWith("Mac") || tok.equals("iPhone", true) || tok.equals("YouTube", true)
                if (!hasCamelException && (transitions >= 2 || (tok.length >= 4 && transitions == 1 && tok.count(Char::isUpperCase) >= 3) || (tok.length == 3 && transitions == 1 && tok[0].isUpperCase()))) {
                    erraticCaseTokens++
                    implausibleTokens++
                }
            }
        }

        if (embeddedNoiseTokens >= 2) return true
        // Short uppercase rune fragments with dotted letters or consonant-only tokens (e.g. "B.I RNB BHI POR")
        val dottedShortCaps = rawTokens.count { Regex("""^[A-Z]\.[A-Z]$""").matches(it) }
        val consonantOnlyShortCaps = rawTokens.count { t ->
            val c = t.trim('.', ',', '!', '?')
            c.length in 2..4 && c.all { it in 'A'..'Z' } && c.none { it in "AEIOUY" } &&
                c !in setOf("MR", "MS", "DR", "ST", "VS", "TV", "PC", "HP", "MP", "XP", "LV", "FX", "PM", "AM", "KM", "KG", "CM", "MM", "HR", "FT", "OK", "NO", "SHH", "GRR", "HMM", "PS", "PT", "BR", "EN", "JP", "KR")
        }
        if ((dottedShortCaps >= 1 && consonantOnlyShortCaps >= 1 && rawTokens.size <= 5) ||
            (consonantOnlyShortCaps >= 2 && !trimmed.any { it in ".?!\"'" } && rawTokens.size <= 5)
        ) {
            return true
        }
        // Short rune header line containing an embedded noise symbol token (e.g. "PIYP* 0121014")
        if (embeddedNoiseTokens >= 1 && rawTokens.size <= 3 && !trimmed.any { it in ".?!\"'" }) return true
        // Impossible English/Latin uppercase consonant onset clusters from misread art/CJK strokes (e.g. "JZE ABDE ULT")
        if (!balloonDetected && !trimmed.any { it in ".?!\"'" } && rawTokens.size in 1..5 &&
            rawTokens.any { raw ->
                val t = raw.trim(',', ';', ':', '(', ')', '[', ']')
                t.length in 3..8 && t.all { it in 'A'..'Z' } && impossibleUpperOnsetRegex.containsMatchIn(t)
            }
        ) {
            return true
        }
        if (erraticCaseTokens >= 2) return true
        // Short 1–2 token line with erratic mixed case or implausible digit-letter code (e.g. "wean 2StN", "IELA B")
        val cleanNonWords = rawTokens.count { raw ->
            val t = raw.trim(',', '.', ';', ':', '!', '?', '~', '"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']')
            t.length in 1..2 && t.all { it.isLetter() } && t.lowercase() !in validTwoLetterRuneSafeWords
        }
        val evaluatedCount = rawTokens.count { it.any(Char::isLetterOrDigit) || it.any { c -> c in noiseSymbolSet } }
        if (evaluatedCount == 2 && !trimmed.any { it in ".?!\"'" } && (implausibleTokens >= 1 || cleanNonWords >= 1)) {
            val allUpperShort = rawTokens.all { it.all { c -> c.isUpperCase() || !c.isLetter() } }
            if (implausibleTokens >= 1 || allUpperShort) return true
        }
        if (evaluatedCount >= 3 && (implausibleTokens + cleanNonWords) >= 2 &&
            (implausibleTokens + cleanNonWords).toFloat() / evaluatedCount >= 0.40f &&
            !trimmed.any { it in ".?!\"'" }
        ) {
            return true
        }
        if (evaluatedCount >= 3 && implausibleTokens >= 3 && implausibleTokens.toFloat() / evaluatedCount >= 0.50f) {
            return true
        }
        // Guardrail: real short questions/exclamations inside a detected balloon with a single
        // OCR-split word (e.g. "CAN yo u SEE ME?") must never be rejected as arcane runes.
        if (balloonDetected &&
            noiseSymbolCount == 0 &&
            compact.count(Char::isDigit) == 0 &&
            (trimmed.endsWith('?') || trimmed.endsWith('!')) &&
            evaluatedCount in 3..10 &&
            implausibleTokens <= 1 &&
            erraticCaseTokens == 0
        ) {
            return false
        }
        if (!balloonDetected && evaluatedCount >= 2 && implausibleTokens == evaluatedCount && rawTokens.any { it.length >= 5 }) {
            return true
        }
        // Single-token non-balloon stylized SFX misread (e.g. Hangul strokes OCR'd as "tlot.", "btok", "yloh", "oldor").
        if (!balloonDetected && rawTokens.size == 1) {
            val single = rawTokens.single().trim(',', '.', ';', ':', '!', '?', '~', '"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']')
            val lower = single.lowercase()
            val excludedRealOnsets = listOf("gnaw", "gnome", "gnar", "khaki", "khan", "pneum", "psych", "pseudo")
            val hasImpossibleOnset = lower.length in 3..8 &&
                lower.all { it in 'a'..'z' } &&
                excludedRealOnsets.none { lower.startsWith(it) } &&
                Regex("""^(?:tl|bt|dl|vl|zm|yl|bh|jh|kh|gd|bd|bm|dn|fn|gn|mn|pn|tn|vn|wn|xn|zn)[a-z]""").containsMatchIn(lower)
            val hasImpossibleSfxBigram = lower.length in 3..6 &&
                lower.all { it in 'a'..'z' } &&
                Regex("""(?:tl|bt|yl|dl|vl|ldo|tok$|loh$)""").containsMatchIn(lower)
            if (hasImpossibleOnset || hasImpossibleSfxBigram) {
                return true
            }
        }
        // Single-token rune dump inside/outside detected box (e.g. "PIYY9RBLSPBSLPB9", "ASSEPTHIYITY")
        if (evaluatedCount == 1 && implausibleTokens == 1 && compact.length >= 5) {
            return true
        }
        // Hyphenated uppercase rune wall (e.g. "HAMUETNOEESPDIT-PEATENTO")
        if (implausibleTokens >= 1 && rawTokens.size <= 3 && compact.length >= 15 &&
            rawTokens.any { it.length >= 13 && it.all { c -> c in 'A'..'Z' } }
        ) {
            return true
        }
        // Any grouped block containing extreme arcane/serial-number OCR garbage tokens
        // (e.g. "HAMUETNOEESPDIT ... PIYY9RBLSPBSLPB9AY40S ...", "YOT TASEDR 6P423282ST02", "veah ests4 T6701887")
        val hasExtremeAlnumGarbage = rawTokens.any { raw ->
            val t = raw.trim(',', '.', ';', ':', '!', '?', '~', '"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']')
            if (cleanRpgStatRegex.matches(t) || validShortAlphaNumTokens.matches(t)) return@any false
            val l = t.count { it in 'a'..'z' || it in 'A'..'Z' }
            val d = t.count(Char::isDigit)
            val allCapsNoise = t.length >= 13 && t.all { it in 'A'..'Z' } &&
                !Regex("""(?:TION|SION|MENT|NESS|ABLE|IBLE|ALLY|SHIP|HOOD|LESS|ICAL|EOUS|IOUS|ING|ED|ES|ER|LY|ITY)$""").containsMatchIn(t)
            val longMixedCode = (l >= 3 && d >= 2 && t.length >= 6) || (l >= 1 && d >= 5 && t.length >= 6)
            allCapsNoise || longMixedCode
        }
        if (hasExtremeAlnumGarbage) return true
        // Fragmented OCR rune lines with no sentence punctuation and mostly tiny garbage tokens (e.g. "B rE ari rta rab")
        if (!balloonDetected && rawTokens.size >= 4 && !trimmed.any { it in ".?!\"'" } &&
            rawTokens.count { it.length <= 3 } >= rawTokens.size - 1 &&
            (erraticCaseTokens >= 1 || implausibleTokens >= 1)
        ) {
            return true
        }
        // High-confidence mixed gibberish with >= 2 digits/letters scrambled inside a detected window
        if (balloonDetected && evaluatedCount >= 2 && implausibleTokens >= 2 && noiseSymbolCount + compact.count(Char::isDigit) >= 3) {
            return true
        }
        return false
    }

    private fun linesMatchRpgStats(trimmed: String): Boolean =
        trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.all { cleanRpgStatRegex.matches(it) }

    fun isTranslatable(block: TranslationBlock): Boolean {
        if (isWatermarkOrCredit(block.text)) return false
        if (isGibberishOrArcaneRuneNoise(block.text, block.balloonDetected)) return false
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
