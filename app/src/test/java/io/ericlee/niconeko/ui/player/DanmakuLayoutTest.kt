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
        assertEquals(0xFF5555, layout[0].colorRgb)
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
}
