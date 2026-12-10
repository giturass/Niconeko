package io.ericlee.niconeko.data.player

import android.content.SharedPreferences
import androidx.core.content.edit

/** A resolution ceiling shared by all videos. Zero allows automatic selection without a ceiling. */
internal class PlaybackQualityPreferences(private val preferences: SharedPreferences) {
    var height: Int
        get() {
            val saved = try { preferences.getInt(KEY, 0) } catch (_: ClassCastException) { 0 }
            return saved.takeIf { it >= 0 && it < Int.MAX_VALUE } ?: 0
        }
        set(value) {
            require(value >= 0 && value < Int.MAX_VALUE) { "画质上限无效" }
            preferences.edit { putInt(KEY, value) }
        }

    val maxVideoHeight: Int get() = height.takeUnless { it == 0 } ?: Int.MAX_VALUE

    companion object {
        internal const val KEY = "max_video_height"
    }
}
