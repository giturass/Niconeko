package io.ericlee.niconeko.data.notifications

import org.junit.Assert.*
import org.junit.Test

class SystemNotificationPolicyTest {
    @Test fun `first successful sync establishes baseline without historical alerts`() {
        val decision = SystemNotificationPolicy.observe(NotificationDeliveryState(), listOf("one", "two"), setOf("one"))
        assertTrue(decision.state.initialized)
        assertEquals(listOf("one", "two"), decision.state.seenIds)
        assertTrue(decision.newUnreadIds.isEmpty())
    }

    @Test fun `only new unread message ids are delivered once`() {
        val baseline = NotificationDeliveryState(true, listOf("old"))
        val first = SystemNotificationPolicy.observe(baseline, listOf("new", "read", "old", "new"), setOf("new", "old"))
        assertEquals(setOf("new"), first.newUnreadIds)
        val duplicate = SystemNotificationPolicy.observe(first.state, listOf("new", "old"), setOf("new", "old"))
        assertTrue(duplicate.newUnreadIds.isEmpty())
    }

    @Test fun `reading old messages does not make them new when unread changes`() {
        val first = SystemNotificationPolicy.observe(NotificationDeliveryState(), listOf("old"), emptySet())
        val second = SystemNotificationPolicy.observe(first.state, listOf("old"), setOf("old"))
        assertTrue(second.newUnreadIds.isEmpty())
    }

    @Test fun `deduplication is bounded and invalid identities are ignored`() {
        val ids = (0..999).map(Int::toString)
        val decision = SystemNotificationPolicy.observe(NotificationDeliveryState(), listOf("", "x".repeat(257)) + ids, ids.toSet())
        assertEquals(512, decision.state.seenIds.size)
        assertEquals("0", decision.state.seenIds.first())
        assertFalse(decision.state.seenIds.any { it.isBlank() || it.length > 256 })
    }

    @Test fun `empty first baseline still notices a later new message`() {
        val first = SystemNotificationPolicy.observe(NotificationDeliveryState(), emptyList(), emptySet())
        val second = SystemNotificationPolicy.observe(first.state, listOf("first"), setOf("first"))
        assertEquals(setOf("first"), second.newUnreadIds)
    }
}
