package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class CommentCommandSelectionTest {
    @Test fun `position and size choices replace only their own command group`() {
        assertEquals("red big 184 custom shita", selectCommentCommand("red ue big 184 custom", "shita"))
        assertEquals("red ue 184 custom small", selectCommentCommand("red ue big 184 custom", "small"))
    }

    @Test fun `color choice replaces named and hexadecimal colors while preserving other commands`() {
        assertEquals("ue big 184 custom blue", selectCommentCommand("red2 #00ffff ue big 184 custom", "blue"))
        assertEquals("ue custom blue", selectCommentCommand("niconicowhite passionorange ue custom", "blue"))
    }

    @Test fun `anonymous toggle preserves all unrelated commands`() {
        assertEquals("ue big custom", selectCommentCommand("184 ue big custom", "184"))
        assertEquals("ue big custom 184", selectCommentCommand("ue big custom", "184"))
    }

    @Test fun `selection tolerates whitespace and mixed-case group commands`() {
        assertEquals("184 custom big", selectCommentCommand("  SMALL\t184\ncustom ", "big"))
    }
}
