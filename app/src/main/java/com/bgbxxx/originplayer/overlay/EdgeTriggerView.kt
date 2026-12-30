package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.abs

class EdgeTriggerView(
    context: Context,
    private val onSwipeLeft: () -> Unit
) : View(context) {

    private val exclusionRect = Rect()
    private val zonePath = Path()
    private val drawRect = RectF()
    private val pillRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val cornerRadii = FloatArray(8)
    private val swipeThresholdPx = dp(24f)
    private val maxExclusionHeightPx = dp(200f).toInt()

    private var accentArgb: Int = 0xFFF9B4C7.toInt()
    private var previewHighlighted: Boolean = false
    private var subtleIndicator: Boolean = false

    private var downRawX = 0f
    private var downRawY = 0f
    private var swipeTriggered = false

    init {
        isClickable = true
        isFocusable = false
        val r = dp(14f)
        // Round top-left and bottom-left corners, flush on right screen edge
        cornerRadii[0] = r; cornerRadii[1] = r
        cornerRadii[2] = 0f; cornerRadii[3] = 0f
        cornerRadii[4] = 0f; cornerRadii[5] = 0f
        cornerRadii[6] = r; cornerRadii[7] = r
        updatePaints()
    }

    fun updateStyle(
        accentColorArgb: Int,
        highlightPreview: Boolean,
        showSubtleIndicator: Boolean
    ) {
        val changed = accentArgb != accentColorArgb ||
            previewHighlighted != highlightPreview ||
            subtleIndicator != showSubtleIndicator
        accentArgb = accentColorArgb
        previewHighlighted = highlightPreview
        subtleIndicator = showSubtleIndicator
        if (changed) {
            updatePaints()
            invalidate()
        }
    }

    private fun updatePaints() {
        fillPaint.color = ColorUtils.setAlphaComponent(accentArgb, 84)
        strokePaint.color = ColorUtils.setAlphaComponent(accentArgb, 235)
        indicatorPaint.color = ColorUtils.setAlphaComponent(accentArgb, 130)
        chevronPaint.color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 230)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { applySystemGestureExclusion() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPaths(w, h)
        applySystemGestureExclusion()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applySystemGestureExclusion()
    }

    /**
     * Blocks the Android system Back gesture inside this edge trigger strip.
     * Android enforces a 200dp vertical cap per screen edge.
     */
    private fun applySystemGestureExclusion() {
        if (width <= 0 || height <= 0) return
        val clampedH = height.coerceAtMost(maxExclusionHeightPx.coerceAtLeast(1))
        val topOffset = ((height - clampedH) / 2).coerceAtLeast(0)
        exclusionRect.set(0, topOffset, width, topOffset + clampedH)
        systemGestureExclusionRects = listOf(exclusionRect)
    }

    private fun rebuildPaths(w: Int, h: Int) {
        zonePath.reset()
        if (w <= 0 || h <= 0) return
        val inset = dp(1f)
        drawRect.set(inset, inset, w.toFloat(), h.toFloat() - inset)
        zonePath.addRoundRect(drawRect, cornerRadii, Path.Direction.CW)

        val pillW = dp(3.5f)
        val pillH = (h * 0.48f).coerceIn(dp(24f), dp(64f))
        val pillRight = w - dp(2f)
        val pillTop = (h - pillH) / 2f
        pillRect.set(pillRight - pillW, pillTop, pillRight, pillTop + pillH)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (zonePath.isEmpty) rebuildPaths(width, height)
        when {
            previewHighlighted -> {
                canvas.drawPath(zonePath, fillPaint)
                canvas.drawPath(zonePath, strokePaint)

                // Draw small inward chevron cue in the center of the blocked strip
                val cx = width * 0.54f
                val cy = height * 0.5f
                val arm = dp(4.5f).coerceAtMost(width * 0.28f)
                canvas.drawLine(cx + arm * 0.5f, cy - arm, cx - arm * 0.5f, cy, chevronPaint)
                canvas.drawLine(cx - arm * 0.5f, cy, cx + arm * 0.5f, cy + arm, chevronPaint)
            }
            subtleIndicator -> {
                val r = pillRect.width() / 2f
                canvas.drawRoundRect(pillRect, r, r, indicatorPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                swipeTriggered = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!swipeTriggered) {
                    val dx = downRawX - event.rawX
                    val dy = abs(event.rawY - downRawY)
                    if (dx >= swipeThresholdPx && dx > dy * 1.15f) {
                        swipeTriggered = true
                        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        onSwipeLeft()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipeTriggered = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
