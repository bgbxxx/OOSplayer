package com.bgbxxx.originplayer.overlay

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import com.bgbxxx.originplayer.R
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Renders localized, progressive live GPU blur strictly around the player card
 * using concentric non-touchable Dialog windows with Android 12+ Window.setBackgroundBlurRadius().
 *
 * - Unlike FLAG_BLUR_BEHIND, Window.setBackgroundBlurRadius() blurs ONLY each window's rounded bounds,
 *   leaving the rest of the screen 100% sharp and un-dimmed.
 * - Stacked below PlayerOverlayView with neutral Color.argb(1, 0, 0, 0), so the player panel
 *   never enters or tints the blur pass.
 * - Uses native windowAnimations for 120Hz enter/exit fades with ZERO updateViewLayout() IPC during springs.
 */
class ProgressiveLiveBlurLayers(
    private val serviceContext: Context,
    private val onError: (String, Throwable) -> Unit
) {

    private data class RingSpec(
        val expandDp: Float,
        val extraCornerDp: Float,
        val blurFactor: Float,
        val layerAlpha: Float
    )

    private val rings = listOf(
        RingSpec(expandDp = 44f, extraCornerDp = 28f, blurFactor = 0.28f, layerAlpha = 0.34f),
        RingSpec(expandDp = 28f, extraCornerDp = 18f, blurFactor = 0.52f, layerAlpha = 0.56f),
        RingSpec(expandDp = 14f, extraCornerDp = 9f, blurFactor = 0.78f, layerAlpha = 0.80f),
        RingSpec(expandDp = 2f, extraCornerDp = 1f, blurFactor = 1.00f, layerAlpha = 1.00f)
    )

    private val activeDialogs = ArrayList<Dialog>(4)

    fun show(
        spec: OverlayLayoutSpec,
        screenWidthPx: Int,
        screenHeightPx: Int,
        targetBlurPx: Int
    ) {
        dismiss()
        if (targetBlurPx <= 0 || screenWidthPx <= 0 || screenHeightPx <= 0) return

        val themedContext = ContextThemeWrapper(serviceContext, R.style.Theme_OriginBlurLayer)
        val baseCardCornerDp = 28f * spec.scaleFactor

        for (ring in rings) {
            val ringBlurPx = (targetBlurPx * ring.blurFactor).roundToInt().coerceAtLeast(2)
            val expandPx = dp(ring.expandDp)
            val cornerPx = dp(baseCardCornerDp + ring.extraCornerDp)

            val left = if (spec.openLeft) {
                floor(spec.cardRect.left - expandPx).coerceAtLeast(0f).toInt()
            } else {
                0
            }
            val top = if (spec.openTop) {
                floor(spec.cardRect.top - expandPx).coerceAtLeast(0f).toInt()
            } else {
                0
            }
            // Tuck right rounded corners past the screen edge when flush right so blur never cuts off
            val right = if (spec.openRight) {
                ceil(spec.cardRect.right + expandPx).coerceAtMost(screenWidthPx.toFloat()).toInt()
            } else {
                screenWidthPx + ceil(cornerPx).toInt()
            }
            val bottom = if (spec.openBottom) {
                ceil(spec.cardRect.bottom + expandPx).coerceAtMost(screenHeightPx.toFloat()).toInt()
            } else {
                screenHeightPx + ceil(cornerPx).toInt()
            }

            val w = (right - left).coerceAtLeast(1)
            val h = (bottom - top).coerceAtLeast(1)

            runCatching {
                val dialog = Dialog(themedContext, R.style.Theme_OriginBlurLayer)
                dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
                dialog.setCancelable(false)
                dialog.setCanceledOnTouchOutside(false)
                dialog.setContentView(View(themedContext))

                val win = dialog.window ?: return@runCatching
                win.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                win.setDecorFitsSystemWindows(false)
                win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                win.addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                )
                win.setGravity(Gravity.TOP or Gravity.START)

                // Uniform cornerRadius + alpha=1 ensures DecorView extracts a valid rounded-rect outline
                // for BackgroundBlurDrawable while staying completely neutral and invisible.
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(Color.argb(1, 0, 0, 0))
                    cornerRadius = cornerPx
                }
                win.setBackgroundDrawable(bg)
                win.setBackgroundBlurRadius(ringBlurPx)

                win.attributes = win.attributes.apply {
                    x = left
                    y = top
                    width = w
                    height = h
                    alpha = ring.layerAlpha
                    dimAmount = 0f
                    format = PixelFormat.TRANSLUCENT
                    windowAnimations = R.style.OriginBlurWindowAnim
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }

                dialog.show()
                activeDialogs.add(dialog)
            }.onFailure { err ->
                onError("showBlurRing", err)
            }
        }
    }

    fun dismiss() {
        if (activeDialogs.isEmpty()) return
        for (dialog in activeDialogs) {
            runCatching { dialog.dismiss() }
        }
        activeDialogs.clear()
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, serviceContext.resources.displayMetrics)
}
