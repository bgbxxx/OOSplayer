package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.ColorUtils
import com.bgbxxx.originplayer.theme.PlayerPalette
import kotlin.math.roundToInt
import kotlin.math.sin

class WindowSizePreviewView(context: Context) : View(context) {

    private var spec: OverlayLayoutSpec? = null
    private var palette: PlayerPalette? = null

    private val blurHaloFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val blurHaloStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(5f)), 0f)
    }
    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val skeletonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val accentFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val tmpRect = RectF()
    private val wavePath = Path()

    fun updatePreview(layoutSpec: OverlayLayoutSpec, playerPalette: PlayerPalette) {
        spec = layoutSpec
        palette = playerPalette

        blurHaloFillPaint.color = ColorUtils.setAlphaComponent(playerPalette.veilArgb, 48)
        blurHaloStrokePaint.color = ColorUtils.setAlphaComponent(playerPalette.accentArgb, 130)
        cardFillPaint.color = ColorUtils.setAlphaComponent(playerPalette.surfaceIslandArgb, 212)
        cardStrokePaint.color = ColorUtils.setAlphaComponent(playerPalette.accentArgb, 235)
        skeletonPaint.color = ColorUtils.setAlphaComponent(playerPalette.onSurfaceArgb, 36)
        accentFillPaint.color = ColorUtils.setAlphaComponent(playerPalette.accentArgb, 220)
        wavePaint.color = ColorUtils.setAlphaComponent(playerPalette.accentArgb, 200)
        badgeBgPaint.color = ColorUtils.setAlphaComponent(playerPalette.accentArgb, 240)
        badgeTextPaint.color = playerPalette.onAccentArgb

        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val s = spec ?: return
        val scale = s.scaleFactor

        // 1. Progressive blur feather footprint
        val haloRadius = dp(24f)
        canvas.drawRoundRect(s.blurZoneRect, haloRadius, haloRadius, blurHaloFillPaint)
        canvas.drawRoundRect(s.blurZoneRect, haloRadius, haloRadius, blurHaloStrokePaint)

        // 2. Exact scaled MD3E player card bounds
        val cardRadius = dp(28f * scale)
        canvas.drawRoundRect(s.cardRect, cardRadius, cardRadius, cardFillPaint)
        canvas.drawRoundRect(s.cardRect, cardRadius, cardRadius, cardStrokePaint)

        // 3. Proportional MD3E wireframe inside card
        val pad = dp(16f * scale)
        val innerLeft = s.cardRect.left + pad
        val innerRight = s.cardRect.right - pad
        val innerTop = s.cardRect.top + pad
        val innerBottom = s.cardRect.bottom - pad
        val innerW = (innerRight - innerLeft).coerceAtLeast(1f)

        // Album art square
        val artSize = dp(60f * scale).coerceAtMost(innerW * 0.34f)
        tmpRect.set(innerLeft, innerTop, innerLeft + artSize, innerTop + artSize)
        canvas.drawRoundRect(tmpRect, dp(16f * scale), dp(16f * scale), skeletonPaint)

        // Title & artist skeleton bars
        val textLeft = tmpRect.right + dp(12f * scale)
        val barH1 = dp(12f * scale)
        val barH2 = dp(9f * scale)
        if (innerRight - textLeft > dp(32f)) {
            tmpRect.set(textLeft, innerTop + dp(10f * scale), innerRight - dp(14f * scale), innerTop + dp(10f * scale) + barH1)
            canvas.drawRoundRect(tmpRect, barH1 / 2f, barH1 / 2f, skeletonPaint)

            tmpRect.set(textLeft, tmpRect.bottom + dp(8f * scale), textLeft + (innerRight - textLeft) * 0.62f, tmpRect.bottom + dp(8f * scale) + barH2)
            canvas.drawRoundRect(tmpRect, barH2 / 2f, barH2 / 2f, skeletonPaint)
        }

        // Wavy seekbar wireframe
        val waveY = innerTop + artSize + dp(20f * scale)
        if (waveY < innerBottom - dp(46f * scale)) {
            wavePath.reset()
            val amp = dp(2.8f * scale)
            val freq = (Math.PI * 2.0) / dp(22f * scale)
            val steps = 36
            val dx = innerW / steps
            for (i in 0..steps) {
                val x = innerLeft + i * dx
                val y = waveY + (sin(i * dx * freq) * amp).toFloat()
                if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            canvas.drawPath(wavePath, wavePaint)
        }

        // Bottom MD3E control pills
        val pillH = dp(42f * scale).coerceAtMost((innerBottom - innerTop) * 0.34f)
        val pillTop = (innerBottom - pillH).coerceAtLeast(innerTop + artSize + dp(8f * scale))
        val centerCx = (innerLeft + innerRight) / 2f
        val playW = dp(52f * scale)
        tmpRect.set(centerCx - playW / 2f, pillTop, centerCx + playW / 2f, pillTop + pillH)
        canvas.drawRoundRect(tmpRect, dp(16f * scale), dp(16f * scale), accentFillPaint)

        val sideSize = pillH * 0.86f
        val sideTop = pillTop + (pillH - sideSize) / 2f
        val gap = dp(10f * scale)
        // Prev
        tmpRect.set(centerCx - playW / 2f - gap - sideSize, sideTop, centerCx - playW / 2f - gap, sideTop + sideSize)
        canvas.drawRoundRect(tmpRect, sideSize / 2f, sideSize / 2f, skeletonPaint)
        // Next
        tmpRect.set(centerCx + playW / 2f + gap, sideTop, centerCx + playW / 2f + gap + sideSize, sideTop + sideSize)
        canvas.drawRoundRect(tmpRect, sideSize / 2f, sideSize / 2f, skeletonPaint)

        // 4. Crisp size badge at top border of card
        val pct = (s.scaleFactor * 100f).roundToInt()
        val label = if (s.isLandscape) {
            "${s.widthDp}×${s.heightDp} dp • ${pct}% • Горизонт."
        } else {
            "${s.widthDp}×${s.heightDp} dp • ${pct}%"
        }
        val textW = badgeTextPaint.measureText(label)
        val badgeW = textW + dp(20f)
        val badgeH = dp(26f)
        val badgeCx = s.cardRect.centerX()
        val badgeCy = (s.cardRect.top - dp(16f)).coerceAtLeast(dp(36f))
        tmpRect.set(badgeCx - badgeW / 2f, badgeCy - badgeH / 2f, badgeCx + badgeW / 2f, badgeCy + badgeH / 2f)
        canvas.drawRoundRect(tmpRect, badgeH / 2f, badgeH / 2f, badgeBgPaint)
        val fm = badgeTextPaint.fontMetrics
        val textBaseline = badgeCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, badgeCx, textBaseline, badgeTextPaint)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
