package io.ericlee.niconeko.ui.notifications

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.SearchScope
import io.ericlee.niconeko.data.notifications.NotificationItem
import io.ericlee.niconeko.ui.navigation.DeepLinkTarget
import io.ericlee.niconeko.ui.navigation.parseNiconicoDeepLink
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface NotificationAction {
    data class OpenVideo(val id: String, val title: String) : NotificationAction
    data class OpenLive(val id: String, val title: String) : NotificationAction
    data class OpenCreator(val creator: Creator) : NotificationAction
    data class OpenSearch(val query: String, val scope: SearchScope = SearchScope.Keyword) : NotificationAction
    data object OpenRanking : NotificationAction
    data object OpenLiveFeed : NotificationAction
    data object OpenActivity : NotificationAction
    data object OpenHistory : NotificationAction
    data object OpenWatchLater : NotificationAction
    data object OpenFavorites : NotificationAction
    data class OpenWebPage(val url: String) : NotificationAction
}

private val MAIN_HOSTS = setOf("www.nicovideo.jp", "nicovideo.jp", "sp.nicovideo.jp")
private val LIVE_HOSTS = setOf("live.nicovideo.jp", "live2.nicovideo.jp", "sp.live.nicovideo.jp")
private val LIVE_FEED_ROOTS = setOf("ranking", "recent")

internal fun resolveNotificationAction(item: NotificationItem): NotificationAction? {
    val rawUrl = item.targetUrl?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val displayTitle = item.body.ifBlank { item.title }

    when (val parsed = parseNiconicoDeepLink(rawUrl)) {
        is DeepLinkTarget.Video -> return NotificationAction.OpenVideo(parsed.id, displayTitle)
        is DeepLinkTarget.Live -> return NotificationAction.OpenLive(parsed.id, displayTitle)
        is DeepLinkTarget.User -> return NotificationAction.OpenCreator(parsed.creator)
        null -> Unit
    }

    val url = rawUrl.toHttpUrlOrNull() ?: return null
    if (!url.isHttps) return null
    val host = url.host.lowercase()
    val segments = url.pathSegments.filter(String::isNotEmpty)

    if (host in MAIN_HOSTS) {
        val first = segments.getOrNull(0)?.lowercase()
        val second = segments.getOrNull(1)
        when (first) {
            "ranking" -> return NotificationAction.OpenRanking
            "tag" -> second?.trim()?.takeIf(String::isNotEmpty)?.let {
                return NotificationAction.OpenSearch(it, SearchScope.Tag)
            }
            "search" -> second?.trim()?.takeIf(String::isNotEmpty)?.let {
                return NotificationAction.OpenSearch(it, SearchScope.Keyword)
            }
            "my" -> when (second?.lowercase()) {
                "history" -> return NotificationAction.OpenHistory
                "watchlater" -> return NotificationAction.OpenWatchLater
                "mylist" -> return NotificationAction.OpenFavorites
                "top", "nicorepo", "follow" -> return NotificationAction.OpenActivity
            }
        }
    }

    if (host in LIVE_HOSTS && (segments.isEmpty() || (segments.size == 1 && segments[0].lowercase() in LIVE_FEED_ROOTS))) {
        return NotificationAction.OpenLiveFeed
    }

    return NotificationAction.OpenWebPage(url.toString())
}
