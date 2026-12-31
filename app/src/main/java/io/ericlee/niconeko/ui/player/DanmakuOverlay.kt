package io.ericlee.niconeko.ui.player

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import io.ericlee.niconeko.data.comments.DanmakuComment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/** Positions derive from media time: pausing, seeking and speed changes stay synchronized. */
@Composable
fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    isPlaying: Boolean,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
    positionProvider: () -> Long,
    pausedPositionProvider: () -> Long = positionProvider,
    translateText: ((String) -> String?)? = null,
    translationRevisionProvider: () -> Long = { 0L },
    onRequestTranslationBatch: ((List<String>) -> Unit)? = null,
) {
    if (!settings.enabled) return
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val density = LocalDensity.current
    val textSize = with(density) { (18.sp * settings.textScale).toPx() }
    val strokeWidth = (textSize * 0.12f).coerceIn(2f, 4.5f)
    val typefaces = remember {
        arrayOf(
            android.graphics.Typeface.DEFAULT_BOLD,
            android.graphics.Typeface.create(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD),
            android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD),
        )
    }
    val fillPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    val strokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    BoxWithConstraints(modifier.clipToBounds()) {
        val width = with(density) { maxWidth.toPx() }
        val height = with(density) { maxHeight.toPx() }
        val laneHeight = textSize * 1.45f
        val lanes = (height * settings.areaFraction / laneHeight).toInt().coerceIn(1, 12)
        val scrollDurationMs = (7000f / settings.speedScale.coerceIn(0.5f, 1.5f))
        val scrollDurationLong = scrollDurationMs.toLong()
        val filterKey = remember(
            settings.blockedWords, settings.density, textSize,
            settings.speedScale, settings.showScroll, settings.showTop, settings.showBottom, settings.showColored,
        ) {
            listOf(
                settings.blockedWords, settings.density, textSize,
                settings.speedScale, settings.showScroll, settings.showTop, settings.showBottom, settings.showColored,
            )
        }
        val layout by produceState(
            initialValue = emptyList<LaidOutComment>(),
            key1 = comments,
            key2 = filterKey,
            key3 = width to lanes,
        ) {
            if (comments.isEmpty() || width <= 0f || lanes <= 0) {
                value = emptyList()
                return@produceState
            }
            value = withContext(Dispatchers.Default) {
                val measuringPaint = Paint().apply {
                    this.textSize = textSize
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                layoutDanmaku(
                    comments = comments,
                    blockedWords = settings.blockedWords,
                    density = settings.density,
                    viewportWidth = width,
                    lanes = lanes,
                    textSize = textSize,
                    measureWidth = { measuringPaint.measureText(it) },
                    checkActive = { coroutineContext.ensureActive() },
                    measureStyledWidth = { text, scale, font ->
                        measuringPaint.textSize = textSize * scale
                        measuringPaint.typeface = typefaces[font]
                        measuringPaint.measureText(text)
                    },
                    scrollDurationMs = scrollDurationMs,
                    showScroll = settings.showScroll,
                    showTop = settings.showTop,
                    showBottom = settings.showBottom,
                    showColored = settings.showColored,
                    assignLanes = false,
                )
            }
        }
        val framePlanner = remember(filterKey, width, lanes, settings.translateComments) { DanmakuFramePlanner() }
        // Invalidate drawing at display refresh rate only while visible comments are on screen;
        // otherwise sleep in short intervals until the next comment window approaches.
        val frame = remember { mutableLongStateOf(0L) }
        val hasComments = layout.isNotEmpty()
        val currentTranslateText by rememberUpdatedState(translateText)
        val currentRequestTranslationBatch by rememberUpdatedState(onRequestTranslationBatch)
        val currentPositionProvider by rememberUpdatedState(positionProvider)
        val currentPausedPositionProvider by rememberUpdatedState(pausedPositionProvider)
        LaunchedEffect(isPlaying, hasComments, layout, scrollDurationLong, visible) {
            if (visible && isPlaying && hasComments) {
                var wasActive = true
                while (isActive) {
                    val pos = currentPositionProvider()
                    val activeNow = hasActiveDanmaku(layout, pos, scrollDurationLong)
                    if (activeNow) {
                        wasActive = true
                        withFrameNanos { frame.longValue = it }
                    } else {
                        if (wasActive) {
                            wasActive = false
                            withFrameNanos { frame.longValue = it }
                        }
                        val nextIndex = lowerBoundByPositionMs(layout, pos)
                        val waitMs = if (nextIndex < layout.size) {
                            (layout[nextIndex].positionMs - pos - 32L).coerceIn(32L, 250L)
                        } else {
                            250L
                        }
                        delay(waitMs)
                    }
                }
            }
        }
        DisposableEffect(Unit) {
            onDispose { currentRequestTranslationBatch?.invoke(emptyList()) }
        }
        val currentLayout by rememberUpdatedState(layout)
        LaunchedEffect(settings.translateComments, isPlaying, visible) {
            val requestBatch = currentRequestTranslationBatch ?: return@LaunchedEffect
            if (!settings.translateComments || !visible) {
                requestBatch(emptyList())
                return@LaunchedEffect
            }
            while (isActive) {
                val activeLayout = currentLayout
                if (activeLayout.isEmpty()) {
                    requestBatch(emptyList())
                    if (!isPlaying) break
                    delay(500)
                    continue
                }
                val pos = if (isPlaying) currentPositionProvider() else currentPausedPositionProvider()
                val upcoming = selectUpcomingCommentsForTranslation(
                    layout = activeLayout,
                    positionMs = pos,
                    isAlreadyTranslated = { text -> currentTranslateText?.invoke(text) != null },
                )
                requestBatch(upcoming)
                if (!isPlaying) break
                delay(1000)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            if (layout.isEmpty()) return@Canvas
            val revision = if (settings.translateComments) translationRevisionProvider() else 0L
            val mediaPosition = if (isPlaying) {
                @Suppress("UNUSED_VARIABLE") val frameTime = frame.longValue
                positionProvider()
            } else {
                pausedPositionProvider()
            }
            val alphaInt = (settings.opacity.coerceIn(0.1f, 1f) * 255).toInt() and 0xFF
            val alphaMask = alphaInt shl 24
            strokePaint.color = alphaMask
            strokePaint.strokeWidth = strokeWidth
            val nativeCanvas = drawContext.canvas.nativeCanvas
            @Suppress("UNUSED_VARIABLE") val currentTranslationRevision = revision
            val visible = framePlanner.frame(layout, mediaPosition, size.width, lanes, textSize, scrollDurationMs,
                translate = translateText.takeIf { settings.translateComments },
                blockedWords = settings.blockedWords,
                measureWidth = { text, scale, font ->
                    fillPaint.textSize = textSize * scale
                    fillPaint.typeface = typefaces[font]
                    fillPaint.measureText(text)
                })
            var lastSizeScale = Float.NaN
            var lastFont = -1
            for (item in visible) {
                val elapsed = mediaPosition - item.positionMs
                if (elapsed < 0) break
                if (elapsed > if (item.fixed == 0) scrollDurationLong else 4000L) continue
                if (lastSizeScale != item.sizeScale) {
                    val scaledSize = textSize * item.sizeScale
                    fillPaint.textSize = scaledSize
                    strokePaint.textSize = scaledSize
                    lastSizeScale = item.sizeScale
                }
                if (lastFont != item.font) {
                    val tf = typefaces[item.font]
                    fillPaint.typeface = tf
                    strokePaint.typeface = tf
                    lastFont = item.font
                }
                fillPaint.color = alphaMask or item.colorRgb
                val x = if (item.fixed != 0) (size.width - item.width) / 2f else
                    size.width - (size.width + item.width) * (elapsed / scrollDurationMs)
                val y = danmakuYPosition(item.fixed, item.lane, item.laneSpan, laneHeight, size.height)
                nativeCanvas.drawText(item.text, x, y, strokePaint)
                nativeCanvas.drawText(item.text, x, y, fillPaint)
            }
        }
    }
}
