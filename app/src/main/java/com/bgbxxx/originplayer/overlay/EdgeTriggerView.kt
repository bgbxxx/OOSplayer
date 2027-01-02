package com.bgbxxx.originplayer.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import com.bgbxxx.originplayer.data.EdgeSide
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class EdgeTriggerView(
    context: Context,
    private val onPassThroughGesture: ((startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) -> Unit)? = null,
    private val onSwipeInward: () -> Unit
) : View(context) {

    private val zonePath = Path()
    private val drawRect = RectF()
    private val wavePath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 56)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 210)
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 138)
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 235)
    }

    private val cornerRadii = FloatArray(8)
    private val cornerRadiusPx = dp(14f)
    private val swipeThresholdPx = dp(18f)
    private val tapSlopPx = dp(10f)
    // Stay strictly below Android's hard 200 dp per-edge exclusion cap so WMS never trims the top/bottom
    private val maxExclusionHeightPx = floor(dp(198f).toDouble()).toInt().coerceAtLeast(1)
    private val maxWaveAmpPx = dp(1.9f)
    private val waveLengthPx = dp(18f)
    private val waveStepPx = dp(2.5f).coerceAtLeast(2f)
    private val restingEdgeInsetPx = dp(3.6f)
    private val twoPiOverLambda = (PI * 2.0 / waveLengthPx).toFloat()

    private var pillTopPx = 0f
    private var pillBottomPx = 0f

    private var edgeSide: EdgeSide = EdgeSide.RIGHT
    private var previewHighlighted: Boolean = false
    private var subtleIndicator: Boolean = false
    private var indicatorAlpha: Float = 0.54f
    private var waveEnabled: Boolean = false
    private var isPlaying: Boolean = false
    private var screenInteractive: Boolean = true
    private var windowVisible: Boolean = true
    private var everAttachedToWindow: Boolean = false

    private var phaseRad: Float = 0f
    private var ampFactor: Float = 0f
    private var lastWaveTickMs: Long = 0L
    private var waveLoopActive: Boolean = false
    private var ampAnimator: ValueAnimator? = null

    private var downRawX = 0f
    private var downRawY = 0f
    private var downTimeMs = 0L
    private var maxMovePx = 0f
    private var swipeTriggered = false
    private var passThroughActive = false

    private val delayedExclusionSync = Runnable { applySystemGestureExclusion() }
    private val attachExclusionSync = Runnable { refreshSystemGestureExclusion() }

    // True ~30 FPS timer loop so LTPO panels aren't woken at 120Hz VSYNC by an infinite ValueAnimator
    private val waveTickRunnable = object : Runnable {
        override fun run() {
            if (!waveLoopActive || !shouldAnimateWave()) {
                waveLoopActive = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dtMs = (now - lastWaveTickMs).coerceIn(1L, 120L)
            lastWaveTickMs = now
            val twoPi = (PI * 2.0).toFloat()
            phaseRad = (phaseRad + twoPi * (dtMs / WAVE_PERIOD_MS)) % twoPi
            invalidate()
            postDelayed(this, WAVE_FRAME_INTERVAL_MS)
        }
    }

    init {
        isClickable = true
        isFocusable = false
        applyCornerRadiiForSide(EdgeSide.RIGHT)
    }

    private fun applyCornerRadiiForSide(side: EdgeSide) {
        val r = cornerRadiusPx
        if (side == EdgeSide.LEFT) {
            cornerRadii[0] = 0f; cornerRadii[1] = 0f
            cornerRadii[2] = r; cornerRadii[3] = r
            cornerRadii[4] = r; cornerRadii[5] = r
            cornerRadii[6] = 0f; cornerRadii[7] = 0f
        } else {
            cornerRadii[0] = r; cornerRadii[1] = r
            cornerRadii[2] = 0f; cornerRadii[3] = 0f
            cornerRadii[4] = 0f; cornerRadii[5] = 0f
            cornerRadii[6] = r; cornerRadii[7] = r
        }
    }

    fun updateStyle(
        highlightPreview: Boolean,
        showSubtleIndicator: Boolean,
        edgeSide: EdgeSide = EdgeSide.RIGHT,
        indicatorAlpha: Float = 0.54f,
        waveEnabled: Boolean = false,
        isPlaying: Boolean = false,
        screenInteractive: Boolean = true
    ) {
        val clampedAlpha = indicatorAlpha.coerceIn(0.15f, 1.0f)
        val sideChanged = this.edgeSide != edgeSide
        val alphaChanged = abs(this.indicatorAlpha - clampedAlpha) > 0.004f
        val visualChanged = sideChanged ||
            previewHighlighted != highlightPreview ||
            subtleIndicator != showSubtleIndicator ||
            alphaChanged
        val animChanged = this.waveEnabled != waveEnabled ||
            this.isPlaying != isPlaying ||
            this.screenInteractive != screenInteractive ||
            previewHighlighted != highlightPreview ||
            subtleIndicator != showSubtleIndicator

        this.edgeSide = edgeSide
        previewHighlighted = highlightPreview
        subtleIndicator = showSubtleIndicator
        this.indicatorAlpha = clampedAlpha
        this.waveEnabled = waveEnabled
        this.isPlaying = isPlaying
        this.screenInteractive = screenInteractive

        if (sideChanged) {
            applyCornerRadiiForSide(edgeSide)
            if (width > 0 && height > 0) {
                rebuildPaths(width, height)
            }
            refreshSystemGestureExclusion()
        }

        val alphaByte = (clampedAlpha * 255f).roundToInt().coerceIn(38, 255)
        indicatorPaint.color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), alphaByte)

        if (animChanged) {
            updateWaveAnimation()
        }
        if (visualChanged) {
            invalidate()
        }
    }

    fun setPassThroughActive(active: Boolean) {
        passThroughActive = active
        if (active) {
            swipeTriggered = false
        }
    }

    fun isDetachedAfterAttach(): Boolean = everAttachedToWindow && !isAttachedToWindow

    fun onScreenUnlocked() {
        if (!isAttachedToWindow) return
        refreshSystemGestureExclusion()
        updateWaveAnimation()
        invalidate()
    }

    fun refreshSystemGestureExclusion() {
        if (!isAttachedToWindow) return
        applySystemGestureExclusion()
        removeCallbacks(delayedExclusionSync)
        postDelayed(delayedExclusionSync, 120L)
    }

    private fun shouldAnimateWave(): Boolean =
        isAttachedToWindow &&
            windowVisible &&
            screenInteractive &&
            !previewHighlighted &&
            subtleIndicator &&
            waveEnabled &&
            isPlaying

    private fun stopWaveTicker() {
        waveLoopActive = false
        removeCallbacks(waveTickRunnable)
    }

    private fun updateWaveAnimation() {
        val active = shouldAnimateWave()
        if (!screenInteractive || !isAttachedToWindow || !windowVisible || !subtleIndicator || !waveEnabled || previewHighlighted) {
            ampAnimator?.cancel()
            ampAnimator = null
            stopWaveTicker()
            if (!active && ampFactor != 0f) {
                ampFactor = 0f
                invalidate()
            }
            return
        }

        val targetAmp = if (active) 1f else 0f
        if (abs(ampFactor - targetAmp) > 0.01f) {
            ampAnimator?.cancel()
            ampAnimator = ValueAnimator.ofFloat(ampFactor, targetAmp).apply {
                duration = 280L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    ampFactor = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            ampFactor = targetAmp
        }

        if (active) {
            if (!waveLoopActive) {
                waveLoopActive = true
                lastWaveTickMs = SystemClock.uptimeMillis()
                removeCallbacks(waveTickRunnable)
                postDelayed(waveTickRunnable, WAVE_FRAME_INTERVAL_MS)
            }
        } else {
            stopWaveTicker()
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        everAttachedToWindow = true
        removeCallbacks(attachExclusionSync)
        post(attachExclusionSync)
        updateWaveAnimation()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(attachExclusionSync)
        removeCallbacks(delayedExclusionSync)
        ampAnimator?.cancel()
        ampAnimator = null
        stopWaveTicker()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = (visibility == View.VISIBLE)
        if (windowVisible) {
            refreshSystemGestureExclusion()
            invalidate()
        }
        updateWaveAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPaths(w, h)
        refreshSystemGestureExclusion()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applySystemGestureExclusion()
    }

    private fun applySystemGestureExclusion() {
        if (!isAttachedToWindow || width <= 0 || height <= 0) return
        val clampedH = height.coerceAtMost(maxExclusionHeightPx)
        val topOffset = ((height - clampedH) / 2).coerceAtLeast(0)
        // Always pass a fresh Rect so ViewRootImpl never treats an in-place mutation as equal
        systemGestureExclusionRects = listOf(Rect(0, topOffset, width, topOffset + clampedH))
    }

    private fun rebuildPaths(w: Int, h: Int) {
        zonePath.reset()
        if (w <= 0 || h <= 0) return
        val inset = dp(1f)
        if (edgeSide == EdgeSide.LEFT) {
            drawRect.set(0f, inset, w.toFloat() - inset, h.toFloat() - inset)
        } else {
            drawRect.set(inset, inset, w.toFloat(), h.toFloat() - inset)
        }
        zonePath.addRoundRect(drawRect, cornerRadii, Path.Direction.CW)

        val pillH = (h * 0.48f).coerceIn(dp(24f), dp(64f))
        pillTopPx = (h - pillH) / 2f
        pillBottomPx = pillTopPx + pillH
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (zonePath.isEmpty) rebuildPaths(width, height)
        when {
            previewHighlighted -> {
                canvas.drawPath(zonePath, fillPaint)
                canvas.drawPath(zonePath, strokePaint)

                val cy = height * 0.5f
                val arm = dp(4.5f).coerceAtMost(width * 0.28f)
                if (edgeSide == EdgeSide.LEFT) {
                    val cx = width * 0.46f
                    canvas.drawLine(cx - arm * 0.5f, cy - arm, cx + arm * 0.5f, cy, chevronPaint)
                    canvas.drawLine(cx + arm * 0.5f, cy, cx - arm * 0.5f, cy + arm, chevronPaint)
                } else {
                    val cx = width * 0.54f
                    canvas.drawLine(cx + arm * 0.5f, cy - arm, cx - arm * 0.5f, cy, chevronPaint)
                    canvas.drawLine(cx - arm * 0.5f, cy, cx + arm * 0.5f, cy + arm, chevronPaint)
                }
            }
            subtleIndicator -> {
                drawSubtleIndicator(canvas)
            }
        }
    }

    private fun drawSubtleIndicator(canvas: Canvas) {
        val len = pillBottomPx - pillTopPx
        if (len <= 1f) return

        val halfStroke = indicatorPaint.strokeWidth / 2f
        val maxFitAmp = ((width - restingEdgeInsetPx - halfStroke - dp(1f)) / 2f)
            .coerceIn(0f, maxWaveAmpPx)
        val amp = maxFitAmp * ampFactor
        val centerX = if (edgeSide == EdgeSide.LEFT) {
            (restingEdgeInsetPx + amp)
                .coerceAtMost(width - halfStroke - amp - dp(0.8f))
        } else {
            (width - restingEdgeInsetPx - amp)
                .coerceAtLeast(halfStroke + amp + dp(0.8f))
        }

        if (amp < 0.12f) {
            canvas.drawLine(centerX, pillTopPx, centerX, pillBottomPx, indicatorPaint)
            return
        }

        wavePath.reset()
        var y = pillTopPx
        var first = true
        while (y < pillBottomPx) {
            val u = ((y - pillTopPx) / len).coerceIn(0f, 1f)
            val edge = (min(u, 1f - u) / 0.18f).coerceIn(0f, 1f)
            val env = edge * edge * (3f - 2f * edge)
            val x = centerX + sin((y - pillTopPx) * twoPiOverLambda - phaseRad) * amp * env
            if (first) {
                wavePath.moveTo(x, y)
                first = false
            } else {
                wavePath.lineTo(x, y)
            }
            y += waveStepPx
        }
        wavePath.lineTo(centerX, pillBottomPx)
        canvas.drawPath(wavePath, indicatorPaint)
    }

    private fun tryTriggerSwipe(event: MotionEvent) {
        if (swipeTriggered) return
        val dx = if (edgeSide == EdgeSide.LEFT) {
            event.rawX - downRawX
        } else {
            downRawX - event.rawX
        }
        val dy = abs(event.rawY - downRawY)
        if (dx >= swipeThresholdPx && dx > dy * 0.85f) {
            swipeTriggered = true
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onSwipeInward()
        }
    }

    private fun forwardNonSwipeGesture(event: MotionEvent) {
        val callback = onPassThroughGesture ?: return
        val upRawX = event.rawX
        val upRawY = event.rawY
        val elapsedMs = (event.eventTime - downTimeMs).coerceAtLeast(1L)

        if (maxMovePx <= tapSlopPx) {
            // Forward tap or long-press directly to the underlying app
            val tapDurationMs = if (elapsedMs >= 380L) elapsedMs.coerceAtMost(850L) else 25L
            callback(downRawX, downRawY, downRawX, downRawY, tapDurationMs)
        } else {
            val absDx = abs(upRawX - downRawX)
            val absDy = abs(upRawY - downRawY)
            if (absDy > tapSlopPx && absDy > absDx) {
                // Forward vertical scroll started inside the edge strip
                val scrollDurationMs = elapsedMs.coerceIn(45L, 260L)
                callback(downRawX, downRawY, upRawX, upRawY, scrollDurationMs)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (passThroughActive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downRawX = event.rawX
                downRawY = event.rawY
                downTimeMs = event.eventTime
                maxMovePx = 0f
                swipeTriggered = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val moveDist = max(abs(event.rawX - downRawX), abs(event.rawY - downRawY))
                if (moveDist > maxMovePx) maxMovePx = moveDist
                tryTriggerSwipe(event)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val moveDist = max(abs(event.rawX - downRawX), abs(event.rawY - downRawY))
                if (moveDist > maxMovePx) maxMovePx = moveDist
                tryTriggerSwipe(event)
                if (!swipeTriggered) {
                    forwardNonSwipeGesture(event)
                }
                swipeTriggered = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                swipeTriggered = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        private const val WAVE_PERIOD_MS = 1600f
        // ~30 fps timer keeps LTPO displays & UI thread idle between frames
        private const val WAVE_FRAME_INTERVAL_MS = 33L
    }
}
