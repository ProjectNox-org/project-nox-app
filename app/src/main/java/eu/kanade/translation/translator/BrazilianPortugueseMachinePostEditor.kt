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

    // Profile card & medical/status table normalization for EN->PT comics
    if (standaloneMaleSourceRegex.matches(source)) {
        return preserveLeadingCase(edited.ifBlank { source }, "Masculino")
    }
    if (standaloneFemaleSourceRegex.matches(source)) {
        return preserveLeadingCase(edited.ifBlank { source }, "Feminino")
    }
    standaloneVocativeNameRegex.matchEntire(source)?.let { m ->
        val rawName = m.groupValues[1]
        val punct = m.groupValues[2]
        if (rawName.equals("LEO", ignoreCase = true) &&
            edited.trim().matches(Regex("""(?iu)^le[ãa]o[!?.…]*$"""))
        ) {
            return preserveLeadingCase(rawName, "Leo") + punct
        }
    }
    if (injuryGradeSequenceSourceRegex.matches(source)) {
        val grades = injuryGradePairRegex.findAll(source).map { it.groupValues[1].uppercase() }.toList()
        if (grades.isNotEmpty()) {
            return grades.joinToString(" ") { "Lesão $it" }
        }
    }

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
    // Preserve natural comic PT-BR flow for common manga/manhwa/webtoon lines
    edited = ptBrDialogueCalques.fold(edited) { acc, (regex, ptBrFn) ->
        regex.replace(acc) { m -> preserveLeadingCase(m.value, ptBrFn(m)) }
    }
    edited = comicGameTermCalques.fold(edited) { acc, (regex, ptBrFn) ->
        regex.replace(acc) { m -> preserveLeadingCase(m.value, ptBrFn(m)) }
    }
    if (source.contains("awakened", ignoreCase = true)) {
        edited = Regex("""(?iu)(?<!\p{L})(acordad[oa]s?)(?!\p{L})""").replace(edited) { m ->
            val target = if (m.value.endsWith("a", ignoreCase = true) || m.value.endsWith("as", ignoreCase = true)) {
                if (m.value.endsWith("s", ignoreCase = true)) "despertadas" else "despertada"
            } else {
                if (m.value.endsWith("s", ignoreCase = true)) "despertados" else "despertado"
            }
            preserveLeadingCase(m.value, target)
        }
    }
    if (source.contains("hunter", ignoreCase = true)) {
        edited = Regex("""(?iu)\b(um|uma|o|os|as|como|ser|de)\s+(hunter)(s?)\b""").replace(edited) { m ->
            val noun = preserveLeadingCase(m.groupValues[2], "caçador") + if (m.groupValues[3].isNotEmpty()) {
                if (m.groupValues[2] == m.groupValues[2].uppercase()) "ES" else "es"
            } else {
                ""
            }
            "${m.groupValues[1]} $noun"
        }
    }
    edited = fullwidthPunctReplacements.fold(edited) { acc, (regex, target) ->
        regex.replace(acc, target)
    }
    edited = ellipsisNormRegex.replace(edited, "...")
    edited = Regex("""\.{3,}\s*\.""").replace(edited, "...")
    // Preserve leading/trailing ellipses collapsed to 1-2 dots by MT (e.g. ".PARA" -> "...PARA")
    val srcTrimStart = source.trimStart()
    val srcTrimEnd = source.trimEnd()
    if (srcTrimStart.startsWith("...") || srcTrimStart.startsWith("…") ||
        Regex("""^[.:]\s*(?=\p{L}|["“'‘])""").containsMatchIn(srcTrimStart) ||
        Regex("""^[.:](?=\p{L}|["“'‘])""").containsMatchIn(edited)
    ) {
        edited = leadingCollapsedEllipsisRegex.replace(edited, "...$1")
    }
    if (srcTrimEnd.endsWith("...") || srcTrimEnd.endsWith("…")) {
        edited = trailingCollapsedEllipsisRegex.replace(edited, "$1...")
    }
    edited = questionBangRegex.replace(edited, "?!")
    edited = gluedBracketTagRegex.replace(edited, "$1 [$2")
    edited = Regex("""(\p{L})(["“])(?=\p{L})""").replace(edited, "$1 $2")
    // Restore space before opening single quote glued to PT articles/prepositions (e.g. O'REI -> O 'REI),
    // while avoiding proper Irish/French surnames like O'Neill or D'Artagnan.
    edited = gluedOpeningSingleQuoteRegex.replace(edited, "$1 '$2")
    edited = spacedPunctuationRegex.replace(edited, "$1")
    edited = multiSpaceRegex.replace(edited, " ").trim()
    val srcTrim = source.trimEnd()
    if (edited.isNotEmpty() && edited.last().isLetterOrDigit()) {
        val trailingPunct = when {
            srcTrim.endsWith("?!") || srcTrim.endsWith("!?") -> "?!"
            srcTrim.endsWith("!") -> "!"
            srcTrim.endsWith("?") -> "?"
            else -> ""
        }
        if (trailingPunct.isNotEmpty()) edited += trailingPunct
    }
    return edited
}

