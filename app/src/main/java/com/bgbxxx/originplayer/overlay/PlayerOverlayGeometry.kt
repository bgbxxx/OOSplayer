package com.bgbxxx.originplayer.overlay

import android.graphics.RectF
import com.bgbxxx.originplayer.data.EdgeSide
import kotlin.math.max
import kotlin.math.roundToInt

data class OverlayLayoutSpec(
    val cardRect: RectF,
    val widthDp: Int,
    val heightDp: Int,
    val scaleFactor: Float,
    val isLandscape: Boolean,
    val edgeSide: EdgeSide = EdgeSide.RIGHT
)

object PlayerOverlayGeometry {

    const val PORTRAIT_BASE_WIDTH_DP = 304f
    const val PORTRAIT_BASE_HEIGHT_DP = 212f

    const val LANDSCAPE_BASE_WIDTH_DP = 276f
    const val LANDSCAPE_BASE_HEIGHT_DP = 236f

    fun compute(
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
        bottomInsetPx: Int,
        scaleFactor: Float,
        isLandscape: Boolean,
        edgeSide: EdgeSide = EdgeSide.RIGHT
    ): OverlayLayoutSpec {
        val safeDensity = density.coerceAtLeast(1f)
        val screenW = screenWidthPx.coerceAtLeast(1).toFloat()
        val screenH = screenHeightPx.coerceAtLeast(1).toFloat()
        val screenWDp = screenW / safeDensity
        val screenHDp = screenH / safeDensity
        val scale = scaleFactor.coerceIn(0.75f, 1.25f)

        val widthDp: Float
        val heightDp: Float
        val rightPx: Float
        val bottomPx: Float
        val topPx: Float
        val leftPx: Float

        if (isLandscape) {
            val bottomInsetDp = bottomInsetPx / safeDensity
            widthDp = (LANDSCAPE_BASE_WIDTH_DP * scale).coerceIn(210f, screenWDp * 0.44f)
            heightDp = (LANDSCAPE_BASE_HEIGHT_DP * scale)
                .coerceIn(170f, (screenHDp - bottomInsetDp - 28f).coerceAtLeast(170f))

            val wPx = widthDp * safeDensity
            val hPx = heightDp * safeDensity
            if (edgeSide == EdgeSide.LEFT) {
                leftPx = 14f * safeDensity
                rightPx = (leftPx + wPx).coerceAtMost(screenW - 12f * safeDensity)
            } else {
                rightPx = screenW - 14f * safeDensity
                leftPx = (rightPx - wPx).coerceAtLeast(12f * safeDensity)
            }
            topPx = ((screenH - hPx) / 2f).coerceAtLeast(16f * safeDensity)
            bottomPx = (topPx + hPx).coerceAtMost(screenH - 12f * safeDensity)
        } else {
            widthDp = (PORTRAIT_BASE_WIDTH_DP * scale).coerceIn(228f, screenWDp - 24f)
            heightDp = (PORTRAIT_BASE_HEIGHT_DP * scale).coerceIn(164f, screenHDp * 0.62f)

            val wPx = widthDp * safeDensity
            val hPx = heightDp * safeDensity
            if (edgeSide == EdgeSide.LEFT) {
                leftPx = 12f * safeDensity
                rightPx = (leftPx + wPx).coerceAtMost(screenW - 12f * safeDensity)
            } else {
                rightPx = screenW - 12f * safeDensity
                leftPx = (rightPx - wPx).coerceAtLeast(12f * safeDensity)
            }
            val bottomMargin = max(24f * safeDensity, bottomInsetPx + 14f * safeDensity)
            bottomPx = (screenH - bottomMargin).coerceAtMost(screenH - 12f * safeDensity)
            topPx = (bottomPx - hPx).coerceAtLeast(24f * safeDensity)
        }

        return OverlayLayoutSpec(
            cardRect = RectF(leftPx, topPx, rightPx, bottomPx),
            widthDp = widthDp.roundToInt(),
            heightDp = heightDp.roundToInt(),
            scaleFactor = scale,
            isLandscape = isLandscape,
            edgeSide = edgeSide
        )
    }
}
