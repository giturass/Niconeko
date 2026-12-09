package io.ericlee.niconeko.data.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackSessionSlotTest {
    private class Session(var paused: Boolean = false, var released: Boolean = false, var pendingRequest: Boolean = true)

    @Test fun reattachingUiKeepsTheSamePausedSessionAndPendingAuthorization() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val original = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        original.paused = true
        val reattached = slot.obtain(PlaybackRequest("sm9", null, 0)) { error("Must reuse the active engine") }
        assertSame(original, reattached)
        assertTrue(reattached.paused)
        assertTrue(reattached.pendingRequest)
        assertFalse(original.released)
    }

    @Test fun replacingVideoReleasesOldRequestBeforeStartingNewOne() {
        val events = mutableListOf<String>()
        val slot = PlaybackSessionSlot<Session> { it.released = true; it.pendingRequest = false; events += "release" }
        val first = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        val second = slot.obtain(PlaybackRequest("sm10", null, 0)) { events += "create"; Session() }
        assertEquals(listOf("release", "create"), events)
        assertFalse(first.pendingRequest)
        assertNotSame(first, second)
        assertSame(second, slot.value)
    }

    @Test fun logoutReplacesAuthenticatedSessionEvenForSameVideo() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val loggedIn = slot.obtain(PlaybackRequest("sm9", "session-a", 0)) { Session() }
        val guest = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        assertTrue(loggedIn.released)
        assertNotSame(loggedIn, guest)
    }

    @Test fun switchingAccountsNeverReusesThePreviousCookieJar() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val first = slot.obtain(PlaybackRequest("sm9", "session-a", 0)) { Session() }
        val second = slot.obtain(PlaybackRequest("sm9", "session-b", 0)) { Session() }
        assertTrue(first.released)
        assertNotSame(first, second)
    }

    @Test fun explicitReloadReleasesAndReopensSameVideo() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val first = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        val reloaded = slot.obtain(PlaybackRequest("sm9", null, 1)) { Session() }
        assertTrue(first.released)
        assertNotSame(first, reloaded)
    }

    @Test fun closeCancelsPendingWorkOnceAndAllowsFreshPlayback() {
        var releases = 0
        val slot = PlaybackSessionSlot<Session> { releases++; it.pendingRequest = false; it.released = true }
        val first = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        slot.clear()
        slot.clear()
        assertEquals(1, releases)
        assertNull(slot.value)
        assertFalse(first.pendingRequest)
        val reopened = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        assertNotSame(first, reopened)
        assertFalse(reopened.released)
    }

    @Test fun failedReplacementCannotLeaveAStaleSessionOwnedByService() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val first = slot.obtain(PlaybackRequest("sm9", null, 0)) { Session() }
        assertThrows(IllegalStateException::class.java) {
            slot.obtain(PlaybackRequest("sm10", null, 0)) { error("Creation failed") }
        }
        assertTrue(first.released)
        assertNull(slot.value)
        val recovered = slot.obtain(PlaybackRequest("sm10", null, 0)) { Session() }
        assertSame(recovered, slot.value)
    }
    @Test fun restoringUiCanAttachWithoutTemporarilyReplacingTheVerifiedCookieJar() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val authenticated = slot.obtain(PlaybackRequest("sm9", "session-a", 3)) { Session(paused = true) }
        val restoring = slot.obtain(PlaybackRequest("sm9", null, 3), retainExisting = true) {
            error("Startup account validation must not interrupt an existing stream")
        }
        assertSame(authenticated, restoring)
        assertTrue(restoring.paused)
        val verifiedAgain = slot.obtain(PlaybackRequest("sm9", "session-a", 3)) {
            error("The original credential identity must remain intact")
        }
        assertSame(authenticated, verifiedAgain)
    }

    @Test fun restoringUiStillHonorsExplicitReloadAndConfirmedLogout() {
        val slot = PlaybackSessionSlot<Session> { it.released = true }
        val authenticated = slot.obtain(PlaybackRequest("sm9", "session-a", 0)) { Session() }
        val reloaded = slot.obtain(PlaybackRequest("sm9", "session-a", 1), retainExisting = true) { Session() }
        assertTrue(authenticated.released)
        assertNotSame(authenticated, reloaded)
        val guest = slot.obtain(PlaybackRequest("sm9", null, 1), retainExisting = false) { Session() }
        assertTrue(reloaded.released)
        assertNotSame(reloaded, guest)
    }

}
