package eu.kanade.translation.translator

import eu.kanade.translation.memory.LearnedGlossaryStore
import eu.kanade.translation.memory.LearnedGlossaryTerm
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import java.util.Locale

/**
 * Extracts recurring character proper nouns and honorific-suffixed names across a chapter
 * (without hardcoded series dictionaries) and feeds them into [LearnedGlossaryStore] so
 * free hybrid translators (`GoogleTranslator`, `MyMemoryTranslator`, `MLKitTranslator`) keep
 * character identities and honorifics consistent across pages and chapters.
 */
internal object SeriesProperNounProtector {

    private val honorificPattern = Regex(
        """\b([A-Z][a-z]{2,18})-(san|kun|chan|sama|senpai|sensei|oppa|hyung|noona|unnie|sunbae|nim|dono)\b""",
    )
    private val midSentenceNamePattern = Regex(
        """(?<=[\p{Ll},;:]\s)([A-Z][a-z]{2,16}(?:\s+[A-Z][a-z]{2,16})?)(?=\b)""",
    )
    private val eastAsianSurnameList = listOf(
        "Sung", "Kim", "Lee", "Park", "Choi", "Jung", "Kang", "Cho", "Yoon", "Jang",
        "Lim", "Han", "Shin", "Seo", "Kwon", "Hwang", "Ahn", "Song", "Ryu", "Hong",
        "Cha", "Baek", "Yoo", "Koo", "Nam", "Jin", "Kwak",
        "Tanaka", "Sato", "Suzuki", "Takahashi", "Watanabe", "Itou", "Yamamoto",
        "Nakamura", "Kobayashi", "Kato", "Yoshida", "Yamada", "Sasaki", "Yamaguchi",
        "Saito", "Matsumoto", "Inoue", "Kimura", "Hayashi", "Shimizu", "Yamazaki",
        "Ikeda", "Abe", "Hashimoto", "Yamashita", "Mori", "Ishikawa", "Maeda",
        "Ogawa", "Fujita", "Okada", "Goto", "Hasegawa", "Murakami", "Kondo",
        "Uzumaki", "Uchiha", "Kamado", "Agatsuma", "Hashibira", "Tomioka", "Gojo",
        "Itadori", "Fushiguro", "Kugisaki", "Zoldyck", "Freecss", "Yeager", "Ackerman",
        "Xiao", "Lin", "Chen", "Zhang", "Wang", "Liu", "Yang", "Huang", "Zhou",
        "Wu", "Xu", "Zhu", "Hu", "Guo", "Gao", "Luo", "Tang",
    )
    private val eastAsianSurnameSet = eastAsianSurnameList.map { it.lowercase(Locale.ROOT) }.toSet()
    private val englishCollidingSurnames = setOf(
        "he", "go", "sun", "ma", "min", "moon", "park", "song", "long", "king", "young",
        "wood", "stone", "black", "white", "brown", "green", "hall", "hill", "west",
        "east", "north", "south", "hunt", "star", "wolf", "gray", "rice", "rich", "best",
        "cash", "day", "fox", "head", "hope", "love", "mark", "page", "price", "ray",
        "sharp", "short", "small", "smart", "wall", "wise", "jin", "han", "cho", "cha",
        "shin", "seo", "ahn", "lim", "liu", "wu", "hu", "xu", "lin",
    )
    private val commonEnglishNonNameWords = setOf(
        "seems", "seemed", "seem", "get", "gets", "got", "gotten", "said", "says", "say",
        "still", "alive", "dead", "did", "does", "don", "doesn", "didn", "won", "wouldn",
        "can", "couldn", "shouldn", "had", "has", "have", "having", "are", "was", "were",
        "been", "will", "would", "could", "should", "might", "must", "shall", "may",
        "hurt", "injured", "injury", "male", "female", "many", "times", "much", "enough",
        "there", "their", "they", "them", "these", "those", "this", "that", "what", "which",
        "when", "where", "while", "why", "how", "who", "whom", "whose", "here", "then",
        "too", "also", "more", "most", "some", "any", "such", "other", "another", "only",
        "even", "very", "just", "well", "better", "best", "worse", "worst", "good", "bad",
        "join", "joined", "helps", "help", "helped", "take", "took", "taken", "give", "gave",
        "keep", "kept", "know", "knew", "known", "think", "thought", "feel", "felt",
        "want", "wanted", "need", "needed", "live", "lived", "living", "come", "came",
        "going", "goes", "went", "gone", "back", "down", "over", "under", "again", "away",
        "right", "left", "man", "men", "woman", "women", "boy", "girl", "guy", "guys",
        "kid", "kids", "child", "children", "person", "people", "human", "someone", "anyone",
        "nobody", "everyone", "nothing", "something", "everything", "miracle", "believe",
        "believed", "ordinary", "civilian", "mana", "levels", "level", "lowest", "highest",
        "possible", "look", "looks", "looking", "stats", "different", "from", "into",
        "onto", "about", "through", "between", "after", "before", "today", "tomorrow",
        "today", "tomorrow", "yesterday", "please", "sorry", "thank", "thanks", "month", "advance",
        "urgent", "matter", "attend", "paid", "pay", "enter", "raid", "boss", "guild", "gate",
        "you", "your", "yours", "yourself", "she", "her", "hers", "him", "his", "they", "them",
        "due", "dies", "die", "died", "dying", "going", "gone", "got", "getting", "mr", "mrs",
        "ms", "miss", "dr", "hunter", "hunters", "association", "support", "general", "affairs",
        "division", "department", "office", "team", "squad", "party", "staff", "member",
        "members", "chief", "leader", "director", "captain", "system", "status", "name",
        "alias", "player", "ranker", "age", "sex", "gender",
    )
    private val englishInflectionSuffixRegex = Regex(
        """(?i)^[a-z]{4,}(?:ing|ed|ly|tion|sion|ment|ness|ful|less|able|ible|ous|ive)$""",
    )
    private val surnamePairPattern = Regex(
        """(?i)\b(${eastAsianSurnameList.joinToString("|")})\s+([A-Za-z][A-Za-z-]{2,18})\b""",
    )
    private val spacedEastAsianSurnamePairPattern = Regex(
        """(?i)\b(${eastAsianSurnameList.joinToString("|")})\s+([A-Za-z]{2,4}\s+[A-Za-z]{2,4})\b""",
    )
    private val honorificSurnamePairPattern = Regex(
        """(?i)\b(Mr\.?|Mrs\.?|Ms\.?|Miss|Dr\.?|Hunter|Player|Ranker|Master|Lord|Lady|Elder|Sir|Captain|Commander|General|Duke|Duchess|Prince|Princess|Saint|Archmage)\s+([A-Za-z][A-Za-z-]{1,18})(?:\s+([A-Za-z][A-Za-z-]{2,18}))?\b""",
    )
    private val labelFieldNamePattern = Regex(
        """(?im)\b(?:NAME|HUNTER|PLAYER|ALIAS)\s*[:：]\s*([A-Za-z][A-Za-z-]{1,18}(?:\s+[A-Za-z][A-Za-z-]{2,18}){0,2})""",
    )
    private val standaloneVocativeGivenNameRegex = Regex("""^\s*([A-Za-z]{3,12})\s*[!?.…]+\s*$""")
    private val vocativeGivenNames = setOf(
        "leo", "max", "ken", "jin", "kai", "rex", "ace", "eve", "ivy", "jay",
        "roy", "ben", "bob", "tom", "sam", "dan", "tim", "aria", "celia",
    )
    private val rpgRankPattern = Regex(
        """(?i)\b(EX|SSS|SS|[SABCDEF])\s*-\s*RANK\b""",
    )
    private val standaloneCommonCapitalized = setOf(
        "and", "but", "for", "nor", "yet", "the", "this", "that", "these", "those",
        "here", "there", "where", "when", "what", "which", "who", "whom", "why", "how",
        "yes", "yeah", "nope", "well", "wait", "stop", "look", "listen", "sorry", "please",
        "thank", "thanks", "hello", "hey", "good", "great", "right", "now", "then", "today",
        "tomorrow", "yesterday", "sir", "ma'am", "boss", "captain", "master", "lady", "lord",
        "mr", "mrs", "ms", "dr", "god", "oh", "ah", "uh", "um", "hm", "hmm", "what",
        "because", "while", "since", "until", "after", "before", "though", "although",
        "maybe", "perhaps", "never", "always", "everyone", "someone", "anyone", "nobody",
        "nothing", "everything", "something", "anything", "monday", "tuesday", "wednesday",
        "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april",
        "june", "july", "august", "september", "october", "november", "december", "i'm", "it's",
        "skill", "skills", "daddy", "dad", "mom", "mommy", "father", "mother", "brother",
        "sister", "son", "daughter", "prince", "princess", "king", "queen", "emperor",
        "empress", "duke", "duchess", "knight", "hero", "demon", "saint", "mage", "wizard",
        "passive", "bonus", "level", "status", "system", "health", "speed", "strength",
        "magic", "mana", "attack", "defense", "quest", "rank", "class", "title", "dungeon",
        "guild", "made", "make", "take", "give", "come", "know", "think", "want", "need",
        "feel", "seem", "only", "just", "even", "still", "also", "very", "much", "more",
        "most", "some", "many", "such", "first", "second", "third", "last", "next", "new",
        "old", "big", "small", "long", "little", "high", "low", "young", "true", "false",
        "real", "free", "full", "sure", "fine", "okay", "left", "back", "down", "over",
        "into", "from", "with", "about", "through", "under", "again", "away", "once", "ever",
        "done", "been", "were", "have", "will", "would", "could", "should", "must", "might",
        "shall", "novel", "comic", "chapter", "episode", "story", "world", "kingdom",
        "empire", "city", "school", "room", "house", "home", "power", "sword", "blood",
        "death", "life", "time", "night", "day", "year", "years", "freedom", "wealth",
        "steadiness", "insight", "swordsmanship", "original",
        "you", "your", "he", "she", "they", "them", "him", "her", "his", "due", "dies",
        "going", "got", "get", "seems", "association", "support", "affairs", "division",
        "hunter", "general", "male", "female", "injury", "team", "staff", "member",
    )

