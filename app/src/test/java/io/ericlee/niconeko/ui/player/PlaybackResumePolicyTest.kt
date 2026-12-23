package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumePolicyTest {
    @Test fun `manual pause before background remains paused on return`() {
        val policy = PlaybackResumePolicy()
        assertFalse(policy.consumeResume())
        policy.onStop(playWhenReady = false, canResume = true)
        assertFalse(policy.consumeResume())
    }

    @Test fun `playing or buffering intent resumes only once per background cycle`() {
        val policy = PlaybackResumePolicy()
        // playWhenReady captures intent even when the engine is currently buffering.
        policy.onStop(playWhenReady = true, canResume = true)
        assertTrue(policy.consumeResume())
        assertFalse(policy.consumeResume())
        policy.onStop(playWhenReady = true, canResume = true)
        assertTrue(policy.consumeResume())
        assertFalse(policy.consumeResume())
    }

    @Test fun `timer expiry in background cancels pending playback`() {
        val policy = PlaybackResumePolicy()
        policy.onStop(playWhenReady = true, canResume = true)
        policy.cancel()
        assertFalse(policy.consumeResume())
        // A subsequent user-initiated playback cycle can resume normally.
        policy.onStop(playWhenReady = true, canResume = true)
        assertTrue(policy.consumeResume())
    }

    @Test fun `focus suppression never becomes an automatic play request`() {
        val policy = PlaybackResumePolicy()
        policy.onStop(playWhenReady = true, canResume = false)
        assertFalse(policy.consumeResume())
        assertFalse(policy.consumeResume())
    }

    @Test fun `new stop or release invalidates earlier pending intent`() {
        val policy = PlaybackResumePolicy()
        policy.onStop(playWhenReady = true, canResume = true)
        policy.onStop(playWhenReady = false, canResume = true)
        assertFalse(policy.consumeResume())
        policy.onStop(playWhenReady = true, canResume = true)
        policy.cancel()
        policy.cancel()
        assertFalse(policy.consumeResume())
    }

    @Test fun `live playback keeps video track enabled in background while vod disables it outside pip`() {
        assertTrue(shouldDisableVideoTrackInBackground(isLive = false, inPictureInPicture = false))
        assertFalse(shouldDisableVideoTrackInBackground(isLive = false, inPictureInPicture = true))
        assertFalse(shouldDisableVideoTrackInBackground(isLive = true, inPictureInPicture = false))
        assertFalse(shouldDisableVideoTrackInBackground(isLive = true, inPictureInPicture = true))
    }

    @Test fun `toggle playback checks ended state before playWhenReady`() {
        assertEquals(
            TogglePlaybackAction.ReplayFromStart,
            resolveTogglePlaybackAction(isEnded = true, playWhenReady = true, isLive = false),
        )
        assertEquals(
            TogglePlaybackAction.ReplayFromStart,
            resolveTogglePlaybackAction(isEnded = true, playWhenReady = false, isLive = false),
        )
        assertEquals(
            TogglePlaybackAction.RestartLive,
            resolveTogglePlaybackAction(isEnded = true, playWhenReady = true, isLive = true),
        )
        assertEquals(
            TogglePlaybackAction.Pause,
            resolveTogglePlaybackAction(isEnded = false, playWhenReady = true, isLive = false),
        )
        assertEquals(
            TogglePlaybackAction.Play,
            resolveTogglePlaybackAction(isEnded = false, playWhenReady = false, isLive = false),
        )
    }

    @Test fun `player ui updates run only when foreground started or in pip`() {
        assertTrue(shouldRunPlayerUiUpdates(isForegroundStarted = true, inPictureInPicture = false))
        assertTrue(shouldRunPlayerUiUpdates(isForegroundStarted = false, inPictureInPicture = true))
        assertTrue(shouldRunPlayerUiUpdates(isForegroundStarted = true, inPictureInPicture = true))
        assertFalse(shouldRunPlayerUiUpdates(isForegroundStarted = false, inPictureInPicture = false))
    }
}
