package com.bgbxxx.originplayer.overlay

import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

data class OverlayLayoutSpec(
    val cardRect: RectF,
    val blurZoneRect: RectF,
    val widthDp: Int,
    val heightDp: Int,
    val scaleFactor: Float,
    val isLandscape: Boolean,
    val openLeft: Boolean,
    val openTop: Boolean,
    val openRight: Boolean,
    val openBottom: Boolean,
    val isFullWidth: Boolean
)

object PlayerOverlayGeometry {

    const val PORTRAIT_BASE_WIDTH_DP = 304f
    const val PORTRAIT_BASE_HEIGHT_DP = 212f

    const val LANDSCAPE_BASE_WIDTH_DP = 276f
    const val LANDSCAPE_BASE_HEIGHT_DP = 236f

    private const val FEATHER_SIDE_DP = 62f
    private const val FEATHER_TOP_FULL_DP = 78f
    private const val FEATHER_TOP_COL_DP = 54f
    private const val FEATHER_BOTTOM_DP = 54f

    fun compute(
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
        bottomInsetPx: Int,
        scaleFactor: Float,
        isLandscape: Boolean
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
        val openBottom: Boolean

        if (isLandscape) {
            val bottomInsetDp = bottomInsetPx / safeDensity
            widthDp = (LANDSCAPE_BASE_WIDTH_DP * scale).coerceIn(210f, screenWDp * 0.44f)
            heightDp = (LANDSCAPE_BASE_HEIGHT_DP * scale)
                .coerceIn(170f, (screenHDp - bottomInsetDp - 28f).coerceAtLeast(170f))

            val wPx = widthDp * safeDensity
            val hPx = heightDp * safeDensity
            rightPx = screenW - 14f * safeDensity
            leftPx = (rightPx - wPx).coerceAtLeast(12f * safeDensity)
            topPx = ((screenH - hPx) / 2f).coerceAtLeast(16f * safeDensity)
            bottomPx = (topPx + hPx).coerceAtMost(screenH - 12f * safeDensity)
            openBottom = true
        } else {
            widthDp = (PORTRAIT_BASE_WIDTH_DP * scale).coerceIn(228f, screenWDp - 24f)
            heightDp = (PORTRAIT_BASE_HEIGHT_DP * scale).coerceIn(164f, screenHDp * 0.62f)

            val wPx = widthDp * safeDensity
            val hPx = heightDp * safeDensity
            rightPx = screenW - 12f * safeDensity
            leftPx = (rightPx - wPx).coerceAtLeast(12f * safeDensity)
            val bottomMargin = max(24f * safeDensity, bottomInsetPx + 14f * safeDensity)
            bottomPx = (screenH - bottomMargin).coerceAtMost(screenH - 12f * safeDensity)
            topPx = (bottomPx - hPx).coerceAtLeast(24f * safeDensity)
            openBottom = (screenH - bottomPx) > 12f * safeDensity
        }

        val isFullWidth = !isLandscape && (widthDp >= screenWDp - 40f)
        val openLeft = true
        val openTop = true
        val openRight = false

        val featherSidePx = FEATHER_SIDE_DP * safeDensity
        val featherTopPx = (if (isFullWidth) FEATHER_TOP_FULL_DP else FEATHER_TOP_COL_DP) * safeDensity
        val featherBottomPx = FEATHER_BOTTOM_DP * safeDensity

        val zLeft = if (openLeft) floor(leftPx - featherSidePx).coerceAtLeast(0f) else floor(leftPx)
        val zTop = if (openTop) floor(topPx - featherTopPx).coerceAtLeast(0f) else floor(topPx)
        val zRight = if (openRight) ceil(rightPx + featherSidePx).coerceAtMost(screenW) else ceil(rightPx)
        val zBottom = if (openBottom) ceil(bottomPx + featherBottomPx).coerceAtMost(screenH) else ceil(bottomPx)

        return OverlayLayoutSpec(
            cardRect = RectF(leftPx, topPx, rightPx, bottomPx),
            blurZoneRect = RectF(zLeft, zTop, zRight, zBottom),
            widthDp = widthDp.roundToInt(),
            heightDp = heightDp.roundToInt(),
            scaleFactor = scale,
            isLandscape = isLandscape,
            openLeft = openLeft,
            openTop = openTop,
            openRight = openRight,
            openBottom = openBottom,
            isFullWidth = isFullWidth
        )
    }
}
