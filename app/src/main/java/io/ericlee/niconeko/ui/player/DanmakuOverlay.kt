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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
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
    val id: String = "",
) {
    val renderKey: Long = run {
        var h = 1125899906842597L
        h = h * 31L + positionMs
        h = h * 31L + lane.toLong()
        h = h * 31L + id.hashCode().toLong()
        h = h * 31L + text.hashCode().toLong()
        h
    }
}

internal class IncrementalDanmakuLayouter(
    private val blockedWords: Set<String>,
    private val density: Float,
    private val viewportWidth: Float,
    private val lanes: Int,
    private val textSize: Float,
    scrollDurationMs: Float = 7000f,
    private val showScroll: Boolean = true,
    private val showTop: Boolean = true,
    private val showBottom: Boolean = true,
    private val showColored: Boolean = true,
) {
    private val effectiveScrollDurationMs = scrollDurationMs.coerceIn(3000f, 15000f)
    private val densityThreshold = (density * 100).toInt()
    private val hasBlockedWords = blockedWords.isNotEmpty()
    private val laneEnds = LongArray(lanes.coerceAtLeast(0)) { Long.MIN_VALUE }
    private val prior = arrayOfNulls<LaidOutComment>(lanes.coerceAtLeast(0))
    private val topEnds = LongArray(lanes.coerceAtLeast(0)) { Long.MIN_VALUE }
    private val bottomEnds = LongArray(lanes.coerceAtLeast(0)) { Long.MIN_VALUE }
    private val laidOut = ArrayList<LaidOutComment>()
    private val seenIds = HashSet<String>()
    private var initialized = false
    private var snapshot: List<LaidOutComment> = emptyList()

    fun reset() {
        laneEnds.fill(Long.MIN_VALUE)
        prior.fill(null)
        topEnds.fill(Long.MIN_VALUE)
        bottomEnds.fill(Long.MIN_VALUE)
        laidOut.clear()
        seenIds.clear()
        initialized = false
        snapshot = emptyList()
    }

    fun update(
        comments: List<DanmakuComment>,
        measureWidth: (String) -> Float,
        checkActive: () -> Unit = {},
        measureStyledWidth: ((String, Float, Int) -> Float)? = null,
        resolveDisplayText: ((String) -> String?)? = null,
    ): List<LaidOutComment> {
        if (comments.isEmpty() || viewportWidth <= 0f || lanes <= 0) {
            reset()
            return emptyList()
        }
        val toProcess: List<DanmakuComment>
        var pruned = false
        if (!initialized) {
            toProcess = comments
            for (i in comments.indices) {
                if (i and 255 == 0) checkActive()
                seenIds.add(comments[i].id)
            }
        } else {
            val currentIds = HashSet<String>(comments.size * 2)
            val incoming = ArrayList<DanmakuComment>()
            var hasOverlap = false
            var newestPos = laidOut.lastOrNull()?.positionMs ?: Long.MIN_VALUE
            for (i in comments.indices) {
                if (i and 255 == 0) checkActive()
                val c = comments[i]
                currentIds.add(c.id)
                if (c.positionMs > newestPos) newestPos = c.positionMs
                if (c.id in seenIds) {
                    hasOverlap = true
                } else {
                    incoming.add(c)
                }
            }
            if (!hasOverlap) {
                reset()
                toProcess = comments
                for (i in comments.indices) {
                    if (i and 255 == 0) checkActive()
                    seenIds.add(comments[i].id)
                }
            } else {
                val keepWindowMs = maxOf(effectiveScrollDurationMs.toLong(), 4000L) + 15_000L
                val maxRetained = maxOf(comments.size + 256, 2000)
                var writeIdx = 0
                for (i in laidOut.indices) {
                    val item = laidOut[i]
                    val inCurrent = item.id in currentIds
                    val recent = newestPos - item.positionMs <= keepWindowMs
                    if (inCurrent || (recent && laidOut.size - i <= maxRetained)) {
                        laidOut[writeIdx++] = item
                    } else {
                        pruned = true
                    }
                }
                if (writeIdx < laidOut.size) {
                    laidOut.subList(writeIdx, laidOut.size).clear()
                }
                seenIds.retainAll(currentIds)
                for (i in laidOut.indices) seenIds.add(laidOut[i].id)
                for (i in incoming.indices) seenIds.add(incoming[i].id)
                if (incoming.isEmpty() && !pruned) return snapshot
                toProcess = incoming
            }
        }

        val filtered = ArrayList<DanmakuComment>(toProcess.size)
        var isSorted = true
        var previousPositionMs = Long.MIN_VALUE
        for (i in toProcess.indices) {
            if (i and 255 == 0) checkActive()
            val c = toProcess[i]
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
        if (filtered.isNotEmpty() && !isSorted) filtered.sortBy { it.positionMs }

        var appended = false
        for (index in filtered.indices) {
            if (index and 63 == 0) checkActive()
            val comment = filtered[index]
            val text = if ('\n' in comment.body) comment.body.replace('\n', ' ') else comment.body
            val translatedText = resolveDisplayText?.invoke(text)?.let { raw ->
                val sanitized = if ('\n' in raw) raw.replace('\n', ' ') else raw
                sanitized.trim().takeIf(String::isNotEmpty)
            }
            if (translatedText != null && hasBlockedWords && blockedWords.any { translatedText.contains(it, ignoreCase = true) }) {
                continue
            }
            val layoutText = translatedText ?: text
            val sizeScale = commentCommandSizeScale(comment.commands)
            val laneSpan = ceil(sizeScale).toInt().coerceIn(1, lanes)
            val font = when (commentCommandFont(comment.commands)) {
                "mincho" -> 1
                "gothic" -> 2
                else -> 0
            }
            val measured = measureStyledWidth?.invoke(layoutText, sizeScale, font) ?: (measureWidth(layoutText) * sizeScale)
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
                id = comment.id,
            )
            if (laidOut.isEmpty() || item.positionMs >= laidOut.last().positionMs) {
                laidOut.add(item)
            } else {
                laidOut.add(lowerBoundByPositionMs(laidOut, item.positionMs), item)
            }
            appended = true
            for (occupiedLane in chosenLane until chosenLane + laneSpan) {
                ends[occupiedLane] = comment.positionMs + 4000
                if (fixed == 0) prior[occupiedLane] = item
            }
        }
        initialized = true
        if (appended || pruned || snapshot.isEmpty()) {
            snapshot = if (laidOut.isEmpty()) emptyList() else ArrayList(laidOut)
        }
        return snapshot
    }
}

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
    resolveDisplayText: ((String) -> String?)? = null,
): List<LaidOutComment> = IncrementalDanmakuLayouter(
    blockedWords = blockedWords,
    density = density,
    viewportWidth = viewportWidth,
    lanes = lanes,
    textSize = textSize,
    scrollDurationMs = scrollDurationMs,
    showScroll = showScroll,
    showTop = showTop,
    showBottom = showBottom,
    showColored = showColored,
).update(
    comments = comments,
    measureWidth = measureWidth,
    checkActive = checkActive,
    measureStyledWidth = measureStyledWidth,
    resolveDisplayText = resolveDisplayText,
)

