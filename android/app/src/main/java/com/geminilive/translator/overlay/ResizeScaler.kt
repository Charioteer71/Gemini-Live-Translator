package com.geminilive.translator.overlay

import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ResizeCorner {
    BOTTOM_RIGHT,
    BOTTOM_LEFT
}

data class OverlayBounds(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int
)

data class ResizeAnchor(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val fontSizeSp: Float
)

/**
 * Persistent proportional font-scaling baseline decoupled from any single drag gesture's
 * starting box, eliminating cumulative rounding drift or clamp distortion across repeated drags
 * and overlay hide/re-show cycles.
 */
data class FontScaleBaseline(
    val anchorWidth: Int,
    val anchorHeight: Int,
    val anchorFontSizeSp: Float
)

data class PersistedOverlayGeometry(
    val widthDp: Float,
    val heightDp: Float,
    val xFraction: Float,
    val yFraction: Float
)

data class ResizeResult(
    val bounds: OverlayBounds,
    val fontSizeSp: Float
)

/**
 * Pure-Kotlin geometry, persistence round-trip, and proportional font-scaling calculator for
 * the floating subtitle overlay. Unit-agnostic in length dimensions (caller passes consistent
 * px or dp values) while font sizes are always in sp clamped to [MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP].
 */
object ResizeScaler {

    const val MIN_FONT_SIZE_SP = 12f
    const val MAX_FONT_SIZE_SP = 34f
    const val DEFAULT_FONT_SIZE_SP = 17f

    const val MIN_OVERLAY_WIDTH_DP = 220
    const val MIN_OVERLAY_HEIGHT_DP = 110
    const val DEFAULT_MARGIN_DP = 8

    fun clampFontSize(fontSizeSp: Float): Float {
        if (!fontSizeSp.isFinite()) return DEFAULT_FONT_SIZE_SP
        return fontSizeSp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
    }

    /**
     * Computes the new font size relative to the baseline dimensions.
     * Uses geometric mean scaling sqrt((newW / anchorW) * (newH / anchorH)) so uniform diagonal
     * drags scale linearly and single-axis drags adjust gently without erratic jumps.
     * When [scaleFontWithResize] is false, the font size remains fixed at the clamped anchor value.
     */
    fun computeScaledFontSize(
        anchorWidth: Int,
        anchorHeight: Int,
        newWidth: Int,
        newHeight: Int,
        anchorFontSizeSp: Float,
        scaleFontWithResize: Boolean
    ): Float {
        val baseFont = clampFontSize(anchorFontSizeSp)
        if (!scaleFontWithResize) return baseFont
        if (anchorWidth <= 0 || anchorHeight <= 0 || newWidth <= 0 || newHeight <= 0) {
            return baseFont
        }
        val widthRatio = newWidth.toDouble() / anchorWidth.toDouble()
        val heightRatio = newHeight.toDouble() / anchorHeight.toDouble()
        val scale = sqrt(widthRatio * heightRatio)
        val rawScaled = (baseFont * scale).toFloat()
        val rounded = round(rawScaled * 10f) / 10f
        return clampFontSize(rounded)
    }

