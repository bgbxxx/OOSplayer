package com.bgbxxx.originplayer.overlay

import android.animation.ObjectAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import com.bgbxxx.originplayer.R

/**
 * Circular rotating vinyl record view for PlayerCardStyle.VINYL.
 * Rotates only the inner album art & vinyl groove rotor while keeping the circular clip
 * container and placeholder note stationary. Automatically pauses when paused or hidden.
 */
class VinylDiscView(context: Context) : FrameLayout(context) {

    private val discRotor = FrameLayout(context)
    private val artView = ImageView(context)
    private val placeholderIcon = ImageView(context)
    private val grooveOverlay = GrooveOverlayView(context)

    private var spinAnimator: ObjectAnimator? = null
    private var playing: Boolean = false
    private var windowVisible: Boolean = true
    private var externalAnimationPaused: Boolean = false
    private var lastArtIdentity: Long = 0L

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val size = minOf(view.width, view.height)
                val left = (view.width - size) / 2
                val top = (view.height - size) / 2
                outline.setOval(left, top, left + size, top + size)
            }
        }

        artView.scaleType = ImageView.ScaleType.CENTER_CROP
        discRotor.addView(artView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        discRotor.addView(grooveOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(discRotor, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        placeholderIcon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        placeholderIcon.setImageResource(R.drawable.ic_md3_music_note)
        addView(placeholderIcon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pad = (minOf(w, h) * 0.28f).toInt().coerceAtLeast(8)
        placeholderIcon.setPadding(pad, pad, pad, pad)
    }

    fun setColors(accentArgb: Int, surfacePillArgb: Int) {
        setBackgroundColor(surfacePillArgb)
        placeholderIcon.imageTintList =
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(accentArgb, 190))
        grooveOverlay.setColors(accentArgb, surfacePillArgb)
    }

    fun setAlbumArt(bitmap: Bitmap?) {
        val nextId = if (bitmap != null && !bitmap.isRecycled) {
            (System.identityHashCode(bitmap).toLong() shl 32) xor bitmap.generationId.toLong()
        } else {
            0L
        }
        if (nextId == lastArtIdentity &&
            ((bitmap != null && artView.visibility == View.VISIBLE) ||
                (bitmap == null && placeholderIcon.visibility == View.VISIBLE))
        ) {
            return
        }
        lastArtIdentity = nextId
        if (bitmap != null && !bitmap.isRecycled) {
            artView.setImageBitmap(bitmap)
            artView.visibility = View.VISIBLE
            placeholderIcon.visibility = View.GONE
        } else {
            artView.setImageDrawable(null)
            artView.visibility = View.GONE
            placeholderIcon.visibility = View.VISIBLE
        }
    }

    fun setExternalAnimationPaused(paused: Boolean) {
        if (externalAnimationPaused == paused) return
        externalAnimationPaused = paused
        syncSpinAnimator()
    }

    fun setPlaying(isPlaying: Boolean) {
        val actuallySpinning = spinAnimator?.let { it.isRunning && !it.isPaused } == true
        val targetSpinning = isPlaying && isAttachedToWindow && windowVisible && !externalAnimationPaused
        if (playing == isPlaying && actuallySpinning == targetSpinning) {
            return
        }
        playing = isPlaying
        syncSpinAnimator()
    }

    private fun syncSpinAnimator() {
        val shouldSpin = isAttachedToWindow && windowVisible && playing && !externalAnimationPaused
        if (!shouldSpin) {
            if (!isAttachedToWindow) {
                spinAnimator?.cancel()
                spinAnimator = null
            } else {
                spinAnimator?.pause()
            }
            return
        }
        val existing = spinAnimator
        if (existing == null) {
            val startRot = discRotor.rotation % 360f
            spinAnimator = ObjectAnimator.ofFloat(discRotor, View.ROTATION, startRot, startRot + 360f).apply {
                duration = 11_000L
                repeatCount = ObjectAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
        } else if (existing.isPaused) {
            existing.resume()
        } else if (!existing.isRunning) {
            existing.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncSpinAnimator()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = (visibility == View.VISIBLE)
        syncSpinAnimator()
    }

    override fun onDetachedFromWindow() {
        spinAnimator?.cancel()
        spinAnimator = null
        artView.setImageDrawable(null)
        lastArtIdentity = 0L
        super.onDetachedFromWindow()
    }

    private class GrooveOverlayView(context: Context) : View(context) {
        private val outerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ColorUtils.setAlphaComponent(0xFF0A080A.toInt(), 210)
        }
        private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 32)
        }
        private val spindleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF181316.toInt()
        }
        private val spindleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFFF9B4C7.toInt()
        }

        fun setColors(accentArgb: Int, surfacePillArgb: Int) {
            spindleRingPaint.color = ColorUtils.blendARGB(surfacePillArgb, Color.BLACK, 0.55f)
            spindleDotPaint.color = ColorUtils.setAlphaComponent(accentArgb, 225)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height).toFloat()
            if (size <= 2f) return
            val cx = width / 2f
            val cy = height / 2f
            val r = size / 2f

            outerRimPaint.strokeWidth = size * 0.085f
            canvas.drawCircle(cx, cy, r - outerRimPaint.strokeWidth / 2f, outerRimPaint)

            groovePaint.strokeWidth = (size * 0.012f).coerceAtLeast(1f)
            canvas.drawCircle(cx, cy, r * 0.84f, groovePaint)
            canvas.drawCircle(cx, cy, r * 0.72f, groovePaint)

            canvas.drawCircle(cx, cy, r * 0.21f, spindleRingPaint)
            canvas.drawCircle(cx, cy, r * 0.095f, spindleDotPaint)
        }
    }
}
