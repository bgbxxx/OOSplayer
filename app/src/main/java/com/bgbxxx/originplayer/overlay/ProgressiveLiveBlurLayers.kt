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
import kotlin.math.roundToInt

// Single live GPU blur layer strictly under the menu card (no outer rings)
class ProgressiveLiveBlurLayers(
    private val serviceContext: Context,
    private val onError: (String, Throwable) -> Unit
) {

    private var activeDialog: Dialog? = null

    fun show(
        spec: OverlayLayoutSpec,
        screenWidthPx: Int,
        screenHeightPx: Int,
        targetBlurPx: Int
    ) {
        dismiss()
        if (targetBlurPx <= 0 || screenWidthPx <= 0 || screenHeightPx <= 0) return

        val themedContext = ContextThemeWrapper(serviceContext, R.style.Theme_OriginBlurLayer)
        val cornerPx = dp(28f * spec.scaleFactor)

        val left = spec.cardRect.left.roundToInt().coerceAtLeast(0)
        val top = spec.cardRect.top.roundToInt().coerceAtLeast(0)
        val right = if (spec.openRight) {
            spec.cardRect.right.roundToInt().coerceAtMost(screenWidthPx)
        } else {
            screenWidthPx + ceil(cornerPx).toInt()
        }
        val bottom = if (spec.openBottom) {
            spec.cardRect.bottom.roundToInt().coerceAtMost(screenHeightPx)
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

            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.argb(1, 0, 0, 0))
                cornerRadius = cornerPx
            }
            win.setBackgroundDrawable(bg)
            win.setBackgroundBlurRadius(targetBlurPx)

            win.attributes = win.attributes.apply {
                x = left
                y = top
                width = w
                height = h
                alpha = 1f
                dimAmount = 0f
                format = PixelFormat.TRANSLUCENT
                windowAnimations = R.style.OriginBlurWindowAnim
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }

            dialog.show()
            activeDialog = dialog
        }.onFailure { err ->
            onError("showBlurLayer", err)
        }
    }

    fun dismiss() {
        val dialog = activeDialog ?: return
        activeDialog = null
        runCatching { dialog.dismiss() }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, serviceContext.resources.displayMetrics)
}
