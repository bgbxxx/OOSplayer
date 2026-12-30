package com.bgbxxx.originplayer.blur

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.widget.FrameLayout
import kotlin.math.roundToInt

class SmoothFadeListContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    // Strictly without ANTI_ALIAS_FLAG
    private val maskPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val fadeHeightPx = dp(28f)
    private val rampDistancePx = dp(16f)

    private var topFrac = 0f
    private var botFrac = 0f

    fun updateScrollOffsets(scrolledFromTopPx: Float, remainingToBottomPx: Float) {
        val newTop = (scrolledFromTopPx / rampDistancePx).coerceIn(0f, 1f)
        val newBot = (remainingToBottomPx / rampDistancePx).coerceIn(0f, 1f)
        if (newTop != topFrac || newBot != botFrac) {
            topFrac = newTop
            botFrac = newBot
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (topFrac <= 0.001f && botFrac <= 0.001f) {
            super.dispatchDraw(canvas)
            return
        }

        val w = width.toFloat()
        val h = height.toFloat()
        val layer = canvas.saveLayer(0f, 0f, w, h, null)

        super.dispatchDraw(canvas)

        if (topFrac > 0.001f) {
            maskPaint.shader = LinearGradient(
                0f, 2f, 0f, fadeHeightPx,
                buildFadeColors(topFrac, fadeOutToEdge = false),
                STOPS, Shader.TileMode.CLAMP
            )
            canvas.drawRect(-1f, -1f, w + 1f, fadeHeightPx + 1f, maskPaint)
        }

        if (botFrac > 0.001f) {
            maskPaint.shader = LinearGradient(
                0f, h - fadeHeightPx, 0f, h - 2f,
                buildFadeColors(botFrac, fadeOutToEdge = true),
                STOPS, Shader.TileMode.CLAMP
            )
            canvas.drawRect(-1f, h - fadeHeightPx - 1f, w + 1f, h + 1f, maskPaint)
        }

        maskPaint.shader = null
        canvas.restoreToCount(layer)
    }

    private fun buildFadeColors(strength: Float, fadeOutToEdge: Boolean): IntArray {
        return IntArray(STOPS.size) { i ->
            val t = if (fadeOutToEdge) 1f - STOPS[i] else STOPS[i]
            val s = t * t * (3f - 2f * t)
            val alpha = ((1f - strength) + strength * s).coerceIn(0f, 1f)
            ((alpha * 255f).roundToInt() shl 24)
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        private val STOPS = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
    }
}
