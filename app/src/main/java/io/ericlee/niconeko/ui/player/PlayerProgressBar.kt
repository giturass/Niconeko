package io.ericlee.niconeko.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp

/** Isolates high-frequency media clock ticks from the player surface composition scope. */
@Stable
internal class PlayerProgressState(initialPosition: Long = 0L) {
    var position by mutableLongStateOf(initialPosition)
    var bufferedPosition by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
}

/** Video-specific thin timeline with an independent buffered layer and a generous touch target. */
@Composable
internal fun PlayerProgressBar(
    progress: PlayerProgressState,
    scrubPosition: Long? = null,
    onScrub: (Long) -> Unit, onCommit: (Long) -> Unit, onCancel: () -> Unit,
    modifier: Modifier = Modifier, interactive: Boolean = true, enabled: Boolean = true,
) {
    val color = MaterialTheme.colorScheme.primary
    val currentScrub = rememberUpdatedState(onScrub)
    val currentCommit = rememberUpdatedState(onCommit)
    val currentCancel = rememberUpdatedState(onCancel)
    val interactiveDuration = if (interactive) progress.duration else 0L
    val acceptsInput = enabled && interactive && interactiveDuration > 0
    val input = if (!acceptsInput) Modifier else Modifier
        .semantics {
            val currentPosition = scrubPosition ?: progress.position
            contentDescription = "播放进度，${timeText(currentPosition)}，共 ${timeText(interactiveDuration)}"
            progressBarRangeInfo = ProgressBarRangeInfo(
                currentPosition.coerceIn(0, interactiveDuration).toFloat(),
                0f..interactiveDuration.toFloat(),
            )
            setProgress { value ->
                if (!value.isFinite()) false else {
                    currentCommit.value(value.toLong().coerceIn(0, interactiveDuration)); true
                }
            }
        }
        .pointerInput(interactiveDuration) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val padding = 7.dp.toPx()
                fun seekTarget(x: Float) = timelinePosition(x - padding, size.width - padding * 2, interactiveDuration)
                var committed = false
                var target = seekTarget(down.position.x)
                currentScrub.value(target)
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        target = seekTarget(change.position.x)
                        change.consume()
                        if (!change.pressed) {
                            committed = true
                            currentCommit.value(target)
                            break
                        }
                        currentScrub.value(target)
                    }
                } finally {
                    if (!committed) currentCancel.value()
                }
            }
        }
    Canvas(modifier.fillMaxWidth().height(if (interactive) 40.dp else 3.dp).then(input)) {
        val currentDuration = progress.duration
        if (!interactive && currentDuration <= 0L) return@Canvas
        val currentPosition = scrubPosition ?: progress.position
        val currentBuffered = progress.bufferedPosition
        val inset = if (interactive) 7.dp.toPx() else 0f
        val width = (size.width - inset * 2).coerceAtLeast(0f)
        val y = size.height / 2f
        val start = Offset(inset, y)
        val stroke = if (interactive) 3.5.dp.toPx() else 3.dp.toPx()
        val progressFraction = timelineFraction(currentPosition, currentDuration)
        val bufferedFraction = timelineFraction(currentBuffered, currentDuration)
        drawLine(Color.White.copy(alpha = 0.2f), start, Offset(size.width - inset, y), stroke, StrokeCap.Round)
        if (bufferedFraction > 0f) drawLine(color.copy(alpha = 0.4f), start, Offset(inset + width * bufferedFraction, y), stroke, StrokeCap.Round)
        if (progressFraction > 0f) drawLine(color, start, Offset(inset + width * progressFraction, y), stroke, StrokeCap.Round)
        if (interactive && currentDuration > 0) drawCircle(color, 7.dp.toPx(), Offset(inset + width * progressFraction, y))
    }
}
