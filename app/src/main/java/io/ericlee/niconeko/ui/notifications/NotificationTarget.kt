package io.ericlee.niconeko.ui.notifications

data class NotificationTarget(val userId: String, val notificationId: String?, val sequence: Long)

internal fun notificationTarget(userId: String?, notificationId: String?, sequence: Long): NotificationTarget? {
    val id = userId?.takeIf { it.matches(Regex("[1-9][0-9]{0,18}")) && it.toLongOrNull() != null } ?: return null
    val messageId = notificationId?.takeIf { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) }
    return NotificationTarget(id, messageId, sequence)
}
