package com.geminilive.translator.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResizeScalerTest {

    @Test
    fun uniformBottomRightDragScalesFontProportionally() {
        val anchor = ResizeAnchor(
            x = 100,
            y = 200,
            width = 400,
            height = 200,
            fontSizeSp = 16f
        )

        val result = ResizeScaler.computeCornerResize(
            anchor = anchor,
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 200, // 400 -> 600 (1.5x)
            deltaY = 100, // 200 -> 300 (1.5x)
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = true
        )

        assertEquals(100, result.bounds.x)
        assertEquals(200, result.bounds.y)
        assertEquals(600, result.bounds.width)
        assertEquals(300, result.bounds.height)
        assertEquals(24.0f, result.fontSizeSp, 0.01f)
    }

    @Test
    fun fixedFontModeResizesBoxWithoutChangingFont() {
        val anchor = ResizeAnchor(
            x = 80,
            y = 120,
            width = 400,
            height = 200,
            fontSizeSp = 18f
        )

        val enlarged = ResizeScaler.computeCornerResize(
            anchor = anchor,
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 300,
            deltaY = 200,
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = false
        )

        assertEquals(700, enlarged.bounds.width)
        assertEquals(400, enlarged.bounds.height)
        assertEquals(18.0f, enlarged.fontSizeSp, 0.01f)

        val shrunk = ResizeScaler.computeCornerResize(
            anchor = anchor,
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = -150,
            deltaY = -80,
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = false
        )

        assertEquals(250, shrunk.bounds.width)
        assertEquals(120, shrunk.bounds.height)
        assertEquals(18.0f, shrunk.fontSizeSp, 0.01f)
    }

    @Test
    fun fontScalingClampsToMinAndMaxLimits() {
        val anchor = ResizeAnchor(
            x = 20,
            y = 20,
            width = 300,
            height = 150,
            fontSizeSp = 28f
        )

        val huge = ResizeScaler.computeCornerResize(
            anchor = anchor,
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 600, // 300 -> 900 (3x)
            deltaY = 300, // 150 -> 450 (3x)
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 200,
            minHeight = 100,
            margin = 16,
            scaleFontWithResize = true
        )
        assertEquals(ResizeScaler.MAX_FONT_SIZE_SP, huge.fontSizeSp, 0.01f)

        val smallAnchor = ResizeAnchor(
            x = 20,
            y = 20,
            width = 800,
            height = 400,
            fontSizeSp = 14f
        )
        val tiny = ResizeScaler.computeCornerResize(
            anchor = smallAnchor,
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = -650, // clamped to minWidth = 200
            deltaY = -350, // clamped to minHeight = 100
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 200,
            minHeight = 100,
            margin = 16,
            scaleFontWithResize = true
        )
        assertEquals(200, tiny.bounds.width)
        assertEquals(100, tiny.bounds.height)
        assertEquals(ResizeScaler.MIN_FONT_SIZE_SP, tiny.fontSizeSp, 0.01f)
    }

    @Test
    fun bottomLeftDragKeepsRightEdgeFixedAndScalesFont() {
        val anchor = ResizeAnchor(
            x = 300,
            y = 100,
            width = 400, // right edge = 700
            height = 200,
            fontSizeSp = 16f
        )

        val result = ResizeScaler.computeCornerResize(
            anchor = anchor,
            corner = ResizeCorner.BOTTOM_LEFT,
            deltaX = -200, // dragging left widens by 200 -> width = 600, x = 100
            deltaY = 100,  // height = 300
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = true
        )

        assertEquals(100, result.bounds.x)
        assertEquals(600, result.bounds.width)
        assertEquals(700, result.bounds.x + result.bounds.width)
        assertEquals(300, result.bounds.height)
        assertEquals(24.0f, result.fontSizeSp, 0.01f)
    }

    @Test
    fun portraitToLandscapeAndBackClampsBoundsInsideScreen() {
        // Overlay positioned near bottom of portrait screen (1080x2400)
        val portraitBounds = OverlayBounds(
            x = 120,
            y = 1900,
            width = 900,
            height = 420
        )

        // Rotate to landscape (2400x1080)
        val landscapeClamped = ResizeScaler.clampToScreen(
            bounds = portraitBounds,
            screenWidth = 2400,
            screenHeight = 1080,
            minWidth = 220,
            minHeight = 110,
            margin = 16
        )
        assertEquals(900, landscapeClamped.width)
        assertEquals(420, landscapeClamped.height)
        assertEquals(120, landscapeClamped.x)
        assertEquals(1080 - 16 - 420, landscapeClamped.y)
        assertTrue(landscapeClamped.y >= 16)
        assertTrue(landscapeClamped.y + landscapeClamped.height <= 1080 - 16)

        // Now place wide overlay in landscape and rotate back to portrait (1080x2400)
        val wideLandscape = OverlayBounds(
            x = 1200,
            y = 200,
            width = 1400,
            height = 360
        )
        val portraitClamped = ResizeScaler.clampToScreen(
            bounds = wideLandscape,
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16
        )
        assertEquals(1080 - 32, portraitClamped.width)
        assertEquals(16, portraitClamped.x)
        assertEquals(360, portraitClamped.height)
        assertEquals(200, portraitClamped.y)
    }

    @Test
    fun unlockPillStaysInsideScreenBoundsAtEdges() {
        val normalOverlay = OverlayBounds(x = 100, y = 400, width = 600, height = 240)
        val (pillX, pillY) = ResizeScaler.computeUnlockPillPosition(
            overlayBounds = normalOverlay,
            pillWidth = 96,
            pillHeight = 96,
            screenWidth = 1080,
            screenHeight = 2400,
            margin = 16,
            gap = 8
        )
        assertEquals(100 + 600 - 96, pillX)
        assertEquals(400 - 96 - 8, pillY)

        // Overlay flush with top edge: pill drops inside top-right so it never leaves screen
        val topOverlay = OverlayBounds(x = 100, y = 16, width = 960, height = 240)
        val (topPillX, topPillY) = ResizeScaler.computeUnlockPillPosition(
            overlayBounds = topOverlay,
            pillWidth = 96,
            pillHeight = 96,
            screenWidth = 1080,
            screenHeight = 2400,
            margin = 16,
            gap = 8
        )
        assertTrue(topPillX >= 16 && topPillX + 96 <= 1080 - 16)
        assertTrue(topPillY >= 16 && topPillY + 96 <= 2400 - 16)
    }

    @Test
    fun cornerDragRespectsScreenRightAndBottomBoundaries() {
        val anchor = ResizeAnchor(
            x = 700,
            y = 2100,
            width = 300,
            height = 200,
            fontSizeSp = 17f
        )

        val result = ResizeScaler.computeCornerResize(
            anchor = anchor,
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 500,
            deltaY = 500,
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = true
        )

        assertTrue(result.bounds.x + result.bounds.width <= 1080 - 16)
        assertTrue(result.bounds.y + result.bounds.height <= 2400 - 16)
    }

    @Test
    fun persistentFontBaselinePreventsDriftAcrossRepeatedDragsAndClampRecovery() {
        val baseline = FontScaleBaseline(
            anchorWidth = 400,
            anchorHeight = 200,
            anchorFontSizeSp = 17f
        )

        // Drag 1: scale up past MAX_FONT_SIZE_SP (2.5x -> 42.5 -> clamped to 34.0sp)
        val step1 = ResizeScaler.computeCornerResize(
            anchor = ResizeAnchor(x = 20, y = 40, width = 400, height = 200, fontSizeSp = 17f),
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 600, // 400 -> 1000
            deltaY = 300, // 200 -> 500
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = true,
            fontBaseline = baseline
        )
        assertEquals(ResizeScaler.MAX_FONT_SIZE_SP, step1.fontSizeSp, 0.01f)

        // Drag 2 (new gesture after lift / re-show): shrink back to exact original size (400x200)
        // Must recover exact original 17.0sp with zero clamp distortion!
        val step2 = ResizeScaler.computeCornerResize(
            anchor = ResizeAnchor(
                x = step1.bounds.x,
                y = step1.bounds.y,
                width = step1.bounds.width,
                height = step1.bounds.height,
                fontSizeSp = step1.fontSizeSp
            ),
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 400 - step1.bounds.width,
            deltaY = 200 - step1.bounds.height,
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = true,
            fontBaseline = baseline
        )
        assertEquals(400, step2.bounds.width)
        assertEquals(200, step2.bounds.height)
        assertEquals(17.0f, step2.fontSizeSp, 0.01f)

        // Drag 3 in fixed-font mode ignores baseline and keeps exact current fontSizeSp
        val fixedStep = ResizeScaler.computeCornerResize(
            anchor = ResizeAnchor(x = 20, y = 40, width = 400, height = 200, fontSizeSp = 21.5f),
            corner = ResizeCorner.BOTTOM_RIGHT,
            deltaX = 200,
            deltaY = 100,
            screenWidth = 1080,
            screenHeight = 2400,
            minWidth = 220,
            minHeight = 110,
            margin = 16,
            scaleFontWithResize = false,
            fontBaseline = baseline
        )
        assertEquals(21.5f, fixedStep.fontSizeSp, 0.01f)
    }

    @Test
    fun persistedOverlayGeometryRoundTripsAccuratelyAcrossHideAndReshow() {
        val density = 3.0f
        val screenW = 1080
        val screenH = 2280

        val restored = ResizeScaler.restoreBoundsFromPersisted(
            widthDp = 310f,
            heightDp = 180f,
            xFraction = 0.62f,
            yFraction = 0.24f,
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = 200f,
            maxWidthDp = 760f,
            minHeightDp = 96f,
            maxHeightDp = 560f,
            marginDp = 8
        )

        val persisted = ResizeScaler.persistBoundsToFractions(
            bounds = restored,
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = 200f,
            maxWidthDp = 760f,
            minHeightDp = 96f,
            maxHeightDp = 560f,
            marginDp = 8,
            fallbackXFraction = 0.62f,
            fallbackYFraction = 0.24f
        )

        val restoredAgain = ResizeScaler.restoreBoundsFromPersisted(
            widthDp = persisted.widthDp,
            heightDp = persisted.heightDp,
            xFraction = persisted.xFraction,
            yFraction = persisted.yFraction,
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = 200f,
            maxWidthDp = 760f,
            minHeightDp = 96f,
            maxHeightDp = 560f,
            marginDp = 8
        )

        assertEquals(restored, restoredAgain)
        assertEquals(310f, persisted.widthDp, 0.5f)
        assertEquals(180f, persisted.heightDp, 0.5f)
        assertEquals(0.62f, persisted.xFraction, 0.02f)
        assertEquals(0.24f, persisted.yFraction, 0.02f)
    }

    @Test
    fun fullWidthOverlayPreservesFallbackXFractionInsteadOfZeroing() {
        val density = 3.0f
        val screenW = 1080
        val screenH = 2280
        val marginPx = (8 * density).toInt()
        val fullWidthPx = screenW - 2 * marginPx

        val persisted = ResizeScaler.persistBoundsToFractions(
            bounds = OverlayBounds(x = marginPx, y = 500, width = fullWidthPx, height = 450),
            density = density,
            screenWidth = screenW,
            screenHeight = screenH,
            minWidthDp = 200f,
            maxWidthDp = 760f,
            minHeightDp = 96f,
            maxHeightDp = 560f,
            marginDp = 8,
            fallbackXFraction = 0.45f,
            fallbackYFraction = 0.70f
        )

        assertEquals(0.45f, persisted.xFraction, 0.001f)
        assertTrue(persisted.yFraction in 0.0f..1.0f)
    }
}