internal data class DanmakuLayoutConfig(
    val blockedWords: Set<String>,
    val density: Float,
    val viewportWidth: Float,
    val lanes: Int,
    val textSize: Float,
    val scrollDurationMs: Float = 7000f,
    val showScroll: Boolean = true,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val showColored: Boolean = true,
    val translateComments: Boolean = false,
)

internal fun sameDanmakuLayoutInputs(
    first: List<DanmakuComment>,
    second: List<DanmakuComment>,
): Boolean {
    if (first === second) return true
    if (first.size != second.size) return false
    for (index in first.indices) {
        val a = first[index]
        val b = second[index]
        if (a === b) continue
        if (a.id != b.id ||
            a.positionMs != b.positionMs ||
            a.score != b.score ||
            a.body != b.body ||
            a.commands != b.commands
        ) {
            return false
        }
    }
    return true
}

/** Caches VOD danmaku layout geometry and styled text widths so metadata-only updates skip reflow. */
class DanmakuLayoutCache(
    private val maxEntries: Int = 4,
    private val maxWidthCacheEntries: Int = MAX_WIDTH_CACHE_ENTRIES,
) {
    private data class WidthKey(val text: String, val scaleBits: Int, val font: Int)
    private class Entry(var comments: List<DanmakuComment>, val layout: List<LaidOutComment>)

    private val lock = Any()
    private val entries = object : LinkedHashMap<DanmakuLayoutConfig, Entry>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DanmakuLayoutConfig, Entry>?): Boolean =
            size > maxEntries
    }
    private var widthCacheTextSize: Float = Float.NaN
    private val widthCache = object : LinkedHashMap<WidthKey, Float>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WidthKey, Float>?): Boolean =
            size > maxWidthCacheEntries
    }

    internal fun widthCacheSize(): Int = synchronized(lock) { widthCache.size }

    internal fun peek(config: DanmakuLayoutConfig, comments: List<DanmakuComment>): List<LaidOutComment>? {
        if (comments.isEmpty() || config.viewportWidth <= 0f || config.lanes <= 0) return emptyList()
        synchronized(lock) {
            val entry = entries[config] ?: return null
            if (!sameDanmakuLayoutInputs(entry.comments, comments)) return null
            entry.comments = comments
            return entry.layout
        }
    }

    internal fun getOrCompute(
        config: DanmakuLayoutConfig,
        comments: List<DanmakuComment>,
        measureWidth: (String) -> Float,
        checkActive: () -> Unit = {},
        measureStyledWidth: ((String, Float, Int) -> Float)? = null,
        resolveDisplayText: ((String) -> String?)? = null,
    ): List<LaidOutComment> {
        peek(config, comments)?.let { return it }
        val knownWidths = synchronized(lock) {
            if (widthCacheTextSize == config.textSize) HashMap(widthCache) else HashMap()
        }
        val newWidths = LinkedHashMap<WidthKey, Float>()
        val cachedMeasureStyled: (String, Float, Int) -> Float = { text, scale, font ->
            val key = WidthKey(text, scale.toBits(), font)
            knownWidths[key] ?: (measureStyledWidth?.invoke(text, scale, font) ?: (measureWidth(text) * scale)).also { measured ->
                knownWidths[key] = measured
                newWidths[key] = measured
            }
        }
        val computed = layoutDanmaku(
            comments = comments,
            blockedWords = config.blockedWords,
            density = config.density,
            viewportWidth = config.viewportWidth,
            lanes = config.lanes,
            textSize = config.textSize,
            measureWidth = measureWidth,
            checkActive = checkActive,
            measureStyledWidth = cachedMeasureStyled,
            scrollDurationMs = config.scrollDurationMs,
            showScroll = config.showScroll,
            showTop = config.showTop,
            showBottom = config.showBottom,
            showColored = config.showColored,
            resolveDisplayText = resolveDisplayText,
        )
        synchronized(lock) {
            entries[config] = Entry(comments, computed)
            if (newWidths.isNotEmpty() && maxWidthCacheEntries > 0) {
                if (widthCacheTextSize != config.textSize) {
                    widthCache.clear()
                    widthCacheTextSize = config.textSize
                }
                for ((key, value) in newWidths) {
                    widthCache[key] = value
                }
            }
        }
        return computed
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            widthCache.clear()
            widthCacheTextSize = Float.NaN
        }
    }

    private companion object {
        const val MAX_WIDTH_CACHE_ENTRIES = 4096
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

private class DanmakuTranslationRenderCache {
    val entries = HashMap<String, CachedDanmakuTranslation>(64)
    val misses = HashSet<String>(64)
    private var sampleSourceText: String? = null
    private var cachedRevision: Long = Long.MIN_VALUE
    private var cachedTextSize: Float = -1f
    private var cachedBlockedWords: Set<String> = emptySet()

    fun sync(revision: Long, textSize: Float, blockedWords: Set<String>, translator: (String) -> String?) {
        if (cachedTextSize != textSize || cachedBlockedWords != blockedWords) {
            entries.clear()
            misses.clear()
            sampleSourceText = null
            cachedTextSize = textSize
            cachedBlockedWords = blockedWords
            cachedRevision = revision
            return
        }
        if (cachedRevision != revision) {
            misses.clear()
            val probe = sampleSourceText
            if (probe != null && translator(probe) == null) {
                entries.clear()
                sampleSourceText = null
            }
            cachedRevision = revision
        }
    }

    fun putHit(cacheKey: String, sourceText: String, value: CachedDanmakuTranslation) {
        if (entries.size >= 512) {
            entries.clear()
            sampleSourceText = null
        }
        entries[cacheKey] = value
        if (sampleSourceText == null) sampleSourceText = sourceText
    }

    fun putMiss(sourceText: String) {
        if (misses.size >= 512) misses.clear()
        misses.add(sourceText)
    }
}

/** Keeps active scrolling danmaku continuous when async translations arrive mid-flight. */
internal class DanmakuScrollTracker {
    private data class TrackedScroll(
        var startElapsedMs: Float,
        var startX: Float,
        var width: Float,
        var speedPxPerMs: Float,
        var lastSeenFrame: Long,
    )

    private val tracked = HashMap<Long, TrackedScroll>(64)
    private var frameCounter = 0L
    private var lastViewportWidth = Float.NaN
    private var lastScrollDurationMs = Float.NaN
    private var lastMediaPositionMs = Long.MIN_VALUE

    fun beginFrame(viewportWidth: Float, scrollDurationMs: Float, mediaPositionMs: Long) {
        frameCounter++
        if (viewportWidth != lastViewportWidth ||
            scrollDurationMs != lastScrollDurationMs ||
            (lastMediaPositionMs != Long.MIN_VALUE && mediaPositionMs < lastMediaPositionMs - 250L)
        ) {
            tracked.clear()
        }
        lastViewportWidth = viewportWidth
        lastScrollDurationMs = scrollDurationMs
        lastMediaPositionMs = mediaPositionMs
    }

    fun resolveX(
        itemKey: Long,
        viewportWidth: Float,
        scrollDurationMs: Float,
        elapsedMs: Float,
        drawWidth: Float,
    ): Float {
        val existing = tracked[itemKey]
        if (existing == null || elapsedMs < existing.startElapsedMs) {
            val speed = (viewportWidth + drawWidth) / scrollDurationMs
            val x = viewportWidth - speed * elapsedMs
            tracked[itemKey] = TrackedScroll(
                startElapsedMs = elapsedMs,
                startX = x,
                width = drawWidth,
                speedPxPerMs = speed,
                lastSeenFrame = frameCounter,
            )
            return x
        }
        val currentX = existing.startX - existing.speedPxPerMs * (elapsedMs - existing.startElapsedMs)
        if (existing.width != drawWidth) {
            existing.startElapsedMs = elapsedMs
            existing.startX = currentX
            existing.width = drawWidth
            val remainingMs = scrollDurationMs - elapsedMs
            if (remainingMs > 100f) {
                val neededSpeed = (currentX + drawWidth) / remainingMs
                if (neededSpeed > existing.speedPxPerMs) {
                    existing.speedPxPerMs = neededSpeed
                }
            }
        }
        existing.lastSeenFrame = frameCounter
        return currentX
    }

    fun endFrame() {
        if (tracked.isEmpty()) return
        val iterator = tracked.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.lastSeenFrame != frameCounter) {
                iterator.remove()
            }
        }
    }
}