    /**
     * Computes updated bounds and font size for a bottom-right or bottom-left corner drag gesture.
     *
     * When [fontBaseline] is supplied and [scaleFontWithResize] is true, proportional font scaling
     * is evaluated against [fontBaseline] rather than the transient gesture start box, preserving
     * exact scaling ratios across multi-step drags and session restarts.
     */
    fun computeCornerResize(
        anchor: ResizeAnchor,
        corner: ResizeCorner,
        deltaX: Int,
        deltaY: Int,
        screenWidth: Int,
        screenHeight: Int,
        minWidth: Int,
        minHeight: Int,
        margin: Int = 0,
        scaleFontWithResize: Boolean = true,
        fontBaseline: FontScaleBaseline? = null
    ): ResizeResult {
        val safeScreenW = screenWidth.coerceAtLeast(1)
        val safeScreenH = screenHeight.coerceAtLeast(1)
        val safeMargin = margin.coerceAtLeast(0).coerceAtMost(((minOf(safeScreenW, safeScreenH) - 1) / 2).coerceAtLeast(0))
        val maxAllowedW = (safeScreenW - 2 * safeMargin).coerceAtLeast(1)
        val maxAllowedH = (safeScreenH - 2 * safeMargin).coerceAtLeast(1)
        val effectiveMinW = minWidth.coerceIn(1, maxAllowedW)
        val effectiveMinH = minHeight.coerceIn(1, maxAllowedH)

        val newX: Int
        val newW: Int
        when (corner) {
            ResizeCorner.BOTTOM_RIGHT -> {
                val maxAnchorX = (safeScreenW - safeMargin - effectiveMinW).coerceAtLeast(safeMargin)
                val clampedAnchorX = anchor.x.coerceIn(safeMargin, maxAnchorX)
                val maxRightW = (safeScreenW - safeMargin - clampedAnchorX).coerceIn(effectiveMinW, maxAllowedW)
                newW = (anchor.width + deltaX).coerceIn(effectiveMinW, maxRightW)
                val maxXForNewW = (safeScreenW - safeMargin - newW).coerceAtLeast(safeMargin)
                newX = clampedAnchorX.coerceIn(safeMargin, maxXForNewW)
            }
            ResizeCorner.BOTTOM_LEFT -> {
                val minRight = safeMargin + effectiveMinW
                val maxRight = (safeScreenW - safeMargin).coerceAtLeast(minRight)
                val anchorRight = (anchor.x + anchor.width).coerceIn(minRight, maxRight)
                val maxLeftW = (anchorRight - safeMargin).coerceIn(effectiveMinW, maxAllowedW)
                newW = (anchor.width - deltaX).coerceIn(effectiveMinW, maxLeftW)
                val maxXForNewW = (safeScreenW - safeMargin - newW).coerceAtLeast(safeMargin)
                newX = (anchorRight - newW).coerceIn(safeMargin, maxXForNewW)
            }
        }

        val maxAnchorY = (safeScreenH - safeMargin - effectiveMinH).coerceAtLeast(safeMargin)
        val clampedAnchorY = anchor.y.coerceIn(safeMargin, maxAnchorY)
        val maxBottomH = (safeScreenH - safeMargin - clampedAnchorY).coerceIn(effectiveMinH, maxAllowedH)
        val newH = (anchor.height + deltaY).coerceIn(effectiveMinH, maxBottomH)
        val maxYForNewH = (safeScreenH - safeMargin - newH).coerceAtLeast(safeMargin)
        val newY = clampedAnchorY.coerceIn(safeMargin, maxYForNewH)

        val newFont = if (!scaleFontWithResize) {
            clampFontSize(anchor.fontSizeSp)
        } else {
            val baseW = fontBaseline?.anchorWidth ?: anchor.width
            val baseH = fontBaseline?.anchorHeight ?: anchor.height
            val baseF = fontBaseline?.anchorFontSizeSp ?: anchor.fontSizeSp
            computeScaledFontSize(
                anchorWidth = baseW,
                anchorHeight = baseH,
                newWidth = newW,
                newHeight = newH,
                anchorFontSizeSp = baseF,
                scaleFontWithResize = true
            )
        }

        return ResizeResult(
            bounds = OverlayBounds(x = newX, y = newY, width = newW, height = newH),
            fontSizeSp = newFont
        )
    }

