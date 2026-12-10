package io.ericlee.niconeko.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerInteractionTest {
    @Test fun `controls hide after three seconds even when no playback is started`() = runTest {
        val controller = PlayerInteractionController(backgroundScope, {}, {})
        assertFalse(controller.state.value.controls)
        controller.setControls(true)
        runCurrent()
        advanceTimeBy(2999)
        assertTrue(controller.state.value.controls)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(controller.state.value.controls)
    }

    @Test fun `showing controls again restarts their hide deadline`() = runTest {
        val controller = PlayerInteractionController(backgroundScope, {}, {})
        controller.setControls(true)
        runCurrent()
        advanceTimeBy(2000)
        controller.setControls(true)
        runCurrent()
        advanceTimeBy(1000)
        runCurrent()
        assertTrue(controller.state.value.controls)
        advanceTimeBy(2000)
        runCurrent()
        assertFalse(controller.state.value.controls)
    }

    @Test fun `comment input keeps controls visible until focus is released`() = runTest {
        val controller = PlayerInteractionController(backgroundScope, {}, {})
        controller.setCommentEditing(true)
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(controller.state.value.controls)
        controller.toggleControls()
        assertTrue(controller.state.value.controls)
        controller.setCommentEditing(false)
        runCurrent()
        advanceTimeBy(2999)
        assertTrue(controller.state.value.controls)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(controller.state.value.controls)
    }

    @Test fun `locking and releasing stop comment editing without playback commands`() = runTest {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speeds::add)
        controller.setCommentEditing(true)
        controller.setLocked(true)
        assertFalse(controller.state.value.editingComment)
        assertFalse(controller.state.value.controls)
        controller.setCommentEditing(true)
        assertFalse(controller.state.value.editingComment)
        controller.setLocked(false)
        controller.setCommentEditing(true)
        controller.close()
        assertFalse(controller.state.value.editingComment)
        assertTrue(seeks.isEmpty())
        assertTrue(speeds.isEmpty())
    }

    @Test fun `scrubbing defers hide and commits exactly once without playback commands`() = runTest {
        val seeks = mutableListOf<Long>()
        val speedChanges = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speedChanges::add)
        controller.setControls(true)
        controller.scrubTo(1000)
        controller.scrubTo(7000)
        runCurrent()
        advanceTimeBy(3000)
        runCurrent()
        assertTrue(controller.state.value.controls)
        assertTrue(seeks.isEmpty())
        assertTrue(speedChanges.isEmpty())
        controller.finishScrub(7000)
        assertEquals(listOf(7000L), seeks)
        assertNull(controller.state.value.scrubPosition)
        assertFalse(controller.state.value.scrubbing)
        runCurrent()
        advanceTimeBy(3000)
        runCurrent()
        assertFalse(controller.state.value.controls)
    }

    @Test fun `cancel or lifecycle close drops pending seek and restores temporary speed`() = runTest {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speeds::add, 1.25f)
        controller.scrubTo(9000)
        controller.cancelScrub()
        assertTrue(seeks.isEmpty())
        assertNull(controller.state.value.scrubPosition)
        controller.beginBoost()
        controller.beginBoost()
        assertEquals(listOf(2f), speeds)
        controller.close()
        controller.endBoost()
        controller.finishScrub(9000)
        assertEquals(listOf(2f, 1.25f), speeds)
        assertTrue(seeks.isEmpty())
    }

    @Test fun `lock cancels gestures and rejects seeking or boosting until unlocked`() = runTest {
        val seeks = mutableListOf<Long>()
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, seeks::add, speeds::add, 1.5f)
        controller.setControls(true)
        controller.scrubTo(6000)
        controller.beginBoost()
        controller.setLocked(true)
        assertTrue(controller.state.value.locked)
        assertFalse(controller.state.value.controls)
        assertFalse(controller.state.value.boosting)
        assertFalse(controller.state.value.scrubbing)
        controller.beginBoost()
        controller.finishScrub(8000)
        assertEquals(listOf(2f, 1.5f), speeds)
        assertTrue(seeks.isEmpty())
        controller.toggleControls() // Tapping while locked exposes only the unlock affordance.
        assertTrue(controller.state.value.controls)
        controller.setLocked(false)
        assertTrue(controller.state.value.controls)
        controller.scrubTo(8000)
        controller.finishScrub(8000)
        assertEquals(listOf(8000L), seeks)
    }

    @Test fun `completion unlocks controls and keeps them visible until the next hide deadline`() = runTest {
        val controller = PlayerInteractionController(backgroundScope, {}, {})
        controller.setLocked(true)
        controller.onPlaybackEnded()
        assertFalse(controller.state.value.locked)
        assertTrue(controller.state.value.controls)
        runCurrent()
        advanceTimeBy(2999)
        assertTrue(controller.state.value.controls)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(controller.state.value.controls)
    }

    @Test fun `temporary speed restoration follows a changed saved rate`() = runTest {
        val speeds = mutableListOf<Float>()
        val controller = PlayerInteractionController(backgroundScope, {}, speeds::add, 0.75f)
        controller.beginBoost()
        controller.updateBaseSpeed(1.25f)
        assertEquals(listOf(2f), speeds)
        controller.endBoost()
        assertEquals(listOf(2f, 1.25f), speeds)
    }

    @Test fun `fullscreen change suppresses every vertical gesture for five hundred milliseconds`() = runTest {
        val controller = PlayerInteractionController(backgroundScope, {}, {})
        assertTrue(controller.markFullscreenGesture(1000))
        assertFalse(controller.acceptsVerticalGesture(1001))
        assertFalse(controller.markFullscreenGesture(1499))
        assertTrue(controller.acceptsVerticalGesture(1500))
        assertTrue(controller.markFullscreenGesture(1500))
        assertFalse(controller.acceptsVerticalGesture(1600))
    }

    @Test fun `touch boundaries and large durations cannot produce invalid seeks`() {
        assertEquals(0L, timelinePosition(-10f, 100f, 60_000))
        assertEquals(60_000L, timelinePosition(110f, 100f, 60_000))
        assertEquals(30_000L, timelinePosition(50f, 100f, 60_000))
        assertEquals(0L, timelinePosition(Float.NaN, 100f, 60_000))
        assertEquals(0L, timelinePosition(10f, 0f, 60_000))
        assertEquals(0L, timelinePosition(10f, 100f, -1))
        assertEquals(Long.MAX_VALUE, timelinePosition(100f, 100f, Long.MAX_VALUE))
        assertEquals(0f, timelineFraction(-1, 10), 0f)
        assertEquals(1f, timelineFraction(20, 10), 0f)
    }

    @Test fun `three zones and directional central swipe follow the reference`() {
        assertEquals(PlayerTapZone.Left, playerTapZone(99f, 300f))
        assertEquals(PlayerTapZone.Center, playerTapZone(100f, 300f))
        assertEquals(PlayerTapZone.Center, playerTapZone(199f, 300f))
        assertEquals(PlayerTapZone.Right, playerTapZone(200f, 300f))
        assertEquals(PlayerTapZone.Center, playerTapZone(0f, 0f))
        assertEquals(true, fullscreenGestureTarget(false, -8f, 0f))
        assertEquals(false, fullscreenGestureTarget(true, 8f, 0f))
        assertNull(fullscreenGestureTarget(false, -7f, 0f))
        assertNull(fullscreenGestureTarget(true, -8f, 0f))
        assertNull(fullscreenGestureTarget(false, -8f, -10f))
    }

    @Test fun `horizontal scrub spans ninety seconds and brightness is gentler than volume`() {
        assertEquals(45_000L, referenceDraggedPosition(0, 150f, 300f, 3_600_000))
        assertEquals(60_000L, referenceDraggedPosition(0, 300f, 300f, 60_000))
        assertEquals(0L, referenceDraggedPosition(1000, -300f, 300f, 60_000))
        assertEquals(0.6f, referenceDraggedLevel(0.5f, -30f, 100f, true), 0.001f)
        assertEquals(0.8f, referenceDraggedLevel(0.5f, -30f, 100f, false), 0.001f)
        assertEquals(0f, referenceDraggedLevel(0.5f, 300f, 100f, true), 0f)
    }
}
