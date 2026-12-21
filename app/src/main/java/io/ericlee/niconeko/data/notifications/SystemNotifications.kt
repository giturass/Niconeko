package io.ericlee.niconeko.data.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.ericlee.niconeko.MainActivity
import io.ericlee.niconeko.R
import io.ericlee.niconeko.data.account.EncryptedSessionStore
import io.ericlee.niconeko.data.account.SessionSnapshotCodec
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class SystemNotificationMessage(val id: String, val title: String, val body: String, val unread: Boolean)

/** Local Android reminders after official inbox synchronization; no server push registration. */
class SystemNotifications(context: Context) {
    private val context = context.applicationContext
    private val preferences = this.context.getSharedPreferences("niconeko_message_notifications", Context.MODE_PRIVATE)
    private val manager = this.context.getSystemService(NotificationManager::class.java)

    init { createChannel() }

    fun createChannel() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "消息通知", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }

    fun permissionAvailable(): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE

    fun foregroundActive(active: Boolean) = synchronized(lock) { foreground = active }

    /** Called only with the application model's remotely verified current identity. */
    fun accountChanged(userId: String?, revision: Long) {
        ioScope.launch { accountChangedSync(userId, revision) }
    }

    private fun accountChangedSync(userId: String?, revision: Long) = synchronized(lock) {
        val validId = userId?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }
        if (preferences.getString(KEY_USER, null) == validId && preferences.getLong(KEY_REVISION, -1) == revision) return@synchronized
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork(WORK_NAME)
        cancelAccountNotifications()
        val edit = preferences.edit().putLong(KEY_REVISION, revision).putString(KEY_EPOCH, UUID.randomUUID().toString())
        if (validId == null) edit.remove(KEY_USER) else edit.putString(KEY_USER, validId)
        disabledInProcess = !edit.commit()
        if (!disabledInProcess) schedule()
    }

    fun permissionChanged() {
        ioScope.launch { permissionChangedSync() }
    }

    private fun permissionChangedSync() = synchronized(lock) {
        if (permissionAvailable()) schedule() else WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    /** Foreground data establishes the same deduplication baseline as a background sync. */
    fun deliver(userId: String, messages: List<SystemNotificationMessage>) {
        ioScope.launch { deliverSync(userId, messages) }
    }

    private fun deliverSync(userId: String, messages: List<SystemNotificationMessage>) = synchronized(lock) {
        if (disabledInProcess || preferences.getString(KEY_USER, null) != userId) return@synchronized
        observeAndDeliver(userId, messages)
    }

    internal fun canRun(userId: String, epoch: String): Boolean = synchronized(lock) {
        !disabledInProcess && !foreground && permissionAvailable() && isCurrent(userId, epoch)
    }

    internal fun deliverVerified(userId: String, epoch: String, session: String, messages: List<SystemNotificationMessage>): Boolean = synchronized(lock) {
        if (!canRun(userId, epoch)) return@synchronized false
        // The encrypted current selection is rechecked after both network requests. Do not mutate it here.
        val active = readActiveSession(context) ?: return@synchronized false
        if (active.userId != userId || active.session != session) return@synchronized false
        observeAndDeliver(userId, messages)
    }

    private fun observeAndDeliver(userId: String, messages: List<SystemNotificationMessage>): Boolean {
        val unique = messages.distinctBy { it.id }.take(512)
        val previous = NotificationDeliveryState(preferences.getBoolean("initialized_$userId", false),
            runCatching { Json.decodeFromString<List<String>>(preferences.getString("seen_$userId", "[]") ?: "[]") }.getOrDefault(emptyList()))
        val decision = SystemNotificationPolicy.observe(previous, unique.map { it.id }, unique.filter { it.unread }.map { it.id }.toSet())
        if (!preferences.edit().putBoolean("initialized_$userId", true)
                .putString("seen_$userId", Json.encodeToString(decision.state.seenIds)).commit()) return false
        unique.filterNot { it.unread }.forEach { manager.cancel(tag(userId), notificationId(it.id)) }
        if (foreground || !permissionAvailable()) return true
        for (message in unique.filter { it.id in decision.newUnreadIds }.take(MAX_ALERTS_PER_SYNC)) {
            val target = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_NOTIFICATIONS
                data = Uri.Builder().scheme("niconeko").authority("messages").appendPath(userId).appendPath(message.id).build()
                putExtra(EXTRA_USER_ID, userId)
                putExtra(EXTRA_NOTIFICATION_ID, message.id)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(context, notificationId("$userId:${message.id}"), target,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_message).setContentTitle("消息通知").setContentText("你有新消息").build()
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_message)
                .setContentTitle(message.title.ifBlank { "消息通知" }.take(120))
                .setContentText(message.body.take(200))
                .setStyle(NotificationCompat.BigTextStyle().bigText(message.body.take(1000)))
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setGroup("niconeko_messages_$userId")
                .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(pending).build()
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) break
            try { manager.notify(tag(userId), notificationId(message.id), notification) }
            catch (_: SecurityException) { break }
        }
        trimNotifications()
        return true
    }

    private fun isCurrent(userId: String, epoch: String) = preferences.getString(KEY_USER, null) == userId &&
        preferences.getString(KEY_EPOCH, null) == epoch

    private fun schedule() {
        if (!permissionAvailable() || disabledInProcess) return
        val userId = preferences.getString(KEY_USER, null) ?: return
        val epoch = preferences.getString(KEY_EPOCH, null) ?: return
        val request = PeriodicWorkRequestBuilder<SystemNotificationWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(EXTRA_USER_ID to userId, KEY_EPOCH to epoch)).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private fun cancelAccountNotifications() {
        manager.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }.forEach { manager.cancel(it.tag, it.id) }
    }

    private fun trimNotifications() {
        manager.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }
            .sortedByDescending { it.postTime }.drop(MAX_ACTIVE_ALERTS).forEach { manager.cancel(it.tag, it.id) }
    }

    companion object {
        const val ACTION_OPEN_NOTIFICATIONS = "io.ericlee.niconeko.OPEN_MESSAGE_NOTIFICATIONS"
        const val EXTRA_USER_ID = "message_user_id"
        const val EXTRA_NOTIFICATION_ID = "message_notification_id"
        internal const val KEY_EPOCH = "message_account_epoch"
        private const val KEY_USER = "active_user_id"
        private const val KEY_REVISION = "active_revision"
        private const val CHANNEL_ID = "niconeko_account_messages"
        private const val WORK_NAME = "niconeko_account_message_sync"
        private const val TAG_PREFIX = "niconeko_message_"
        private const val MAX_ALERTS_PER_SYNC = 5
        private const val MAX_ACTIVE_ALERTS = 8
        private val lock = Any()
        @OptIn(ExperimentalCoroutinesApi::class)
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        private var foreground = false
        private var disabledInProcess = false
        private fun tag(userId: String) = "$TAG_PREFIX$userId"
        private fun notificationId(id: String) = id.hashCode()

        internal class ActiveSession(val userId: String, val session: String)
        internal fun readActiveSession(context: Context): ActiveSession? = runCatching {
            val snapshot = SessionSnapshotCodec.decode(EncryptedSessionStore(context).read())
            val userId = snapshot.activeUserId ?: return@runCatching null
            val session = snapshot.activeSession() ?: return@runCatching null
            ActiveSession(userId, session)
        }.getOrNull()
    }
}
