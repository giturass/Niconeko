package io.ericlee.niconeko.ui.player

import kotlinx.coroutines.launch

internal enum class PlaybackToggleAction { Pause, Play, Restart, Retry }

internal fun playbackToggleAction(ended: Boolean, playWhenReady: Boolean, isLive: Boolean): PlaybackToggleAction = when {
    ended -> if (isLive) PlaybackToggleAction.Retry else PlaybackToggleAction.Restart
    playWhenReady -> PlaybackToggleAction.Pause
    else -> PlaybackToggleAction.Play
}

internal fun timelineFraction(position: Long, duration: Long): Float =
    if (duration <= 0) 0f else (position.coerceIn(0, duration).toDouble() / duration).toFloat()

internal fun timelinePosition(x: Float, width: Float, duration: Long): Long {
    if (!x.isFinite() || !width.isFinite() || width <= 0f || duration <= 0L) return 0L
    return ((x.toDouble() / width).coerceIn(0.0, 1.0) * duration).toLong().coerceIn(0L, duration)
}

internal enum class PlayerTapZone { Left, Center, Right }

/** Align the program's comment timeline with the delayed frame rendered by Media3. */
internal fun liveDanmakuPosition(programPositionMs: Long, liveOffsetMs: Long): Long =
    (programPositionMs.coerceAtLeast(0L) - liveOffsetMs.coerceAtLeast(0L)).coerceAtLeast(0L)

internal fun playerTapZone(x: Float, width: Float): PlayerTapZone = when {
    !x.isFinite() || !width.isFinite() || width <= 0f -> PlayerTapZone.Center
    x < width / 3f -> PlayerTapZone.Left
    x < width * 2f / 3f -> PlayerTapZone.Center
    else -> PlayerTapZone.Right
}

/** Controller semantics follow PiliPala: dragging does not pause/play and visibility expires after 3s. */
internal data class PlayerInteractionState(
    val controls: Boolean = false,
    val locked: Boolean = false,
    val scrubbing: Boolean = false,
    val scrubPosition: Long? = null,
    val boosting: Boolean = false,
    val editingComment: Boolean = false,
)

internal class PlayerInteractionController(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val seek: (Long) -> Unit,
    private val setSpeed: (Float) -> Unit,
    initialSpeed: Float = 1f,
    private val isLive: Boolean = false,
) {
    private val mutableState = kotlinx.coroutines.flow.MutableStateFlow(PlayerInteractionState())
    val state: kotlinx.coroutines.flow.StateFlow<PlayerInteractionState> = mutableState
    private var hideTask: kotlinx.coroutines.Job? = null
    private var baseSpeed = if (isLive) 1f else initialSpeed
    private var closed = false
    private var lastFullscreenGestureAt: Long? = null

    fun setControls(visible: Boolean) {
        if (closed) return
        if (!visible && state.value.editingComment) return
        mutableState.value = mutableState.value.copy(controls = visible)
        hideTask?.cancel()
        if (visible) scheduleHide()
    }

    fun toggleControls() = setControls(!state.value.controls)

    fun setCommentEditing(editing: Boolean) {
        if (closed || (editing && state.value.locked)) return
        mutableState.value = mutableState.value.copy(editingComment = editing)
        if (editing) setControls(true)
        else if (state.value.controls) scheduleHide()
    }

    fun setLocked(locked: Boolean) {
        if (closed) return
        endBoost()
        cancelScrub()
        mutableState.value = mutableState.value.copy(locked = locked, editingComment = false)
        setControls(!locked)
    }

    fun scrubTo(position: Long) {
        if (closed || state.value.locked || isLive) return
        mutableState.value = mutableState.value.copy(scrubbing = true, scrubPosition = position.coerceAtLeast(0L))
    }

    fun finishScrub(position: Long) {
        if (closed || state.value.locked || isLive) return
        seek(position.coerceAtLeast(0L))
        mutableState.value = mutableState.value.copy(scrubbing = false, scrubPosition = null)
        scheduleHide()
    }

    fun cancelScrub() {
        if (closed) return
        mutableState.value = mutableState.value.copy(scrubbing = false, scrubPosition = null)
        if (state.value.controls) scheduleHide()
    }

    fun updateBaseSpeed(speed: Float) {
        baseSpeed = if (isLive) 1f else speed
        if (!closed && !state.value.boosting) setSpeed(baseSpeed)
    }

    fun beginBoost() {
        if (closed || state.value.locked || state.value.boosting || isLive) return
        mutableState.value = mutableState.value.copy(boosting = true)
        setSpeed(2f)
    }

    fun endBoost() {
        if (closed || !state.value.boosting) return
        mutableState.value = mutableState.value.copy(boosting = false)
        setSpeed(baseSpeed)
    }

    fun acceptsVerticalGesture(nowMs: Long): Boolean = !closed &&
        lastFullscreenGestureAt?.let { nowMs - it >= 500L }.let { it != false }

    fun markFullscreenGesture(nowMs: Long): Boolean {
        if (!acceptsVerticalGesture(nowMs)) return false
        lastFullscreenGestureAt = nowMs
        return true
    }

    fun onPlaybackEnded() {
        if (closed) return
        setLocked(false)
    }

    fun close() {
        if (closed) return
        endBoost()
        hideTask?.cancel()
        mutableState.value = mutableState.value.copy(scrubbing = false, scrubPosition = null, editingComment = false)
        closed = true
    }

    private fun scheduleHide() {
        hideTask?.cancel()
        hideTask = scope.launchHide {
            if (!closed && !state.value.scrubbing && !state.value.editingComment) {
                mutableState.value = mutableState.value.copy(controls = false)
            }
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchHide(block: () -> Unit): kotlinx.coroutines.Job =
    launch {
        kotlinx.coroutines.delay(3_000)
        block()
    }

internal enum class PlayerVideoFit(val label: String) {
    Contain("包含"), Cover("覆盖"), Fill("填充"), FitHeight("高度适应"), FitWidth("宽度适应"), ScaleDown("缩小适应"),
}

/** The reference player uses a fixed 90-second span across the video width. */
internal fun referenceDraggedPosition(startMs: Long, deltaX: Float, width: Float, durationMs: Long): Long {
    if (!deltaX.isFinite() || !width.isFinite() || width <= 0f || durationMs <= 0) return startMs.coerceAtLeast(0)
    return (startMs + deltaX.toDouble() / width * 90_000L).toLong().coerceIn(0L, durationMs)
}

internal fun referenceDraggedLevel(start: Float, deltaY: Float, height: Float, brightness: Boolean): Float {
    if (height <= 0f || !height.isFinite() || !deltaY.isFinite()) return start.coerceIn(0f, 1f)
    return (start - deltaY / (height * if (brightness) 3f else 1f)).coerceIn(0f, 1f)
}

/** Match the reference's central vertical threshold: directional movement beyond seven pixels. */
internal fun fullscreenGestureTarget(fullscreen: Boolean, deltaY: Float, previousDeltaY: Float): Boolean? = when {
    fullscreen && deltaY > previousDeltaY && deltaY > 7f -> false
    !fullscreen && deltaY < previousDeltaY && deltaY < -7f -> true
    else -> null
}
