package io.ericlee.niconeko.data.translation

internal data class TranslationPart(val text: String, val literal: Boolean = false)

/** Keep blank lines and boundary whitespace exactly, avoid cutting a URL or surrogate pair. */
internal fun splitTranslationText(text: String, limit: Int = 1400): List<TranslationPart> {
    require(limit > 32)
    val result = mutableListOf<TranslationPart>()
    fun paragraph(value: String) {
        var remaining = value
        while (remaining.isNotEmpty()) {
            val leading = remaining.takeWhile(Char::isWhitespace)
            if (leading.isNotEmpty()) {
                result += TranslationPart(leading, literal = true)
                remaining = remaining.drop(leading.length)
                if (remaining.isEmpty()) break
            }
            var end = minOf(limit, remaining.length)
            if (end < remaining.length) {
                val boundary = remaining.substring(0, end).indexOfLast { it.isWhitespace() || it in "。！？.!?" }
                if (boundary >= limit / 2) end = boundary + 1
                val url = TRANSLATION_URL_PATTERN.findAll(remaining).firstOrNull { it.range.first < end && it.range.last >= end }
                if (url != null) end = if (url.range.first > 0) url.range.first else url.range.last + 1
                if (end > 1 && end < remaining.length && remaining[end - 1].isHighSurrogate() && remaining[end].isLowSurrogate()) end--
            }
            val part = remaining.take(end)
            val trimmed = part.trimEnd()
            if (trimmed.isNotEmpty()) result += TranslationPart(trimmed)
            if (trimmed.length < part.length) result += TranslationPart(part.drop(trimmed.length), literal = true)
            remaining = remaining.drop(end)
        }
    }
    var start = 0
    for (breaks in PARAGRAPH_BREAK_PATTERN.findAll(text)) {
        paragraph(text.substring(start, breaks.range.first))
        result += TranslationPart(breaks.value, literal = true)
        start = breaks.range.last + 1
    }
    paragraph(text.substring(start))
    return result
}


internal val TRANSLATION_URL_PATTERN = Regex("https?://[^\\s<>]+")
private val PARAGRAPH_BREAK_PATTERN = Regex("(?:\\r\\n|\\r|\\n){2,}")
