package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.comments.DanmakuComment
import org.junit.Assert.*
import org.junit.Test

class DanmakuLayoutTest {

    @Test fun `sanitizes newlines precomputes colors and filters blocked or invalid comments`() {
        val comments = listOf(
            DanmakuComment("1", "hello\nworld", 1000L, listOf("red")),
            DanmakuComment("2", "spoiler text", 2000L, listOf("cyan")),
            DanmakuComment("3", "   ", 3000L, emptyList()),
            DanmakuComment("4", "low score", 4000L, emptyList(), score = -20000),
            DanmakuComment("5", "x".repeat(161), 5000L, emptyList()),
            DanmakuComment("6", "default white", 1500L, emptyList()),
        )
        val layout = layoutDanmaku(
            comments = comments,
            blockedWords = setOf("SPOILER"),
            density = 1f,
            viewportWidth = 1000f,
            lanes = 4,
            textSize = 24f,
            measureWidth = { it.length * 12f },
        )
        assertEquals(2, layout.size)
        // Sorted by positionMs
        assertEquals(1000L, layout[0].positionMs)
        assertEquals("hello world", layout[0].text)
        assertEquals(0xFF0000, layout[0].colorRgb)
        assertEquals(1500L, layout[1].positionMs)
        assertEquals("default white", layout[1].text)
        assertEquals(0xFFFFFF, layout[1].colorRgb)
    }

    @Test fun `separates colliding comments into distinct lanes and places fixed top and bottom`() {
        val comments = listOf(
            DanmakuComment("s1", "scrolling one", 1000L, emptyList()),
            DanmakuComment("s2", "scrolling two", 1100L, emptyList()),
            DanmakuComment("t1", "top one", 1000L, listOf("ue")),
            DanmakuComment("t2", "top two", 1500L, listOf("ue")),
            DanmakuComment("b1", "bottom one", 1000L, listOf("shita")),
        )
        val layout = layoutDanmaku(
            comments = comments,
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 800f,
            lanes = 3,
            textSize = 24f,
            measureWidth = { it.length * 14f },
        )
        val scrolling = layout.filter { it.fixed == 0 }
        assertEquals(2, scrolling.size)
        assertNotEquals(scrolling[0].lane, scrolling[1].lane)

        val top = layout.filter { it.fixed == 1 }
        assertEquals(2, top.size)
        assertEquals(0, top[0].lane)
        assertEquals(1, top[1].lane)

        val bottom = layout.filter { it.fixed == 2 }
        assertEquals(1, bottom.size)
        assertEquals(0, bottom[0].lane)
    }

    @Test fun `empty comments or zero viewport produces empty layout`() {
        assertTrue(layoutDanmaku(emptyList(), emptySet(), 1f, 800f, 4, 24f, { 10f }).isEmpty())
        val sample = listOf(DanmakuComment("1", "hi", 1000L, emptyList()))
        assertTrue(layoutDanmaku(sample, emptySet(), 1f, 0f, 4, 24f, { 10f }).isEmpty())
        assertTrue(layoutDanmaku(sample, emptySet(), 1f, 800f, 0, 24f, { 10f }).isEmpty())
    }

    @Test fun `big comments reserve their full height and scale measured width`() {
        val comments = listOf(
            DanmakuComment("big", "big", 1000L, listOf("big")),
            DanmakuComment("medium", "medium", 1000L, listOf("medium")),
            DanmakuComment("overflow", "overflow", 1000L),
        )
        val layout = layoutDanmaku(comments, emptySet(), 1f, 800f, 3, 24f, { 120f })
        assertEquals(2, layout.size)
        assertEquals(2, layout[0].laneSpan)
        assertEquals(195f, layout[0].width, 0.01f)
        assertEquals(39f / 24f, layout[0].sizeScale, 0.01f)
        assertEquals(2, layout[1].lane)
        assertEquals(1, layout[1].laneSpan)
    }

    @Test fun `small fixed comments keep their own scaled width`() {
        val comments = listOf(DanmakuComment("small", "small", 1000L, listOf("small", "shita")))
        val item = layoutDanmaku(comments, emptySet(), 1f, 800f, 3, 24f, { 120f }).single()
        assertEquals(75f, item.width, 0.01f)
        assertEquals(15f / 24f, item.sizeScale, 0.01f)
        assertEquals(1, item.laneSpan)
        assertEquals(2, item.fixed)
    }

    @Test fun `font-specific width is used for layout and drawing style`() {
        val comments = listOf(DanmakuComment("serif", "serif", 1000L, listOf("mincho", "big")))
        var measuredFont = -1
        var measuredScale = 0f
        val item = layoutDanmaku(comments, emptySet(), 1f, 800f, 3, 24f, { fail("Base width was used"); 0f },
            measureStyledWidth = { _, scale, font -> measuredScale = scale; measuredFont = font; 190f }).single()
        assertEquals(1, measuredFont)
        assertEquals(39f / 24f, measuredScale, 0.01f)
        assertEquals(190f, item.width, 0.01f)
        assertEquals(1, item.font)
    }

