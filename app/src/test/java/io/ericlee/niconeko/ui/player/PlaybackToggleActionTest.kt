package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackToggleActionTest {
    @Test fun `ended video restarts even when playWhenReady remains true`() {
        assertEquals(PlaybackToggleAction.Restart, playbackToggleAction(true, true, false))
        assertEquals(PlaybackToggleAction.Restart, playbackToggleAction(true, false, false))
    }
    @Test fun `ended live retries its source on the first click`() {
        assertEquals(PlaybackToggleAction.Retry, playbackToggleAction(true, true, true))
    }
    @Test fun `normal playback still toggles pause and play`() {
        assertEquals(PlaybackToggleAction.Pause, playbackToggleAction(false, true, false))
        assertEquals(PlaybackToggleAction.Play, playbackToggleAction(false, false, false))
    }
}
