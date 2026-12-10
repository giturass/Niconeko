package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentPlaybackControllerTest {
    @Test fun `playing video pauses while composing and restores once on finish`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.controller.open()
        assertFalse(fixture.playWhenReady)
        assertEquals(1, fixture.pauses)
        fixture.controller.finish()
        fixture.controller.finish()
        assertTrue(fixture.playWhenReady)
        assertEquals(1, fixture.plays)
    }

    @Test fun `originally paused video remains paused after finish`() {
        val fixture = Fixture(playWhenReady = false)
        fixture.controller.open()
        fixture.controller.finish()
        assertFalse(fixture.playWhenReady)
        assertEquals(1, fixture.pauses)
        assertEquals(0, fixture.plays)
        assertEquals(0, fixture.resumeChecks)
    }

    @Test fun `buffering play intent is captured without depending on actual isPlaying`() {
        var requestedPlayback = true
        var plays = 0
        lateinit var controller: CommentPlaybackController
        controller = CommentPlaybackController(playWhenReady = { requestedPlayback },
            pause = { requestedPlayback = false; controller.onPlayWhenReadyChanged(false) },
            play = { requestedPlayback = true; plays++ }, canResume = { true })
        controller.open()
        controller.finish()
        assertTrue(requestedPlayback)
        assertEquals(1, plays)
    }

    @Test fun `repeated open preserves initial intent and does not pause again`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.controller.open()
        fixture.controller.open()
        assertEquals(1, fixture.pauses)
        fixture.controller.finish()
        assertEquals(1, fixture.plays)
    }

    @Test fun `abandon prevents delayed completion from restoring playback`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.controller.open()
        fixture.controller.abandon()
        fixture.controller.finish()
        assertFalse(fixture.playWhenReady)
        assertEquals(0, fixture.plays)
        assertEquals(0, fixture.resumeChecks)
    }

    @Test fun `external pause after own pause cancels automatic restore`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.controller.open()
        fixture.externalChange(false)
        fixture.controller.finish()
        assertFalse(fixture.playWhenReady)
        assertEquals(0, fixture.plays)
    }

    @Test fun `external play overrides pause without another play on finish`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.controller.open()
        fixture.externalChange(true)
        fixture.controller.finish()
        assertTrue(fixture.playWhenReady)
        assertEquals(0, fixture.plays)
    }

    @Test fun `external play before delayed own pause notification cancels restore`() {
        val fixture = Fixture(playWhenReady = true, notifyOwnPause = false)
        fixture.controller.open()
        fixture.externalChange(true)
        fixture.externalChange(false)
        fixture.controller.finish()
        assertFalse(fixture.playWhenReady)
        assertEquals(0, fixture.plays)
    }

    @Test fun `resume guard rejection consumes intent without a delayed retry`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.allowedToResume = false
        fixture.controller.open()
        fixture.controller.finish()
        fixture.allowedToResume = true
        fixture.controller.finish()
        assertFalse(fixture.playWhenReady)
        assertEquals(1, fixture.resumeChecks)
        assertEquals(0, fixture.plays)
    }

    @Test fun `new composer after abandonment captures new paused state`() {
        val fixture = Fixture(playWhenReady = true)
        fixture.controller.open()
        fixture.controller.abandon()
        fixture.controller.open()
        fixture.controller.finish()
        assertEquals(2, fixture.pauses)
        assertFalse(fixture.playWhenReady)
        assertEquals(0, fixture.plays)
    }

    private class Fixture(var playWhenReady: Boolean, private val notifyOwnPause: Boolean = true) {
        var pauses = 0
        var plays = 0
        var resumeChecks = 0
        var allowedToResume = true
        val controller = CommentPlaybackController(playWhenReady = { playWhenReady },
            pause = { pauses++; playWhenReady = false; if (notifyOwnPause) notifyPause() },
            play = { plays++; playWhenReady = true },
            canResume = { resumeChecks++; allowedToResume })

        private fun notifyPause() { controller.onPlayWhenReadyChanged(false) }

        fun externalChange(value: Boolean) {
            playWhenReady = value
            controller.onPlayWhenReadyChanged(value)
        }
    }
}
