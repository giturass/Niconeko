package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentChallengeResourcesTest {
    @Test fun `permits official Turnstile HTTPS resources only`() {
        assertTrue(isTurnstileResourceAllowed("https://challenges.cloudflare.com/turnstile/v0/api.js"))
        assertTrue(isTurnstileResourceAllowed("https://challenges.cloudflare.com:443/cdn-cgi/challenge-platform/example"))
    }

    @Test fun `blocks alternate origins schemes credentials ports and malformed addresses`() {
        listOf(
            "http://challenges.cloudflare.com/turnstile/v0/api.js",
            "https://challenges.cloudflare.com.attacker.test/turnstile/v0/api.js",
            "https://attacker.challenges.cloudflare.com/turnstile/v0/api.js",
            "https://user:pass@challenges.cloudflare.com/turnstile/v0/api.js",
            "https://challenges.cloudflare.com:8443/turnstile/v0/api.js",
            "https://www.nicovideo.jp/",
            "file:///data/local/file", "content://provider/file", "javascript:alert(1)", "invalid url",
        ).forEach { assertFalse(it, isTurnstileResourceAllowed(it)) }
    }
}
