package io.ericlee.niconeko.ui.player

import android.graphics.Paint
import androidx.core.content.edit
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.commentCommandColor
import io.ericlee.niconeko.data.comments.commentCommandFont
import io.ericlee.niconeko.data.comments.commentCommandPosition
import io.ericlee.niconeko.data.comments.commentCommandSizeScale
import io.ericlee.niconeko.data.translation.isNonTranslatableComment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil

data class DanmakuSettings(
    val enabled: Boolean = true,
    val opacity: Float = 0.85f,
    val textScale: Float = 1f,
    val areaFraction: Float = 0.5f,
    val density: Float = 0.6f,
    val speedScale: Float = 1f,
    val showScroll: Boolean = true,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val showColored: Boolean = true,
    val blockedWords: Set<String> = emptySet(),
    val translateComments: Boolean = false,
    val translateOutgoingToJapanese: Boolean = false,
)

@Composable
fun rememberDanmakuSettings(): MutableState<DanmakuSettings> {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("danmaku", android.content.Context.MODE_PRIVATE) }
    val state = remember(preferences) {
        mutableStateOf(DanmakuSettings(
            enabled = preferences.getBoolean("enabled", true),
            opacity = preferences.getFloat("opacity", 0.85f).coerceIn(0.2f, 1f),
            textScale = preferences.getFloat("textScale", 1f).coerceIn(0.7f, 1.5f),
            areaFraction = preferences.getFloat("areaFraction", 0.5f).coerceIn(0.25f, 1f),
            density = preferences.getFloat("density", 0.6f).coerceIn(0.1f, 1f),
            speedScale = preferences.getFloat("speedScale", 1f).coerceIn(0.5f, 1.5f),
            showScroll = preferences.getBoolean("showScroll", true),
            showTop = preferences.getBoolean("showTop", true),
            showBottom = preferences.getBoolean("showBottom", true),
            showColored = preferences.getBoolean("showColored", true),
            blockedWords = preferences.getStringSet("blockedWords", emptySet()).orEmpty().toSet(),
        ))
    }
    LaunchedEffect(state.value) {
        val settings = state.value
        preferences.edit {
            putBoolean("enabled", settings.enabled)
            putFloat("opacity", settings.opacity)
            putFloat("textScale", settings.textScale)
            putFloat("areaFraction", settings.areaFraction)
            putFloat("density", settings.density)
            putFloat("speedScale", settings.speedScale)
            putBoolean("showScroll", settings.showScroll)
            putBoolean("showTop", settings.showTop)
            putBoolean("showBottom", settings.showBottom)
            putBoolean("showColored", settings.showColored)
            putStringSet("blockedWords", settings.blockedWords.toSet())
        }
    }
    return state
}

internal data class LaidOutComment(
    val positionMs: Long,
    val text: String,
    val colorRgb: Int,
    val lane: Int,
    val width: Float,
    val fixed: Int,
    val sizeScale: Float = 1f,
    val laneSpan: Int = 1,
    val font: Int = 0,
)

