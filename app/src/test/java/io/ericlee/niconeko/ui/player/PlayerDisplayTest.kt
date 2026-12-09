package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerDisplayTest {
    @Test fun actualLandscapePortraitAndNonSquarePixelsArePreserved() {
        assertEquals(16f / 9f, pictureInPictureRatio(1920, 1080, 1f), 0.0001f)
        assertEquals(9f / 16f, pictureInPictureRatio(1080, 1920, 1f), 0.0001f)
        assertEquals(4f / 3f, pictureInPictureRatio(720, 576, 16f / 15f), 0.0001f)
    }
    @Test fun quantizedRationalRemainsInsideAndroidLimits() {
        assertTrue(pictureInPictureNumerator(1, 10_000, 1f) / 10_000.0 >= 1.0 / 2.39)
        assertTrue(pictureInPictureNumerator(10_000, 1, 1f) / 10_000.0 <= 2.39)
    }
    @Test fun extremeAndUnknownGeometryCannotCrashSystemPip() {
        assertEquals(2.39f, pictureInPictureRatio(10_000, 1, 1f), 0.0001f)
        assertEquals(1f / 2.39f, pictureInPictureRatio(1, 10_000, 1f), 0.0001f)
        assertEquals(16f / 9f, pictureInPictureRatio(0, 0, 1f), 0.0001f)
        assertEquals(16f / 9f, pictureInPictureRatio(100, 100, Float.NaN), 0.0001f)
    }
}