    /**
     * Restores pixel [OverlayBounds] from persisted dp dimensions and normalized screen fractions,
     * clamped safely inside the current display dimensions (e.g. across restarts or rotations).
     */
    fun restoreBoundsFromPersisted(
        widthDp: Float,
        heightDp: Float,
        xFraction: Float,
        yFraction: Float,
        density: Float,
        screenWidth: Int,
        screenHeight: Int,
        minWidthDp: Float,
        maxWidthDp: Float,
        minHeightDp: Float,
        maxHeightDp: Float,
        marginDp: Int = DEFAULT_MARGIN_DP
    ): OverlayBounds {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeScreenW = screenWidth.coerceAtLeast(1)
        val safeScreenH = screenHeight.coerceAtLeast(1)
        val rawMarginPx = (marginDp * safeDensity).toInt().coerceAtLeast(0)
        val safeMargin = rawMarginPx.coerceAtMost(((minOf(safeScreenW, safeScreenH) - 1) / 2).coerceAtLeast(0))

        val minWPx = (minWidthDp * safeDensity).roundToInt().coerceAtLeast(1)
        val minHPx = (minHeightDp * safeDensity).roundToInt().coerceAtLeast(1)
        val clampedWidthDp = if (widthDp.isFinite()) widthDp.coerceIn(minWidthDp, maxWidthDp) else minWidthDp
        val clampedHeightDp = if (heightDp.isFinite()) heightDp.coerceIn(minHeightDp, maxHeightDp) else minHeightDp

        val maxW = (safeScreenW - 2 * safeMargin).coerceAtLeast(1)
        val maxH = (safeScreenH - 2 * safeMargin).coerceAtLeast(1)
        val desiredW = (clampedWidthDp * safeDensity).roundToInt().coerceIn(minWPx.coerceAtMost(maxW), maxW)
        val desiredH = (clampedHeightDp * safeDensity).roundToInt().coerceIn(minHPx.coerceAtMost(maxH), maxH)

        val availX = (safeScreenW - 2 * safeMargin - desiredW).coerceAtLeast(0)
        val availY = (safeScreenH - 2 * safeMargin - desiredH).coerceAtLeast(0)
        val safeXFrac = if (xFraction.isFinite()) xFraction.coerceIn(0f, 1f) else 0f
        val safeYFrac = if (yFraction.isFinite()) yFraction.coerceIn(0f, 1f) else 0f
        val desiredX = safeMargin + (safeXFrac * availX).roundToInt()
        val desiredY = safeMargin + (safeYFrac * availY).roundToInt()

        return clampToScreen(
            bounds = OverlayBounds(desiredX, desiredY, desiredW, desiredH),
            screenWidth = safeScreenW,
            screenHeight = safeScreenH,
            minWidth = minWPx,
            minHeight = minHPx,
            margin = safeMargin
        )
    }

    /**
     * Converts pixel [OverlayBounds] into persisted dp dimensions and normalized screen fractions.
     * Preserves [fallbackXFraction] / [fallbackYFraction] when the overlay spans the full usable
     * axis (avail == 0) so saved horizontal/vertical preferences are not zeroed out.
     */
    fun persistBoundsToFractions(
        bounds: OverlayBounds,
        density: Float,
        screenWidth: Int,
        screenHeight: Int,
        minWidthDp: Float,
        maxWidthDp: Float,
        minHeightDp: Float,
        maxHeightDp: Float,
        marginDp: Int = DEFAULT_MARGIN_DP,
        fallbackXFraction: Float = 0f,
        fallbackYFraction: Float = 0f
    ): PersistedOverlayGeometry {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeScreenW = screenWidth.coerceAtLeast(1)
        val safeScreenH = screenHeight.coerceAtLeast(1)
        val rawMarginPx = (marginDp * safeDensity).toInt().coerceAtLeast(0)
        val safeMargin = rawMarginPx.coerceAtMost(((minOf(safeScreenW, safeScreenH) - 1) / 2).coerceAtLeast(0))

        val widthDp = (bounds.width / safeDensity).coerceIn(minWidthDp, maxWidthDp)
        val heightDp = (bounds.height / safeDensity).coerceIn(minHeightDp, maxHeightDp)

        val availX = safeScreenW - 2 * safeMargin - bounds.width
        val availY = safeScreenH - 2 * safeMargin - bounds.height

        val xFrac = if (availX > 0) {
            ((bounds.x - safeMargin).toFloat() / availX.toFloat()).coerceIn(0f, 1f)
        } else {
            if (fallbackXFraction.isFinite()) fallbackXFraction.coerceIn(0f, 1f) else 0f
        }
        val yFrac = if (availY > 0) {
            ((bounds.y - safeMargin).toFloat() / availY.toFloat()).coerceIn(0f, 1f)
        } else {
            if (fallbackYFraction.isFinite()) fallbackYFraction.coerceIn(0f, 1f) else 0f
        }

        return PersistedOverlayGeometry(
            widthDp = widthDp,
            heightDp = heightDp,
            xFraction = xFrac,
            yFraction = yFrac
        )
    }