internal fun postEditNovelTranslation(
    sourceText: String,
    translatedText: String,
    targetLanguageCode: String,
): String {
    if (!targetLanguageCode.startsWith("pt", ignoreCase = true)) return translatedText
    val trimmed = translatedText.trim()
    if (trimmed.isEmpty()) return trimmed

    val hasHtml = trimmed.contains('<') && trimmed.contains('>')
    var edited = postEditMachineTranslation(
        sourceText = sourceText,
        translatedText = trimmed,
        targetLanguage = TextTranslatorLanguage.PORTUGUESE,
    )
    edited = novelLiteraryCalques.fold(edited) { acc, (regex, ptBrFn) ->
        regex.replace(acc) { m -> preserveLeadingCase(m.value, ptBrFn(m)) }
    }
    // Preserve clean spacing after leading dialogue em-dash ("—Disse" -> "— Disse") without corrupting HTML attributes
    if (!hasHtml) {
        edited = leadingDialogueDashRegex.replace(edited, "— ")
    }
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

private val standaloneMaleSourceRegex = Regex("""(?i)^\s*male\s*$""")
private val standaloneFemaleSourceRegex = Regex("""(?i)^\s*female\s*$""")
private val standaloneVocativeNameRegex = Regex("""(?i)^\s*(leo)\s*([!?.…]+)\s*$""")
private val injuryGradePairRegex = Regex("""(?i)\binjury\s+(EX|SSS|SS|[SABCDEF])\b""")
private val injuryGradeSequenceSourceRegex = Regex("""(?i)^\s*(?:injury\s+(?:EX|SSS|SS|[SABCDEF])\s*)+$""")
private val standaloneISeeSourceRegex = Regex("""(?iu)^\s*(?:i\s+see|see\?*|なるほど)[.!…]*\s*$""")
private val ptStandaloneEuVejoRegex = Regex("""(?iu)(?<!\p{L})eu\s+vejo(?!\p{L})""")

private val ptBrDialogueCalques: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    Regex("""(?<!\p{L})(?:n[aã]o\s+h[aá]\s+maneira|de\s+jeito\s+nenhum\s+que)(?!\p{L})""", RegexOption.IGNORE_CASE) to {
        "não pode ser"
    },
    Regex("""(?<!\p{L})de\s+nenhuma(?=[!?.\s…]*$)""", RegexOption.IGNORE_CASE) to { "sem chance" },
    Regex("""(?<!\p{L})nenhuma\s+maneira(?!\p{L})""", RegexOption.IGNORE_CASE) to { "sem chance" },
    Regex("""(?<!\p{L})o\s+que\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "o que diabos" },
    Regex("""(?<!\p{L})quem\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "quem diabos" },
    Regex("""(?<!\p{L})como\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "como diabos" },
    Regex("""(?<!\p{L})por\s+que\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "por que diabos" },
    Regex("""(?<!\p{L})onde\s+no\s+mundo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "onde diabos" },
    Regex("""(?<!\p{L})leve\s+com\s+calma(?!\p{L})""", RegexOption.IGNORE_CASE) to { "vai com calma" },
    Regex("""(?<!\p{L})fazer\s+um\s+sentido(?!\p{L})""", RegexOption.IGNORE_CASE) to { "fazer sentido" },
    Regex("""(?<!\p{L})me\s+escute\s+aqui(?!\p{L})""", RegexOption.IGNORE_CASE) to { "olha só" },
    Regex("""(?<!\p{L})dar\s+um\s+olhar(?!\p{L})""", RegexOption.IGNORE_CASE) to { "dar uma olhada" },
    Regex("""(?<!\p{L})tomar\s+um\s+assento(?!\p{L})""", RegexOption.IGNORE_CASE) to { "sentar-se" },
    Regex("""(?<!\p{L})quebr(?:e|ar)\s+uma\s+perna(?!\p{L})""", RegexOption.IGNORE_CASE) to { "boa sorte" },
    Regex("""(?<!\p{L})voc[eê]\s+tem\s+que\s+estar\s+brincando(?!\p{L})""", RegexOption.IGNORE_CASE) to { "só pode estar brincando" },
    Regex("""(?<!\p{L})eu\s+n[aã]o\s+posso\s+acreditar(?!\p{L})""", RegexOption.IGNORE_CASE) to { "não acredito" },
    Regex("""(?<!\p{L})n[aã]o\s+me\s+fa[cç]a\s+rir(?!\p{L})""", RegexOption.IGNORE_CASE) to { "não me faça rir" },
    Regex("""(?<!\p{L})d[eê]-?me\s+um\s+tempo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "me dá um tempo" },
    Regex("""(?<!\p{L})me\s+d[eê]\s+um\s+descanso(?!\p{L})""", RegexOption.IGNORE_CASE) to { "me dá um tempo" },
    Regex("""(?<!\p{L})fique\s+fora\s+do\s+meu\s+caminho(?!\p{L})""", RegexOption.IGNORE_CASE) to { "sai da minha frente" },
    Regex("""(?<!\p{L})saia\s+do\s+meu\s+caminho(?!\p{L})""", RegexOption.IGNORE_CASE) to { "sai da minha frente" },
    Regex("""(?<!\p{L})voc[eê]\s+est[aá]\s+acabado(?!\p{L})""", RegexOption.IGNORE_CASE) to { "já era pra você" },
    Regex("""(?<!\p{L})n[aã]o\s+se\s+atreva\s+a(?!\p{L})""", RegexOption.IGNORE_CASE) to { "nem pense em" },
    Regex("""(?<!\p{L})estou\s+ficando\s+sem\s+tempo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "tô ficando sem tempo" },
    Regex("""(?<!\p{L})de\s+qualquer\s+maneira(?!\p{L})""", RegexOption.IGNORE_CASE) to { "enfim" },
    Regex("""(?<!\p{L})por\s+outro\s+lado(?!\p{L})""", RegexOption.IGNORE_CASE) to { "mas por outro lado" },
    Regex("""(?<!\p{L})o\s+que\s+voc[eê]\s+pensa\s+que\s+est[aá]\s+fazendo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "que diabos você pensa que tá fazendo" },
    Regex("""(?<!\p{L})traga-o\s+para\s+mim(?!\p{L})""", RegexOption.IGNORE_CASE) to { "pode vir" },
    Regex("""(?<!\p{L})espere\s+um\s+momento(?!\p{L})""", RegexOption.IGNORE_CASE) to { "espera aí" },
    Regex("""(?<!\p{L})cale\s+a\s+boca(?!\p{L})""", RegexOption.IGNORE_CASE) to { "cala a boca" },
    Regex("""(?<!\p{L})fique\s+quieto(?!\p{L})""", RegexOption.IGNORE_CASE) to { "fica quieto" },
    Regex("""(?<!\p{L})eu\s+entendo(?=[.!…]*\s*$)""", RegexOption.IGNORE_CASE) to { "entendi" },
    Regex("""(?<!\p{L})(?:isto|isso)\s+[eé]\s+mau(?!\p{L})""", RegexOption.IGNORE_CASE) to { "isso é ruim" },
    Regex("""(?<!\p{L})eu\s+n[aã]o\s+tenho\s+ideia(?!\p{L})""", RegexOption.IGNORE_CASE) to { "não faço ideia" },
    Regex("""(?<!\p{L})voc[eê]\s+n[aã]o\s+tem\s+ideia(?!\p{L})""", RegexOption.IGNORE_CASE) to { "você não faz ideia" },
    Regex("""(?<!\p{L})tenha\s+cuidado(?!\p{L})""", RegexOption.IGNORE_CASE) to { "toma cuidado" },
    Regex("""(?<!\p{L})me\s+deixe\s+em\s+paz(?!\p{L})""", RegexOption.IGNORE_CASE) to { "me deixa em paz" },
    Regex("""(?<!\p{L})fique\s+longe\s+de\s+mim(?!\p{L})""", RegexOption.IGNORE_CASE) to { "fica longe de mim" },
    Regex("""(?<!\p{L})voc[eê]\s+est[aá]\s+certo(?!\p{L})""", RegexOption.IGNORE_CASE) to { "você tem razão" },
    Regex("""(?<!\p{L})eu\s+me\s+pergunto\s+se(?!\p{L})""", RegexOption.IGNORE_CASE) to { "será que" },
    Regex("""(?<!\p{L})d[eê]\s+uma\s+olhada\s+nisso(?!\p{L})""", RegexOption.IGNORE_CASE) to { "olha só isso" },
)

