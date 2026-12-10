package io.ericlee.niconeko.ui.notifications

import org.junit.Assert.*
import org.junit.Test

class NotificationTargetTest {
    @Test fun `valid notification links preserve identity and message`() {
        assertEquals(NotificationTarget("42", "notice-123", 7), notificationTarget("42", "notice-123", 7))
    }

    @Test fun `invalid users cannot select an account and malformed message ids are ignored`() {
        for (user in listOf(null, "", "0", "-1", "1/path", "+1", "9223372036854775808")) {
            assertNull(notificationTarget(user, "notice-123", 1))
        }
        for (message in listOf("", " ", "x".repeat(513), "bad\nmessage")) {
            assertEquals(NotificationTarget("1", null, 1), notificationTarget("1", message, 1))
        }
    }
}
