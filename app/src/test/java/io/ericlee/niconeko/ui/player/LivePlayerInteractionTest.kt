package io.ericlee.niconeko.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LivePlayerInteractionTest {
    @Test fun `live comments follow the rendered frame offset within the program timeline`() {
        assertEquals(115_000L, liveDanmakuPosition(120_000L, 5_000L))
        assertEquals(120_000L, liveDanmakuPosition(120_000L, -1L))
        assertEquals(0L, liveDanmakuPosition(1_000L, 5_000L))
        assertEquals(0L, liveDanmakuPosition(-1L, 5_000L))
        assertEquals(0L, liveDanmakuPosition(Long.MAX_VALUE, Long.MAX_VALUE))
    }
    @Test fun `live refuses drag seeks and temporary boost without changing playback`() = runTest {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speeds::add, isLive = true)
        controller.setControls(true)
        controller.scrubTo(30_000)
        controller.finishScrub(30_000)
        controller.scrubTo(Long.MAX_VALUE)
        controller.finishScrub(Long.MAX_VALUE)
        controller.beginBoost()
        controller.endBoost()
        assertTrue(seeks.isEmpty())
        assertTrue(speeds.isEmpty())
        assertFalse(controller.state.value.scrubbing)
        assertNull(controller.state.value.scrubPosition)
        assertFalse(controller.state.value.boosting)
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()
        assertFalse(controller.state.value.controls)
    }

    @Test fun `live always applies normal speed despite a saved VOD rate or invalid updates`() = runTest {
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, {}, speeds::add,
            initialSpeed = 1.75f, isLive = true)
        listOf(2f, 0.25f, Float.NaN, Float.POSITIVE_INFINITY).forEach(controller::updateBaseSpeed)
        controller.beginBoost()
        controller.endBoost()
        assertEquals(listOf(1f, 1f, 1f, 1f), speeds)
        assertFalse(controller.state.value.boosting)
    }

    @Test fun `unlocking live controls keeps seek and boost disabled while fullscreen remains available`() = runTest {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speeds::add, isLive = true)
        controller.setLocked(true)
        controller.setLocked(false)
        controller.scrubTo(10_000)
        controller.finishScrub(10_000)
        controller.beginBoost()
        assertTrue(controller.state.value.controls)
        assertFalse(controller.state.value.locked)
        assertTrue(controller.markFullscreenGesture(1_000))
        assertFalse(controller.acceptsVerticalGesture(1_499))
        assertTrue(controller.acceptsVerticalGesture(1_500))
        assertTrue(seeks.isEmpty())
        assertTrue(speeds.isEmpty())
    }

    @Test fun `closing live rejects delayed interaction and cancels its visibility timer`() = runTest {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speeds::add, isLive = true)
        controller.setControls(true)
        runCurrent()
        controller.close()
        val closedState = controller.state.value
        controller.close()
        controller.updateBaseSpeed(2f)
        controller.scrubTo(45_000)
        controller.finishScrub(45_000)
        controller.beginBoost()
        controller.endBoost()
        controller.setLocked(true)
        controller.setControls(false)
        controller.toggleControls()
        controller.onPlaybackEnded()
        assertFalse(controller.markFullscreenGesture(5_000))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(closedState, controller.state.value)
        assertTrue(seeks.isEmpty())
        assertTrue(speeds.isEmpty())
    }
}