    @Test fun `received commands use first case-insensitive style in each group`() {
        val comments = listOf(DanmakuComment("styled", "styled", 1000L,
            listOf("UE", "shita", "SMALL", "big", "MINCHO", "gothic", "#123456", "red")))
        val item = layoutDanmaku(comments, emptySet(), 1f, 800f, 3, 24f, { 120f }).single()
        assertEquals(1, item.fixed)
        assertEquals(15f / 24f, item.sizeScale, 0.01f)
        assertEquals(1, item.font)
        assertEquals(0x123456, item.colorRgb)
    }

    @Test fun `upcoming comment selection respects time window deduplicates and skips non translatable or cached`() {
        val layout = listOf(
            LaidOutComment(1_000L, "古すぎる", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(9_000L, "888888", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(10_000L, "うぽつ", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(10_500L, "うぽつ", 0xFFFFFF, 1, 50f, 0),
            LaidOutComment(11_000L, "既訳済み", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(12_000L, "かわいい", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(13_000L, "すごい", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(40_000L, "遠すぎる", 0xFFFFFF, 0, 50f, 0),
        )
        val selected = selectUpcomingCommentsForTranslation(
            layout = layout,
            positionMs = 10_000L,
            windowBehindMs = 2_000L,
            windowAheadMs = 15_000L,
            maxCount = 2,
            isAlreadyTranslated = { it == "既訳済み" },
        )
        assertEquals(listOf("うぽつ", "かわいい"), selected)
    }

    @Test fun `presorted and unsorted comments produce identical chronological layout`() {
        val sorted = listOf(
            DanmakuComment("a", "first", 1000L, emptyList()),
            DanmakuComment("b", "second", 2000L, listOf("RED")),
            DanmakuComment("c", "third", 3000L, listOf("big", "ue")),
        )
        val unsorted = listOf(sorted[2], sorted[0], sorted[1])
        val layoutSorted = layoutDanmaku(sorted, emptySet(), 1f, 800f, 4, 24f, { it.length * 12f })
        val layoutUnsorted = layoutDanmaku(unsorted, emptySet(), 1f, 800f, 4, 24f, { it.length * 12f })
        assertEquals(layoutSorted, layoutUnsorted)
    }

    @Test fun `lowerBoundByPositionMs and upcoming selection include all duplicate timestamps at window start`() {
        val layout = listOf(
            LaidOutComment(5_000L, "前", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(8_000L, "一番目", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(8_000L, "二番目", 0xFFFFFF, 1, 50f, 0),
            LaidOutComment(8_000L, "三番目", 0xFFFFFF, 2, 50f, 0),
            LaidOutComment(8_000L, "四番目", 0xFFFFFF, 3, 50f, 0),
            LaidOutComment(12_000L, "後", 0xFFFFFF, 0, 50f, 0),
        )
        assertEquals(1, lowerBoundByPositionMs(layout, 8_000L))
        assertEquals(1, lowerBoundByPositionMs(layout, 7_500L))
        assertEquals(layout.size, lowerBoundByPositionMs(layout, 20_000L))
        val selected = selectUpcomingCommentsForTranslation(
            layout = layout,
            positionMs = 10_000L,
            windowBehindMs = 2_000L,
            windowAheadMs = 5_000L,
            maxCount = 10,
        )
        assertEquals(listOf("一番目", "二番目", "三番目", "四番目", "後"), selected)
    }

    @Test fun `dense window prioritizes repeated comments before unique later comments`() {
        val layout = listOf(
            LaidOutComment(10_000L, "単発A", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(11_000L, "頻出B", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(12_000L, "単発C", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(13_000L, "頻出B", 0xFFFFFF, 1, 50f, 0),
            LaidOutComment(14_000L, "頻出D", 0xFFFFFF, 0, 50f, 0),
            LaidOutComment(15_000L, "頻出D", 0xFFFFFF, 1, 50f, 0),
            LaidOutComment(16_000L, "頻出B", 0xFFFFFF, 2, 50f, 0),
        )
        val selected = selectUpcomingCommentsForTranslation(
            layout = layout,
            positionMs = 10_000L,
            windowBehindMs = 0L,
            windowAheadMs = 10_000L,
            maxCount = 2,
        )
        assertEquals(listOf("頻出B", "頻出D"), selected)
    }

    @Test fun `incremental live layouter only measures new comments and keeps active lanes stable after eviction`() {
        val measuredTexts = mutableListOf<String>()
        val layouter = IncrementalDanmakuLayouter(
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 800f,
            lanes = 4,
            textSize = 24f,
        )
        val initial = listOf(
            DanmakuComment("c1", "first", 1_000L, emptyList()),
            DanmakuComment("c2", "second", 1_100L, emptyList()),
            DanmakuComment("c3", "third", 1_200L, emptyList()),
        )
        val firstLayout = layouter.update(initial, measureWidth = { measuredTexts += it; it.length * 14f })
        assertEquals(listOf("first", "second", "third"), measuredTexts)
        val laneByIdBefore = firstLayout.associate { it.id to it.lane }

        measuredTexts.clear()
        // Evict c1 from head and append c4; existing comments must not be remeasured or jump lanes.
        val updated = listOf(
            initial[1],
            initial[2],
            DanmakuComment("c4", "fourth", 50_000L, emptyList()),
        )
        val secondLayout = layouter.update(updated, measureWidth = { measuredTexts += it; it.length * 14f })
        assertEquals(listOf("fourth"), measuredTexts)
        val laneByIdAfter = secondLayout.associate { it.id to it.lane }
        assertEquals(laneByIdBefore["c2"], laneByIdAfter["c2"])
        assertEquals(laneByIdBefore["c3"], laneByIdAfter["c3"])
        assertTrue("c4" in laneByIdAfter)
        assertFalse("c1" in laneByIdAfter)
    }

    @Test fun `scroll tracker prevents horizontal jumps when translation changes width mid flight`() {
        val tracker = DanmakuScrollTracker()
        val viewport = 1000f
        val duration = 7000f
        val key = 42L

        tracker.beginFrame(viewport, duration, 12_000L)
        val xBeforeSwap = tracker.resolveX(key, viewport, duration, elapsedMs = 2000f, drawWidth = 360f)
        tracker.endFrame()

        // Translation arrives next frame with a much shorter width: x must remain continuous without jumping right.
        tracker.beginFrame(viewport, duration, 12_016L)
        val xShorter = tracker.resolveX(key, viewport, duration, elapsedMs = 2016f, drawWidth = 90f)
        tracker.endFrame()
        val expectedStep = ((viewport + 360f) / duration) * 16f
        assertEquals(xBeforeSwap - expectedStep, xShorter, 0.01f)

        // Translation arrives with a longer width: x must still be continuous at the swap frame and exit off-screen by duration.
        val keyLong = 99L
        tracker.beginFrame(viewport, duration, 22_000L)
        val xLongStart = tracker.resolveX(keyLong, viewport, duration, elapsedMs = 2000f, drawWidth = 100f)
        tracker.endFrame()

        tracker.beginFrame(viewport, duration, 22_016L)
        val xLongSwap = tracker.resolveX(keyLong, viewport, duration, elapsedMs = 2016f, drawWidth = 450f)
        tracker.endFrame()
        val expectedLongStep = ((viewport + 100f) / duration) * 16f
        assertEquals(xLongStart - expectedLongStep, xLongSwap, 0.01f)

        tracker.beginFrame(viewport, duration, 27_000L)
        val xLongEnd = tracker.resolveX(keyLong, viewport, duration, elapsedMs = duration, drawWidth = 450f)
        tracker.endFrame()
        assertEquals(-450f, xLongEnd, 0.5f)
    }

    @Test fun `vod layout cache skips measurement and reflow when only nicoru metadata changes`() {
        val cache = DanmakuLayoutCache()
        val config = DanmakuLayoutConfig(
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 1000f,
            lanes = 6,
            textSize = 24f,
        )
        val initial = listOf(
            DanmakuComment("c1", "うぽつ", 1_000L, emptyList(), nicoruCount = 3, nicoruId = null),
            DanmakuComment("c2", "88888888", 1_200L, listOf("big", "red"), nicoruCount = 12, nicoruId = null),
            DanmakuComment("c3", "草", 2_000L, listOf("ue"), nicoruCount = 0, nicoruId = null),
        )
        var measurements = 0
        val measure: (String) -> Float = { measurements++; it.length * 14f }

        val firstLayout = cache.getOrCompute(config, initial, measureWidth = measure)
        assertEquals(3, measurements)
        assertEquals(3, firstLayout.size)

        // Simulate tapping nicoru on one comment (same pattern as NativePlayer.kt:449).
        val afterFirstNicoru = initial.map { item ->
            if (item.id == "c2") item.copy(nicoruId = "nicoru-1", nicoruCount = 13) else item
        }
        measurements = 0
        val peeked = cache.peek(config, afterFirstNicoru)
        assertSame(firstLayout, peeked)
        val secondLayout = cache.getOrCompute(config, afterFirstNicoru, measureWidth = measure)
        assertSame(firstLayout, secondLayout)
        assertEquals(0, measurements)

        // Consecutive nicoru updates on another comment also stay cached with zero measurements.
        val afterSecondNicoru = afterFirstNicoru.map { item ->
            if (item.id == "c1") item.copy(nicoruId = "nicoru-2", nicoruCount = 4) else item
        }
        assertSame(firstLayout, cache.getOrCompute(config, afterSecondNicoru, measureWidth = measure))
        assertEquals(0, measurements)
    }

    @Test fun `vod layout cache recomputes on geometry or content changes while reusing cached widths`() {
        val cache = DanmakuLayoutCache()
        val portrait = DanmakuLayoutConfig(
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 800f,
            lanes = 4,
            textSize = 24f,
        )
        val landscape = portrait.copy(viewportWidth = 1600f, lanes = 8)
        val comments = listOf(
            DanmakuComment("c1", "first", 1_000L, emptyList()),
            DanmakuComment("c2", "second", 1_100L, listOf("big")),
        )
        val measured = mutableListOf<String>()
        val measureStyled: (String, Float, Int) -> Float = { text, scale, _ ->
            measured += text
            text.length * 12f * scale
        }

        val portraitLayout = cache.getOrCompute(portrait, comments, { 0f }, measureStyledWidth = measureStyled)
        assertEquals(listOf("first", "second"), measured)

        // Switching to landscape re-assigns lanes for the wider viewport without re-measuring unchanged text widths.
        measured.clear()
        val landscapeLayout = cache.getOrCompute(landscape, comments, { 0f }, measureStyledWidth = measureStyled)
        assertTrue(measured.isEmpty())
        assertEquals(2, landscapeLayout.size)

        // Returning to portrait hits the cached geometry directly.
        assertSame(portraitLayout, cache.peek(portrait, comments))

        // Posting a new comment invalidates layout and only measures the newly added comment text.
        val withNewComment = comments + DanmakuComment("c3", "third", 1_200L, emptyList())
        val updatedLayout = cache.getOrCompute(portrait, withNewComment, { 0f }, measureStyledWidth = measureStyled)
        assertEquals(listOf("third"), measured)
        assertEquals(3, updatedLayout.size)

        // Changing textSize invalidates the width cache and measures at the new text size.
        measured.clear()
        val largerText = portrait.copy(textSize = 32f)
        cache.getOrCompute(largerText, withNewComment, { 0f }, measureStyledWidth = measureStyled)
        assertEquals(listOf("first", "second", "third"), measured)
    }

    @Test fun `layout measures translated display text width and applies blocked words to translations`() {
        val translations = mapOf(
            "草" to "哈哈哈哈哈哈哈哈哈哈哈哈哈哈哈哈",
            "ネタバレ" to "含剧透内容",
        )
        val comments = listOf(
            DanmakuComment("c1", "草", 1_000L, emptyList()),
            DanmakuComment("c2", "次", 1_400L, emptyList()),
            DanmakuComment("c3", "ネタバレ", 2_000L, emptyList()),
        )
        val layoutOriginal = layoutDanmaku(
            comments = comments,
            blockedWords = setOf("剧透"),
            density = 1f,
            viewportWidth = 600f,
            lanes = 4,
            textSize = 24f,
            measureWidth = { it.length * 24f },
        )
        // Without translation resolver, "草" (24px) clears quickly and "ネタバレ" is not blocked.
        assertEquals(3, layoutOriginal.size)

        val layoutTranslated = layoutDanmaku(
            comments = comments,
            blockedWords = setOf("剧透"),
            density = 1f,
            viewportWidth = 600f,
            lanes = 4,
            textSize = 24f,
            measureWidth = { it.length * 24f },
            resolveDisplayText = { translations[it] },
        )
        // "ネタバレ" is filtered because its translated text contains "剧透".
        assertEquals(2, layoutTranslated.size)
        // Original text is preserved as lookup key, while width reflects translated text and separates lanes.
        assertEquals("草", layoutTranslated[0].text)
        assertEquals(translations["草"]!!.length * 24f, layoutTranslated[0].width, 0.01f)
        assertNotEquals(layoutTranslated[0].lane, layoutTranslated[1].lane)
    }

    @Test fun `width cache enforces strict LRU cap even on single batch exceeding cap`() {
        val cache = DanmakuLayoutCache(maxWidthCacheEntries = 8)
        val config = DanmakuLayoutConfig(
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 1000f,
            lanes = 8,
            textSize = 24f,
        )
        val comments = (1..50).map { i ->
            DanmakuComment("c$i", "distinct_comment_$i", i * 100L, emptyList())
        }
        cache.getOrCompute(config, comments, measureWidth = { it.length * 10f })
        assertTrue(cache.widthCacheSize() <= 8)
    }
}
