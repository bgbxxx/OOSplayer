package com.bgbxxx.originplayer.overlay

import android.graphics.RectF
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.PlayerCardStyle
import kotlin.math.max
import kotlin.math.roundToInt

data class OverlayLayoutSpec(
    val cardRect: RectF,
    val widthDp: Int,
    val heightDp: Int,
    val scaleFactor: Float,
    val isLandscape: Boolean,
    val edgeSide: EdgeSide = EdgeSide.RIGHT,
    val cardStyle: PlayerCardStyle = PlayerCardStyle.COMPACT
)

object PlayerOverlayGeometry {

    fun basePortraitSizeDp(style: PlayerCardStyle): Pair<Float, Float> = when (style) {
        PlayerCardStyle.COMPACT -> 304f to 212f
        PlayerCardStyle.ORIGIN_CARD -> 312f to 468f
        PlayerCardStyle.MD3E_CARD -> 308f to 442f
        PlayerCardStyle.ARTWORK_GLASS -> 304f to 220f
        PlayerCardStyle.VINYL -> 316f to 200f
        PlayerCardStyle.MINI_PILL -> 332f to 92f
    }

    fun baseLandscapeSizeDp(style: PlayerCardStyle): Pair<Float, Float> = when (style) {
        PlayerCardStyle.COMPACT -> 276f to 236f
        PlayerCardStyle.ORIGIN_CARD -> 476f to 256f
        PlayerCardStyle.MD3E_CARD -> 468f to 256f
        PlayerCardStyle.ARTWORK_GLASS -> 276f to 236f
        PlayerCardStyle.VINYL -> 288f to 244f
        PlayerCardStyle.MINI_PILL -> 300f to 96f
    }

    fun compute(
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
        topInsetPx: Int,
        bottomInsetPx: Int,
        scaleFactor: Float,
        isLandscape: Boolean,
        edgeSide: EdgeSide = EdgeSide.RIGHT,
        cardStyle: PlayerCardStyle = PlayerCardStyle.COMPACT,
        verticalPositionPct: Int = -1,
        leftInsetPx: Int = 0,
        rightInsetPx: Int = 0
    ): OverlayLayoutSpec {
        val safeDensity = density.coerceAtLeast(1f)
        val screenW = screenWidthPx.coerceAtLeast(1).toFloat()
        val screenH = screenHeightPx.coerceAtLeast(1).toFloat()
        val scale = scaleFactor.coerceIn(0.75f, 1.25f)

        val minTopPx = max(topInsetPx + 12f * safeDensity, 20f * safeDensity)
        val bottomMarginPx = max(bottomInsetPx + 14f * safeDensity, 20f * safeDensity)
        val edgePadDp = if (isLandscape) 14f else 12f
        val safeLeftPx = max(leftInsetPx + 8f * safeDensity, edgePadDp * safeDensity)
        val safeRightPx = (screenW - max(rightInsetPx + 8f * safeDensity, edgePadDp * safeDensity))
            .coerceAtLeast(safeLeftPx + 160f * safeDensity)

        val safeWidthDp = ((safeRightPx - safeLeftPx) / safeDensity).coerceAtLeast(180f)
        val safeVertAvailDp = ((screenH - minTopPx - bottomMarginPx) / safeDensity).coerceAtLeast(150f)

        val widthDp: Float
        val heightDp: Float
        val leftPx: Float
        val rightPx: Float

        if (cardStyle.isFullscreenBackdrop) {
            if (isLandscape) {
                val (bw, bh) = baseLandscapeSizeDp(cardStyle)
                widthDp = (bw * scale).coerceIn(minOf(330f, safeWidthDp), safeWidthDp)
                heightDp = (bh * scale).coerceIn(minOf(196f, safeVertAvailDp), safeVertAvailDp)
            } else {
                val (bw, bh) = basePortraitSizeDp(cardStyle)
                widthDp = (bw * scale).coerceIn(minOf(244f, safeWidthDp), safeWidthDp)
                heightDp = (bh * scale).coerceIn(minOf(330f, safeVertAvailDp), safeVertAvailDp)
            }
            val wPx = widthDp * safeDensity
            leftPx = (safeLeftPx + ((safeRightPx - safeLeftPx) - wPx) / 2f).coerceAtLeast(safeLeftPx)
            rightPx = (leftPx + wPx).coerceAtMost(safeRightPx)
        } else if (isLandscape) {
            val (bw, bh) = baseLandscapeSizeDp(cardStyle)
            val minH = if (cardStyle == PlayerCardStyle.MINI_PILL) 76f else 166f
            widthDp = (bw * scale).coerceIn(minOf(210f, safeWidthDp), max(210f, safeWidthDp * 0.50f).coerceAtMost(safeWidthDp))
            heightDp = (bh * scale).coerceIn(minOf(minH, safeVertAvailDp), safeVertAvailDp)

            val wPx = widthDp * safeDensity
            if (edgeSide == EdgeSide.LEFT) {
                leftPx = safeLeftPx
                rightPx = (leftPx + wPx).coerceAtMost(safeRightPx)
            } else {
                rightPx = safeRightPx
                leftPx = (rightPx - wPx).coerceAtLeast(safeLeftPx)
            }
        } else {
            val (bw, bh) = basePortraitSizeDp(cardStyle)
            val minH = if (cardStyle == PlayerCardStyle.MINI_PILL) 74f else 160f
            widthDp = (bw * scale).coerceIn(minOf(228f, safeWidthDp), safeWidthDp)
            val maxPortraitHDp = minOf(safeVertAvailDp, (screenH / safeDensity) * 0.62f).coerceAtLeast(minH)
            heightDp = (bh * scale).coerceIn(minOf(minH, maxPortraitHDp), maxPortraitHDp)

            val wPx = widthDp * safeDensity
            if (edgeSide == EdgeSide.LEFT) {
                leftPx = safeLeftPx
                rightPx = (leftPx + wPx).coerceAtMost(safeRightPx)
            } else {
                rightPx = safeRightPx
                leftPx = (rightPx - wPx).coerceAtLeast(safeLeftPx)
            }
        }

        val hPx = heightDp * safeDensity
        val maxTopPx = (screenH - bottomMarginPx - hPx).coerceAtLeast(minTopPx)

        val effectivePos = when {
            verticalPositionPct in 0..100 -> verticalPositionPct / 100f
            cardStyle == PlayerCardStyle.ORIGIN_CARD && !isLandscape -> 0.42f
            cardStyle.isFullscreenBackdrop || isLandscape -> 0.5f
            else -> 0.0f
        }

        val topPx = (maxTopPx - (maxTopPx - minTopPx) * effectivePos).coerceIn(minTopPx, maxTopPx)
        val bottomPx = (topPx + hPx).coerceAtMost(screenH - bottomMarginPx)

        return OverlayLayoutSpec(
            cardRect = RectF(leftPx, topPx, rightPx, bottomPx),
            widthDp = widthDp.roundToInt(),
            heightDp = heightDp.roundToInt(),
            scaleFactor = scale,
            isLandscape = isLandscape,
            edgeSide = edgeSide,
            cardStyle = cardStyle
        )
    }
}
