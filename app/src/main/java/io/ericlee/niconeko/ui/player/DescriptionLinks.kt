package io.ericlee.niconeko.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import io.ericlee.niconeko.data.live.parseLiveProgramId
import io.ericlee.niconeko.ui.navigation.DeepLinkTarget
import io.ericlee.niconeko.ui.navigation.normalizeCanonicalVideoId
import io.ericlee.niconeko.ui.navigation.parseCanonicalChannelCreator
import io.ericlee.niconeko.ui.navigation.parseNiconicoDeepLink

sealed interface DescriptionLinkAction {
    data class OpenDeepLink(val target: DeepLinkTarget) : DescriptionLinkAction
    data class OpenExternalUrl(val url: String) : DescriptionLinkAction
    data class SeekTo(val positionMs: Long) : DescriptionLinkAction
}

internal data class DescriptionLinkSpan(
    val start: Int,
    val end: Int,
    val text: String,
    val action: DescriptionLinkAction,
)

private val URL_REGEX = Regex("""https?://[^\s<>()\[\]{}"'、。，；！？]+""")
private val MEDIA_ID_REGEX = Regex("""(?<![A-Za-z0-9_])((?:sm|nm|so|lv|ch)[1-9]\d{0,18})(?![A-Za-z0-9_])""")
private val TIMESTAMP_REGEX = Regex("""(?<![0-9:])(\d{1,2}):([0-5]\d)(?::([0-5]\d))?(?![0-9:])""")
private val TRAILING_PUNCTUATION = setOf('.', ',', ')', ']', '}', '!', '?', ';', ':')

/** Extracts non-overlapping clickable links, video/live/channel IDs, and timestamps from plain description text. */
internal fun extractDescriptionLinks(text: String, allowSeek: Boolean = true): List<DescriptionLinkSpan> {
    if (text.isBlank()) return emptyList()
    val candidates = ArrayList<DescriptionLinkSpan>()

    for (match in URL_REGEX.findAll(text)) {
        var end = match.range.last + 1
        while (end > match.range.first && text[end - 1] in TRAILING_PUNCTUATION) end--
        val raw = text.substring(match.range.first, end)
        val deepLink = parseNiconicoDeepLink(raw)
        val action = if (deepLink != null) DescriptionLinkAction.OpenDeepLink(deepLink)
        else DescriptionLinkAction.OpenExternalUrl(raw)
        candidates.add(DescriptionLinkSpan(match.range.first, end, raw, action))
    }

    for (match in MEDIA_ID_REGEX.findAll(text)) {
        val id = match.groupValues[1]
        val start = match.range.first
        val end = match.range.last + 1
        if (candidates.any { start < it.end && end > it.start }) continue
        val target = when {
            id.startsWith("lv") -> parseLiveProgramId(id)?.let(DeepLinkTarget::Live)
            id.startsWith("ch") -> parseCanonicalChannelCreator(id)?.let(DeepLinkTarget::User)
            else -> normalizeCanonicalVideoId(id)?.let(DeepLinkTarget::Video)
        } ?: continue
        candidates.add(DescriptionLinkSpan(start, end, id, DescriptionLinkAction.OpenDeepLink(target)))
    }

    if (allowSeek) {
        for (match in TIMESTAMP_REGEX.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (candidates.any { start < it.end && end > it.start }) continue
            val first = match.groupValues[1].toLongOrNull() ?: continue
            val second = match.groupValues[2].toLongOrNull() ?: continue
            val third = match.groupValues[3].takeIf(String::isNotEmpty)?.toLongOrNull()
            val seconds = if (third != null) first * 3600L + second * 60L + third else first * 60L + second
            candidates.add(
                DescriptionLinkSpan(
                    start = start,
                    end = end,
                    text = match.value,
                    action = DescriptionLinkAction.SeekTo(seconds * 1000L),
                ),
            )
        }
    }

    candidates.sortBy { it.start }
    val accepted = ArrayList<DescriptionLinkSpan>(candidates.size)
    var lastEnd = 0
    for (span in candidates) {
        if (span.start >= lastEnd) {
            accepted.add(span)
            lastEnd = span.end
        }
    }
    return accepted
}

internal fun buildDescriptionAnnotatedString(
    text: String,
    linkColor: Color,
    allowSeek: Boolean,
    onAction: (DescriptionLinkAction) -> Unit,
): AnnotatedString {
    val spans = extractDescriptionLinks(text, allowSeek = allowSeek)
    if (spans.isEmpty()) return AnnotatedString(text)
    val style = TextLinkStyles(
        style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
    )
    return buildAnnotatedString {
        append(text)
        spans.forEachIndexed { index, span ->
            addLink(
                clickable = LinkAnnotation.Clickable(
                    tag = "desc_link_$index",
                    styles = style,
                    linkInteractionListener = { onAction(span.action) },
                ),
                start = span.start,
                end = span.end,
            )
        }
    }
}