private val comicGameTermCalques: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    Regex("""(?<!\p{L})n[ií]vel\s+acima(?!\p{L})""", RegexOption.IGNORE_CASE) to { "subiu de nível" },
    Regex("""(?<!\p{L})barra\s+de\s+sa[uú]de(?!\p{L})""", RegexOption.IGNORE_CASE) to { "barra de vida" },
    Regex("""(?<!\p{L})pontos\s+de\s+sa[uú]de(?!\p{L})""", RegexOption.IGNORE_CASE) to { "pontos de vida" },
    Regex("""(?<!\p{L})po[cç][aã]o\s+de\s+sa[uú]de(?!\p{L})""", RegexOption.IGNORE_CASE) to { "poção de vida" },
    Regex("""(?<!\p{L})porta\s+s-?rank(?!\p{L})""", RegexOption.IGNORE_CASE) to { "portão Rank S" },
    Regex("""(?<!\p{L})masmorra\s+de\s+grau\s+([SABCDEF])(?!\p{L})""", RegexOption.IGNORE_CASE) to { m -> "masmorra Rank ${m.groupValues[1].uppercase()}" },
    Regex("""(?<!\p{L})rank\s+eletr[oô]nico(?!\p{L})""", RegexOption.IGNORE_CASE) to { "Rank E" },
    Regex("""(?<!\p{L})les[aã]o\s+um(?!\p{L})""", RegexOption.IGNORE_CASE) to { "Lesão A" },
)