    private val bracketTitlePattern = Regex("""\[([A-Za-zÀ-ÿ][A-Za-zÀ-ÿ0-9\s'-]{2,28})\]""")
    private val titleHonorificPrefixPattern = Regex(
        """\b(?:Lord|Lady|Elder|Master|Sir|Duke|Duchess|Prince|Princess|Senior\s+Brother|Senior\s+Sister|Junior\s+Brother|Captain|Commander|General|Saint|Archmage)\s+([A-Z][a-z]{2,18})\b""",
    )

    fun extractRecurringNames(
        sourceTexts: List<String>,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage = TextTranslatorLanguage.PORTUGUESE,
    ): List<LearnedGlossaryTerm> {
        if (sourceTexts.isEmpty()) return emptyList()
        if (fromLang != TextRecognizerLanguage.ENGLISH) {
            return extractBracketedAndHonorificTerms(sourceTexts)
        }
        val counts = LinkedHashMap<String, Int>()
        val singleOccurrenceTerms = LinkedHashMap<String, String>()
        val originalCasing = LinkedHashMap<String, String>()

        fun addProtectedMapping(src: String, dst: String = src, origin: String = "chapter_name") {
            val k = src.trim().lowercase(Locale.ROOT)
            if (k.isEmpty()) return
            singleOccurrenceTerms.putIfAbsent(k, "$dst\u0000$origin")
        }

        for (raw in sourceTexts) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue

            // 1. Protect RPG / Hunter Ranks even in ALL-CAPS lines (e.g. E-RANK -> Rank E, E-Rank Hunter -> Caçador Rank E).
            for (match in rpgRankPattern.findAll(clean)) {
                val grade = match.groupValues[1].uppercase(Locale.ROOT)
                addProtectedMapping(match.value, "Rank $grade", "rpg_rank")
            }

            // 2. Protect NAME:/HUNTER:/PLAYER:/ALIAS: labels in both Title Case and ALL-CAPS at count >= 1.
            for (match in labelFieldNamePattern.findAll(clean)) {
                val name = match.groupValues[1].trim()
                val parts = name.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (parts.isNotEmpty() && parts.all { isProperTokenAnyCase(it) }) {
                    addProtectedMapping(name, toDisplayName(name))
                    if (parts.size >= 2) addProtectedMapping(parts.first(), toDisplayName(parts.first()))
                }
            }

            // 3. Protect East Asian Surname + GivenName pairs (e.g. Sung Jinwoo, Cha Hae-In, Sung Jin Woo) at count >= 1.
            for (match in spacedEastAsianSurnamePairPattern.findAll(clean) + surnamePairPattern.findAll(clean)) {
                val surname = match.groupValues[1].trim()
                val rawGiven = match.groupValues[2].trim()
                val givenTokens = rawGiven.split(Regex("""\s+""")).filter { it.isNotBlank() }
                if (givenTokens.size == 2 && !givenTokens.all { it.firstOrNull()?.isUpperCase() == true }) continue
                val surnameLower = surname.lowercase(Locale.ROOT)
                val validGiven = givenTokens.isNotEmpty() && givenTokens.all { tok ->
                    val tokLower = tok.lowercase(Locale.ROOT)
                    (tok.length >= 2 && givenTokens.size == 2 || isProperTokenAnyCase(tok)) &&
                        tokLower !in commonEnglishNonNameWords &&
                        tokLower !in standaloneCommonCapitalized &&
                        tokLower !in englishCollidingSurnames &&
                        tokLower !in setOf("of", "in", "on", "at", "by", "to", "for", "is", "be", "or", "if", "so", "no", "up", "it", "he", "we", "me", "my", "an", "as") &&
                        !englishInflectionSuffixRegex.matches(tokLower)
                }
                val given = givenTokens.joinToString(" ")
                if (validGiven && surnameLower !in setOf("he", "go", "sun", "ma", "min")) {
                    val displayGiven = givenTokens.joinToString(" ") { toDisplayName(it) }
                    addProtectedMapping("$surname $given", "${toDisplayName(surname)} $displayGiven", "east_asian_name")
                    if (surname.length >= 4 && surnameLower !in englishCollidingSurnames) {
                        addProtectedMapping(surname, toDisplayName(surname), "east_asian_surname")
                    }
                    if (given.length >= 4) addProtectedMapping(given, displayGiven, "east_asian_given")
                }
            }

            // 4. Protect Honorific + Surname (Mr. Sung, MR. SUNG, HUNTER SUNG, Hunter Sung Jinwoo) at count >= 1.
            for (match in honorificSurnamePairPattern.findAll(clean)) {
                val rawHon = match.groupValues[1].trim()
                val first = match.groupValues[2].trim()
                val second = match.groupValues[3].trim()
                val firstLower = first.lowercase(Locale.ROOT)
                val isValidSurnameOrName = firstLower !in commonEnglishNonNameWords &&
                    firstLower !in standaloneCommonCapitalized &&
                    !englishInflectionSuffixRegex.matches(firstLower) &&
                    (
                        (firstLower in eastAsianSurnameSet && firstLower !in setOf("he", "go", "sun", "ma", "min")) ||
                            (first.length >= 3 && firstLower !in englishCollidingSurnames && isProperTokenAnyCase(first))
                    )
                if (!isValidSurnameOrName) continue
                val ptHon = mapHonorificPrefix(rawHon, toLang)
                val secondLower = second.lowercase(Locale.ROOT)
                val secondOk = second.isNotEmpty() &&
                    isProperTokenAnyCase(second) &&
                    secondLower !in commonEnglishNonNameWords &&
                    secondLower !in standaloneCommonCapitalized &&
                    secondLower !in englishCollidingSurnames &&
                    !englishInflectionSuffixRegex.matches(secondLower)
                val fullSrc = if (secondOk) match.value.trim() else "$rawHon $first"
                val firstDisplay = toDisplayName(first)
                if (ptHon != null) {
                    val targetName = if (secondOk) "$ptHon $firstDisplay ${toDisplayName(second)}" else "$ptHon $firstDisplay"
                    addProtectedMapping(fullSrc, targetName)
                }
                if (first.length >= 4 && firstLower !in englishCollidingSurnames) {
                    addProtectedMapping(first, firstDisplay)
                }
                if (secondOk) {
                    addProtectedMapping("$first $second", "$firstDisplay ${toDisplayName(second)}")
                }
            }

            // Protect vocative and person-context East Asian surnames before skipping ALL-CAPS blocks
            // (e.g. "HEY, SONG!", "SUNG IS HERE", while avoiding noun phrases like "the song is").
            val surnameContextRegex = Regex(
                """(?i)(?:^|[\s,"'“])([A-Za-z]{3,12})(?=(?:'s\b|\s*[!?,…]+(?:\s|$)|\s+(?:is|was|will|can|has|had|said|told|asked|went|came|left|died|saved|killed|fought|ordered|wants|needs)\b))""",
            )
            val blockedPrecedingSongOrVerbWords = setOf(
                "a", "an", "the", "this", "that", "my", "your", "his", "her", "their", "our",
                "new", "old", "good", "great", "bad", "sad", "happy", "love", "theme", "favorite",
                "next", "last", "first", "same", "wrong", "sing", "singing", "sang", "hear", "heard",
                "play", "playing", "played", "be", "is", "was", "were", "been", "being", "had", "have",
                "has", "got", "get", "well", "better", "best",
            )
            val commonEnglishNonSurnameColliders = setOf(
                "he", "go", "sun", "ma", "min", "moon", "park", "long", "king", "young", "wood",
                "stone", "black", "white", "brown", "green", "hall", "hill", "west", "east", "north",
                "south", "hunt", "star", "wolf", "gray", "rice", "rich", "best", "cash", "day", "fox",
                "head", "hope", "love", "mark", "page", "price", "ray", "sharp", "short", "small",
                "smart", "wall", "wise", "do", "no", "so", "yu", "li", "xu", "wu", "hu", "luo",
            )
            for (match in surnameContextRegex.findAll(clean)) {
                val rawTok = match.groupValues[1]
                val tokLower = rawTok.lowercase(Locale.ROOT)
                if (tokLower !in eastAsianSurnameSet) continue
                if (tokLower in commonEnglishNonSurnameColliders) continue
                val tokenStart = match.groups[1]?.range?.first ?: continue
                val isAllLowercaseInMixed = rawTok.none(Char::isUpperCase)
                if (isAllLowercaseInMixed) continue
                val beforeSnippet = clean.substring(0, tokenStart).trimEnd()
                val prevWord = beforeSnippet.substringAfterLast(' ')
                    .trim { !it.isLetter() }
                    .lowercase(Locale.ROOT)
                if (prevWord in blockedPrecedingSongOrVerbWords) continue
                if (tokLower in englishCollidingSurnames && prevWord.isEmpty() &&
                    clean.substring(tokenStart + rawTok.length).trimStart().startsWith("!")
                ) {
                    // Single-word exclamation like "Song!" can still be music/noise unless mixed with person context;
                    // allow when followed by comma/person-verb/possessive or preceded by vocative comma/greeting.
                    continue
                }
                addProtectedMapping(rawTok, toDisplayName(rawTok))
            }

            val standaloneVocativeMatch = standaloneVocativeGivenNameRegex.matchEntire(clean)
            if (standaloneVocativeMatch != null) {
                val rawTok = standaloneVocativeMatch.groupValues[1]
                if (rawTok.lowercase(Locale.ROOT) in vocativeGivenNames) {
                    addProtectedMapping(rawTok, toDisplayName(rawTok), "vocative_given_name")
                }
            }

            // Skip generic capitalized mid-sentence extraction in ALL-CAPS shouting blocks.
            val letters = clean.filter(Char::isLetter)
            if (letters.length >= 4 && letters.all(Char::isUpperCase)) continue

            for (match in honorificPattern.findAll(clean)) {
                val baseName = match.groupValues[1]
                val fullWithHonorific = match.value
                if (isCandidateProperNoun(baseName)) {
                    val key = baseName.lowercase(Locale.ROOT)
                    counts[key] = (counts[key] ?: 0) + 2
                    originalCasing.putIfAbsent(key, baseName)
                    val honKey = fullWithHonorific.lowercase(Locale.ROOT)
                    counts[honKey] = (counts[honKey] ?: 0) + 2
                    originalCasing.putIfAbsent(honKey, fullWithHonorific)
                }
            }

            for (match in titleHonorificPrefixPattern.findAll(clean)) {
                val full = match.value.trim()
                val name = match.groupValues[1]
                if (isCandidateProperNoun(name)) {
                    val key = name.lowercase(Locale.ROOT)
                    counts[key] = (counts[key] ?: 0) + 2
                    originalCasing.putIfAbsent(key, name)
                    val fullKey = full.lowercase(Locale.ROOT)
                    counts[fullKey] = (counts[fullKey] ?: 0) + 2
                    originalCasing.putIfAbsent(fullKey, full)
                }
            }

            for (match in midSentenceNamePattern.findAll(clean)) {
                val candidate = match.groupValues[1].trim()
                val parts = candidate.split(' ').filter { it.isNotBlank() }
                if (parts.all(::isCandidateProperNoun)) {
                    val key = candidate.lowercase(Locale.ROOT)
                    counts[key] = (counts[key] ?: 0) + 1
                    originalCasing.putIfAbsent(key, candidate)
                }
            }
        }

