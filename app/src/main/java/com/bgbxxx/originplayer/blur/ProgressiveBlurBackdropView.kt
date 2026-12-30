package com.bgbxxx.originplayer.blur

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

class ProgressiveBlurBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val veilPaint = Paint()

    // Strictly without ANTI_ALIAS_FLAG to avoid edge blending artifacts on DST_IN masks
    private val maskPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    // Reusable unit shaders + matrices => zero heap allocations during 120Hz spring animations
    private val leftUnitShader = LinearGradient(
        0f, 0f, 1f, 0f, SMOOTHSTEP_COLORS_IN, SMOOTHSTEP_STOPS, Shader.TileMode.CLAMP
    )
    private val rightUnitShader = LinearGradient(
        0f, 0f, 1f, 0f, SMOOTHSTEP_COLORS_OUT, SMOOTHSTEP_STOPS, Shader.TileMode.CLAMP
    )
    private val topUnitShader = LinearGradient(
        0f, 0f, 0f, 1f, SMOOTHSTEP_COLORS_IN, SMOOTHSTEP_STOPS, Shader.TileMode.CLAMP
    )
    private val bottomUnitShader = LinearGradient(
        0f, 0f, 0f, 1f, SMOOTHSTEP_COLORS_OUT, SMOOTHSTEP_STOPS, Shader.TileMode.CLAMP
    )

    private val leftMatrix = Matrix()
    private val rightMatrix = Matrix()
    private val topMatrix = Matrix()
    private val bottomMatrix = Matrix()

    private var hasLeftMask = false
    private var hasRightMask = false
    private var hasTopMask = false
    private var hasBottomMask = false

    private var blurredBg: Bitmap? = null
    private val fullScreenRect = RectF()
    private val zoneRect = RectF()
    private val maskDrawRect = RectF()

    private var colLeft = 0f
    private var colTop = 0f
    private var colRight = 0f
    private var colBottom = 0f

    private var openLeft = true
    private var openTop = true
    private var openRight = false
    private var openBottom = false
    private var isFullWidth = false

    private val featherSidePx = dp(62f)
    private val featherTopFullPx = dp(78f)
    private val featherTopColPx = dp(54f)
    private val featherBottomPx = dp(54f)

    init {
        setWillNotDraw(false)
        setThemeVeilColor(Color.parseColor("#181316"), alpha = 96)
    }

    fun setBlurredBackground(bitmap: Bitmap?) {
        blurredBg = bitmap
        invalidate()
    }

    fun setThemeVeilColor(colorArgb: Int, alpha: Int = 96) {
        veilPaint.color = ColorUtils.setAlphaComponent(colorArgb, alpha.coerceIn(0, 255))
        invalidate()
    }

    fun updateContentZone(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        openLeft: Boolean = true,
        openTop: Boolean = true,
        openRight: Boolean = false,
        openBottom: Boolean = false,
        isFullWidth: Boolean = false
    ) {
        this.colLeft = left
        this.colTop = top
        this.colRight = right
        this.colBottom = bottom
        this.openLeft = openLeft
        this.openTop = openTop
        this.openRight = openRight
        this.openBottom = openBottom
        this.isFullWidth = isFullWidth

        rebuildZoneAndShaders()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fullScreenRect.set(0f, 0f, w.toFloat(), h.toFloat())
        rebuildZoneAndShaders()
    }

    private fun rebuildZoneAndShaders() {
        if (width == 0 || height == 0 || colRight <= colLeft || colBottom <= colTop) {
            zoneRect.setEmpty()
            hasLeftMask = false
            hasRightMask = false
            hasTopMask = false
            hasBottomMask = false
            return
        }

        val wF = width.toFloat()
        val hF = height.toFloat()
        val featherTop = if (isFullWidth) featherTopFullPx else featherTopColPx

        val zLeft = if (openLeft) floor(colLeft - featherSidePx).coerceAtLeast(0f) else floor(colLeft).coerceAtLeast(0f)
        val zTop = if (openTop) floor(colTop - featherTop).coerceAtLeast(0f) else floor(colTop).coerceAtLeast(0f)
        val zRight = if (openRight) ceil(colRight + featherSidePx).coerceAtMost(wF) else ceil(colRight).coerceAtMost(wF)
        val zBottom = if (openBottom) ceil(colBottom + featherBottomPx).coerceAtMost(hF) else ceil(colBottom).coerceAtMost(hF)

        if (zRight <= zLeft || zBottom <= zTop) {
            zoneRect.setEmpty()
            hasLeftMask = false
            hasRightMask = false
            hasTopMask = false
            hasBottomMask = false
            return
        }

        zoneRect.set(zLeft, zTop, zRight, zBottom)
        // 1px overlap outside zoneRect to eliminate 1px seam on saveLayer borders
        maskDrawRect.set(zLeft - 1f, zTop - 1f, zRight + 1f, zBottom + 1f)

        // Start gradients 2px inside open borders using pre-allocated matrices
        val leftSpan = colLeft - (zLeft + 2f)
        hasLeftMask = openLeft && leftSpan > 1f
        if (hasLeftMask) {
            leftMatrix.setScale(leftSpan, 1f)
            leftMatrix.postTranslate(zLeft + 2f, 0f)
            leftUnitShader.setLocalMatrix(leftMatrix)
        }

        val rightSpan = (zRight - 2f) - colRight
        hasRightMask = openRight && rightSpan > 1f
        if (hasRightMask) {
            rightMatrix.setScale(rightSpan, 1f)
            rightMatrix.postTranslate(colRight, 0f)
            rightUnitShader.setLocalMatrix(rightMatrix)
        }

        val topSpan = colTop - (zTop + 2f)
        hasTopMask = openTop && topSpan > 1f
        if (hasTopMask) {
            topMatrix.setScale(1f, topSpan)
            topMatrix.postTranslate(0f, zTop + 2f)
            topUnitShader.setLocalMatrix(topMatrix)
        }

        val bottomSpan = (zBottom - 2f) - colBottom
        hasBottomMask = openBottom && bottomSpan > 1f
        if (hasBottomMask) {
            bottomMatrix.setScale(1f, bottomSpan)
            bottomMatrix.postTranslate(0f, colBottom)
            bottomUnitShader.setLocalMatrix(bottomMatrix)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bg = blurredBg ?: return
        if (zoneRect.isEmpty) return

        val layer = canvas.saveLayer(zoneRect, null)

        // 1. Fullscreen blurred bitmap (0..w, 0..h)
        canvas.drawBitmap(bg, null, fullScreenRect, bitmapPaint)
        // 2. Semi-transparent theme veil over zoneRect
        canvas.drawRect(zoneRect, veilPaint)

        // 3. Horizontal DST_IN masks
        if (hasLeftMask) {
            maskPaint.shader = leftUnitShader
            canvas.drawRect(maskDrawRect, maskPaint)
        }
        if (hasRightMask) {
            maskPaint.shader = rightUnitShader
            canvas.drawRect(maskDrawRect, maskPaint)
        }

        // 4. Vertical DST_IN masks over same saveLayer (multiplies alphas for soft corners)
        if (hasTopMask) {
            maskPaint.shader = topUnitShader
            canvas.drawRect(maskDrawRect, maskPaint)
        }
        if (hasBottomMask) {
            maskPaint.shader = bottomUnitShader
            canvas.drawRect(maskDrawRect, maskPaint)
        }

        maskPaint.shader = null
        canvas.restoreToCount(layer)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        private val SMOOTHSTEP_STOPS = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)

        private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)

        private val SMOOTHSTEP_COLORS_IN = IntArray(SMOOTHSTEP_STOPS.size) { i ->
            val a = (smoothstep(SMOOTHSTEP_STOPS[i]) * 255f).roundToInt().coerceIn(0, 255)
            a shl 24
        }

        private val SMOOTHSTEP_COLORS_OUT = IntArray(SMOOTHSTEP_STOPS.size) { i ->
            val a = (smoothstep(1f - SMOOTHSTEP_STOPS[i]) * 255f).roundToInt().coerceIn(0, 255)
            a shl 24
        }
    }
}
