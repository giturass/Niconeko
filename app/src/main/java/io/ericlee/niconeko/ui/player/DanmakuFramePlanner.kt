package io.ericlee.niconeko.ui.player

/** Freezes text when a comment enters the screen and allocates lanes using its actual drawn width. */
internal class DanmakuFramePlanner(private val maxRemembered: Int = 10_000) {
    private data class Seen(val positionMs: Long, val durationMs: Long)
    private val seen = LinkedHashMap<String, Seen>()
    internal val rememberedCount: Int get() = seen.size
    private val active = ArrayList<LaidOutComment>()
    private var previousPosition: Long? = null

    fun frame(
        candidates: List<LaidOutComment>,
        positionMs: Long,
        viewportWidth: Float,
        lanes: Int,
        textSize: Float,
        scrollDurationMs: Float,
        translate: ((String) -> String?)? = null,
        blockedWords: Set<String> = emptySet(),
        measureWidth: (String, Float, Int) -> Float,
    ): List<LaidOutComment> {
        val duration = scrollDurationMs.coerceIn(3000f, 15000f)
        val lookback = maxOf(duration.toLong(), 4000L)
        previousPosition?.let { previous ->
            if (positionMs < previous || positionMs - previous > lookback) {
                seen.clear()
                active.clear()
            }
        }
        previousPosition = positionMs
        seen.entries.removeAll { positionMs - it.value.positionMs > it.value.durationMs }
        active.removeAll { positionMs - it.positionMs > if (it.fixed == 0) duration.toLong() else 4000L }
        if (viewportWidth <= 0f || lanes <= 0) return emptyList()
        val first = lowerBoundByPositionMs(candidates, positionMs - lookback)
        var added = false
        for (index in first until candidates.size) {
            val candidate = candidates[index]
            if (candidate.positionMs > positionMs) break
            val lifetime = if (candidate.fixed == 0) duration.toLong() else 4000L
            if (positionMs - candidate.positionMs > lifetime) continue
            val key = candidate.id.ifEmpty { "${candidate.positionMs}:${candidate.fixed}:${candidate.text}" }
            if (key in seen || active.any { it.id.isNotEmpty() && it.id == candidate.id }) continue
            seen[key] = Seen(candidate.positionMs, lifetime)
            while (seen.size > maxRemembered.coerceAtLeast(1)) seen.remove(seen.keys.first())
            val text = translate?.invoke(candidate.text)?.replace('\n', ' ')?.trim()
                ?.takeIf(String::isNotEmpty) ?: candidate.text
            if (blockedWords.any { text.contains(it, ignoreCase = true) }) continue
            val width = if (text == candidate.text) candidate.width
                else measureWidth(text, candidate.sizeScale, candidate.font)
            if (!width.isFinite() || width < 0f) continue
            val item = candidate.copy(text = text, width = width)
            val lane = (0..(lanes - item.laneSpan)).firstOrNull { fits(item, it, viewportWidth, textSize, duration) }
                ?: continue
            active.add(item.copy(lane = lane))
            added = true
        }
        // Inputs are bounded by the video/live comment repositories; only the current window is retained.
        if (added) active.sortBy { it.positionMs }
        return active
    }

    private fun fits(item: LaidOutComment, lane: Int, viewportWidth: Float, textSize: Float, duration: Float): Boolean =
        active.all { previous ->
            if (previous.fixed != item.fixed || previous.lane >= lane + item.laneSpan ||
                lane >= previous.lane + previous.laneSpan) return@all true
            val elapsed = item.positionMs - previous.positionMs
            if (item.fixed != 0) return@all elapsed >= 4000L
            if (elapsed >= duration) return@all true
            val previousSpeed = (viewportWidth + previous.width) / duration
            val speed = (viewportWidth + item.width) / duration
            val spacing = textSize * maxOf(item.sizeScale, previous.sizeScale)
            val gap = previousSpeed * elapsed - previous.width
            val remaining = (duration - elapsed).coerceAtLeast(0f)
            gap >= spacing && (speed <= previousSpeed || gap - (speed - previousSpeed) * remaining >= spacing)
        }
}
