package io.ericlee.niconeko.ui.navigation

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.live.parseLiveProgramId
import io.ericlee.niconeko.data.videoIdPattern
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

sealed interface DeepLinkTarget {
    data class Video(val id: String) : DeepLinkTarget
    data class Live(val id: String) : DeepLinkTarget
    data class User(val creator: Creator) : DeepLinkTarget
}

data class DeepLinkRequest(val target: DeepLinkTarget, val token: Long)

private val VIDEO_HOSTS = setOf("www.nicovideo.jp", "nicovideo.jp", "sp.nicovideo.jp")
private val LIVE_HOSTS = setOf("live.nicovideo.jp", "live2.nicovideo.jp", "sp.live.nicovideo.jp")
private val CHANNEL_HOSTS = setOf("ch.nicovideo.jp", "sp.ch.nicovideo.jp")
private val SHORT_HOSTS = setOf("nico.ms", "www.nico.ms")
private val CHANNEL_ID_PATTERN = Regex("ch(\\d+)")

/** Parses official Niconico video, live, and user URLs for external intents and in-app links. */
fun parseNiconicoDeepLink(rawUrl: String?): DeepLinkTarget? {
    val trimmed = rawUrl?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val url = trimmed.toHttpUrlOrNull() ?: return null
    if (url.scheme !in setOf("https", "http")) return null
    val host = url.host.lowercase()
    val segments = url.pathSegments.filter(String::isNotEmpty)
    if (segments.isEmpty()) return null

    if (host in SHORT_HOSTS) {
        val id = segments.first()
        if (segments.size == 1) {
            if (videoIdPattern.matches(id)) return DeepLinkTarget.Video(id)
            parseLiveProgramId(id)?.let { return DeepLinkTarget.Live(it) }
            CHANNEL_ID_PATTERN.matchEntire(id)?.groupValues?.getOrNull(1)?.let { chId ->
                val creator = Creator(chId, "", type = CreatorType.Channel)
                if (creator.isValid) return DeepLinkTarget.User(creator)
            }
        }
        return null
    }

    if (host in VIDEO_HOSTS && segments.size >= 2) {
        val head = segments[0]
        val id = segments[1]
        if (head == "watch" && videoIdPattern.matches(id)) {
            return DeepLinkTarget.Video(id)
        }
        if (head == "user") {
            val creator = Creator(id, "", type = CreatorType.User)
            if (creator.isValid) return DeepLinkTarget.User(creator)
        }
    }

    if (host in LIVE_HOSTS && segments.size >= 2 && segments[0] == "watch") {
        parseLiveProgramId(segments[1])?.let { return DeepLinkTarget.Live(it) }
    }

    if (host in CHANNEL_HOSTS && segments.size >= 1) {
        CHANNEL_ID_PATTERN.matchEntire(segments[0])?.groupValues?.getOrNull(1)?.let { chId ->
            val creator = Creator(chId, "", type = CreatorType.Channel)
            if (creator.isValid) return DeepLinkTarget.User(creator)
        }
    }

    return null
}