private val novelLiteraryCalques: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    Regex("""(?<!\p{L})fazer\s+o\s+seu\s+melhor(?!\p{L})""", RegexOption.IGNORE_CASE) to { "dar o seu melhor" },
    Regex("""(?<!\p{L})fazer\s+o\s+meu\s+melhor(?!\p{L})""", RegexOption.IGNORE_CASE) to { "dar o meu melhor" },
    Regex("""(?<!\p{L})ter\s+uma\s+palavra\s+com(?!\p{L})""", RegexOption.IGNORE_CASE) to { "conversar com" },
    Regex("""(?<!\p{L})pegou\s+f[oô]lego(?!\p{L})""", RegexOption.IGNORE_CASE) to { "tomou fôlego" },
    Regex("""(?<!\p{L})eu\s+sinto\s+muito\s+por\s+incomodar(?!\p{L})""", RegexOption.IGNORE_CASE) to { "desculpe incomodar" },
    Regex("""(?<!\p{L})n[aã]o\s+importa\s+o\s+que(?!\p{L})""", RegexOption.IGNORE_CASE) to { "não importa o quê" },
    Regex("""(?<!\p{L})olhos\s+se\s+arregalaram\s+em\s+choque(?!\p{L})""", RegexOption.IGNORE_CASE) to { "olhos se arregalaram de choque" },
    Regex("""(?<!\p{L})uma\s+respira[cç][aã]o\s+profunda(?!\p{L})""", RegexOption.IGNORE_CASE) to { "um suspiro fundo" },
)

private val leadingDialogueDashRegex = Regex("""^—\s*(?=[^\s])""")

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
private val spacedPunctuationRegex = Regex("""\s+([!?.,;:~～]|\.{3})""")
private val gluedBracketTagRegex = Regex("""(\p{L})\[(\p{L})""")
private val gluedOpeningSingleQuoteRegex = Regex(
    pattern = """(?iu)\b(o|a|os|as|de|do|da|dos|das|em|no|na|um|uma|que|por|com)'(?!(?:neill|connor|brien|hara|toole|malley|sullivan|artagnan)\b)(\p{L}{2,})""",
)
private val leadingCollapsedEllipsisRegex = Regex("""^(?:\.{1,2}|:)\s*(?=[^\s.])(\p{L}|["“'‘])""")
private val trailingCollapsedEllipsisRegex = Regex("""(\p{L}|["”'’])\.{1,2}$""")
private val questionBangRegex = Regex("""\?\s*!""")
private val ellipsisNormRegex = Regex("""…|\.\s+\.\s+\.(?:\s*\.)*|(?:\.\s*){4,}""")
private val multiSpaceRegex = Regex("""\s{2,}""")
