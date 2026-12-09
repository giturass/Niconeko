package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerScreenControllerTest {
    @Test fun `back leaves fullscreen before allowing detail navigation`() {
        val controller = PlayerScreenController()
        var detailExits = 0
        fun dispatchBack() {
            if (!controller.back()) detailExits++
        }

        controller.enterFullscreen()
        dispatchBack()
        assertFalse(controller.fullscreen.value)
        assertEquals(0, detailExits)

        dispatchBack()
        assertEquals(1, detailExits)
    }

    @Test fun `repeated directional commands cannot reverse the requested screen mode`() {
        val controller = PlayerScreenController()
        controller.enterFullscreen()
        controller.enterFullscreen()
        assertTrue(controller.fullscreen.value)

        controller.exitFullscreen()
        controller.exitFullscreen()
        assertFalse(controller.fullscreen.value)
        assertFalse(controller.back())
    }

    @Test fun `fullscreen button and back share the latest screen mode`() {
        val controller = PlayerScreenController()
        controller.toggleFullscreen()
        assertTrue(controller.back())
        assertFalse(controller.fullscreen.value)

        controller.toggleFullscreen()
        assertTrue(controller.fullscreen.value)
        controller.toggleFullscreen()
        assertFalse(controller.back())
        assertFalse(controller.fullscreen.value)
    }

    @Test fun `closing detail clears fullscreen and rejects delayed callbacks`() {
        val controller = PlayerScreenController()
        val delayedToggle = controller::toggleFullscreen
        val delayedEnter = controller::enterFullscreen
        controller.enterFullscreen()

        controller.close()
        controller.close()
        assertFalse(controller.fullscreen.value)

        delayedToggle()
        assertFalse(controller.fullscreen.value)
        delayedEnter()
        assertFalse(controller.fullscreen.value)
        controller.exitFullscreen()
        assertFalse(controller.back())
    }
}
