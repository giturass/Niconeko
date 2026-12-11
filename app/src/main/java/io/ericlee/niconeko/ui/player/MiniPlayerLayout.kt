package io.ericlee.niconeko.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MINI_PLAYER_ASPECT_RATIO = 16f / 9f
internal val MINI_PLAYER_DEFAULT_WIDTH = 208.dp
internal val MINI_PLAYER_MIN_WIDTH = 168.dp
internal val MINI_PLAYER_MAX_WIDTH = 300.dp
internal val MINI_PLAYER_EDGE_MARGIN = 12.dp

internal data class MiniPlayerBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
)

internal data class MiniPlayerPlacement(
    val x: Float,
    val y: Float,
    val snappedRight: Boolean,
    val verticalFraction: Float,
)

internal fun clampMiniPlayerWidth(
    requestedWidthPx: Float,
    minWidthPx: Float,
    maxWidthPx: Float,
): Float {
    val safeMax = maxWidthPx.coerceAtLeast(1f)
    val safeMin = minWidthPx.coerceAtMost(safeMax).coerceAtLeast(1f)
    return requestedWidthPx.coerceIn(safeMin, safeMax)
}

internal fun computeMiniPlayerBounds(
    containerWidthPx: Float,
    containerHeightPx: Float,
    cardWidthPx: Float,
    cardHeightPx: Float,
    leftInsetPx: Float,
    rightInsetPx: Float,
    topInsetPx: Float,
    bottomInsetPx: Float,
): MiniPlayerBounds {
    val maxX = (containerWidthPx - rightInsetPx - cardWidthPx).coerceAtLeast(leftInsetPx)
    val maxY = (containerHeightPx - bottomInsetPx - cardHeightPx).coerceAtLeast(topInsetPx)
    return MiniPlayerBounds(
        minX = leftInsetPx,
        maxX = maxX,
        minY = topInsetPx,
        maxY = maxY,
    )
}

internal fun resolveMiniPlayerAnchor(
    snappedRight: Boolean,
    verticalFraction: Float,
    bounds: MiniPlayerBounds,
): Offset {
    val x = if (snappedRight) bounds.maxX else bounds.minX
    val fraction = verticalFraction.coerceIn(0f, 1f)
    val y = bounds.minY + (bounds.maxY - bounds.minY) * fraction
    return Offset(x, y)
}

internal fun snapMiniPlayerRelease(
    currentX: Float,
    currentY: Float,
    velocityX: Float,
    velocityY: Float,
    bounds: MiniPlayerBounds,
): MiniPlayerPlacement {
    val projectedX = currentX + velocityX * 0.12f
    val midX = (bounds.minX + bounds.maxX) * 0.5f
    val snappedRight = projectedX >= midX
    val targetX = if (snappedRight) bounds.maxX else bounds.minX
    val projectedY = currentY + velocityY * 0.08f
    val targetY = projectedY.coerceIn(bounds.minY, bounds.maxY)
    val spanY = (bounds.maxY - bounds.minY).coerceAtLeast(0f)
    val verticalFraction = if (spanY > 0.5f) ((targetY - bounds.minY) / spanY).coerceIn(0f, 1f) else 1f
    return MiniPlayerPlacement(
        x = targetX,
        y = targetY,
        snappedRight = snappedRight,
        verticalFraction = verticalFraction,
    )
}

@Stable
internal class FloatingMiniPlayerState(
    initialWidthDp: Float = MINI_PLAYER_DEFAULT_WIDTH.value,
) {
    var widthDp by mutableFloatStateOf(initialWidthDp)
    var snappedRight by mutableStateOf(true)
    var verticalFraction by mutableFloatStateOf(1f)
    val offsetX = Animatable(0f)
    val offsetY = Animatable(0f)
    var initialized by mutableStateOf(false)
    var interacting by mutableStateOf(false)
}

@Composable
internal fun rememberFloatingMiniPlayerState(): FloatingMiniPlayerState =
    remember { FloatingMiniPlayerState() }

