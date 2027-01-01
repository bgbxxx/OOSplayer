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

    const val PORTRAIT_BASE_WIDTH_DP = 304f
    const val PORTRAIT_BASE_HEIGHT_DP = 212f

    fun basePortraitSizeDp(style: PlayerCardStyle): Pair<Float, Float> = when (style) {
        PlayerCardStyle.COMPACT -> 304f to 212f
        PlayerCardStyle.ORIGIN_CARD -> 308f to 442f
        PlayerCardStyle.ARTWORK_GLASS -> 304f to 220f
        PlayerCardStyle.VINYL -> 316f to 200f
        PlayerCardStyle.MINI_PILL -> 332f to 92f
    }

    fun baseLandscapeSizeDp(style: PlayerCardStyle): Pair<Float, Float> = when (style) {
        PlayerCardStyle.COMPACT -> 276f to 236f
        PlayerCardStyle.ORIGIN_CARD -> 468f to 256f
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
        verticalPositionPct: Int = -1
    ): OverlayLayoutSpec {
        val safeDensity = density.coerceAtLeast(1f)
        val screenW = screenWidthPx.coerceAtLeast(1).toFloat()
        val screenH = screenHeightPx.coerceAtLeast(1).toFloat()
        val screenWDp = screenW / safeDensity
        val screenHDp = screenH / safeDensity
        val scale = scaleFactor.coerceIn(0.75f, 1.25f)
        val topInsetDp = topInsetPx / safeDensity
        val bottomInsetDp = bottomInsetPx / safeDensity
        val safeVertAvailDp = (screenHDp - topInsetDp - bottomInsetDp - 36f).coerceAtLeast(160f)

        val widthDp: Float
        val heightDp: Float
        val leftPx: Float
        val rightPx: Float

        if (cardStyle == PlayerCardStyle.ORIGIN_CARD) {
            if (isLandscape) {
                val (bw, bh) = baseLandscapeSizeDp(cardStyle)
                widthDp = (bw * scale).coerceIn(330f, (screenWDp - 36f).coerceAtLeast(330f))
                heightDp = (bh * scale).coerceIn(196f, safeVertAvailDp.coerceAtLeast(196f))
            } else {
                val (bw, bh) = basePortraitSizeDp(cardStyle)
                widthDp = (bw * scale).coerceIn(244f, (screenWDp - 28f).coerceAtLeast(244f))
                heightDp = (bh * scale).coerceIn(330f, safeVertAvailDp.coerceAtLeast(330f))
            }
            val wPx = widthDp * safeDensity
            leftPx = ((screenW - wPx) / 2f).coerceAtLeast(12f * safeDensity)
            rightPx = (leftPx + wPx).coerceAtMost(screenW - 12f * safeDensity)
        } else if (isLandscape) {
            val (bw, bh) = baseLandscapeSizeDp(cardStyle)
            val minH = if (cardStyle == PlayerCardStyle.MINI_PILL) 76f else 170f
            widthDp = (bw * scale).coerceIn(210f, (screenWDp * 0.48f).coerceAtLeast(210f))
            heightDp = (bh * scale).coerceIn(minH, safeVertAvailDp.coerceAtLeast(minH))

            val wPx = widthDp * safeDensity
            if (edgeSide == EdgeSide.LEFT) {
                leftPx = 14f * safeDensity
                rightPx = (leftPx + wPx).coerceAtMost(screenW - 12f * safeDensity)
            } else {
                rightPx = screenW - 14f * safeDensity
                leftPx = (rightPx - wPx).coerceAtLeast(12f * safeDensity)
            }
        } else {
            val (bw, bh) = basePortraitSizeDp(cardStyle)
            val minH = if (cardStyle == PlayerCardStyle.MINI_PILL) 74f else 160f
            widthDp = (bw * scale).coerceIn(228f, (screenWDp - 20f).coerceAtLeast(228f))
            heightDp = (bh * scale).coerceIn(minH, (screenHDp * 0.62f).coerceAtLeast(minH))

            val wPx = widthDp * safeDensity
            if (edgeSide == EdgeSide.LEFT) {
                leftPx = 12f * safeDensity
                rightPx = (leftPx + wPx).coerceAtMost(screenW - 12f * safeDensity)
            } else {
                rightPx = screenW - 12f * safeDensity
                leftPx = (rightPx - wPx).coerceAtLeast(12f * safeDensity)
            }
        }

        val hPx = heightDp * safeDensity
        val minTopPx = max(topInsetPx + 12f * safeDensity, 28f * safeDensity)
        val bottomMarginPx = max(24f * safeDensity, bottomInsetPx + 14f * safeDensity)
        val maxTopPx = (screenH - bottomMarginPx - hPx).coerceAtLeast(minTopPx)

        val effectivePos = if (verticalPositionPct in 0..100) {
            verticalPositionPct / 100f
        } else if (cardStyle == PlayerCardStyle.ORIGIN_CARD || isLandscape) {
            0.5f
        } else {
            0.0f
        }

        val topPx = (maxTopPx - (maxTopPx - minTopPx) * effectivePos).coerceIn(minTopPx, maxTopPx)
        val bottomPx = (topPx + hPx).coerceAtMost(screenH - 8f * safeDensity)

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