    /**
     * Clamps overlay bounds to remain fully visible within the display, e.g. after portrait <-> landscape rotation.
     */
    fun clampToScreen(
        bounds: OverlayBounds,
        screenWidth: Int,
        screenHeight: Int,
        minWidth: Int,
        minHeight: Int,
        margin: Int = 0
    ): OverlayBounds {
        val safeScreenW = screenWidth.coerceAtLeast(1)
        val safeScreenH = screenHeight.coerceAtLeast(1)
        val safeMargin = margin.coerceAtLeast(0).coerceAtMost(((minOf(safeScreenW, safeScreenH) - 1) / 2).coerceAtLeast(0))
        val maxAllowedW = (safeScreenW - 2 * safeMargin).coerceAtLeast(1)
        val maxAllowedH = (safeScreenH - 2 * safeMargin).coerceAtLeast(1)
        val effectiveMinW = minWidth.coerceIn(1, maxAllowedW)
        val effectiveMinH = minHeight.coerceIn(1, maxAllowedH)

        val clampedW = bounds.width.coerceIn(effectiveMinW, maxAllowedW)
        val clampedH = bounds.height.coerceIn(effectiveMinH, maxAllowedH)
        val maxX = (safeScreenW - safeMargin - clampedW).coerceAtLeast(safeMargin)
        val maxY = (safeScreenH - safeMargin - clampedH).coerceAtLeast(safeMargin)
        val clampedX = bounds.x.coerceIn(safeMargin, maxX)
        val clampedY = bounds.y.coerceIn(safeMargin, maxY)

        return OverlayBounds(x = clampedX, y = clampedY, width = clampedW, height = clampedH)
    }

    /**
     * Clamps a dragged window's top-left (x, y) within screen bounds while preserving its size.
     */
    fun clampPosition(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        screenWidth: Int,
        screenHeight: Int,
        margin: Int = 0
    ): Pair<Int, Int> {
        val safeScreenW = screenWidth.coerceAtLeast(1)
        val safeScreenH = screenHeight.coerceAtLeast(1)
        val safeMargin = margin.coerceAtLeast(0).coerceAtMost(((minOf(safeScreenW, safeScreenH) - 1) / 2).coerceAtLeast(0))
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val maxX = (safeScreenW - safeMargin - safeW).coerceAtLeast(safeMargin)
        val maxY = (safeScreenH - safeMargin - safeH).coerceAtLeast(safeMargin)
        return x.coerceIn(safeMargin, maxX) to y.coerceIn(safeMargin, maxY)
    }

    /**
     * Computes a safe initial anchor position for Window B (the floating unlock padlock pill)
     * near the top-right corner of Window A without overlapping off-screen edges.
     */
    fun computeUnlockPillPosition(
        overlayBounds: OverlayBounds,
        pillWidth: Int,
        pillHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        margin: Int = 0,
        gap: Int = 6
    ): Pair<Int, Int> {
        val safeGap = gap.coerceAtLeast(0)
        val aboveY = overlayBounds.y - pillHeight - safeGap
        val preferredY = if (aboveY >= margin) {
            aboveY
        } else {
            overlayBounds.y + safeGap
        }
        val preferredX = if (aboveY >= margin) {
            overlayBounds.x + overlayBounds.width - pillWidth
        } else {
            overlayBounds.x + overlayBounds.width - pillWidth - safeGap
        }
        return clampPosition(
            x = preferredX,
            y = preferredY,
            width = pillWidth,
            height = pillHeight,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            margin = margin
        )
    }
}
