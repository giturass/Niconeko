package io.ericlee.niconeko.ui.navigation

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.live.parseLiveProgramId
import io.ericlee.niconeko.data.parseDirectVideoId
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

sealed interface DeepLinkTarget {
    data class Video(val id: String) : DeepLinkTarget
    data class Live(val id: String) : DeepLinkTarget
    data class User(val creator: Creator) : DeepLinkTarget
}

data class DeepLinkRequest(val target: DeepLinkTarget, val token: Long)

private val VIDEO_HOSTS = setOf(
    "www.nicovideo.jp",
    "nicovideo.jp",
    "sp.nicovideo.jp",
    "m.nicovideo.jp",
    "embed.nicovideo.jp",
)
private val LIVE_HOSTS = setOf("live.nicovideo.jp", "live2.nicovideo.jp", "sp.live.nicovideo.jp")
private val CHANNEL_HOSTS = setOf("ch.nicovideo.jp", "sp.ch.nicovideo.jp")
private val SHORT_HOSTS = setOf("nico.ms", "www.nico.ms")
private val CANONICAL_VIDEO_ID_PATTERN = Regex("^(sm|nm|so)?([1-9][0-9]{0,18})$", RegexOption.IGNORE_CASE)
private val CHANNEL_ID_PATTERN = Regex("^ch([1-9][0-9]{0,18})$", RegexOption.IGNORE_CASE)
private val DIRECT_URL_CANDIDATE_PATTERN = Regex(
    """https?://[!#$%&*+,./0-9:;=?@A-Z^_`a-z|~-]+|(?<![A-Za-z0-9._/@:-])(?:(?:www\.|sp\.|m\.|embed\.)?nicovideo\.jp/(?:watch|user)/|(?:live|live2|sp\.live)\.nicovideo\.jp/watch/|(?:sp\.)?ch\.nicovideo\.jp/ch|(?:www\.)?nico\.ms/)[!#$%&*+,./0-9:;=?@A-Z^_`a-z|~-]+""",
    RegexOption.IGNORE_CASE,
)
private val URL_TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}')

internal fun normalizeCanonicalVideoId(raw: String): String? {
    val match = CANONICAL_VIDEO_ID_PATTERN.matchEntire(raw) ?: return null
    val digits = match.groupValues[2]
    if (digits.toLongOrNull() == null) return null
    return "${match.groupValues[1].lowercase()}$digits"
}

internal fun parseCanonicalChannelCreator(raw: String): Creator? {
    val digits = CHANNEL_ID_PATTERN.matchEntire(raw)?.groupValues?.getOrNull(1) ?: return null
    if (digits.toLongOrNull() == null) return null
    return Creator(digits, "", type = CreatorType.Channel).takeIf(Creator::isValid)
}

/** Parses official Niconico video, live, and user/channel URLs for external intents and in-app links. */
fun parseNiconicoDeepLink(rawUrl: String?): DeepLinkTarget? {
    val trimmed = rawUrl?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (trimmed.length > 4096 || trimmed.any { it.code < 32 }) return null
    val url = trimmed.toHttpUrlOrNull() ?: return null
    if (url.scheme !in setOf("https", "http") ||
        url.username.isNotEmpty() ||
        url.password.isNotEmpty() ||
        url.port != if (url.isHttps) 443 else 80
    ) return null
    val host = url.host.lowercase()
    val segments = url.pathSegments.filter(String::isNotEmpty)
    if (segments.isEmpty()) return null

    if (host in SHORT_HOSTS) {
        if (segments.size == 1) {
            val id = segments[0]
            normalizeCanonicalVideoId(id)?.let { return DeepLinkTarget.Video(it) }
            parseLiveProgramId(id)?.let { return DeepLinkTarget.Live(it) }
            parseCanonicalChannelCreator(id)?.let { return DeepLinkTarget.User(it) }
        } else if (segments.size >= 2 && segments[0].equals("user", ignoreCase = true)) {
            val creator = Creator(segments[1], "", type = CreatorType.User)
            if (creator.isValid) return DeepLinkTarget.User(creator)
        }
        return null
    }

    if (host in VIDEO_HOSTS && segments.size >= 2) {
        val head = segments[0].lowercase()
        val id = segments[1]
        if (head == "watch" && segments.size == 2) {
            normalizeCanonicalVideoId(id)?.let { return DeepLinkTarget.Video(it) }
        }
        if (head == "user") {
            val creator = Creator(id, "", type = CreatorType.User)
            if (creator.isValid) return DeepLinkTarget.User(creator)
        }
    }

    if (host in LIVE_HOSTS && segments.size == 2 && segments[0].equals("watch", ignoreCase = true)) {
        parseLiveProgramId(segments[1])?.let { return DeepLinkTarget.Live(it) }
    }

    if (host in CHANNEL_HOSTS && segments.isNotEmpty()) {
        parseCanonicalChannelCreator(segments[0])?.let { return DeepLinkTarget.User(it) }
    }

    return null
}

/**
 * Resolves explicit direct IDs or official Niconico links pasted into any search box
 * without silently rewriting free-text search queries.
 */
fun parseDirectNavigationTarget(input: String): DeepLinkTarget? {
    if (input.length > 4096 || input.any { it.code < 32 && it != '\n' && it != '\r' && it != '\t' }) return null
    val trimmed = input.trim { it.isWhitespace() }
    if (trimmed.isEmpty()) return null

    parseDirectVideoId(trimmed)?.let { return DeepLinkTarget.Video(it) }
    if (!trimmed.any(Char::isWhitespace)) {
        parseLiveProgramId(trimmed)?.let { return DeepLinkTarget.Live(it) }
        parseCanonicalChannelCreator(trimmed)?.let { return DeepLinkTarget.User(it) }
    }
    for (match in DIRECT_URL_CANDIDATE_PATTERN.findAll(trimmed)) {
        val cleaned = match.value.trimEnd { it in URL_TRAILING_PUNCTUATION }
        val withScheme = if (cleaned.startsWith("http://", ignoreCase = true) ||
            cleaned.startsWith("https://", ignoreCase = true)
        ) cleaned else "https://$cleaned"
        parseNiconicoDeepLink(withScheme)?.let { return it }
    }
    return null
}
