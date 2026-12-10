package io.ericlee.niconeko.data.account

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** Validates the session value issued by the official login service. */
object SessionCookie {
    private val valuePattern = Regex("user_session_[A-Za-z0-9_-]+")

    fun parse(input: String): String {
        require(input.length <= 4096 && valuePattern.matches(input)) { "登录凭据无效，请重新登录。" }
        return input
    }

    fun forUrl(value: String, url: HttpUrl): Cookie? {
        if (!url.isHttps || !(url.host == "nicovideo.jp" || url.host.endsWith(".nicovideo.jp"))) return null
        return Cookie.Builder().name("user_session").value(value).domain("nicovideo.jp")
            .path("/").secure().httpOnly().build()
    }
}

/** Account API client jar. Playback keeps its own temporary jar for HLS authorization cookies. */
class AccountCookieJar(private val session: () -> String?) : CookieJar {
    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        session()?.let { SessionCookie.forUrl(it, url) }?.let(::listOf).orEmpty()

    // A response cannot replace the verified identity or persist arbitrary server cookies.
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
}
