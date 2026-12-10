package io.ericlee.niconeko.data.account

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

private const val SESSION_FIRST = "user_session_123_official_handoff_test"
private const val SESSION_SECOND = "user_session_456_official_handoff_test"

class OfficialLoginSessionTest {
    @After fun releasePendingHandoff() = OfficialLoginSession.discard()

    @Test fun `owner accepts one browser session and consumes it exactly once`() {
        val owner = OfficialLoginSession.begin()
        assertTrue(owner > 0)
        assertTrue(OfficialLoginSession.isCurrent(owner))
        assertTrue(OfficialLoginSession.offer(owner, "nicosid=discarded; user_session=$SESSION_FIRST"))
        assertFalse(OfficialLoginSession.offer(owner, "user_session=$SESSION_SECOND"))
        assertEquals(SESSION_FIRST, OfficialLoginSession.take(owner))
        assertNull(OfficialLoginSession.take(owner))
        assertFalse(OfficialLoginSession.isCurrent(owner))
        assertFalse(OfficialLoginSession.offer(owner, "user_session=$SESSION_SECOND"))
    }

    @Test fun `new owner discards the previous candidate and rejects every stale offer or take`() {
        val oldOwner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(oldOwner, "user_session=$SESSION_FIRST"))
        val owner = OfficialLoginSession.begin()
        assertTrue(owner > oldOwner)
        assertFalse(OfficialLoginSession.isCurrent(oldOwner))
        assertTrue(OfficialLoginSession.isCurrent(owner))
        assertFalse(OfficialLoginSession.offer(oldOwner, "user_session=$SESSION_FIRST"))
        assertNull(OfficialLoginSession.take(oldOwner))
        assertTrue(OfficialLoginSession.offer(owner, "user_session=$SESSION_SECOND"))
        assertNull(OfficialLoginSession.take(oldOwner))
        assertEquals(SESSION_SECOND, OfficialLoginSession.take(owner))
    }

    @Test fun `cancelling a stale owner cannot cancel or discard a newer candidate`() {
        val oldOwner = OfficialLoginSession.begin()
        val owner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(owner, "user_session=$SESSION_SECOND"))
        OfficialLoginSession.cancel(oldOwner)
        assertTrue(OfficialLoginSession.isCurrent(owner))
        assertEquals(SESSION_SECOND, OfficialLoginSession.take(owner))
    }

    @Test fun `cancelling the current owner clears its candidate and invalidates later completion`() {
        val owner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(owner, "user_session=$SESSION_FIRST"))
        OfficialLoginSession.cancel(owner)
        assertFalse(OfficialLoginSession.isCurrent(owner))
        assertNull(OfficialLoginSession.take(owner))
        assertFalse(OfficialLoginSession.offer(owner, "user_session=$SESSION_FIRST"))
        val nextOwner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(nextOwner, "user_session=$SESSION_SECOND"))
        assertEquals(SESSION_SECOND, OfficialLoginSession.take(nextOwner))
    }

    @Test fun `discard clears pending credentials and invalidates the previous owner`() {
        val owner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(owner, "user_session=$SESSION_FIRST"))
        OfficialLoginSession.discard()
        assertFalse(OfficialLoginSession.isCurrent(owner))
        assertNull(OfficialLoginSession.take(owner))
        assertFalse(OfficialLoginSession.offer(owner, "user_session=$SESSION_FIRST"))
        val nextOwner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.isCurrent(nextOwner))
        assertTrue(OfficialLoginSession.offer(nextOwner, "user_session=$SESSION_SECOND"))
        assertEquals(SESSION_SECOND, OfficialLoginSession.take(nextOwner))
    }

    @Test fun `invalid cookie headers leave the current owner free to accept a valid session`() {
        val owner = OfficialLoginSession.begin()
        for (header in listOf(null, "", "user_session=invalid", "nicosid=other",
            "user_session=$SESSION_FIRST; user_session=$SESSION_SECOND",
            "Cookie: nicosid=other; user_session=$SESSION_FIRST",
            "user_session=$SESSION_FIRST\r\nCookie: private")) {
            assertFalse(OfficialLoginSession.offer(owner, header))
            assertTrue(OfficialLoginSession.isCurrent(owner))
        }
        assertTrue(OfficialLoginSession.offer(owner, "user_session=$SESSION_SECOND"))
        assertEquals(SESSION_SECOND, OfficialLoginSession.take(owner))
    }

    @Test fun `invalid and unknown owner identifiers cannot read or modify a pending login`() {
        val owner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(owner, "user_session=$SESSION_FIRST"))
        for (invalidOwner in listOf(-1L, 0L, owner + 1000)) {
            assertFalse(OfficialLoginSession.isCurrent(invalidOwner))
            assertFalse(OfficialLoginSession.offer(invalidOwner, "user_session=$SESSION_SECOND"))
            assertNull(OfficialLoginSession.take(invalidOwner))
            OfficialLoginSession.cancel(invalidOwner)
            assertTrue(OfficialLoginSession.isCurrent(owner))
        }
        assertEquals(SESSION_FIRST, OfficialLoginSession.take(owner))
    }

    @Test fun `taking an empty attempt still ends ownership and prevents a delayed browser offer`() {
        val owner = OfficialLoginSession.begin()
        assertNull(OfficialLoginSession.take(owner))
        assertFalse(OfficialLoginSession.isCurrent(owner))
        assertFalse(OfficialLoginSession.offer(owner, "user_session=$SESSION_FIRST"))
        val nextOwner = OfficialLoginSession.begin()
        assertTrue(OfficialLoginSession.offer(nextOwner, "user_session=$SESSION_SECOND"))
        assertEquals(SESSION_SECOND, OfficialLoginSession.take(nextOwner))
    }
}
