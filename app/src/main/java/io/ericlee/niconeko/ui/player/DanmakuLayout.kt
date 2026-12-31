package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.comments.DanmakuComment
import io.ericlee.niconeko.data.comments.commentCommandColor
import io.ericlee.niconeko.data.comments.commentCommandFont
import io.ericlee.niconeko.data.comments.commentCommandPosition
import io.ericlee.niconeko.data.comments.commentCommandSizeScale
import io.ericlee.niconeko.data.translation.isNonTranslatableComment
import kotlin.math.ceil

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
    assignLanes: Boolean = true,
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
            var chosenLane = if (assignLanes) -1 else 0
            if (assignLanes) for (laneIndex in 0..(lanes - laneSpan)) {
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
