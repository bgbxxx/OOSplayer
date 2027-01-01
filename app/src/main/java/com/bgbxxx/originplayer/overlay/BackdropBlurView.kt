package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * GPU-blurred backdrop view supporting:
 * 1. Fullscreen / card-sized RenderEffect blur on album art (ALBUM_AMBIENT / ARTWORK_GLASS).
 * 2. Matrix-offset screen-space lens blur on a RAM screenshot (SCREENSHOT_BLUR) so floating
 *    cards reveal the stationary screen behind them even while dragging on AOSP.
 */
class BackdropBlurView(context: Context) : FrameLayout(context) {

    private val imageView = ImageView(context)
    private val scrimView = View(context)
    private val lensMatrix = Matrix()
    private val scrimGradient = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT)
    )

    private var matrixLensMode: Boolean = false
    private var lastBitmapIdentity: Long = 0L
    private var lastBlurPx: Float = -1f
    private var lastScrimTop: Int = 0
    private var lastScrimBottom: Int = 0
    private var hasScrimApplied: Boolean = false

    init {
        isClickable = false
        isFocusable = false
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(scrimView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setBackdrop(
        bitmap: Bitmap?,
        blurRadiusPx: Float,
        scrimTopColor: Int,
        scrimBottomColor: Int = scrimTopColor,
        useMatrixLens: Boolean = false
    ) {
        val nextId = if (bitmap != null && !bitmap.isRecycled) {
            (System.identityHashCode(bitmap).toLong() shl 32) xor bitmap.generationId.toLong()
        } else {
            0L
        }

        if (matrixLensMode != useMatrixLens) {
            matrixLensMode = useMatrixLens
            imageView.scaleType = if (useMatrixLens) ImageView.ScaleType.MATRIX else ImageView.ScaleType.CENTER_CROP
        }

        if (nextId != lastBitmapIdentity) {
            lastBitmapIdentity = nextId
            if (bitmap != null && !bitmap.isRecycled) {
                imageView.setImageBitmap(bitmap)
                imageView.visibility = View.VISIBLE
            } else {
                imageView.setImageDrawable(null)
                imageView.visibility = View.GONE
            }
        }

        val clampedBlur = blurRadiusPx.coerceIn(0f, 110f)
        if (kotlin.math.abs(clampedBlur - lastBlurPx) >= 0.5f) {
            lastBlurPx = clampedBlur
            if (clampedBlur >= 1f) {
                imageView.setRenderEffect(
                    RenderEffect.createBlurEffect(clampedBlur, clampedBlur, Shader.TileMode.CLAMP)
                )
            } else {
                imageView.setRenderEffect(null)
            }
        }

        if (!hasScrimApplied || scrimTopColor != lastScrimTop || scrimBottomColor != lastScrimBottom) {
            hasScrimApplied = true
            lastScrimTop = scrimTopColor
            lastScrimBottom = scrimBottomColor
            if (scrimTopColor == scrimBottomColor) {
                scrimView.setBackgroundColor(scrimTopColor)
            } else {
                scrimGradient.colors = intArrayOf(scrimTopColor, scrimBottomColor)
                if (scrimView.background !== scrimGradient) {
                    scrimView.background = scrimGradient
                } else {
                    scrimGradient.invalidateSelf()
                }
            }
        }
    }

    fun updateMatrixLensOffset(windowLeftPx: Float, windowTopPx: Float) {
        if (!matrixLensMode) return
        lensMatrix.reset()
        lensMatrix.setTranslate(-windowLeftPx, -windowTopPx)
        imageView.imageMatrix = lensMatrix
        imageView.invalidate()
    }

    fun clear() {
        lastBitmapIdentity = 0L
        lastBlurPx = -1f
        hasScrimApplied = false
        lastScrimTop = 0
        lastScrimBottom = 0
        imageView.setRenderEffect(null)
        imageView.setImageDrawable(null)
        imageView.visibility = View.GONE
        scrimView.setBackgroundColor(Color.TRANSPARENT)
    }
}
