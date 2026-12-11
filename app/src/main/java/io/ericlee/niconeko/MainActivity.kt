package io.ericlee.niconeko

import android.os.Bundle
import android.os.SystemClock
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.ericlee.niconeko.ui.NicoApp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ericlee.niconeko.data.notifications.SystemNotifications
import io.ericlee.niconeko.ui.navigation.DeepLinkRequest
import io.ericlee.niconeko.ui.navigation.parseNiconicoDeepLink
import io.ericlee.niconeko.ui.notifications.NotificationTarget
import io.ericlee.niconeko.ui.notifications.notificationTarget

class MainActivity : ComponentActivity() {
    private var notificationRequest by mutableStateOf<NotificationTarget?>(null)
    private var deepLinkRequest by mutableStateOf<DeepLinkRequest?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readLaunchIntent(intent)
        setContent {
            NicoApp(
                notificationTarget = notificationRequest,
                onNotificationHandled = {
                    notificationRequest = null
                    intent?.takeIf { it.action == SystemNotifications.ACTION_OPEN_NOTIFICATIONS }?.apply {
                        action = null
                        removeExtra(SystemNotifications.EXTRA_USER_ID)
                        removeExtra(SystemNotifications.EXTRA_NOTIFICATION_ID)
                    }
                },
                deepLinkRequest = deepLinkRequest,
                onDeepLinkHandled = {
                    deepLinkRequest = null
                    intent?.takeIf { it.action == Intent.ACTION_VIEW }?.apply {
                        action = null
                        data = null
                    }
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readLaunchIntent(intent)
    }

    private fun readLaunchIntent(intent: Intent?) {
        when (intent?.action) {
            SystemNotifications.ACTION_OPEN_NOTIFICATIONS -> {
                notificationRequest = notificationTarget(
                    intent.getStringExtra(SystemNotifications.EXTRA_USER_ID),
                    intent.getStringExtra(SystemNotifications.EXTRA_NOTIFICATION_ID),
                    SystemClock.elapsedRealtimeNanos(),
                )
            }
            Intent.ACTION_VIEW -> {
                parseNiconicoDeepLink(intent.dataString)?.let { target ->
                    deepLinkRequest = DeepLinkRequest(target, SystemClock.elapsedRealtimeNanos())
                }
            }
        }
    }
}
