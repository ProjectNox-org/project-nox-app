package eu.kanade.translation.translator

internal fun postEditMachineTranslation(
    sourceText: String,
    translatedText: String,
    targetLanguage: TextTranslatorLanguage,
): String {
    if (targetLanguage != TextTranslatorLanguage.PORTUGUESE) return translatedText

    @Suppress("UNUSED_VARIABLE")
    val source = normalizeOcrText(sourceText)
    var edited = translatedText.trim()

    // Generalized PT-BR localization & comic balloon polish
    edited = ptEuProgressiveRegex.replace(edited) { match ->
        val aux = match.groupValues[1]
        val verb = match.groupValues[2]
        val gerund = infinitiveToGerund(verb)
        if (gerund != null) "$aux $gerund" else match.value
    }
    if (standaloneISeeSourceRegex.matches(source)) {
        edited = ptStandaloneEuVejoRegex.replace(edited) { m -> preserveLeadingCase(m.value, "Entendi") }
    }
    edited = ptEuVocabReplacements.fold(edited) { acc, (regex, ptBrFn) ->
        regex.replace(acc) { m -> preserveLeadingCase(m.value, ptBrFn(m)) }
    }
    edited = ptBrDialogueCalques.fold(edited) { acc, (regex, ptBrFn) ->
        regex.replace(acc) { m -> preserveLeadingCase(m.value, ptBrFn(m)) }
    }
    edited = fullwidthPunctReplacements.fold(edited) { acc, (regex, target) ->
        regex.replace(acc, target)
    }
    edited = ellipsisNormRegex.replace(edited, "...")
    edited = questionBangRegex.replace(edited, "?!")
    edited = spacedPunctuationRegex.replace(edited, "$1")
    edited = multiSpaceRegex.replace(edited, " ").trim()
    return edited
}

private fun infinitiveToGerund(verbLowerOrMixed: String): String? {
    val lower = verbLowerOrMixed.lowercase()
    if (lower.length < 4) return null
    val stem = when {
        lower.endsWith("ar") -> verbLowerOrMixed.dropLast(2) + "ando"
        lower.endsWith("er") -> verbLowerOrMixed.dropLast(2) + "endo"
        lower.endsWith("ir") -> verbLowerOrMixed.dropLast(2) + "indo"
        lower.endsWith("ôr") || lower.endsWith("or") -> verbLowerOrMixed.dropLast(1) + "ndo"
        else -> null
    }
    return stem
}

private fun preserveLeadingCase(original: String, target: String): String {
    if (original.isEmpty()) return target
    if (original == original.uppercase()) return target.uppercase()
    if (original.first().isUpperCase()) {
        return target.replaceFirstChar { it.uppercaseChar() }
    }
    return target
}

private val ptEuProgressiveRegex = Regex(
    pattern = """(?<!\p{L})(estou|est[aá]s?|estamos|est[aã]o|estava|estavas|est[aá]vamos|estavam|andar|ando|anda)\s+a\s+([a-zçãõáéíóúâêô]{2,}(?:ar|er|ir|p[oô]r))(?!\p{L})""",
    option = RegexOption.IGNORE_CASE,
)

private val ptEuVocabReplacements: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    Regex("""(?<!\p{L})telem[oó]vel(?!\p{L})""", RegexOption.IGNORE_CASE) to { "celular" },
    Regex("""(?<!\p{L})telem[oó]veis(?!\p{L})""", RegexOption.IGNORE_CASE) to { "celulares" },
    Regex("""(?<!\p{L})no\s+ecr[aã](s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "na tela${m.groupValues[1]}" },
    Regex("""(?<!\p{L})do\s+ecr[aã](s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "da tela${m.groupValues[1]}" },
    Regex("""(?<!\p{L})ao\s+ecr[aã](s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "à tela${m.groupValues[1]}" },
    Regex("""(?<!\p{L})o\s+ecr[aã](s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "a tela${m.groupValues[1]}" },
    Regex("""(?<!\p{L})ecr[aã](s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "tela${m.groupValues[1]}" },
    Regex("""(?<!\p{L})ficheiro(s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "arquivo${m.groupValues[1]}" },
    Regex("""(?<!\p{L})autocarro(s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { _ -> "ônibus" },
    Regex("""(?<!\p{L})comboio(s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m ->
        if (m.groupValues[1].isNotEmpty()) "trens" else "trem"
    },
    Regex("""(?<!\p{L})pequeno-almo[cç]o(?!\p{L})""", RegexOption.IGNORE_CASE) to { "café da manhã" },
    Regex("""(?<!\p{L})rapazote(s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "garoto${m.groupValues[1]}" },
    Regex("""(?<!\p{L})porreiro(s)?(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "legal" + if (m.groupValues[1].isNotEmpty()) "s" else "" },
    Regex("""(?<!\p{L})fixe\s+demais(?!\p{L})""", RegexOption.IGNORE_CASE) to { "muito legal" },
)

private val standaloneISeeSourceRegex = Regex("""(?iu)^\s*(?:i\s+see|see\?*|なるほど)[.!…]*\s*$""")
private val ptStandaloneEuVejoRegex = Regex("""(?iu)(?<!\p{L})eu\s+vejo(?!\p{L})""")

private val ptBrDialogueCalques: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    Regex("""(?<!\p{L})(?:n[aã]o\s+h[aá]\s+maneira|de\s+jeito\s+nenhum\s+que)(?!\p{L})""", RegexOption.IGNORE_CASE) to {
        "não pode ser"
    },
    Regex("""(?<!\p{L})nenhuma\s+maneira(?!\p{L})""", RegexOption.IGNORE_CASE) to { "sem chance" },
    Regex("""(?<!\p{L})o\s+que\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "o que diabos" },
    Regex("""(?<!\p{L})quem\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "quem diabos" },
    Regex("""(?<!\p{L})como\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "como diabos" },
    Regex("""(?<!\p{L})por\s+que\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "por que diabos" },
    Regex("""(?<!\p{L})onde\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "onde diabos" },
    Regex("""(?<!\p{L})leve\s+com\s+calma(?!\p{L})""", RegexOption.IGNORE_CASE) to { "vai com calma" },
    Regex("""(?<!\p{L})fazer\s+um\s+sentido(?!\p{L})""", RegexOption.IGNORE_CASE) to { "fazer sentido" },
    Regex("""(?<!\p{L})me\s+escute\s+aqui(?!\p{L})""", RegexOption.IGNORE_CASE) to { "olha só" },
)

private val fullwidthPunctReplacements = listOf(
    Regex("""！？|？！""") to "?!",
    Regex("""！""") to "!",
    Regex("""？""") to "?",
    Regex("""。""") to ".",
    Regex("""、|，""") to ", ",
    Regex("""：""") to ": ",
    Regex("""；""") to "; ",
    Regex("""「|『""") to "“",
    Regex("""」|』""") to "”",
    Regex("""[—–]{2,}""") to " — ",
)
private val spacedPunctuationRegex = Regex("""\s+([!?.,;:]|\.{3})""")
private val questionBangRegex = Regex("""\?\s*!""")
private val ellipsisNormRegex = Regex("""…|\.\s+\.\s+\.""")
private val multiSpaceRegex = Regex("""\s{2,}""")
