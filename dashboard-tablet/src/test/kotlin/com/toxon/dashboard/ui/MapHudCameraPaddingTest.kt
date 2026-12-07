package com.toxon.dashboard.ui

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class MapHudCameraPaddingTest {

    private fun targetY(cardHeightPx: Float, padding: MapHudInsets): Float =
        padding.topPx + (cardHeightPx - padding.topPx - padding.bottomPx) / 2f

    @Test
    fun placesPuckOneThirdUpFromBottomHudInPortrait() {
        val cardHeight = 1244f
        val topHud = 380f
        val bottomHud = 245f
        val margin = 16f

        val padding = computeHudCameraPadding(
            cardHeightPx = cardHeight,
            topEdgePx = topHud,
            bottomEdgePx = bottomHud,
            marginPx = margin,
        )

        val effectiveTop = topHud + margin
        val effectiveBottom = bottomHud + margin
        val clearHeight = cardHeight - effectiveTop - effectiveBottom
        val expectedTargetY = effectiveTop + (2f / 3f) * clearHeight
        val actualTargetY = targetY(cardHeight, padding)

        assertTrue(
            abs(actualTargetY - expectedTargetY) <= 4f,
            "Expected targetY near $expectedTargetY but got $actualTargetY (padding=$padding)",
        )
        assertTrue(padding.topPx >= 0 && padding.bottomPx >= 0)
    }

    @Test
    fun placesPuckOneThirdUpFromBottomHudInLandscape() {
        val cardHeight = 576f
        val topHud = 152f
        val bottomHud = 112f
        val margin = 16f

        val padding = computeHudCameraPadding(
            cardHeightPx = cardHeight,
            topEdgePx = topHud,
            bottomEdgePx = bottomHud,
            marginPx = margin,
        )

        val effectiveTop = topHud + margin
        val effectiveBottom = bottomHud + margin
        val clearHeight = cardHeight - effectiveTop - effectiveBottom
        val expectedTargetY = (cardHeight - effectiveBottom) - clearHeight / 3f
        val actualTargetY = targetY(cardHeight, padding)

        assertTrue(
            abs(actualTargetY - expectedTargetY) <= 4f,
            "Expected targetY near $expectedTargetY but got $actualTargetY (padding=$padding)",
        )
    }

    @Test
    fun fallsBackToOneThirdFromCardBottomWhenClearStripTooSmall() {
        val cardHeight = 300f
        val padding = computeHudCameraPadding(
            cardHeightPx = cardHeight,
            topEdgePx = 180f,
            bottomEdgePx = 110f,
            marginPx = 16f,
        )
        val actualTargetY = targetY(cardHeight, padding)
        val expectedTargetY = (2f / 3f) * cardHeight
        assertTrue(abs(actualTargetY - expectedTargetY) <= 4f)
        assertEquals(0, padding.bottomPx)
    }
}
