package io.ericlee.niconeko.data.comments

import org.junit.Assert.*
import org.junit.Test

class CommentCommandsTest {
    @Test fun `mail input separates supported style from body and deduplicates without reordering`() {
        assertEquals(listOf("184", "red", "ue", "big", "mincho"),
            parseCommentCommands(" 184\tred  ue\nbig mincho red "))
        assertTrue(parseCommentCommands(" \t\n").isEmpty())
        assertEquals(listOf("white2", "naka", "small", "gothic"), parseCommentCommands("white2 naka small gothic"))
        assertEquals(listOf("RED", "UE", "#AaBbCc"), parseCommentCommands("RED UE #AaBbCc"))
    }

    @Test fun `unsupported malformed and oversized commands are rejected rather than ignored`() {
        listOf("rainbow", "nico:flash", "red;Cookie", "#GGGGGG", "a".repeat(257),
            List(17) { "184" }.joinToString(" ")).forEach { input ->
            val error = runCatching { parseCommentCommands(input) }.exceptionOrNull()
            assertTrue(input, error is CommentCommandException)
            assertFalse(error?.message.isNullOrBlank())
        }
        assertTrue(runCatching { validateCommentCommands(listOf("red blue")) }.exceptionOrNull() is CommentCommandException)
    }

    @Test fun `official named colors and received hexadecimal colors use actual RGB and preserve first style`() {
        assertEquals(0xFFFFFFFF.toInt(), commentCommandColor(emptyList()))
        assertEquals(0xFFFF0000.toInt(), commentCommandColor(listOf("red")))
        assertEquals(0xFFFFC000.toInt(), commentCommandColor(listOf("orange")))
        assertEquals(0xFF3399FF.toInt(), commentCommandColor(listOf("marineblue")))
        assertEquals(0xFF6633CC.toInt(), commentCommandColor(listOf("nobleviolet")))
        assertEquals(0xFF123aBc.toInt(), commentCommandColor(listOf("#123aBc", "red")))
        assertEquals(0xFFFF0000.toInt(), commentCommandColor(listOf("red", "blue")))
        assertEquals(0xFFFFFFFF.toInt(), commentCommandColor(listOf("unknown", "#invalid")))
    }

    @Test fun `font size changes scale relative to the medium size`() {
        assertEquals(1f, commentCommandSizeScale(emptyList()), 0f)
        assertEquals(39f / 24f, commentCommandSizeScale(listOf("big")), 0f)
        assertEquals(15f / 24f, commentCommandSizeScale(listOf("small")), 0f)
        assertEquals(39f / 24f, commentCommandSizeScale(listOf("big", "medium")), 0f)
        assertEquals(39f / 24f, commentCommandSizeScale(listOf("BIG")), 0f)
        assertEquals("ue", commentCommandPosition(listOf("UE")))
        assertEquals("gothic", commentCommandFont(listOf("GOTHIC")))
    }
}
