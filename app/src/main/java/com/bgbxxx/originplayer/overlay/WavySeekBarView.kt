package com.bgbxxx.originplayer.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure View MD3E Wavy SeekBar:
 * - Animated sine wave on played segment while playing
 * - Smoothly flattens to a clean line when paused
 * - Dragging requests parent disallow intercept so scrubbing never triggers swipe-dismiss
 */
class WavySeekBarView(
    context: Context,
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

    private var phaseRad: Float = 0f
    private var ampFactor: Float = 0f

    private var waveAnimator: ValueAnimator? = null
    private var ampAnimator: ValueAnimator? = null

    private val maxAmpPx = dp(2.8f)
    private val waveLengthPx = dp(22f)
    private val thumbWidthPx = dp(4f)
    private val thumbHeightPx = dp(14f)

    fun setColors(accentArgb: Int, trackArgb: Int) {
        activePaint.color = accentArgb
        thumbPaint.color = accentArgb
        inactivePaint.color = ColorUtils.setAlphaComponent(trackArgb, 90)
        invalidate()
    }

    fun setPlaybackState(fraction: Float, playing: Boolean, canSeek: Boolean) {
        seekEnabled = canSeek
        if (!isDragging) {
            progressFraction = fraction.coerceIn(0f, 1f)
        }
        if (isPlaying != playing) {
            isPlaying = playing
            animateAmplitude(if (playing) 1f else 0f)
            updateWaveLoop()
        }
        invalidate()
    }

    private fun animateAmplitude(target: Float) {
        ampAnimator?.cancel()
        ampAnimator = ValueAnimator.ofFloat(ampFactor, target).apply {
            duration = 260L
            addUpdateListener {
                ampFactor = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun updateWaveLoop() {
        if (isPlaying && isAttachedToWindow) {
            if (waveAnimator == null) {
                waveAnimator = ValueAnimator.ofFloat(0f, (PI * 2.0).toFloat()).apply {
                    duration = 1400L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        phaseRad = it.animatedValue as Float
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

        val padX = dp(4f)
        val startX = padX
        val endX = (w - padX).coerceAtLeast(startX + 1f)
        val trackW = endX - startX
        val cy = h / 2f
        val thumbX = startX + trackW * progressFraction
        val gap = dp(6f)

        // Inactive right track
        val inactiveStart = (thumbX + gap).coerceAtMost(endX)
        if (inactiveStart < endX) {
            canvas.drawLine(inactiveStart, cy, endX, cy, inactivePaint)
        }

        // Active left track (wavy when playing, flat when paused)
        val activeEnd = (thumbX - gap).coerceAtLeast(startX)
        if (activeEnd > startX + 1f) {
            val amp = maxAmpPx * ampFactor
            if (amp < 0.15f) {
                canvas.drawLine(startX, cy, activeEnd, cy, activePaint)
            } else {
                wavePath.reset()
                val step = dp(3f).coerceAtLeast(2f)
                val twoPiOverLambda = (PI * 2.0 / waveLengthPx).toFloat()
                var x = startX
                var first = true
                while (x <= activeEnd) {
                    val distFromEnd = (activeEnd - x).coerceAtMost(dp(10f)) / dp(10f)
                    val y = cy + sin((x - startX) * twoPiOverLambda - phaseRad) * amp * distFromEnd
                    if (first) {
                        wavePath.moveTo(x, y)
                        first = false
                    } else {
                        wavePath.lineTo(x, y)
                    }
                    x += step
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!seekEnabled || width <= 0) return false
        val padX = dp(4f)
        val trackW = (width - padX * 2f).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                progressFraction = ((event.x - padX) / trackW).coerceIn(0f, 1f)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                progressFraction = ((event.x - padX) / trackW).coerceIn(0f, 1f)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                progressFraction = ((event.x - padX) / trackW).coerceIn(0f, 1f)
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                onSeekCommitted(progressFraction)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