internal fun layoutDanmaku(
    comments: List<DanmakuComment>,
    blockedWords: Set<String>,
    density: Float,
    viewportWidth: Float,
    lanes: Int,
    textSize: Float,
    measureWidth: (String) -> Float,
    checkActive: () -> Unit = {},
    measureStyledWidth: ((String, Float, Int) -> Float)? = null,
    scrollDurationMs: Float = 7000f,
    showScroll: Boolean = true,
    showTop: Boolean = true,
    showBottom: Boolean = true,
    showColored: Boolean = true,
): List<LaidOutComment> {
    if (comments.isEmpty() || viewportWidth <= 0f || lanes <= 0) return emptyList()
    val effectiveScrollDurationMs = scrollDurationMs.coerceIn(3000f, 15000f)
    val densityThreshold = (density * 100).toInt()
    val hasBlockedWords = blockedWords.isNotEmpty()
    val filtered = ArrayList<DanmakuComment>(comments.size)
    var isSorted = true
    var previousPositionMs = Long.MIN_VALUE
    for (i in comments.indices) {
        if (i and 255 == 0) checkActive()
        val c = comments[i]
        if (c.body.isBlank() || c.body.length > 160 || c.score < -10000) continue
        val positionCmd = commentCommandPosition(c.commands)
        if (positionCmd == "ue" && !showTop) continue
        if (positionCmd == "shita" && !showBottom) continue
        if (positionCmd != "ue" && positionCmd != "shita" && !showScroll) continue
        val colorRgb = commentCommandColor(c.commands) and 0x00FFFFFF
        if (!showColored && colorRgb != 0xFFFFFF) continue
        if (densityThreshold < 100 && (c.id.hashCode().toLong().and(0x7FFFFFFF) % 100) >= densityThreshold) continue
        if (hasBlockedWords && blockedWords.any { c.body.contains(it, ignoreCase = true) }) continue
        if (c.positionMs < previousPositionMs) isSorted = false
        previousPositionMs = c.positionMs
        filtered.add(c)
    }
    if (filtered.isEmpty()) return emptyList()
    if (!isSorted) filtered.sortBy { it.positionMs }
    val laneEnds = LongArray(lanes) { Long.MIN_VALUE }
    val prior = arrayOfNulls<LaidOutComment>(lanes)
    val topEnds = LongArray(lanes) { Long.MIN_VALUE }
    val bottomEnds = LongArray(lanes) { Long.MIN_VALUE }
    return buildList(filtered.size) {
        for (index in filtered.indices) {
            if (index and 63 == 0) checkActive()
            val comment = filtered[index]
            val text = if ('\n' in comment.body) comment.body.replace('\n', ' ') else comment.body
            val sizeScale = commentCommandSizeScale(comment.commands)
            val laneSpan = ceil(sizeScale).toInt().coerceIn(1, lanes)
            val font = when (commentCommandFont(comment.commands)) {
                "mincho" -> 1
                "gothic" -> 2
                else -> 0
            }
            val measured = measureStyledWidth?.invoke(text, sizeScale, font) ?: (measureWidth(text) * sizeScale)
            val fixed = when (commentCommandPosition(comment.commands)) {
                "ue" -> 1
                "shita" -> 2
                else -> 0
            }
            val ends = when (fixed) { 1 -> topEnds; 2 -> bottomEnds; else -> laneEnds }
            var chosenLane = -1
            for (laneIndex in 0..(lanes - laneSpan)) {
                val fits = (laneIndex until laneIndex + laneSpan).all { occupiedLane ->
                    if (fixed != 0) ends[occupiedLane] <= comment.positionMs
                    else {
                        val last = prior[occupiedLane]
                        if (last == null) true else {
                            val elapsed = comment.positionMs - last.positionMs
                            val previousSpeed = (viewportWidth + last.width) / effectiveScrollDurationMs
                            val speed = (viewportWidth + measured) / effectiveScrollDurationMs
                            val gap = previousSpeed * elapsed - last.width
                            val remaining = (effectiveScrollDurationMs - elapsed).coerceAtLeast(0f)
                            val spacing = textSize * maxOf(sizeScale, last.sizeScale)
                            gap >= spacing && (speed <= previousSpeed || gap - (speed - previousSpeed) * remaining >= spacing)
                        }
                    }
                }
                if (fits) {
                    chosenLane = laneIndex
                    break
                }
            }
            if (chosenLane < 0) continue
            val item = LaidOutComment(
                positionMs = comment.positionMs,
                text = text,
                colorRgb = commentCommandColor(comment.commands) and 0x00FFFFFF,
                lane = chosenLane,
                width = measured,
                fixed = fixed,
                sizeScale = sizeScale,
                laneSpan = laneSpan,
                font = font,
            )
            add(item)
            for (occupiedLane in chosenLane until chosenLane + laneSpan) {
                ends[occupiedLane] = comment.positionMs + 4000
                if (fixed == 0) prior[occupiedLane] = item
            }
        }
    }
}

internal fun hasActiveDanmaku(layout: List<LaidOutComment>, positionMs: Long, scrollDurationMs: Long): Boolean {
    if (layout.isEmpty()) return false
    val lookback = maxOf(scrollDurationMs, 4000L)
    val first = lowerBoundByPositionMs(layout, positionMs - lookback)
    for (index in first until layout.size) {
        val item = layout[index]
        val elapsed = positionMs - item.positionMs
        if (elapsed < 0L) return false
        val maxAge = if (item.fixed == 0) scrollDurationMs else 4000L
        if (elapsed <= maxAge) return true
    }
    return false
}

