package eu.kanade.tachiyomi.data.telegram

import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipFile

enum class TelegramChatKind {
    UNKNOWN,
    CHANNEL,
    BASIC_GROUP,
    SUPERGROUP,
    FORUM_GROUP,
}

enum class TelegramImportScope {
    SINGLE_TOPIC,
    SELECTED_TOPICS,
    FULL_GROUP_TOPICS,
    DEDICATED_SINGLE_WORK,
    MULTI_WORK_AUTO,
    MANUAL,
}

enum class MetadataOrigin {
    UNKNOWN,
    TOPIC_MESSAGE,
    CATALOG_MENU,
    FILENAME_INFERRED,
    USER_EDITED,
}

data class ExtractedDocInfo(
    val seriesTitle: String,
    val displayChapterTitle: String,
    val chapterStart: Float,
    val chapterEnd: Float? = null,
    val volumeNumber: Float? = null,
    val isRange: Boolean = false,
    val isAmbiguousSeries: Boolean = false,
    val formatExt: String = "",
    val mediaHint: String = "MANGA",
    val languageHint: String = "",
    val groupTag: String = "",
)

data class ExtractedTopicMetadata(
    val title: String,
    val description: String = "",
    val author: String = "",
    val artist: String = "",
    val genres: List<String> = emptyList(),
    val status: Int = SManga.UNKNOWN,
    val language: String = "",
    val year: Int? = null,
    val mediaType: String = "MANGA",
    val expectedChapters: Int? = null,
    val isAdult: Boolean = false,
    val isMenuOrAdmin: Boolean = false,
    val origin: MetadataOrigin = MetadataOrigin.UNKNOWN,
)

data class InternalSubChapter(
    val title: String,
    val chapterNumber: Float,
    val internalPath: String,
    val isNestedArchive: Boolean,
)

data class ArchiveInspectionResult(
    val isValid: Boolean,
    val hasInternalChapterSplit: Boolean,
    val subChapters: List<InternalSubChapter> = emptyList(),
    val loosePageCount: Int = 0,
    val comicSeries: String = "",
    val comicTitle: String = "",
    val comicSummary: String = "",
    val comicWriter: String = "",
    val comicPenciller: String = "",
    val comicGenres: List<String> = emptyList(),
    val errorReason: String? = null,
)

/**
 * Pure local classification, filename/caption parser, forum topic metadata parser,
 * and archive security validator for Telegram Extension. Runs strictly off the main thread.
 */
object TelegramDocumentClassifier {

    const val MAX_ARCHIVE_ENTRIES = 30_000
    const val MAX_UNCOMPRESSED_BYTES = 8_000_000_000L // 8 GB safety ceiling for multi-chapter anthologies
    const val MAX_SINGLE_ENTRY_BYTES = 150_000_000L
    const val MAX_COMPRESSION_RATIO = 120L

    private val SUPPORTED_EXT = setOf("cbz", "zip", "pdf", "epub")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")

