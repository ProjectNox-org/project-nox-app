package eu.kanade.translation.model

/**
 * Produces text safe for OCR, translation storage, and Compose rendering.
 *
 * Paragraph boundaries are retained; whitespace is normalized only inside an
 * individual line so real word boundaries are never removed.
 */
internal fun normalizeTranslationText(text: String): String {
    val withoutInvisibleFormatting = buildString {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            when {
                codePoint == NON_BREAKING_SPACE || codePoint == NARROW_NON_BREAKING_SPACE -> append(' ')
                Character.getType(codePoint) != Character.FORMAT.toInt() -> appendCodePoint(codePoint)
            }
            index += Character.charCount(codePoint)
        }
    }

    return withoutInvisibleFormatting
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .split('\n')
        .joinToString(separator = "\n", transform = ::normalizeLine)
        .trim()
}

private fun normalizeLine(line: String): String {
    val spacesNormalized = buildString {
        var previousWasSpace = false
        var index = 0
        while (index < line.length) {
            val codePoint = line.codePointAt(index)
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                if (!previousWasSpace) append(' ')
                previousWasSpace = true
            } else {
                appendCodePoint(codePoint)
                previousWasSpace = false
            }
            index += Character.charCount(codePoint)
        }
    }.trim()

    val placeholderTokenRegex = Regex("""^(?:NOXTERM|YOMOTSUTERM)[0-9Oo]+ZXQ$""", RegexOption.IGNORE_CASE)
    val ocrLookalikeNormalized = Regex("""[A-Za-z0-9']+""").replace(spacesNormalized) { tokenMatch ->
        val token = tokenMatch.value
        if (placeholderTokenRegex.matches(token)) {
            token
        } else {
            token
                .replace(Regex("""^1S$"""), "IS")
                .replace(Regex("""(?<=[A-Z])4(?=[A-Z])|^4(?=[A-Z]{2,})"""), "A")
                .replace(Regex("""(?<=[A-Z])0+(?=[A-Z])|(?<=[A-Z]{2})0+$""")) { m ->
                    "O".repeat(m.value.length)
                }
        }
    }

    return ocrLookalikeNormalized
        .replace(Regex("""(?<=^|[\s"'(])[lL1|]-(?=\p{Lu}{2,}\b)"""), "I ")
        .replace(Regex("""(?<=^|[\s"'(])[lL1|](?=\s+(?:AM|WAS|WILL|WOULD|SHOULD|COULD|CAN|CAN'T|DON'T|DIDN'T|HAVE|HAD|FEEL|THINK|PUT|KNOW|SEE|NEED|WANT)\b)"""), "I")
        .replace(
            Regex("""(?i)\b(it's|that's|what's|he's|she's|there's|here's|who's|let's)(a|an|the|to|in|on|at|of|my|so|no|not)\b"""),
            "$1 $2",
        )
        .replace(
            Regex("""\b([A-Z]{2,})-(IN|ON|AT|TO|OF|BY|UP|IT|IS|AS|OR|SO|NO|GO|DO|MY|ME|WE|HE|BE|AM|AN|US|OUT|OFF)\b"""),
            "$1 $2",
        )
        .replace(Regex("""\b([A-Za-z]{3,})-\s+([A-Za-z]{2,})\b"""), "$1$2")
        .replace(Regex(" +(?=[.,;:!?)\\]}»”’~～])"), "")
        .replace(Regex("""(\p{L})(["“])(?=\p{L})"""), "$1 $2")
}

private const val NON_BREAKING_SPACE = 0x00A0
private const val NARROW_NON_BREAKING_SPACE = 0x202F
