package io.ericlee.niconeko.data.account

import org.junit.Assert.*
import org.junit.Test

private const val POLICY_SESSION = "user_session_123_official_policy_test"

class OfficialLoginPolicyTest {
    @Test fun `official login and callback origins allow HTTPS navigation on any normal path`() {
        val urls = listOf(
            OfficialLoginPolicy.LOGIN_URL,
            OfficialLoginPolicy.COOKIE_URL,
            "https://account.nicovideo.jp/spa/login/index.html?redirect_uri=https%3A%2F%2Fwww.nicovideo.jp%2F",
            "https://account.nicovideo.jp:443/any/callback/path?state=public-test",
            "https://www.nicovideo.jp/",
            "https://www.nicovideo.jp:443/watch/sm9",
            "https://api.id.nicovideo.jp/v1/auth/with-password",
            "https://api.id.nicovideo.jp:443/any/callback/path",
            "HTTPS://ACCOUNT.NICOVIDEO.JP/login",
        )
        for (url in urls) {
            assertTrue(url, OfficialLoginPolicy.allowNavigation(url, isMainFrame = true))
            assertTrue(url, OfficialLoginPolicy.isCompletionUrl(url))
        }
    }

    @Test fun `main page cannot navigate to unrelated insecure or credentialed addresses`() {
        for (url in listOf(
            "https://evil.example/login",
            "https://account.nicovideo.jp.evil.example/login",
            "https://evilaccount.nicovideo.jp/login",
            "https://account.nicovideo.jp./login",
            "https://nicovideo.jp/login",
            "https://live.nicovideo.jp/login",
            "https://sub.account.nicovideo.jp/login",
            "https://account%2enicovideo.jp/login",
            "https://account.nicovideo.jp%40evil.example/login",
            "https://account.nicovideo.jp@evil.example/login",
            "https://username@account.nicovideo.jp/login",
            "https://username:password@account.nicovideo.jp/login",
            "https://@account.nicovideo.jp/login",
            "http://account.nicovideo.jp/login",
            "https://account.nicovideo.jp:80/login",
            "https://account.nicovideo.jp:444/login",
            "https://account.nicovideo.jp:65536/login",
            "https://account.nicovideo.jp\\@evil.example/login",
            "https://account.nicovideo.jp/login\r\nX: private",
            "https://account.nicovideo.jp/ invalid",
            " https://account.nicovideo.jp/login",
            "https://account.nicovideo.jp/login ",
            "//account.nicovideo.jp/login",
            "javascript:location='https://account.nicovideo.jp/'",
            "data:text/html,official-login",
            "file:///login.html", "content://login", "about:blank", "about:srcdoc",
            "blob:https://account.nicovideo.jp/generated-object-id",
            "https:", "", "not a URL",
        )) {
            assertFalse(url, OfficialLoginPolicy.allowNavigation(url, isMainFrame = true))
            assertFalse(url, OfficialLoginPolicy.isCompletionUrl(url))
        }
    }

    @Test fun `official forms may load HTTPS subresources and internal challenge frames`() {
        for (url in listOf(
            "https://challenges.cloudflare.com/turnstile/v0/api.js",
            "https://hagen.challenges.cloudflare.com/path",
            "https://dnstest.dev/path",
            "https://fonts.googleapis.com/css2?family=example",
            "https://fonts.gstatic.com/font.woff2",
            "https://nicovideo.cdn.nimg.jp/uni/images/icon.png",
            "https://resource.example.test:443/challenge",
            "about:blank", "about:srcdoc",
            "data:text/html,official-login",
            "data:image/svg+xml;base64,PHN2Zy8+",
            "blob:https://challenges.cloudflare.com/generated-object-id",
            "blob:https://account.nicovideo.jp/generated-object-id",
            "blob:https://resource.example.test:443/generated-object-id",
        )) assertTrue(url, OfficialLoginPolicy.allowNavigation(url, isMainFrame = false))
    }

    @Test fun `subresources cannot use unsafe schemes credentials or alternate ports`() {
        for (url in listOf(
            "http://challenges.cloudflare.com/path",
            "https://resource.example.test:444/path",
            "https://username@resource.example.test/path",
            "https://username:password@resource.example.test/path",
            "javascript:alert(1)", "data:", "file:///private", "content://private",
            "about:config", "about:blank#payload", "about:srcdoc?payload", "about:%62lank", "about:blank\n",
            "blob:null/generated-object-id",
            "blob:http://resource.example.test/generated-object-id",
            "blob:https://username@resource.example.test/generated-object-id",
            "blob:https://resource.example.test:444/generated-object-id",
            "blob:javascript:alert(1)", "blob:about:blank", "blob:blob:https://resource.example.test/id",
            "https://resource.example.test/path\r\nCookie: private", "", "not a URL",
        )) assertFalse(url, OfficialLoginPolicy.allowNavigation(url, isMainFrame = false))
    }

    @Test fun `resource permission alone never marks a page as a completed official login`() {
        for (url in listOf(
            "https://challenges.cloudflare.com/path",
            "https://resource.example.test/path",
            "https://fonts.googleapis.com/path",
            "about:blank", "about:srcdoc",
            "blob:https://account.nicovideo.jp/generated-object-id",
        )) {
            assertTrue(url, OfficialLoginPolicy.allowNavigation(url, isMainFrame = false))
            assertFalse(url, OfficialLoginPolicy.isCompletionUrl(url))
        }
    }

    @Test fun `CookieManager header yields one exact session and discards every unrelated cookie`() {
        for (header in listOf(
            "user_session=$POLICY_SESSION",
            "nicosid=ignored; user_session=$POLICY_SESSION; other=discarded",
            "user_session=$POLICY_SESSION; user_session_secure=ignored; nicosid=discarded",
            "other=a=b=c; USER_SESSION=ignored; user_session=$POLICY_SESSION; another=discarded",
            " nicosid=discarded ; user_session=$POLICY_SESSION ; ",
        )) assertEquals(POLICY_SESSION, OfficialLoginPolicy.sessionFromCookieHeader(header))
    }

    @Test fun `empty duplicate invalid or injected browser cookies never produce a native session`() {
        val headers = listOf(null, "", " ",
            "nicosid=ignored", "USER_SESSION=$POLICY_SESSION", "user_session_secure=$POLICY_SESSION",
            "user_session=", "user_session=arbitrary", "user_session=user_session_with space",
            "user_session=$POLICY_SESSION; user_session=$POLICY_SESSION",
            "user_session=$POLICY_SESSION; user_session=user_session_other_account",
            "user_session; user_session=$POLICY_SESSION",
            "user_session = $POLICY_SESSION",
            "user_session=$POLICY_SESSION\r\nX: injected",
            "nicosid=other\n; user_session=$POLICY_SESSION",
            "nicosid=other\u007f; user_session=$POLICY_SESSION",
            "user_session=user_session_" + "a".repeat(4096),
            "nicosid=" + "a".repeat(32768) + "; user_session=$POLICY_SESSION",
        )
        for (header in headers) assertNull(OfficialLoginPolicy.sessionFromCookieHeader(header))
    }

    @Test fun `former user supplied Cookie header formats are rejected including unrelated leading cookies`() {
        for (header in listOf(
            "Cookie: user_session=$POLICY_SESSION",
            "Cookie: nicosid=discarded; user_session=$POLICY_SESSION",
            "cookie: other=discarded; user_session=$POLICY_SESSION",
            " COOKIE: nicosid=discarded; user_session=$POLICY_SESSION ",
        )) assertNull(OfficialLoginPolicy.sessionFromCookieHeader(header))
    }
}