internal fun danmakuYPosition(
    fixed: Int,
    lane: Int,
    laneSpan: Int,
    laneHeight: Float,
    viewportHeight: Float,
): Float = if (fixed == 2) {
    (viewportHeight - lane * laneHeight - 10f).coerceAtLeast(laneHeight)
} else {
    (lane + laneSpan) * laneHeight
}

internal fun lowerBoundByPositionMs(layout: List<LaidOutComment>, targetMs: Long): Int {
    var low = 0
    var high = layout.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (layout[mid].positionMs < targetMs) low = mid + 1 else high = mid
    }
    return low
}

internal fun selectUpcomingCommentsForTranslation(
    layout: List<LaidOutComment>,
    positionMs: Long,
    windowBehindMs: Long = 2_000L,
    windowAheadMs: Long = 35_000L,
    maxCount: Int = 24,
    maxScanItems: Int = 400,
    isAlreadyTranslated: (String) -> Boolean = { false },
): List<String> {
    if (layout.isEmpty() || maxCount <= 0) return emptyList()
    val startMs = positionMs - windowBehindMs
    val endMs = positionMs + windowAheadMs
    val first = lowerBoundByPositionMs(layout, startMs)
    val scanEnd = minOf(layout.size, first + maxScanItems.coerceAtLeast(maxCount))
    val counts = LinkedHashMap<String, Int>()
    val firstSeen = HashMap<String, Long>()
    for (index in first until scanEnd) {
        val item = layout[index]
        if (item.positionMs > endMs) break
        val text = item.text
        if (!isNonTranslatableComment(text) && !isAlreadyTranslated(text)) {
            counts[text] = (counts[text] ?: 0) + 1
            if (text !in firstSeen) firstSeen[text] = item.positionMs
        }
    }
    if (counts.size <= maxCount) return counts.keys.toList()
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { firstSeen[it.key] ?: Long.MAX_VALUE })
        .take(maxCount)
        .map { it.key }
}