@Composable
internal fun Modifier.floatingMiniPlayer(
    state: FloatingMiniPlayerState,
    containerWidth: Dp,
    containerHeight: Dp,
    leftInset: Dp,
    rightInset: Dp,
    topInset: Dp,
    bottomInset: Dp,
): Modifier {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val containerWidthPx = with(density) { containerWidth.toPx() }
    val containerHeightPx = with(density) { containerHeight.toPx() }
    val leftInsetPx = with(density) { leftInset.toPx() }
    val rightInsetPx = with(density) { rightInset.toPx() }
    val topInsetPx = with(density) { topInset.toPx() }
    val bottomInsetPx = with(density) { bottomInset.toPx() }
    val minWidthPx = with(density) { MINI_PLAYER_MIN_WIDTH.toPx() }
    val maxWidthPx = with(density) {
        minOf(MINI_PLAYER_MAX_WIDTH, (containerWidth - leftInset - rightInset).coerceAtLeast(MINI_PLAYER_MIN_WIDTH)).toPx()
    }
    val cardWidthPx = clampMiniPlayerWidth(
        requestedWidthPx = with(density) { state.widthDp.dp.toPx() },
        minWidthPx = minWidthPx,
        maxWidthPx = maxWidthPx,
    )
    val cardHeightPx = cardWidthPx / MINI_PLAYER_ASPECT_RATIO
    val cardWidthDp = with(density) { cardWidthPx.toDp() }
    val cardHeightDp = with(density) { cardHeightPx.toDp() }
    val bounds = computeMiniPlayerBounds(
        containerWidthPx = containerWidthPx,
        containerHeightPx = containerHeightPx,
        cardWidthPx = cardWidthPx,
        cardHeightPx = cardHeightPx,
        leftInsetPx = leftInsetPx,
        rightInsetPx = rightInsetPx,
        topInsetPx = topInsetPx,
        bottomInsetPx = bottomInsetPx,
    )

    LaunchedEffect(bounds, state.interacting) {
        if (state.interacting) return@LaunchedEffect
        val anchor = resolveMiniPlayerAnchor(state.snappedRight, state.verticalFraction, bounds)
        if (!state.initialized) {
            state.offsetX.snapTo(anchor.x)
            state.offsetY.snapTo(anchor.y)
            state.initialized = true
        } else {
            val spec = spring<Float>(
                dampingRatio = 0.85f,
                stiffness = Spring.StiffnessMediumLow,
            )
            launch { state.offsetX.animateTo(anchor.x, spec) }
            launch { state.offsetY.animateTo(anchor.y, spec) }
        }
    }

    val latestBounds by rememberUpdatedState(bounds)
    val latestDensity by rememberUpdatedState(density)
    val latestContainerWidthPx by rememberUpdatedState(containerWidthPx)
    val latestContainerHeightPx by rememberUpdatedState(containerHeightPx)
    val latestLeftInsetPx by rememberUpdatedState(leftInsetPx)
    val latestRightInsetPx by rememberUpdatedState(rightInsetPx)
    val latestTopInsetPx by rememberUpdatedState(topInsetPx)
    val latestBottomInsetPx by rememberUpdatedState(bottomInsetPx)
    val latestMinWidthPx by rememberUpdatedState(minWidthPx)
    val latestMaxWidthPx by rememberUpdatedState(maxWidthPx)

    return this
        .offset { IntOffset(state.offsetX.value.roundToInt(), state.offsetY.value.roundToInt()) }
        .size(cardWidthDp, cardHeightDp)
        .pointerInput(state) {
            detectFloatingMiniPlayerGestures(
                state = state,
                scope = scope,
                boundsProvider = { latestBounds },
                resizeBoundsProvider = { newWidthPx ->
                    val clampedWidth = clampMiniPlayerWidth(newWidthPx, latestMinWidthPx, latestMaxWidthPx)
                    val newHeightPx = clampedWidth / MINI_PLAYER_ASPECT_RATIO
                    clampedWidth to computeMiniPlayerBounds(
                        containerWidthPx = latestContainerWidthPx,
                        containerHeightPx = latestContainerHeightPx,
                        cardWidthPx = clampedWidth,
                        cardHeightPx = newHeightPx,
                        leftInsetPx = latestLeftInsetPx,
                        rightInsetPx = latestRightInsetPx,
                        topInsetPx = latestTopInsetPx,
                        bottomInsetPx = latestBottomInsetPx,
                    )
                },
                pxToDp = { px -> with(latestDensity) { px.toDp().value } },
                dpToPx = { dp -> with(latestDensity) { dp.dp.toPx() } },
            )
        }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectFloatingMiniPlayerGestures(
    state: FloatingMiniPlayerState,
    scope: CoroutineScope,
    boundsProvider: () -> MiniPlayerBounds,
    resizeBoundsProvider: (Float) -> Pair<Float, MiniPlayerBounds>,
    pxToDp: (Float) -> Float,
    dpToPx: (Float) -> Float,
) {
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var pastSlop = false
        var cumulativePan = Offset.Zero
        var cumulativeZoom = 1f
        var dragX = state.offsetX.value
        var dragY = state.offsetY.value
        val velocityTracker = VelocityTracker()

        try {
            while (true) {
                val event = awaitPointerEvent()
                val activeChanges = event.changes.filter { it.pressed }
                if (activeChanges.isEmpty()) break

                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()

                if (!pastSlop) {
                    cumulativePan += panChange
                    cumulativeZoom *= zoomChange
                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                    val zoomMotion = abs(1f - cumulativeZoom) * centroidSize
                    if (activeChanges.size >= 2 && zoomMotion > touchSlop ||
                        cumulativePan.getDistance() > touchSlop
                    ) {
                        pastSlop = true
                        state.interacting = true
                        dragX = state.offsetX.value + cumulativePan.x
                        dragY = state.offsetY.value + cumulativePan.y
                        val targetX = dragX
                        val targetY = dragY
                        scope.launch {
                            state.offsetX.stop()
                            state.offsetY.stop()
                            state.offsetX.snapTo(targetX)
                            state.offsetY.snapTo(targetY)
                        }
                        activeChanges.firstOrNull()?.let {
                            velocityTracker.addPosition(it.uptimeMillis, Offset(dragX, dragY))
                        }
                        activeChanges.forEach { if (it.positionChanged()) it.consume() }
                    }
                } else {
                    if (activeChanges.size >= 2 && abs(zoomChange - 1f) > 0.001f) {
                        val oldWidthPx = dpToPx(state.widthDp)
                        val oldHeightPx = oldWidthPx / MINI_PLAYER_ASPECT_RATIO
                        val (newWidthPx, newBounds) = resizeBoundsProvider(oldWidthPx * zoomChange)
                        val newHeightPx = newWidthPx / MINI_PLAYER_ASPECT_RATIO
                        val deltaW = newWidthPx - oldWidthPx
                        val deltaH = newHeightPx - oldHeightPx
                        state.widthDp = pxToDp(newWidthPx)
                        dragX = (dragX - deltaW * 0.5f + panChange.x)
                            .coerceIn(newBounds.minX, newBounds.maxX)
                        dragY = (dragY - deltaH * 0.5f + panChange.y)
                            .coerceIn(newBounds.minY, newBounds.maxY)
                        val targetX = dragX
                        val targetY = dragY
                        scope.launch {
                            state.offsetX.snapTo(targetX)
                            state.offsetY.snapTo(targetY)
                        }
                    } else if (panChange != Offset.Zero) {
                        dragX += panChange.x
                        dragY += panChange.y
                        val targetX = dragX
                        val targetY = dragY
                        scope.launch {
                            state.offsetX.snapTo(targetX)
                            state.offsetY.snapTo(targetY)
                        }
                    }
                    if (activeChanges.size == 1) {
                        val change = activeChanges.first()
                        velocityTracker.addPosition(change.uptimeMillis, Offset(dragX, dragY))
                    }
                    activeChanges.forEach { if (it.positionChanged()) it.consume() }
                }
            }
        } finally {
            if (pastSlop) {
                val velocity = velocityTracker.calculateVelocity()
                val currentBounds = boundsProvider()
                val target = snapMiniPlayerRelease(
                    currentX = dragX,
                    currentY = dragY,
                    velocityX = velocity.x,
                    velocityY = velocity.y,
                    bounds = currentBounds,
                )
                state.snappedRight = target.snappedRight
                state.verticalFraction = target.verticalFraction
                state.interacting = false
                val spec = spring<Float>(
                    dampingRatio = 0.82f,
                    stiffness = Spring.StiffnessMediumLow,
                )
                scope.launch { state.offsetX.animateTo(target.x, spec) }
                scope.launch { state.offsetY.animateTo(target.y, spec) }
            } else {
                state.interacting = false
            }
        }
    }
}
