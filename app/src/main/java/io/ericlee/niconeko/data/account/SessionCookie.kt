package io.ericlee.niconeko.data.account

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** Only user_session is imported; unrelated cookies and headers are never retained. */
object SessionCookie {
    private val valuePattern = Regex("user_session_[A-Za-z0-9_-]+")

    fun parse(input: String): String {
        require(input.length <= 32768 && input.none { it == '\r' || it == '\n' || it.code < 32 }) {
            "Cookie 格式不正确，请仅粘贴 user_session 值或单行 Cookie。"
        }
        val text = input.trim().replaceFirst(Regex("^Cookie:\\s*", RegexOption.IGNORE_CASE), "")
        val value = if (!text.contains('=')) text else {
            val matches = text.split(';').map { it.trim() }.filter { it.substringBefore('=') == "user_session" }
            require(matches.size == 1) { "没有找到唯一的 user_session，请重新复制登录 Cookie。" }
            matches.single().substringAfter('=', "")
        }
        require(value.length <= 4096 && valuePattern.matches(value)) { "user_session 格式不正确，请重新复制。" }
        return value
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