private data class CachedDanmakuTranslation(
    val text: String,
    val width: Float,
    val blocked: Boolean,
)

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
    // Bounded per-frame translation + text width cache to avoid per-frame allocations and measureText calls.
    val translationCache = remember { HashMap<String, CachedDanmakuTranslation>(64) }
    var cachedRevision by remember { mutableLongStateOf(Long.MIN_VALUE) }
    var cachedTextSize by remember { mutableFloatStateOf(-1f) }
    var cachedBlockedWords by remember { mutableStateOf<Set<String>>(emptySet()) }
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
                )
            }
        }
        // Invalidate drawing at display refresh rate only while visible comments are on screen;
        // otherwise sleep in short intervals until the next comment window approaches.
        val frame = remember { mutableLongStateOf(0L) }
        val hasComments = layout.isNotEmpty()
        val currentTranslateText by rememberUpdatedState(translateText)
        val currentRequestTranslationBatch by rememberUpdatedState(onRequestTranslationBatch)
        val currentPositionProvider by rememberUpdatedState(positionProvider)
        val currentPausedPositionProvider by rememberUpdatedState(pausedPositionProvider)
        LaunchedEffect(isPlaying, hasComments, layout, scrollDurationLong) {
            if (isPlaying && hasComments) {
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
        LaunchedEffect(settings.translateComments, isPlaying) {
            val requestBatch = currentRequestTranslationBatch ?: return@LaunchedEffect
            if (!settings.translateComments) {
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
            // Lower-bound binary search skips history without missing duplicate timestamps at the boundary.
            val first = lowerBoundByPositionMs(layout, mediaPosition - maxOf(scrollDurationLong, 4000L))
            val nativeCanvas = drawContext.canvas.nativeCanvas
            val translator = if (settings.translateComments) translateText else null
            if (translator != null && (cachedRevision != revision || cachedTextSize != textSize || cachedBlockedWords != settings.blockedWords)) {
                translationCache.clear()
                cachedRevision = revision
                cachedTextSize = textSize
                cachedBlockedWords = settings.blockedWords
            }
            var lastSizeScale = Float.NaN
            var lastFont = -1
            for (index in first until layout.size) {
                val item = layout[index]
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
                val drawText: String
                val drawWidth: Float
                if (translator != null) {
                    val cacheKey = if (item.sizeScale == 1f && item.font == 0) item.text
                    else "${item.sizeScale}:${item.font}:${item.text}"
                    var resolved = translationCache[cacheKey]
                    if (resolved == null) {
                        val raw = translator.invoke(item.text)
                        val cleaned = raw?.let { s ->
                            val replaced = if ('\n' in s) s.replace('\n', ' ') else s
                            replaced.trim().takeIf(String::isNotEmpty)
                        }
                        if (cleaned != null) {
                            val isBlocked = settings.blockedWords.isNotEmpty() &&
                                settings.blockedWords.any { cleaned.contains(it, ignoreCase = true) }
                            val w = if (isBlocked) 0f else fillPaint.measureText(cleaned)
                            resolved = CachedDanmakuTranslation(cleaned, w, isBlocked)
                            if (translationCache.size >= 512) translationCache.clear()
                            translationCache[cacheKey] = resolved
                        }
                    }
                    if (resolved != null) {
                        if (resolved.blocked) continue
                        drawText = resolved.text
                        drawWidth = resolved.width
                    } else {
                        drawText = item.text
                        drawWidth = item.width
                    }
                } else {
                    drawText = item.text
                    drawWidth = item.width
                }
                fillPaint.color = alphaMask or item.colorRgb
                val x = if (item.fixed != 0) (size.width - drawWidth) / 2f else
                    size.width - (size.width + drawWidth) * (elapsed / scrollDurationMs)
                val y = danmakuYPosition(item.fixed, item.lane, item.laneSpan, laneHeight, size.height)
                nativeCanvas.drawText(drawText, x, y, strokePaint)
                nativeCanvas.drawText(drawText, x, y, fillPaint)
            }
        }
    }
}

@Composable
private fun DanmakuSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onChange: (Float) -> Unit,
) {
    val state = remember(range, steps) { SliderState(value, steps, range) }
    state.value = value
    Slider(state = state, onValueChange = onChange)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DanmakuSettingsPanel(settings: DanmakuSettings, onChange: (DanmakuSettings) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("显示弹幕", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Switch(settings.enabled, { onChange(settings.copy(enabled = it)) })
        }
        Text("透明度 ${(settings.opacity * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.opacity, 0.2f..1f) { onChange(settings.copy(opacity = it)) }
        Text("字号 ${(settings.textScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.textScale, 0.7f..1.5f) { onChange(settings.copy(textScale = it)) }
        Text("滚动速度 ${(settings.speedScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.speedScale, 0.5f..1.5f) { onChange(settings.copy(speedScale = it)) }
        Text("密度 ${(settings.density * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.density, 0.1f..1f) { onChange(settings.copy(density = it)) }
        Text("显示区域 ${(settings.areaFraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        DanmakuSlider(settings.areaFraction, 0.25f..1f, steps = 2) { onChange(settings.copy(areaFraction = it)) }
        Text("弹幕类型", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(settings.showScroll, { onChange(settings.copy(showScroll = !settings.showScroll)) }, label = { Text("滚动") })
            FilterChip(settings.showTop, { onChange(settings.copy(showTop = !settings.showTop)) }, label = { Text("顶部") })
            FilterChip(settings.showBottom, { onChange(settings.copy(showBottom = !settings.showBottom)) }, label = { Text("底部") })
            FilterChip(settings.showColored, { onChange(settings.copy(showColored = !settings.showColored)) }, label = { Text("彩色") })
        }
        var words by remember { mutableStateOf(settings.blockedWords.joinToString("，")) }
        LaunchedEffect(settings.blockedWords) {
            val parsed = words.split(',', '，', '\n').map(String::trim).filter(String::isNotEmpty).toSet()
            if (parsed != settings.blockedWords) words = settings.blockedWords.joinToString("，")
        }
        OutlinedTextField(words, {
            words = it
            onChange(settings.copy(blockedWords = it.split(',', '，', '\n').map(String::trim).filter(String::isNotEmpty).toSet()))
        }, modifier = Modifier.fillMaxWidth(), label = { Text("屏蔽关键词") },
            supportingText = { Text("用逗号分隔，命中的弹幕不会显示") }, maxLines = 3)
    }
}
