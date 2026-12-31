package io.ericlee.niconeko.ui.player

import org.junit.Assert.*
import org.junit.Test

class DanmakuFramePlannerTest {
    @Test fun `paused replacement batches cannot grow remembered ids without bound`() {
        val planner = DanmakuFramePlanner(maxRemembered = 8)
        repeat(100) { index ->
            frame(planner, listOf(comment("id$index", 0)), 100, lanes = 2)
            assertTrue(planner.rememberedCount <= 8)
        }
    }

    private fun comment(id: String, position: Long, fixed: Int = 0, span: Int = 1) =
        LaidOutComment(position, id, 0xFFFFFF, 0, 100f, fixed, laneSpan = span, id = id)

    private fun frame(planner: DanmakuFramePlanner, items: List<LaidOutComment>, position: Long,
        lanes: Int = 2, translated: Boolean = true, blocked: Set<String> = emptySet()) =
        planner.frame(items, position, 1000f, lanes, 18f, 7000f,
            translate = if (translated) ({ "译文:$it" }) else null,
            blockedWords = blocked, measureWidth = { _, _, _ -> 600f }).toList()

    @Test fun `longer translations reserve separate lanes using their actual widths`() {
        val items = frame(DanmakuFramePlanner(), listOf(comment("a", 0), comment("b", 1000)), 1500)
        assertEquals(2, items.size)
        assertNotEquals(items[0].lane, items[1].lane)
        assertTrue(items.all { it.width == 600f })
    }

    @Test fun `insufficient lanes drop an overlapping translation`() {
        val items = frame(DanmakuFramePlanner(), listOf(comment("a", 0), comment("b", 1000)), 1500, lanes = 1)
        assertEquals(listOf("a"), items.map { it.id })
    }

    @Test fun `late translation does not move or resize a visible comment`() {
        val planner = DanmakuFramePlanner()
        val candidates = listOf(comment("a", 0))
        val before = frame(planner, candidates, 100, translated = false).single()
        val after = frame(planner, candidates, 1200).single()
        assertEquals(before, after)
    }

    @Test fun `seeking backward rebuilds the window with available translations`() {
        val planner = DanmakuFramePlanner()
        val candidates = listOf(comment("a", 0))
        frame(planner, candidates, 1200, translated = false)
        assertEquals("译文:a", frame(planner, candidates, 100).single().text)
    }

    @Test fun `new live batches preserve active text and reject duplicate ids`() {
        val planner = DanmakuFramePlanner()
        val first = comment("a", 0)
        frame(planner, listOf(first), 100, translated = false)
        val items = frame(planner, listOf(first, first, comment("b", 1000)), 1500)
        assertEquals(2, items.size)
        assertEquals("a", items.first().text)
    }

    @Test fun `expired items release lanes and translated blocked words stay hidden`() {
        val planner = DanmakuFramePlanner()
        val candidates = listOf(comment("a", 0), comment("b", 8000))
        frame(planner, candidates, 100)
        assertEquals(listOf("b"), frame(planner, candidates, 8100).map { it.id })
        assertTrue(frame(DanmakuFramePlanner(), listOf(comment("a", 0)), 100, blocked = setOf("译文")).isEmpty())
    }

    @Test fun `large fixed comments reserve all of their lanes`() {
        val items = frame(DanmakuFramePlanner(), listOf(comment("a", 0, fixed = 1, span = 2),
            comment("b", 1000, fixed = 1)), 1500, lanes = 2)
        assertEquals(1, items.size)
        assertEquals(2, items.single().laneSpan)
    }
}
