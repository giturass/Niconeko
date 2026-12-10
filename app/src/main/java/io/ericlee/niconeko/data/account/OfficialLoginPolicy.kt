package io.ericlee.niconeko.data.account

import java.net.URI

/** The browser owns the official form; only its authenticated cookie is handed to native APIs. */
internal object OfficialLoginPolicy {
    const val LOGIN_URL = "https://account.nicovideo.jp/login?site=niconico"
    const val COOKIE_URL = "https://www.nicovideo.jp/"
    const val EXTRA_ATTEMPT_ID = "official_login_attempt"
    private val accountHosts = setOf("account.nicovideo.jp", "www.nicovideo.jp", "api.id.nicovideo.jp")

    fun allowNavigation(url: String, isMainFrame: Boolean): Boolean {
        if (!isMainFrame && url in setOf("about:blank", "about:srcdoc")) return true
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!isMainFrame && uri.scheme.equals("data", ignoreCase = true)) return uri.rawSchemeSpecificPart.isNotBlank()
        if (!isMainFrame && uri.scheme.equals("blob", ignoreCase = true)) {
            val origin = runCatching { URI(uri.rawSchemeSpecificPart) }.getOrNull() ?: return false
            return validHttps(origin)
        }
        return validHttps(uri) && (!isMainFrame || accountHosts.any { uri.host.equals(it, ignoreCase = true) })
    }

    fun isCompletionUrl(url: String): Boolean = allowNavigation(url, isMainFrame = true)

    /** Called only with CookieManager's cookie header for COOKIE_URL, never from a user input. */
    fun sessionFromCookieHeader(header: String?): String? {
        if (header == null || header.length > 32768 || header.any { it.code < 32 || it.code == 127 }) return null
        if (header.trimStart().startsWith("Cookie:", ignoreCase = true)) return null
        val sessions = header.split(';').map(String::trim).filter { it.substringBefore('=') == "user_session" }
        if (sessions.size != 1) return null
        return runCatching { SessionCookie.parse(sessions.single().substringAfter('=', "")) }.getOrNull()
    }

    private fun validHttps(uri: URI): Boolean = uri.scheme.equals("https", ignoreCase = true) &&
        uri.host != null && uri.rawUserInfo == null && uri.port in listOf(-1, 443)
}
