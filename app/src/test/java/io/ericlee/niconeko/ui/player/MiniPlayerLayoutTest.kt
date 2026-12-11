package io.ericlee.niconeko.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerLayoutTest {

    @Test
    fun clampMiniPlayerWidth_respectsMinAndMaxBounds() {
        assertEquals(168f, clampMiniPlayerWidth(100f, 168f, 300f), 0.01f)
        assertEquals(220f, clampMiniPlayerWidth(220f, 168f, 300f), 0.01f)
        assertEquals(300f, clampMiniPlayerWidth(420f, 168f, 300f), 0.01f)
        assertEquals(140f, clampMiniPlayerWidth(200f, 168f, 140f), 0.01f)
    }

    @Test
    fun computeMiniPlayerBounds_clampsWhenCardExceedsAvailableSpace() {
        val bounds = computeMiniPlayerBounds(
            containerWidthPx = 400f,
            containerHeightPx = 800f,
            cardWidthPx = 200f,
            cardHeightPx = 112.5f,
            leftInsetPx = 12f,
            rightInsetPx = 12f,
            topInsetPx = 48f,
            bottomInsetPx = 96f,
        )
        assertEquals(12f, bounds.minX, 0.01f)
        assertEquals(188f, bounds.maxX, 0.01f)
        assertEquals(48f, bounds.minY, 0.01f)
        assertEquals(591.5f, bounds.maxY, 0.01f)

        val cramped = computeMiniPlayerBounds(
            containerWidthPx = 180f,
            containerHeightPx = 160f,
            cardWidthPx = 200f,
            cardHeightPx = 112.5f,
            leftInsetPx = 12f,
            rightInsetPx = 12f,
            topInsetPx = 48f,
            bottomInsetPx = 48f,
        )
        assertEquals(12f, cramped.maxX, 0.01f)
        assertEquals(48f, cramped.maxY, 0.01f)
    }

    @Test
    fun snapMiniPlayerRelease_snapsToNearestHorizontalEdgeByPosition() {
        val bounds = MiniPlayerBounds(minX = 12f, maxX = 188f, minY = 48f, maxY = 600f)

        val leftSnap = snapMiniPlayerRelease(
            currentX = 60f,
            currentY = 200f,
            velocityX = 0f,
            velocityY = 0f,
            bounds = bounds,
        )
        assertFalse(leftSnap.snappedRight)
        assertEquals(12f, leftSnap.x, 0.01f)
        assertEquals(200f, leftSnap.y, 0.01f)

        val rightSnap = snapMiniPlayerRelease(
            currentX = 140f,
            currentY = 200f,
            velocityX = 0f,
            velocityY = 0f,
            bounds = bounds,
        )
        assertTrue(rightSnap.snappedRight)
        assertEquals(188f, rightSnap.x, 0.01f)
    }

    @Test
    fun snapMiniPlayerRelease_usesFlingVelocityAndClampsVerticalPosition() {
        val bounds = MiniPlayerBounds(minX = 12f, maxX = 188f, minY = 48f, maxY = 600f)

        val flingRight = snapMiniPlayerRelease(
            currentX = 60f,
            currentY = 50f,
            velocityX = 1200f,
            velocityY = -2000f,
            bounds = bounds,
        )
        assertTrue(flingRight.snappedRight)
        assertEquals(188f, flingRight.x, 0.01f)
        assertEquals(48f, flingRight.y, 0.01f)
        assertEquals(0f, flingRight.verticalFraction, 0.01f)

        val flingBottomLeft = snapMiniPlayerRelease(
            currentX = 150f,
            currentY = 580f,
            velocityX = -1200f,
            velocityY = 2000f,
            bounds = bounds,
        )
        assertFalse(flingBottomLeft.snappedRight)
        assertEquals(12f, flingBottomLeft.x, 0.01f)
        assertEquals(600f, flingBottomLeft.y, 0.01f)
        assertEquals(1f, flingBottomLeft.verticalFraction, 0.01f)
    }

    @Test
    fun resolveMiniPlayerAnchor_adaptsToUpdatedInsets() {
        val withBottomBar = MiniPlayerBounds(minX = 12f, maxX = 188f, minY = 48f, maxY = 540f)
        val withoutBottomBar = MiniPlayerBounds(minX = 12f, maxX = 188f, minY = 48f, maxY = 640f)

        val bottomRightBefore = resolveMiniPlayerAnchor(snappedRight = true, verticalFraction = 1f, bounds = withBottomBar)
        val bottomRightAfter = resolveMiniPlayerAnchor(snappedRight = true, verticalFraction = 1f, bounds = withoutBottomBar)
        assertEquals(188f, bottomRightBefore.x, 0.01f)
        assertEquals(540f, bottomRightBefore.y, 0.01f)
        assertEquals(188f, bottomRightAfter.x, 0.01f)
        assertEquals(640f, bottomRightAfter.y, 0.01f)

        val topLeft = resolveMiniPlayerAnchor(snappedRight = false, verticalFraction = 0f, bounds = withoutBottomBar)
        assertEquals(12f, topLeft.x, 0.01f)
        assertEquals(48f, topLeft.y, 0.01f)
    }
}
