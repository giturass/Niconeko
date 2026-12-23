package io.ericlee.niconeko.ui.notifications

import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.SearchScope
import io.ericlee.niconeko.data.notifications.NotificationItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationNavigationTest {

    private fun notification(
        url: String?,
        title: String = "通知标题",
        body: String = "内容标题",
    ) = NotificationItem(
        id = "notice_1",
        title = title,
        body = body,
        iconUrl = null,
        createdAt = "2026-12-10T01:00:00+09:00",
        read = false,
        targetUrl = url,
    )

    @Test
    fun resolvesVideoLiveAndCreatorTargets() {
        val video = resolveNotificationAction(notification("https://www.nicovideo.jp/watch/sm9?ref=oshirase"))
        assertEquals(NotificationAction.OpenVideo("sm9", "内容标题"), video)

        val live = resolveNotificationAction(notification("https://live.nicovideo.jp/watch/lv345678901", body = ""))
        assertEquals(NotificationAction.OpenLive("lv345678901", "通知标题"), live)

        val user = resolveNotificationAction(notification("https://www.nicovideo.jp/user/12345")) as NotificationAction.OpenCreator
        assertEquals("12345", user.creator.id)
        assertEquals(CreatorType.User, user.creator.type)

        val channel = resolveNotificationAction(notification("https://ch.nicovideo.jp/ch2640001")) as NotificationAction.OpenCreator
        assertEquals("2640001", channel.creator.id)
        assertEquals(CreatorType.Channel, channel.creator.type)
    }

    @Test
    fun resolvesInAppSectionTargets() {
        assertEquals(
            NotificationAction.OpenRanking,
            resolveNotificationAction(notification("https://www.nicovideo.jp/ranking/genre/all")),
        )
        assertEquals(
            NotificationAction.OpenSearch("VOCALOID", SearchScope.Tag),
            resolveNotificationAction(notification("https://www.nicovideo.jp/tag/VOCALOID")),
        )
        assertEquals(
            NotificationAction.OpenSearch("初音ミク", SearchScope.Keyword),
            resolveNotificationAction(notification("https://sp.nicovideo.jp/search/%E5%88%9D%E9%9F%B3%E3%83%9F%E3%82%AF")),
        )
        assertEquals(
            NotificationAction.OpenLiveFeed,
            resolveNotificationAction(notification("https://live.nicovideo.jp/ranking")),
        )
        assertEquals(
            NotificationAction.OpenActivity,
            resolveNotificationAction(notification("https://www.nicovideo.jp/my/top")),
        )
        assertEquals(
            NotificationAction.OpenHistory,
            resolveNotificationAction(notification("https://www.nicovideo.jp/my/history")),
        )
        assertEquals(
            NotificationAction.OpenWatchLater,
            resolveNotificationAction(notification("https://www.nicovideo.jp/my/watchlater")),
        )
        assertEquals(
            NotificationAction.OpenFavorites,
            resolveNotificationAction(notification("https://www.nicovideo.jp/my/mylist/12345")),
        )
    }

    @Test
    fun resolvesCampaignAndAnnouncementPagesToWebPage() {
        val newsUrl = "https://blog.nicovideo.jp/niconews/234567.html"
        assertEquals(
            NotificationAction.OpenWebPage(newsUrl),
            resolveNotificationAction(notification(newsUrl)),
        )

        val eventUrl = "https://chokaigi.jp/2026/"
        assertEquals(
            NotificationAction.OpenWebPage(eventUrl),
            resolveNotificationAction(notification(eventUrl)),
        )

        val liveEventUrl = "https://live.nicovideo.jp/s/campaign/2026"
        assertEquals(
            NotificationAction.OpenWebPage(liveEventUrl),
            resolveNotificationAction(notification(liveEventUrl)),
        )
    }

    @Test
    fun ignoresMissingOrNonHttpsTargets() {
        assertNull(resolveNotificationAction(notification(null)))
        assertNull(resolveNotificationAction(notification("")))
        assertNull(resolveNotificationAction(notification("http://blog.nicovideo.jp/niconews/1.html")))
        assertNull(resolveNotificationAction(notification("javascript:alert(1)")))
    }
}