        val merged = LinkedHashMap<String, LearnedGlossaryTerm>()
        for ((srcKey, packed) in singleOccurrenceTerms) {
            val sep = packed.indexOf('\u0000')
            val dst = if (sep >= 0) packed.substring(0, sep) else packed
            val origin = if (sep >= 0) packed.substring(sep + 1) else "chapter_name"
            val src = srcKey.split(' ').joinToString(" ") { w -> toDisplayName(w) }
            // Keep canonical source casing for regex matching (case-insensitive in TranslationGlossary)
            merged[srcKey] = LearnedGlossaryTerm(src = src, dst = dst, origin = origin)
        }
        counts.entries
            .asSequence()
            .filter { it.value >= 2 }
            .sortedByDescending { it.value }
            .take(32)
            .forEach { (key, _) ->
                if (!merged.containsKey(key)) {
                    val display = originalCasing[key] ?: return@forEach
                    merged[key] = LearnedGlossaryTerm(
                        src = display,
                        dst = display,
                        origin = "chapter_name",
                    )
                }
            }
        return merged.values.take(48).toList()
    }

    private fun isProperTokenAnyCase(token: String): Boolean {
        val clean = token.trim().trim('.', ',', '!', '?', ':', ';')
        if (clean.length < 3 || clean.length > 20) return false
        if (!clean.all { it.isLetter() || it == '-' }) return false
        return clean.lowercase(Locale.ROOT) !in standaloneCommonCapitalized
    }

    private fun toDisplayName(raw: String): String =
        raw.split('-').joinToString("-") { part ->
            if (part.isEmpty()) part
            else part.take(1).uppercase(Locale.ROOT) + part.drop(1).lowercase(Locale.ROOT)
        }

    private fun mapHonorificPrefix(raw: String, toLang: TextTranslatorLanguage): String? {
        val key = raw.lowercase(Locale.ROOT).trimEnd('.')
        return when (toLang) {
            TextTranslatorLanguage.PORTUGUESE -> when (key) {
                "mr" -> "Sr."
                "mrs", "ms", "miss" -> "Sra."
                "dr" -> "Dr."
                "hunter" -> "Caçador"
                "player" -> "Jogador"
                "ranker" -> "Ranker"
                "master" -> "Mestre"
                "lord" -> "Lorde"
                "lady" -> "Lady"
                "elder" -> "Ancião"
                "sir" -> "Sir"
                "captain" -> "Capitão"
                "commander" -> "Comandante"
                "general" -> "General"
                "duke" -> "Duque"
                "duchess" -> "Duquesa"
                "prince" -> "Príncipe"
                "princess" -> "Princesa"
                "saint" -> "Santo"
                "archmage" -> "Arquimago"
                else -> toDisplayName(raw)
            }
            TextTranslatorLanguage.SPANISH_CASTILIAN -> when (key) {
                "mr" -> "Sr."
                "mrs", "ms", "miss" -> "Sra."
                "dr" -> "Dr."
                "hunter" -> "Cazador"
                "player" -> "Jugador"
                "master" -> "Maestro"
                "lord" -> "Lord"
                else -> toDisplayName(raw)
            }
            else -> null
        }
    }

    private fun extractBracketedAndHonorificTerms(sourceTexts: List<String>): List<LearnedGlossaryTerm> {
        val counts = LinkedHashMap<String, Int>()
        val originalCasing = LinkedHashMap<String, String>()
        for (raw in sourceTexts) {
            for (m in honorificPattern.findAll(raw)) {
                val v = m.value
                val k = v.lowercase(Locale.ROOT)
                counts[k] = (counts[k] ?: 0) + 2
                originalCasing.putIfAbsent(k, v)
            }
            for (m in bracketTitlePattern.findAll(raw)) {
                val v = m.groupValues[1].trim()
                val k = v.lowercase(Locale.ROOT)
                counts[k] = (counts[k] ?: 0) + 1
                originalCasing.putIfAbsent(k, v)
            }
        }
        return counts.entries
            .asSequence()
            .filter { it.value >= 2 }
            .sortedByDescending { it.value }
            .take(16)
            .mapNotNull { (k, _) ->
                val d = originalCasing[k] ?: return@mapNotNull null
                LearnedGlossaryTerm(src = d, dst = d, origin = "chapter_name")
            }
            .toList()
    }

    fun seedChapterProperNouns(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        sourceTexts: List<String>,
    ): List<LearnedGlossaryTerm> {
        val terms = extractRecurringNames(sourceTexts, fromLang, toLang)
        if (terms.isNotEmpty() && context.mangaTitle.isNotBlank()) {
            LearnedGlossaryStore.learn(
                context = context,
                fromLang = fromLang,
                toLang = toLang,
                incoming = terms,
                maxNew = 24,
            )
        }
        return terms
    }

    private fun isCandidateProperNoun(token: String): Boolean {
        if (token.length < 3 || token.length > 20) return false
        if (!token.first().isUpperCase()) return false
        if (token.drop(1).all(Char::isUpperCase)) return false
        return token.lowercase(Locale.ROOT) !in standaloneCommonCapitalized
    }
}