/** Positions derive from media time: pausing, seeking and speed changes stay synchronized. */
@Composable
fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    isPlaying: Boolean,
    settings: DanmakuSettings,
    modifier: Modifier = Modifier,
    isLive: Boolean = false,
    positionProvider: () -> Long,
    pausedPositionProvider: () -> Long = positionProvider,
    translateText: ((String) -> String?)? = null,
    translationRevisionProvider: () -> Long = { 0L },
    onRequestTranslationBatch: ((List<String>) -> Unit)? = null,
    layoutCache: DanmakuLayoutCache = remember { DanmakuLayoutCache() },
    uiActive: Boolean = true,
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
    val translationCache = remember { DanmakuTranslationRenderCache() }
    val scrollTracker = remember { DanmakuScrollTracker() }
    val currentComments by rememberUpdatedState(comments)
    BoxWithConstraints(modifier.clipToBounds()) {
        val width = with(density) { maxWidth.toPx() }
        val height = with(density) { maxHeight.toPx() }
        val laneHeight = textSize * 1.45f
        val lanes = (height * settings.areaFraction / laneHeight).toInt().coerceIn(1, 12)
        val scrollDurationMs = (7000f / settings.speedScale.coerceIn(0.5f, 1.5f))
        val scrollDurationLong = scrollDurationMs.toLong()
        val layoutConfig = remember(
            settings.blockedWords, settings.density, width, lanes, textSize,
            scrollDurationMs, settings.showScroll, settings.showTop, settings.showBottom, settings.showColored,
            settings.translateComments,
        ) {
            DanmakuLayoutConfig(
                blockedWords = settings.blockedWords,
                density = settings.density,
                viewportWidth = width,
                lanes = lanes,
                textSize = textSize,
                scrollDurationMs = scrollDurationMs,
                showScroll = settings.showScroll,
                showTop = settings.showTop,
                showBottom = settings.showBottom,
                showColored = settings.showColored,
                translateComments = settings.translateComments,
            )
        }
        val currentTranslateText by rememberUpdatedState(translateText)
        var layout by remember(layoutCache) {
            mutableStateOf(
                if (!isLive && width > 0f && lanes > 0) layoutCache.peek(layoutConfig, comments).orEmpty()
                else emptyList(),
            )
        }
        LaunchedEffect(isLive, layoutConfig, layoutCache) {
            if (width <= 0f || lanes <= 0) {
                layout = emptyList()
                return@LaunchedEffect
            }
            val layouter = if (isLive) IncrementalDanmakuLayouter(
                blockedWords = layoutConfig.blockedWords,
                density = layoutConfig.density,
                viewportWidth = layoutConfig.viewportWidth,
                lanes = layoutConfig.lanes,
                textSize = layoutConfig.textSize,
                scrollDurationMs = layoutConfig.scrollDurationMs,
                showScroll = layoutConfig.showScroll,
                showTop = layoutConfig.showTop,
                showBottom = layoutConfig.showBottom,
                showColored = layoutConfig.showColored,
            ) else null
            snapshotFlow { currentComments }
                .conflate()
                .collect { incomingComments ->
                    if (incomingComments.isEmpty()) {
                        layouter?.reset()
                        layout = emptyList()
                        return@collect
                    }
                    if (layouter == null) {
                        layoutCache.peek(layoutConfig, incomingComments)?.let { cached ->
                            layout = cached
                            return@collect
                        }
                    }
                    val resolveDisplay = if (layoutConfig.translateComments) currentTranslateText else null
                    layout = withContext(Dispatchers.Default) {
                        val measuringPaint = Paint().apply {
                            this.textSize = layoutConfig.textSize
                            typeface = android.graphics.Typeface.DEFAULT_BOLD
                        }
                        val measureWidth: (String) -> Float = { measuringPaint.measureText(it) }
                        val measureStyledWidth: (String, Float, Int) -> Float = { text, scale, font ->
                            measuringPaint.textSize = layoutConfig.textSize * scale
                            measuringPaint.typeface = typefaces[font]
                            measuringPaint.measureText(text)
                        }
                        if (layouter != null) {
                            layouter.update(
                                comments = incomingComments,
                                measureWidth = measureWidth,
                                checkActive = { coroutineContext.ensureActive() },
                                measureStyledWidth = measureStyledWidth,
                                resolveDisplayText = resolveDisplay,
                            )
                        } else {
                            layoutCache.getOrCompute(
                                config = layoutConfig,
                                comments = incomingComments,
                                measureWidth = measureWidth,
                                checkActive = { coroutineContext.ensureActive() },
                                measureStyledWidth = measureStyledWidth,
                                resolveDisplayText = resolveDisplay,
                            )
                        }
                    }
                }
        }
        // Invalidate drawing at display refresh rate only while visible comments are on screen;
        // otherwise sleep in short intervals until the next comment window approaches.
        val frame = remember { mutableLongStateOf(0L) }
        val hasComments = layout.isNotEmpty()
        val currentRequestTranslationBatch by rememberUpdatedState(onRequestTranslationBatch)
        val currentPositionProvider by rememberUpdatedState(positionProvider)
        val currentPausedPositionProvider by rememberUpdatedState(pausedPositionProvider)
        val currentTranslationRevisionProvider by rememberUpdatedState(translationRevisionProvider)
        LaunchedEffect(isPlaying, hasComments, layout, scrollDurationLong, uiActive) {
            if (uiActive && isPlaying && hasComments) {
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
        LaunchedEffect(settings.translateComments, isPlaying, uiActive) {
            val requestBatch = currentRequestTranslationBatch ?: return@LaunchedEffect
            if (!settings.translateComments || !uiActive) {
                requestBatch(emptyList())
                return@LaunchedEffect
            }
            if (!isPlaying) {
                snapshotFlow {
                    Triple(currentLayout, currentPausedPositionProvider(), currentTranslationRevisionProvider())
                }
                    .distinctUntilChanged()
                    .collectLatest { (activeLayout, pos, _) ->
                        if (activeLayout.isEmpty()) {
                            requestBatch(emptyList())
                            return@collectLatest
                        }
                        val upcoming = withContext(Dispatchers.Default) {
                            selectUpcomingCommentsForTranslation(
                                layout = activeLayout,
                                positionMs = pos,
                                isAlreadyTranslated = { text -> currentTranslateText?.invoke(text) != null },
                            )
                        }
                        requestBatch(upcoming)
                    }
            } else {
                while (isActive) {
                    val activeLayout = currentLayout
                    if (activeLayout.isEmpty()) {
                        requestBatch(emptyList())
                        delay(500)
                        continue
                    }
                    val pos = currentPositionProvider()
                    val upcoming = withContext(Dispatchers.Default) {
                        selectUpcomingCommentsForTranslation(
                            layout = activeLayout,
                            positionMs = pos,
                            isAlreadyTranslated = { text -> currentTranslateText?.invoke(text) != null },
                        )
                    }
                    requestBatch(upcoming)
                    delay(1000)
                }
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
            if (translator != null) {
                translationCache.sync(revision, textSize, settings.blockedWords, translator)
            }
            scrollTracker.beginFrame(size.width, scrollDurationMs, mediaPosition)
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
                    var resolved = translationCache.entries[cacheKey]
                    if (resolved == null && item.text !in translationCache.misses) {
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
                            translationCache.putHit(cacheKey, item.text, resolved)
                        } else {
                            translationCache.putMiss(item.text)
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
                    scrollTracker.resolveX(item.renderKey, size.width, scrollDurationMs, elapsed.toFloat(), drawWidth)
                val y = danmakuYPosition(item.fixed, item.lane, item.laneSpan, laneHeight, size.height)
                nativeCanvas.drawText(drawText, x, y, strokePaint)
                nativeCanvas.drawText(drawText, x, y, fillPaint)
            }
            scrollTracker.endFrame()
        }
    }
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
        Slider(settings.opacity, { onChange(settings.copy(opacity = it)) }, valueRange = 0.2f..1f)
        Text("字号 ${(settings.textScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(settings.textScale, { onChange(settings.copy(textScale = it)) }, valueRange = 0.7f..1.5f)
        Text("滚动速度 ${(settings.speedScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(settings.speedScale, { onChange(settings.copy(speedScale = it)) }, valueRange = 0.5f..1.5f)
        Text("密度 ${(settings.density * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(settings.density, { onChange(settings.copy(density = it)) }, valueRange = 0.1f..1f)
        Text("显示区域 ${(settings.areaFraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(settings.areaFraction, { onChange(settings.copy(areaFraction = it)) }, valueRange = 0.25f..1f, steps = 2)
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
