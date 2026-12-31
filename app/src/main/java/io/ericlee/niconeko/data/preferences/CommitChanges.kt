package io.ericlee.niconeko.data.preferences

import android.annotation.SuppressLint
import android.content.SharedPreferences

// KTX edit(commit = true) discards the result. Account and notification state must handle write failures.
@SuppressLint("UseKtx")
internal inline fun SharedPreferences.commitChanges(changes: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(changes).commit()
