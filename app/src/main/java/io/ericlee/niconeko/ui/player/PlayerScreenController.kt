package io.ericlee.niconeko.ui.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Shared by the detail layout and player controls; commands run on the UI thread. */
internal class PlayerScreenController {
    private val mutableFullscreen = MutableStateFlow(false)
    val fullscreen: StateFlow<Boolean> = mutableFullscreen.asStateFlow()
    private var closed = false

    fun enterFullscreen() {
        if (!closed) mutableFullscreen.value = true
    }

    fun exitFullscreen() {
        if (!closed) mutableFullscreen.value = false
    }

    fun toggleFullscreen() {
        if (!closed) mutableFullscreen.value = !mutableFullscreen.value
    }

    /** Consuming back exits fullscreen without also leaving the video detail. */
    fun back(): Boolean {
        if (closed || !mutableFullscreen.value) return false
        mutableFullscreen.value = false
        return true
    }

    /** Leaving the detail invalidates callbacks captured by old controls or gestures. */
    fun close() {
        if (closed) return
        closed = true
        mutableFullscreen.value = false
    }
}
