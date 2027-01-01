package com.bgbxxx.originplayer.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pure View MD3E Wavy SeekBar:
 * - Animated sine wave on played segment while playing (continuous phase on resume)
 * - Smoothly flattens to a clean line when paused & pauses animation when window is hidden
 * - Dragging requests parent disallow intercept and emits live scrub preview fractions
 */
class WavySeekBarView(
    context: Context,
    private val onScrubPreview: ((fraction: Float?) -> Unit)? = null,
    private val onSeekCommitted: (fraction: Float) -> Unit
) : View(context) {

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.2f)
        strokeCap = Paint.Cap.ROUND
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val wavePath = Path()

    private var progressFraction: Float = 0f
    private var isPlaying: Boolean = false
    private var isDragging: Boolean = false
    private var seekEnabled: Boolean = true
    private var windowVisible: Boolean = true
    private var externalAnimationPaused: Boolean = false

    private var phaseRad: Float = 0f
    private var ampFactor: Float = 0f

    private var waveAnimator: ValueAnimator? = null
    private var ampAnimator: ValueAnimator? = null

    private val padXPx = dp(4f)
    private val gapPx = dp(6f)
    private val waveStepPx = dp(3f).coerceAtLeast(2f)
    private val taperLenPx = dp(10f)
    private val maxAmpPx = dp(2.8f)
    private val waveLengthPx = dp(22f)
    private val twoPiOverLambda = (PI * 2.0 / waveLengthPx).toFloat()
    private val thumbWidthPx = dp(4f)
    private val thumbHeightPx = dp(14f)
    private val flatTrackHeightPx = dp(2.8f)
    private val flatTrackDragHeightPx = dp(4.2f)
    private val flatDragKnobRadiusPx = dp(4.8f)

    var flatOriginStyle: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                waveAnimator?.cancel()
                waveAnimator = null
                ampAnimator?.cancel()
                ampAnimator = null
                ampFactor = 0f
            } else {
                ampFactor = if (isPlaying) 1f else 0f
                updateWaveLoop()
            }
            invalidate()
        }

    fun setColors(accentArgb: Int, trackArgb: Int) {
        val nextInactive = ColorUtils.setAlphaComponent(trackArgb, 90)
        if (activePaint.color == accentArgb && inactivePaint.color == nextInactive) return
        activePaint.color = accentArgb
        thumbPaint.color = accentArgb
        inactivePaint.color = nextInactive
        invalidate()
    }

    fun setPlaybackState(fraction: Float, playing: Boolean, canSeek: Boolean) {
        seekEnabled = canSeek
        var dirty = false
        if (!isDragging) {
            val clamped = fraction.coerceIn(0f, 1f)
            if (abs(progressFraction - clamped) > 0.0005f) {
                progressFraction = clamped
                dirty = true
            }
        }
        if (isPlaying != playing) {
            isPlaying = playing
            animateAmplitude(if (playing) 1f else 0f)
            updateWaveLoop()
            dirty = true
        }
        if (dirty) {
            invalidate()
        }
    }

    private fun animateAmplitude(target: Float) {
        ampAnimator?.cancel()
        ampAnimator = null
        if (flatOriginStyle) {
            ampFactor = 0f
            return
        }
        if (!isAttachedToWindow || !windowVisible) {
            ampFactor = target
            return
        }
        if (abs(ampFactor - target) < 0.01f) {
            ampFactor = target
            return
        }
        ampAnimator = ValueAnimator.ofFloat(ampFactor, target).apply {
            duration = 260L
            addUpdateListener {
                ampFactor = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setExternalAnimationPaused(paused: Boolean) {
        if (externalAnimationPaused == paused) return
        externalAnimationPaused = paused
        updateWaveLoop()
    }

    private fun updateWaveLoop() {
        val shouldRun = !flatOriginStyle && !externalAnimationPaused && isPlaying && isAttachedToWindow && windowVisible
        if (shouldRun) {
            if (waveAnimator == null) {
                val twoPi = (PI * 2.0).toFloat()
                val startPhase = phaseRad
                waveAnimator = ValueAnimator.ofFloat(startPhase, startPhase + twoPi).apply {
                    duration = 1400L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        phaseRad = (it.animatedValue as Float) % twoPi
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            waveAnimator?.cancel()
            waveAnimator = null
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ampFactor = if (isPlaying) 1f else 0f
        updateWaveLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = (visibility == View.VISIBLE)
        if (!windowVisible) {
            ampAnimator?.cancel()
            ampAnimator = null
            ampFactor = if (isPlaying) 1f else 0f
        }
        updateWaveLoop()
    }

    override fun onDetachedFromWindow() {
        waveAnimator?.cancel()
        waveAnimator = null
        ampAnimator?.cancel()
        ampAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val startX = padXPx
        val endX = (w - padXPx).coerceAtLeast(startX + 1f)
        val trackW = endX - startX
        val cy = h / 2f
        val thumbX = startX + trackW * progressFraction

        if (flatOriginStyle) {
            drawFlatOriginBar(canvas, startX, endX, cy, thumbX)
            return
        }

        // Inactive right track
        val inactiveStart = (thumbX + gapPx).coerceAtMost(endX)
        if (inactiveStart < endX) {
            canvas.drawLine(inactiveStart, cy, endX, cy, inactivePaint)
        }

        // Active left track (wavy when playing, flat when paused)
        val activeEnd = (thumbX - gapPx).coerceAtLeast(startX)
        if (activeEnd > startX + 1f) {
            val amp = maxAmpPx * ampFactor
            if (amp < 0.15f) {
                canvas.drawLine(startX, cy, activeEnd, cy, activePaint)
            } else {
                wavePath.reset()
                var x = startX
                var first = true
                while (x <= activeEnd) {
                    val distFromEnd = (activeEnd - x).coerceAtMost(taperLenPx) / taperLenPx
                    val y = cy + sin((x - startX) * twoPiOverLambda - phaseRad) * amp * distFromEnd
                    if (first) {
                        wavePath.moveTo(x, y)
                        first = false
                    } else {
                        wavePath.lineTo(x, y)
                    }
                    x += waveStepPx
                }
                wavePath.lineTo(activeEnd, cy)
                canvas.drawPath(wavePath, activePaint)
            }
        }

        // Expressive vertical pill thumb
        val th = if (isDragging) thumbHeightPx * 1.2f else thumbHeightPx
        val tw = thumbWidthPx
        canvas.drawRoundRect(
            thumbX - tw / 2f,
            cy - th / 2f,
            thumbX + tw / 2f,
            cy + th / 2f,
            tw / 2f,
            tw / 2f,
            thumbPaint
        )
    }

    private fun drawFlatOriginBar(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        cy: Float,
        thumbX: Float
    ) {
        val prevActiveW = activePaint.strokeWidth
        val prevInactiveW = inactivePaint.strokeWidth
        val strokeW = if (isDragging) flatTrackDragHeightPx else flatTrackHeightPx
        activePaint.strokeWidth = strokeW
        inactivePaint.strokeWidth = strokeW

        canvas.drawLine(startX, cy, endX, cy, inactivePaint)
        if (thumbX > startX + 0.5f) {
            canvas.drawLine(startX, cy, thumbX, cy, activePaint)
        }
        if (isDragging) {
            canvas.drawCircle(thumbX, cy, flatDragKnobRadiusPx, thumbPaint)
        }

        activePaint.strokeWidth = prevActiveW
        inactivePaint.strokeWidth = prevInactiveW
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!seekEnabled || width <= 0) return false
        val trackW = (width - padXPx * 2f).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                progressFraction = ((event.x - padXPx) / trackW).coerceIn(0f, 1f)
                onScrubPreview?.invoke(progressFraction)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                progressFraction = ((event.x - padXPx) / trackW).coerceIn(0f, 1f)
                onScrubPreview?.invoke(progressFraction)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val committed = ((event.x - padXPx) / trackW).coerceIn(0f, 1f)
                progressFraction = committed
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                onSeekCommitted(committed)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onScrubPreview?.invoke(null)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
