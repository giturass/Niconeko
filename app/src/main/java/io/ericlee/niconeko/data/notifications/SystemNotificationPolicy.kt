package io.ericlee.niconeko.data.notifications

internal data class NotificationDeliveryState(
    val initialized: Boolean = false,
    val seenIds: List<String> = emptyList(),
)

internal data class NotificationDeliveryDecision(
    val state: NotificationDeliveryState,
    val newUnreadIds: Set<String>,
)

/** Establish a quiet first baseline, then notify each newly observed unread message once. */
internal object SystemNotificationPolicy {
    private const val MAX_SEEN_IDS = 512

    fun observe(previous: NotificationDeliveryState, currentIds: List<String>, unreadIds: Set<String>): NotificationDeliveryDecision {
        val boundedIds = currentIds.filter { it.isNotBlank() && it.length <= 256 }.distinct().take(MAX_SEEN_IDS)
        val oldIds = previous.seenIds.toSet()
        val fresh = if (previous.initialized) boundedIds.filter { it in unreadIds && it !in oldIds }.toSet() else emptySet()
        val state = NotificationDeliveryState(initialized = true,
            seenIds = (boundedIds + previous.seenIds).distinct().take(MAX_SEEN_IDS))
        return NotificationDeliveryDecision(state, fresh)
    }
}
