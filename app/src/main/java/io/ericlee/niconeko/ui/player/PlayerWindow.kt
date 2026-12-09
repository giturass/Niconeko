package io.ericlee.niconeko.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** The detail owns one Activity window throughout inline and fullscreen playback. */
@Composable
internal fun PlayerWindow(
    fullscreen: Boolean,
    inPictureInPicture: Boolean,
    portraitVideo: Boolean,
) {
    val activity = LocalContext.current.playerActivity() ?: return
    val view = LocalView.current

    DisposableEffect(activity, view) {
        val insets = WindowCompat.getInsetsController(activity.window, view)
        val previousOrientation = activity.requestedOrientation
        val previousBarsBehavior = insets.systemBarsBehavior
        onDispose {
            if (activity.requestedOrientation != previousOrientation) {
                activity.requestedOrientation = previousOrientation
            }
            insets.show(WindowInsetsCompat.Type.systemBars())
            insets.systemBarsBehavior = previousBarsBehavior
        }
    }

    DisposableEffect(activity, view, fullscreen, inPictureInPicture, portraitVideo) {
        if (!inPictureInPicture) {
            val orientation = when {
                !fullscreen -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                portraitVideo -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            if (activity.requestedOrientation != orientation) {
                activity.requestedOrientation = orientation
            }
        }

        val insets = WindowCompat.getInsetsController(activity.window, view)
        if (fullscreen) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
        // Only leaving the detail restores its original window; a mode change must not.
        onDispose { }
    }
}

private tailrec fun Context.playerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.playerActivity()
    else -> null
}