    // Precompiled Regexes — zero per-call allocation during batch indexing.
    private val TAG_HASH_REGEX = Regex("""#\S+""")
    private val TAG_MENTION_REGEX = Regex("""@[A-Za-z0-9_]{3,}""")
    private val BRACKET_TAG_REGEX = Regex("""\[(?:scan|raw|pt-?br|pt|en|es|hd|hq|full|complete|completo|v\d+|dl|web|digital)[^\]]*]""", RegexOption.IGNORE_CASE)
    private val PAREN_TAG_REGEX = Regex("""\((?:pt-?br|en|es|raw|full|completo|digital|hd|cbr|cbz|pdf|epub)[^)]*\)""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val DIACRITICS_REGEX = Regex("""[\p{InCombiningDiacriticalMarks}]""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

    // Prefix patterns: "Cap. 01-20 Ichi the Witch", "Capítulos 01 ao 100 - Solo Leveling", "Cap. 01-1952 Renegade Immortal"
    private val PREFIX_RANGE_REGEX = Regex(
        """^(?:cap(?:[íi]tulos?)?|ch(?:apters?)?|ep(?:is[óo]dios?)?|vols?\.?|volumes?)?\.?\s*(\d+(?:[.,]\d+)?)\s*(?:-|–|—|\bao\b|\ba\b|\bto\b)\s*(\d+(?:[.,]\d+)?)\b\s*[-–—:]*\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val PREFIX_SINGLE_REGEX = Regex(
        """^(?:cap(?:[íi]tulo)?|ch(?:apter)?|ep(?:is[óo]dio)?|c|#)\.?\s*(\d+(?:[.,]\d+)?)\b\s*[-–—:]*\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    // Suffix patterns: "Solo Leveling - Capítulos 01 ao 100", "Sequestrando Dragões01-61", "O Suporte Faz Tudo 01 a 55"
    private val SUFFIX_KEYWORD_RANGE_REGEX = Regex(
        """^(.*?)(?:[-–—:\s]+)(?:cap(?:[íi]tulos?)?|ch(?:apters?)?|ep(?:is[óo]dios?)?)\.?\s*(\d+(?:[.,]\d+)?)\s*(?:-|–|—|\bao\b|\ba\b|\bto\b)\s*(\d+(?:[.,]\d+)?)\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SUFFIX_GLUED_OR_SPACED_RANGE_REGEX = Regex(
        """^(.*?[A-Za-zÀ-ÿ])[\s._-]*(\d{1,4}(?:[.,]\d+)?)\s*(?:-|–|—|\bao\b|\ba\b|\bto\b)\s*(\d{1,4}(?:[.,]\d+)?)\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SUFFIX_KEYWORD_SINGLE_REGEX = Regex(
        """^(.*?)(?:[-–—:\s]+)(?:cap(?:[íi]tulo)?|ch(?:apter)?|ep(?:is[óo]dio)?|c|#)\.?\s*(\d+(?:[.,]\d+)?)\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SUFFIX_SPECIAL_REGEX = Regex(
        """^(.*?)(?:[-–—:\s]+)(extras?|side\s*story|pr[óo]logo|prologue|ep[íi]logo|epilogue|one[\s-]?shot)\b(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val SUFFIX_TRAIL_NUM_REGEX = Regex("""^(.*?[A-Za-zÀ-ÿ])\s*(?:[-–—]\s*|#)(\d{1,4}(?:[.,]\d+)?)\s*$""")
    private val VOLUME_REGEX = Regex("""\b(?:vol(?:ume)?|v)\.?\s*(\d+(?:[.,]\d+)?)\b""", RegexOption.IGNORE_CASE)
    private val PURE_NUMBER_ONLY_REGEX = Regex("""^\d+(?:[.,]\d+)?$""")

    // Caption metadata patterns
    private val LEADING_DECOR_REGEX = Regex("""^[^\p{L}\p{N}#@]+""")
    private val DIVIDER_LINE_REGEX = Regex("""^[═─━\-_*=~•·.\s]{4,}$""")
    private val URL_TOKEN_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val MENU_LINK_REGEX = Regex("""https?://t\.me/(?:c/\d+|[A-Za-z0-9_]{3,})/(\d+)(?:\?\S*)?""", RegexOption.IGNORE_CASE)
    private val CAPTION_KEY_VALUE_REGEX = Regex(
        """^(t[íi]tulo|nome|obra|title|manhwa|mang[áa]|manhua|novel|light\s*novel|web\s*novel|webtoon|hq|quadrinho|autor|author|roteiro|arte|artista|artist|desenho|g[êe]neros?|genres?|tags?|ano|lan[çc]amento|year|idioma|language|status|situa[çc][ãa]o|cap[íi]tulos?|chapters?|sinopse|descri[çc][ãa]o|synopsis|description|media|tipo)\s*:\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val ADMIN_OR_MENU_NAMES = setOf(
        "general",
        "geral",
        "chat",
        "chat geral",
        "bate papo",
        "regras",
        "rules",
        "avisos",
        "aviso",
        "anuncios",
        "menu",
        "menus",
        "catalogo",
        "indice",
        "index",
        "menu mangas",
        "menu manhwas",
        "menu manhwas 18",
        "menu manhwa",
        "menu novels",
        "menu animes",
        "pedidos",
        "requests",
        "suporte",
        "off topic",
    )

    private val MENU_PREFIX_NAMES = listOf(
        "menu ",
        "indice ",
        "index ",
        "catalogo ",
        "regras ",
        "rules ",
        "avisos ",
        "aviso ",
        "anuncios ",
        "pedidos ",
        "requests ",
    )

    fun isSupportedDocument(fileName: String, mimeType: String = ""): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in SUPPORTED_EXT) return true
        return mimeType.equals("application/pdf", true) ||
            mimeType.equals("application/epub+zip", true) ||
            mimeType.equals("application/vnd.comicbook+zip", true)
    }

    fun normalizeSearchKey(raw: String): String {
        if (raw.isBlank()) return ""
        val nfkd = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        return DIACRITICS_REGEX.replace(nfkd, "")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    fun normalizeSeriesKey(raw: String): String = normalizeSearchKey(raw)

    fun isAdminOrMenuTopicName(topicName: String): Boolean {
        val norm = normalizeSearchKey(topicName)
        if (norm.isBlank()) return false
        if (norm in ADMIN_OR_MENU_NAMES) return true
        return MENU_PREFIX_NAMES.any { norm.startsWith(it) }
    }

    fun extractDocInfo(
        fileName: String,
        caption: String = "",
        topicName: String? = null,
    ): ExtractedDocInfo {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val rawBase = if (fileName.contains('.')) fileName.substringBeforeLast('.') else fileName

        val hashTags = TAG_HASH_REGEX.findAll(rawBase).map { it.value }.toList()
        val langHint = detectLanguageHint("$rawBase $caption")

        val working = rawBase
            .replace('_', ' ')
            .let { TAG_HASH_REGEX.replace(it, " ") }
            .let { TAG_MENTION_REGEX.replace(it, " ") }
            .let { BRACKET_TAG_REGEX.replace(it, " ") }
            .let { PAREN_TAG_REGEX.replace(it, " ") }
            .let { MULTI_SPACE_REGEX.replace(it, " ") }
            .trim(' ', '-', '–', '—', ':', '|')

        val volMatch = VOLUME_REGEX.find(working)
        val volNum = volMatch?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()

        var series = ""
        var chStart = -1f
        var chEnd: Float? = null
        var isRange = false
        var specialLabel = ""

        val pureNumMatch = PURE_NUMBER_ONLY_REGEX.matchEntire(working)
        if (pureNumMatch != null) {
            chStart = working.replace(',', '.').toFloatOrNull() ?: -1f
        } else {
            val suffixKeywordRange = SUFFIX_KEYWORD_RANGE_REGEX.matchEntire(working)
            val prefixRange = PREFIX_RANGE_REGEX.matchEntire(working)
            val suffixKeywordSingle = SUFFIX_KEYWORD_SINGLE_REGEX.matchEntire(working)
            val prefixSingle = PREFIX_SINGLE_REGEX.matchEntire(working)
            val suffixGluedRange = SUFFIX_GLUED_OR_SPACED_RANGE_REGEX.matchEntire(working)
            val suffixSpecial = SUFFIX_SPECIAL_REGEX.matchEntire(working)
            val suffixTrailNum = SUFFIX_TRAIL_NUM_REGEX.matchEntire(working)

            when {
                suffixKeywordRange != null -> {
                    series = cleanSeriesCandidate(suffixKeywordRange.groupValues[1])
                    chStart = suffixKeywordRange.groupValues[2].replace(',', '.').toFloatOrNull() ?: -1f
                    chEnd = suffixKeywordRange.groupValues[3].replace(',', '.').toFloatOrNull()
                    isRange = chEnd != null && chEnd >= chStart
                }
                prefixRange != null && (prefixRange.groupValues[1].isNotBlank()) -> {
                    chStart = prefixRange.groupValues[1].replace(',', '.').toFloatOrNull() ?: -1f
                    chEnd = prefixRange.groupValues[2].replace(',', '.').toFloatOrNull()
                    series = cleanSeriesCandidate(prefixRange.groupValues[3])
                    isRange = chEnd != null && chEnd >= chStart
                }
                suffixGluedRange != null -> {
                    series = cleanSeriesCandidate(suffixGluedRange.groupValues[1])
                    chStart = suffixGluedRange.groupValues[2].replace(',', '.').toFloatOrNull() ?: -1f
                    chEnd = suffixGluedRange.groupValues[3].replace(',', '.').toFloatOrNull()
                    isRange = chEnd != null && chEnd >= chStart
                }
                suffixKeywordSingle != null -> {
                    series = cleanSeriesCandidate(suffixKeywordSingle.groupValues[1])
                    chStart = suffixKeywordSingle.groupValues[2].replace(',', '.').toFloatOrNull() ?: -1f
                }
                prefixSingle != null -> {
                    chStart = prefixSingle.groupValues[1].replace(',', '.').toFloatOrNull() ?: -1f
                    series = cleanSeriesCandidate(prefixSingle.groupValues[2])
                }
                suffixSpecial != null -> {
                    series = cleanSeriesCandidate(suffixSpecial.groupValues[1])
                    specialLabel = suffixSpecial.groupValues[2].trim()
                }
                suffixTrailNum != null -> {
                    series = cleanSeriesCandidate(suffixTrailNum.groupValues[1])
                    chStart = suffixTrailNum.groupValues[2].replace(',', '.').toFloatOrNull() ?: -1f
                }
                else -> {
                    series = cleanSeriesCandidate(working)
                }
            }
        }

        // Caption fallback ONLY if filename lacked a series name and caption carries an explicit work label
        if (series.isBlank() && caption.isNotBlank()) {
            val captionMeta = parseTopicPresentation(listOf(caption), fallbackTopicTitle = "")
            if (captionMeta.title.isNotBlank() && !captionMeta.title.matches(PURE_NUMBER_ONLY_REGEX)) {
                series = captionMeta.title
            }
        }

        // If inside a dedicated forum topic with a known non-admin title, that title owns unambiguous context
        val usableTopicName = topicName?.takeIf { it.isNotBlank() && !isAdminOrMenuTopicName(it) }
        val isAmbiguous = series.length < 3 || series.none { it.isLetter() }
        val finalSeries = when {
            !usableTopicName.isNullOrBlank() -> usableTopicName
            !isAmbiguous -> series
            else -> ""
        }

        val mediaHint = if (ext == "epub") "NOVEL" else "MANGA"

        val displayChapterTitle = formatChapterDisplayLabel(
            rawBase = working,
            series = finalSeries,
            chapterStart = chStart,
            chapterEnd = chEnd,
            volumeNumber = volNum,
            isRange = isRange,
            specialLabel = specialLabel,
        )

        return ExtractedDocInfo(
            seriesTitle = finalSeries,
            displayChapterTitle = displayChapterTitle,
            chapterStart = chStart,
            chapterEnd = chEnd,
            volumeNumber = volNum,
            isRange = isRange,
            isAmbiguousSeries = isAmbiguous && usableTopicName == null,
            formatExt = ext,
            mediaHint = mediaHint,
            languageHint = langHint,
            groupTag = hashTags.firstOrNull().orEmpty(),
        )
    }

    fun parseTopicPresentation(
        messageTexts: List<String>,
        fallbackTopicTitle: String,
    ): ExtractedTopicMetadata {
        val isMenu = isAdminOrMenuTopicName(fallbackTopicTitle)
        var title = fallbackTopicTitle.trim()
        var author = ""
        var artist = ""
        var language = ""
        var year: Int? = null
        var expectedChapters: Int? = null
        var status = SManga.UNKNOWN
        val genres = mutableListOf<String>()
        val descLines = mutableListOf<String>()
        var inSynopsisBlock = false
        var isAdult = fallbackTopicTitle.contains("+18") || fallbackTopicTitle.contains("18+")
        var foundStructuredMeta = false

        val hashtags = mutableListOf<String>()
        var explicitMediaType: String? = null
        val combinedLines = messageTexts
            .flatMap { it.lines() }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (rawLine in combinedLines) {
            if (DIVIDER_LINE_REGEX.matches(rawLine)) {
                inSynopsisBlock = false
                continue
            }
            val line = rawLine.replace(LEADING_DECOR_REGEX, "").trim()
            if (line.isEmpty()) continue
            if (line.contains("+18") || line.contains("nsfw", ignoreCase = true) || line.contains("adulto", ignoreCase = true)) {
                isAdult = true
            }
            if (line.startsWith("#")) {
                inSynopsisBlock = false
                TAG_HASH_REGEX.findAll(line).forEach { m ->
                    val cleanedTag = m.value.removePrefix("#").trim(',', '.', ';', ':')
                    if (cleanedTag.length >= 2 && !cleanedTag.matches(PURE_NUMBER_ONLY_REGEX)) {
                        hashtags.add(cleanedTag.replace('_', ' '))
                    }
                }
                continue
            }
            val kv = CAPTION_KEY_VALUE_REGEX.matchEntire(line)
            if (kv != null) {
                val key = normalizeSearchKey(kv.groupValues[1])
                val value = kv.groupValues[2].trim()
                inSynopsisBlock = false
                foundStructuredMeta = true
                when (key) {
                    "titulo", "nome", "obra", "title", "manhwa", "manga", "manhua", "novel", "light novel", "web novel", "webtoon", "hq", "quadrinho" -> {
                        if (value.isNotBlank() && !value.matches(PURE_NUMBER_ONLY_REGEX)) {
                            title = value
                        }
                        if (key in setOf("novel", "light novel", "web novel")) {
                            explicitMediaType = "NOVEL"
                        } else if (key in setOf("manhwa", "manga", "manhua", "webtoon", "hq", "quadrinho")) {
                            explicitMediaType = explicitMediaType ?: "MANGA"
                        }
                    }
                    "autor", "author", "roteiro" -> if (value.isNotBlank()) author = value
                    "arte", "artista", "artist", "desenho" -> if (value.isNotBlank()) artist = value
                    "generos", "genero", "genres", "genre", "tags", "tag" -> {
                        genres += value.split(',', '|', '•', '/', ';')
                            .map { it.trim().removePrefix("#").trim() }
                            .filter { it.isNotBlank() && !it.matches(PURE_NUMBER_ONLY_REGEX) }
                    }
                    "ano", "lancamento", "year" -> {
                        year = Regex("""\b(19\d{2}|20\d{2})\b""").find(value)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    "idioma", "language" -> if (value.isNotBlank()) language = value
                    "capitulo", "capitulos", "chapter", "chapters" -> {
                        expectedChapters = Regex("""(\d+)""").find(value)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    "status", "situacao" -> {
                        status = parseStatusString(value)
                    }
                    "media", "tipo" -> {
                        val normMedia = normalizeSearchKey(value)
                        if (normMedia.contains("novel")) explicitMediaType = "NOVEL"
                    }
                    "sinopse", "descricao", "synopsis", "description" -> {
                        inSynopsisBlock = true
                        if (value.isNotBlank()) descLines.add(value)
                    }
                }
            } else if (inSynopsisBlock) {
                if (!line.startsWith("#") && !line.startsWith("http", ignoreCase = true) && !DIVIDER_LINE_REGEX.matches(rawLine)) {
                    descLines.add(rawLine)
                } else {
                    inSynopsisBlock = false
                }
            }
        }
        if (hashtags.isNotEmpty()) {
            genres += hashtags
        }

        // If no explicit "Sinopse:" label existed, grab longest informative paragraph (>60 chars) as synopsis if present.
        if (descLines.isEmpty()) {
            val candidateParagraphs = combinedLines.filter { line ->
                line.length >= 60 &&
                    !line.startsWith("#") &&
                    !line.startsWith("http", ignoreCase = true) &&
                    CAPTION_KEY_VALUE_REGEX.matchEntire(line) == null
            }
            if (candidateParagraphs.isNotEmpty()) {
                descLines.addAll(candidateParagraphs.take(3))
            }
        }

        val mediaType = explicitMediaType ?: when {
            containsAny(combinedLines, listOf("novel", "light novel", "web novel")) -> "NOVEL"
            else -> "MANGA"
        }

        val origin = when {
            foundStructuredMeta || descLines.isNotEmpty() -> MetadataOrigin.TOPIC_MESSAGE
            fallbackTopicTitle.isNotBlank() -> MetadataOrigin.TOPIC_MESSAGE
            else -> MetadataOrigin.UNKNOWN
        }

        return ExtractedTopicMetadata(
            title = title,
            description = descLines.joinToString("\n\n").trim(),
            author = author,
            artist = artist,
            genres = genres.distinct(),
            status = status,
            language = language,
            year = year,
            mediaType = mediaType,
            expectedChapters = expectedChapters,
            isAdult = isAdult || genres.any { g ->
                val ng = normalizeSearchKey(g)
                ng in setOf("18", "adult", "adulto", "hentai", "erotico", "smut")
            },
            isMenuOrAdmin = isMenu,
            origin = origin,
        )
    }

    /**
     * Parses Menu/Index photo captions such as:
     * "O Psicopata do Murim\nhttps://t.me/LeitoresSuperiores/17462"
     * returning `(topicId, cleanedTitle)` when a valid Telegram topic link is present.
     */
    fun parseMenuCoverLink(caption: String): Pair<Int, String>? {
        if (caption.isBlank()) return null
        val match = MENU_LINK_REGEX.find(caption) ?: return null
        val topicId = match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it > 1 } ?: return null
        val cleanedLines = caption
            .lines()
            .map { it.replace(URL_TOKEN_REGEX, "").replace(LEADING_DECOR_REGEX, "").trim() }
            .filter { it.isNotBlank() && !DIVIDER_LINE_REGEX.matches(it) && !it.startsWith("#") }
        val title = cleanedLines.firstOrNull { line ->
            line.length >= 2 && !line.matches(PURE_NUMBER_ONLY_REGEX)
        } ?: return null
        return topicId to title
    }

    /**
     * Validates image magic bytes so non-image attachments or corrupted payloads never render as comic pages.
     */
    fun isValidImageHeader(bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (length < 4) return false
        // JPEG: FF D8 FF
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return true
        // PNG: 89 50 4E 47
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return true
        // GIF87a / GIF89a
        if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) return true
        // WEBP: RIFF....WEBP
        if (length >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return true
        // BMP: BM
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) return true
        // AVIF / HEIC ftyp box at offset 4
        if (length >= 12 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() && bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) return true
        return false
    }

    fun isSafeArchiveEntryPath(entryName: String): Boolean {
        if (entryName.isBlank()) return false
        if (entryName.contains('\u0000') || entryName.contains('\\')) return false
        if (entryName.startsWith("/")) return false
        val firstSegment = entryName.substringBefore('/')
        if (firstSegment.contains(':')) return false
        val parts = entryName.split('/')
        return parts.any { it.isNotBlank() } && parts.none { it == ".." || it == "." }
    }

    /**
     * Resolves an archive leaf name strictly inside [extractDir], neutralizing traversal
     * sequences, directory-prefix collisions, and symbolic link escapes.
     */
    fun resolveSafeExtractFile(extractDir: File, rawFileName: String): File {
        if (Files.isSymbolicLink(extractDir.toPath())) {
            throw SecurityException("Symbolic link extraction directory is not allowed")
        }
        val leaf = rawFileName
            .replace('\\', '/')
            .substringAfterLast('/')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (leaf.isBlank() || leaf == "." || leaf == ".." || rawFileName.contains('\u0000')) {
            throw SecurityException("Unsafe archive entry name")
        }
        val canonicalBase = extractDir.canonicalFile
        val basePath = canonicalBase.toPath().normalize()
        val candidate = File(canonicalBase, leaf)
        val candidatePath = candidate.toPath().normalize()
        val canonicalTarget = candidate.canonicalFile
        val basePrefix = canonicalBase.canonicalPath + File.separator
        if (!candidatePath.startsWith(basePath) ||
            candidatePath == basePath ||
            !canonicalTarget.canonicalPath.startsWith(basePrefix) ||
            Files.isSymbolicLink(candidate.toPath()) ||
            Files.isSymbolicLink(canonicalTarget.toPath())
        ) {
            throw SecurityException("Archive entry escapes extraction directory")
        }
        return canonicalTarget
    }

    /**
     * Safely inspects a downloaded CBZ/ZIP archive for ZipBombs, ZipSlip, ComicInfo.xml,
     * and trustworthy internal chapter divisions (nested archives or chapter subdirectories).
     */
    fun inspectZipArchiveSafely(file: File): ArchiveInspectionResult {
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return ArchiveInspectionResult(isValid = false, hasInternalChapterSplit = false, errorReason = "MISSING_FILE")
        }
        return runCatching {
            ZipFile(file).use { zip ->
                var entryCount = 0
                var totalUncompressed = 0L
                val imageEntries = mutableListOf<String>()
                val nestedArchives = mutableListOf<String>()
                var comicSeries = ""
                var comicTitle = ""
                var comicSummary = ""
                var comicWriter = ""
                var comicPenciller = ""
                val comicGenres = mutableListOf<String>()

                val enumEntries = zip.entries()
                while (enumEntries.hasMoreElements()) {
                    val entry = enumEntries.nextElement()
                    entryCount++
                    if (entryCount > MAX_ARCHIVE_ENTRIES) {
                        return@runCatching ArchiveInspectionResult(
                            isValid = false,
                            hasInternalChapterSplit = false,
                            errorReason = "ARCHIVE_TOO_MANY_ENTRIES",
                        )
                    }
                    val name = entry.name.orEmpty()
                    if (!isSafeArchiveEntryPath(name)) {
                        return@runCatching ArchiveInspectionResult(
                            isValid = false,
                            hasInternalChapterSplit = false,
                            errorReason = "UNSAFE_ENTRY_PATH",
                        )
                    }
                    if (entry.isDirectory || name.contains("__MACOSX")) continue
                    val size = entry.size
                    val compSize = entry.compressedSize
                    if (size > MAX_SINGLE_ENTRY_BYTES) {
                        return@runCatching ArchiveInspectionResult(
                            isValid = false,
                            hasInternalChapterSplit = false,
                            errorReason = "ENTRY_TOO_LARGE",
                        )
                    }
                    if (compSize > 0L && size > 10_000_000L && size / compSize > MAX_COMPRESSION_RATIO) {
                        return@runCatching ArchiveInspectionResult(
                            isValid = false,
                            hasInternalChapterSplit = false,
                            errorReason = "ZIP_BOMB_DETECTED",
                        )
                    }
                    if (size > 0L) {
                        totalUncompressed += size
                        if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                            return@runCatching ArchiveInspectionResult(
                                isValid = false,
                                hasInternalChapterSplit = false,
                                errorReason = "ZIP_BOMB_DETECTED",
                            )
                        }
                    }

                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val fileNameOnly = name.substringAfterLast('/')
                    when {
                        fileNameOnly.equals("ComicInfo.xml", ignoreCase = true) && comicSeries.isBlank() -> {
                            runCatching {
                                zip.getInputStream(entry).use { stream ->
                                    val parsed = parseComicInfoStream(stream)
                                    comicSeries = parsed["series"].orEmpty()
                                    comicTitle = parsed["title"].orEmpty()
                                    comicSummary = parsed["summary"].orEmpty()
                                    comicWriter = parsed["writer"].orEmpty()
                                    comicPenciller = parsed["penciller"].orEmpty()
                                    parsed["genre"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.let {
                                        comicGenres.addAll(it)
                                    }
                                }
                            }
                        }
                        ext in IMAGE_EXT -> imageEntries.add(name)
                        ext == "cbz" || ext == "zip" -> nestedArchives.add(name)
                    }
                }

                // Detect trustworthy internal chapters: nested CBZ/ZIPs OR >= 2 distinct top-level chapter directories.
                val subChapters = mutableListOf<InternalSubChapter>()
                if (nestedArchives.size >= 2) {
                    nestedArchives.sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
                        .forEachIndexed { idx, path ->
                            val parsed = extractDocInfo(path.substringAfterLast('/'))
                            subChapters.add(
                                InternalSubChapter(
                                    title = parsed.displayChapterTitle.ifBlank { path.substringAfterLast('/').substringBeforeLast('.') },
                                    chapterNumber = if (parsed.chapterStart >= 0f) parsed.chapterStart else (idx + 1).toFloat(),
                                    internalPath = path,
                                    isNestedArchive = true,
                                ),
                            )
                        }
                } else {
                    val groupedByDir = imageEntries
                        .filter { '/' in it }
                        .groupBy { it.substringBeforeLast('/') }
                    if (groupedByDir.size >= 2) {
                        groupedByDir.keys
                            .sortedWith { a, b -> a.compareToCaseInsensitiveNaturalOrder(b) }
                            .forEachIndexed { idx, dirPath ->
                                val folderName = dirPath.substringAfterLast('/')
                                val parsed = extractDocInfo("$folderName.cbz")
                                val cleanTitle = if (parsed.chapterStart >= 0f) {
                                    "Capítulo ${formatNum(parsed.chapterStart)}"
                                } else {
                                    folderName
                                }
                                subChapters.add(
                                    InternalSubChapter(
                                        title = cleanTitle,
                                        chapterNumber = if (parsed.chapterStart >= 0f) parsed.chapterStart else (idx + 1).toFloat(),
                                        internalPath = dirPath,
                                        isNestedArchive = false,
                                    ),
                                )
                            }
                    }
                }

                ArchiveInspectionResult(
                    isValid = true,
                    hasInternalChapterSplit = subChapters.size >= 2,
                    subChapters = subChapters,
                    loosePageCount = imageEntries.size,
                    comicSeries = comicSeries,
                    comicTitle = comicTitle,
                    comicSummary = comicSummary,
                    comicWriter = comicWriter,
                    comicPenciller = comicPenciller,
                    comicGenres = comicGenres.distinct(),
                )
            }
        }.getOrElse { err ->
            ArchiveInspectionResult(
                isValid = false,
                hasInternalChapterSplit = false,
                errorReason = err.message ?: "INVALID_ZIP",
            )
        }
    }

    private fun parseComicInfoStream(stream: InputStream): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(stream, "UTF-8")
        var currentTag = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> currentTag = parser.name?.lowercase(Locale.ROOT).orEmpty()
                XmlPullParser.TEXT -> {
                    val txt = parser.text?.trim().orEmpty()
                    if (txt.isNotEmpty() && currentTag in setOf("series", "title", "summary", "writer", "penciller", "genre")) {
                        map[currentTag] = txt
                    }
                }
                XmlPullParser.END_TAG -> currentTag = ""
            }
            event = parser.next()
        }
        return map
    }

    private fun cleanSeriesCandidate(raw: String): String {
        return VOLUME_REGEX.replace(raw, "")
            .trim(' ', '-', '–', '—', '_', ':', '.', '|')
            .let { MULTI_SPACE_REGEX.replace(it, " ") }
            .trim()
    }

    private fun formatChapterDisplayLabel(
        rawBase: String,
        series: String,
        chapterStart: Float,
        chapterEnd: Float?,
        volumeNumber: Float?,
        isRange: Boolean,
        specialLabel: String,
    ): String {
        if (isRange && chapterStart >= 0f && chapterEnd != null) {
            return "Capítulos ${formatNum(chapterStart)}–${formatNum(chapterEnd)} (Arquivo único)"
        }
        if (chapterStart >= 0f) {
            val volPrefix = volumeNumber?.let { "Vol. ${formatNum(it)} • " }.orEmpty()
            return "${volPrefix}Capítulo ${formatNum(chapterStart)}"
        }
        if (specialLabel.isNotBlank()) {
            return specialLabel.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        }
        if (volumeNumber != null) {
            return "Volume ${formatNum(volumeNumber)}"
        }
        val stripped = if (series.isNotBlank()) {
            rawBase.replace(series, "", ignoreCase = true).trim(' ', '-', '–', '—', ':')
        } else {
            ""
        }
        return stripped.ifBlank { rawBase.ifBlank { "Documento" } }
    }

    private fun formatNum(value: Float): String {
        return if (value % 1f == 0f) {
            value.toInt().toString()
        } else {
            value.toString().trimEnd('0').trimEnd('.')
        }
    }

    private fun detectLanguageHint(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        return when {
            "pt-br" in lower || "ptbr" in lower || "portugu" in lower || "capitulo" in lower || "capítulo" in lower -> "pt-BR"
            "[en]" in lower || "english" in lower || "chapter" in lower -> "en"
            "[es]" in lower || "espanol" in lower || "español" in lower -> "es"
            else -> ""
        }
    }

    private fun containsAny(lines: List<String>, needles: List<String>): Boolean {
        return lines.any { line ->
            val lower = line.lowercase(Locale.ROOT)
            needles.any { it in lower }
        }
    }

    private fun parseStatusString(raw: String): Int {
        val lower = normalizeSearchKey(raw)
        return when {
            "atualizando" in lower || "lancamento" in lower || "andamento" in lower || "ongoing" in lower -> SManga.ONGOING
            "completo" in lower || "finalizado" in lower || "concluido" in lower || "completed" in lower -> SManga.COMPLETED
            "hiato" in lower || "pausado" in lower || "hiatus" in lower -> SManga.ON_HIATUS
            "cancelado" in lower || "cancelled" in lower || "dropped" in lower -> SManga.CANCELLED
            else -> SManga.UNKNOWN
        }
    }
}
