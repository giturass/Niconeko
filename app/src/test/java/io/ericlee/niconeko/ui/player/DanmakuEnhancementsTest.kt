package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.comments.DanmakuComment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuEnhancementsTest {
    @Test
    fun filtersByTypeAndColor() {
        val comments = listOf(
            DanmakuComment("1", "scroll white", 1000L, emptyList()),
            DanmakuComment("2", "top red", 1000L, listOf("ue", "red")),
            DanmakuComment("3", "bottom white", 1000L, listOf("shita")),
        )

        val onlyBottom = layoutDanmaku(
            comments = comments,
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 800f,
            lanes = 6,
            textSize = 24f,
            measureWidth = { it.length * 12f },
            showScroll = false,
            showTop = false,
            showBottom = true,
            showColored = true,
        )
        assertEquals(listOf("bottom white"), onlyBottom.map { it.text })

        val noColored = layoutDanmaku(
            comments = comments,
            blockedWords = emptySet(),
            density = 1f,
            viewportWidth = 800f,
            lanes = 6,
            textSize = 24f,
            measureWidth = { it.length * 12f },
            showColored = false,
        )
        assertEquals(listOf("scroll white", "bottom white"), noColored.map { it.text })
    }

    @Test
    fun detectsActiveWindowAndPositionsBottomDanmakuNearViewportBottom() {
        val layout = listOf(
            LaidOutComment(positionMs = 10_000L, text = "hello", colorRgb = 0xFFFFFF, lane = 0, width = 100f, fixed = 0),
        )
        assertFalse(hasActiveDanmaku(layout, 2_000L, 7_000L))
        assertTrue(hasActiveDanmaku(layout, 12_000L, 7_000L))
        assertFalse(hasActiveDanmaku(layout, 18_000L, 7_000L))

        // Bottom fixed danmaku stays near viewport bottom regardless of areaFraction.
        val y = danmakuYPosition(fixed = 2, lane = 0, laneSpan = 1, laneHeight = 36f, viewportHeight = 600f)
        assertEquals(590f, y, 0.01f)
    }
}
