package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.ColorUtils
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.PlayerCardStyle
import com.bgbxxx.originplayer.theme.PlayerPalette
import kotlin.math.roundToInt
import kotlin.math.sin

// Clean exact-bounds MD3E window size preview for all 5 styles
class WindowSizePreviewView(context: Context) : View(context) {

    private var spec: OverlayLayoutSpec? = null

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

        cardFillPaint.color = ColorUtils.setAlphaComponent(playerPalette.surfaceIslandArgb, 212)
        cardStrokePaint.color = ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 180)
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

        val cardRadius = when (s.cardStyle) {
            PlayerCardStyle.MINI_PILL -> dp(24f * scale)
            PlayerCardStyle.ORIGIN_CARD -> dp(34f * scale)
            else -> dp(28f * scale)
        }
        canvas.drawRoundRect(s.cardRect, cardRadius, cardRadius, cardFillPaint)
        canvas.drawRoundRect(s.cardRect, cardRadius, cardRadius, cardStrokePaint)

        val pad = dp(15f * scale)
        val innerLeft = s.cardRect.left + pad
        val innerRight = s.cardRect.right - pad
        val innerTop = s.cardRect.top + pad
        val innerBottom = s.cardRect.bottom - pad
        val innerW = (innerRight - innerLeft).coerceAtLeast(1f)
        val innerH = (innerBottom - innerTop).coerceAtLeast(1f)

        when (s.cardStyle) {
            PlayerCardStyle.MINI_PILL -> {
                val artSize = (innerH * 0.72f).coerceAtMost(dp(48f * scale))
                val cy = s.cardRect.centerY() - dp(3f)
                tmpRect.set(innerLeft, cy - artSize / 2f, innerLeft + artSize, cy + artSize / 2f)
                canvas.drawRoundRect(tmpRect, dp(12f * scale), dp(12f * scale), skeletonPaint)

                val playSize = dp(34f * scale).coerceAtMost(innerH * 0.66f)
                tmpRect.set(innerRight - playSize * 2.1f, cy - playSize / 2f, innerRight - playSize * 1.1f, cy + playSize / 2f)
                canvas.drawRoundRect(tmpRect, playSize / 2f, playSize / 2f, accentFillPaint)

                val lineY = s.cardRect.bottom - dp(7f)
                canvas.drawLine(innerLeft, lineY, innerLeft + innerW * 0.6f, lineY, wavePaint)
            }
            PlayerCardStyle.ORIGIN_CARD -> {
                // Full-bleed OriginOS style preview
                if (s.isLandscape) {
                    val splitX = s.cardRect.left + s.cardRect.width() * 0.48f
                    tmpRect.set(s.cardRect.left, s.cardRect.top, splitX, s.cardRect.bottom)
                    canvas.drawRoundRect(tmpRect, cardRadius, cardRadius, skeletonPaint)

                    val rx = splitX + dp(10f * scale)
                    val rw = (innerRight - rx).coerceAtLeast(1f)
                    val barY = innerBottom - dp(54f * scale)
                    canvas.drawLine(rx, barY, rx + rw * 0.55f, barY, wavePaint)
                    val dotR = dp(10f * scale)
                    canvas.drawCircle(rx + rw * 0.5f, innerBottom - dp(18f * scale), dotR, accentFillPaint)
                } else {
                    val artBottom = s.cardRect.top + s.cardRect.height() * 0.58f
                    tmpRect.set(s.cardRect.left, s.cardRect.top, s.cardRect.right, artBottom)
                    canvas.drawRoundRect(tmpRect, cardRadius, cardRadius, skeletonPaint)

                    val titleY = artBottom + dp(12f * scale)
                    tmpRect.set(innerLeft, titleY, innerLeft + innerW * 0.56f, titleY + dp(14f * scale))
                    canvas.drawRoundRect(tmpRect, dp(7f * scale), dp(7f * scale), skeletonPaint)

                    val lineY = innerBottom - dp(54f * scale)
                    canvas.drawLine(innerLeft, lineY, innerLeft + innerW * 0.42f, lineY, wavePaint)

                    val dotR = dp(11f * scale)
                    canvas.drawCircle(s.cardRect.centerX(), innerBottom - dp(18f * scale), dotR, accentFillPaint)
                }
            }
            PlayerCardStyle.MD3E_CARD -> {
                if (s.isLandscape) {
                    val artSize = minOf(innerH, innerW * 0.42f)
                    tmpRect.set(innerLeft, innerTop, innerLeft + artSize, innerTop + artSize)
                    canvas.drawRoundRect(tmpRect, dp(20f * scale), dp(20f * scale), skeletonPaint)
                    val rx = tmpRect.right + dp(12f * scale)
                    val rw = (innerRight - rx).coerceAtLeast(1f)
                    drawWave(canvas, rx, innerTop + artSize * 0.56f, rw, scale)
                    val pillH = dp(38f * scale)
                    tmpRect.set(rx + rw * 0.34f, innerBottom - pillH, rx + rw * 0.66f, innerBottom)
                    canvas.drawRoundRect(tmpRect, dp(14f * scale), dp(14f * scale), accentFillPaint)
                } else {
                    val artSize = minOf(innerW, innerH * 0.52f)
                    val artLeft = s.cardRect.centerX() - artSize / 2f
                    val artTop = innerTop + dp(28f * scale)
                    tmpRect.set(artLeft, artTop, artLeft + artSize, artTop + artSize)
                    canvas.drawRoundRect(tmpRect, dp(22f * scale), dp(22f * scale), skeletonPaint)

                    val titleY = tmpRect.bottom + dp(14f * scale)
                    tmpRect.set(innerLeft, titleY, innerLeft + innerW * 0.7f, titleY + dp(12f * scale))
                    canvas.drawRoundRect(tmpRect, dp(6f * scale), dp(6f * scale), skeletonPaint)

                    val waveY = tmpRect.bottom + dp(22f * scale)
                    if (waveY < innerBottom - dp(48f * scale)) {
                        drawWave(canvas, innerLeft, waveY, innerW, scale)
                    }

                    val pillH = dp(42f * scale)
                    val cx = s.cardRect.centerX()
                    tmpRect.set(cx - dp(28f * scale), innerBottom - pillH, cx + dp(28f * scale), innerBottom)
                    canvas.drawRoundRect(tmpRect, dp(16f * scale), dp(16f * scale), accentFillPaint)
                }
            }
            PlayerCardStyle.ARTWORK_GLASS -> {
                val pillTopH = dp(18f * scale)
                tmpRect.set(innerLeft, innerTop, innerLeft + innerW * 0.34f, innerTop + pillTopH)
                canvas.drawRoundRect(tmpRect, pillTopH / 2f, pillTopH / 2f, skeletonPaint)

                val pillH = dp(42f * scale).coerceAtMost(innerH * 0.32f)
                val pillTop = innerBottom - pillH
                val waveY = pillTop - dp(20f * scale)
                val artistBottom = waveY - dp(14f * scale)
                val barH1 = dp(13f * scale)
                val barH2 = dp(9f * scale)
                if (artistBottom > innerTop + pillTopH + dp(24f * scale)) {
                    tmpRect.set(innerLeft, artistBottom - barH2 - dp(7f * scale) - barH1, innerLeft + innerW * 0.72f, artistBottom - barH2 - dp(7f * scale))
                    canvas.drawRoundRect(tmpRect, barH1 / 2f, barH1 / 2f, skeletonPaint)
                    tmpRect.set(innerLeft, artistBottom - barH2, innerLeft + innerW * 0.48f, artistBottom)
                    canvas.drawRoundRect(tmpRect, barH2 / 2f, barH2 / 2f, skeletonPaint)
                    drawWave(canvas, innerLeft, waveY, innerW, scale)
                }

                val centerCx = (innerLeft + innerRight) / 2f
                val playW = dp(52f * scale)
                tmpRect.set(centerCx - playW / 2f, pillTop, centerCx + playW / 2f, innerBottom)
                canvas.drawRoundRect(tmpRect, dp(16f * scale), dp(16f * scale), accentFillPaint)
            }
            PlayerCardStyle.VINYL -> {
                val discSize = dp(64f * scale).coerceAtMost(innerW * 0.34f)
                val cx = innerLeft + discSize / 2f
                val cy = innerTop + discSize / 2f
                canvas.drawCircle(cx, cy, discSize / 2f, skeletonPaint)
                canvas.drawCircle(cx, cy, discSize * 0.14f, accentFillPaint)

                val textLeft = innerLeft + discSize + dp(12f * scale)
                if (innerRight - textLeft > dp(32f)) {
                    tmpRect.set(textLeft, innerTop + dp(12f * scale), innerRight - dp(12f * scale), innerTop + dp(24f * scale))
                    canvas.drawRoundRect(tmpRect, dp(6f * scale), dp(6f * scale), skeletonPaint)
                }
                val waveY = innerTop + discSize + dp(16f * scale)
                if (waveY < innerBottom - dp(44f * scale)) {
                    drawWave(canvas, innerLeft, waveY, innerW, scale)
                }
                val pillH = dp(40f * scale)
                val centerCx = (innerLeft + innerRight) / 2f
                tmpRect.set(centerCx - dp(26f * scale), innerBottom - pillH, centerCx + dp(26f * scale), innerBottom)
                canvas.drawRoundRect(tmpRect, dp(15f * scale), dp(15f * scale), accentFillPaint)
            }
            PlayerCardStyle.COMPACT -> {
                val artSize = dp(60f * scale).coerceAtMost(innerW * 0.34f)
                tmpRect.set(innerLeft, innerTop, innerLeft + artSize, innerTop + artSize)
                canvas.drawRoundRect(tmpRect, dp(16f * scale), dp(16f * scale), skeletonPaint)

                val textLeft = tmpRect.right + dp(12f * scale)
                val barH1 = dp(12f * scale)
                val barH2 = dp(9f * scale)
                if (innerRight - textLeft > dp(32f)) {
                    tmpRect.set(textLeft, innerTop + dp(10f * scale), innerRight - dp(14f * scale), innerTop + dp(10f * scale) + barH1)
                    canvas.drawRoundRect(tmpRect, barH1 / 2f, barH1 / 2f, skeletonPaint)

                    tmpRect.set(textLeft, tmpRect.bottom + dp(8f * scale), textLeft + (innerRight - textLeft) * 0.62f, tmpRect.bottom + dp(8f * scale) + barH2)
                    canvas.drawRoundRect(tmpRect, barH2 / 2f, barH2 / 2f, skeletonPaint)
                }

                val waveY = innerTop + artSize + dp(20f * scale)
                if (waveY < innerBottom - dp(46f * scale)) {
                    drawWave(canvas, innerLeft, waveY, innerW, scale)
                }

                val pillH = dp(42f * scale).coerceAtMost(innerH * 0.34f)
                val pillTop = (innerBottom - pillH).coerceAtLeast(innerTop + artSize + dp(8f * scale))
                val centerCx = (innerLeft + innerRight) / 2f
                val playW = dp(52f * scale)
                tmpRect.set(centerCx - playW / 2f, pillTop, centerCx + playW / 2f, pillTop + pillH)
                canvas.drawRoundRect(tmpRect, dp(16f * scale), dp(16f * scale), accentFillPaint)
            }
        }

        val pct = (s.scaleFactor * 100f).roundToInt()
        val label = if (s.isLandscape) {
            context.getString(R.string.size_badge_landscape, s.widthDp, s.heightDp, pct)
        } else {
            context.getString(R.string.size_badge_portrait, s.widthDp, s.heightDp, pct)
        }
        val textW = badgeTextPaint.measureText(label)
        val badgeW = textW + dp(20f)
        val badgeH = dp(26f)
        val marginX = dp(12f)
        val minCx = badgeW / 2f + marginX
        val maxCx = (width - badgeW / 2f - marginX).coerceAtLeast(minCx)
        val badgeCx = s.cardRect.centerX().coerceIn(minCx, maxCx)
        val badgeCy = if (s.cardRect.top - dp(26f) >= dp(28f)) {
            s.cardRect.top - dp(16f)
        } else {
            (s.cardRect.bottom + dp(18f)).coerceAtMost(height - dp(24f))
        }
        tmpRect.set(badgeCx - badgeW / 2f, badgeCy - badgeH / 2f, badgeCx + badgeW / 2f, badgeCy + badgeH / 2f)
        canvas.drawRoundRect(tmpRect, badgeH / 2f, badgeH / 2f, badgeBgPaint)
        val fm = badgeTextPaint.fontMetrics
        val textBaseline = badgeCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, badgeCx, textBaseline, badgeTextPaint)
    }

    private fun drawWave(canvas: Canvas, left: Float, yCenter: Float, width: Float, scale: Float) {
        wavePath.reset()
        val amp = dp(2.8f * scale)
        val freq = (Math.PI * 2.0) / dp(22f * scale)
        val steps = 36
        val dx = width / steps
        for (i in 0..steps) {
            val x = left + i * dx
            val y = yCenter + (sin(i * dx * freq) * amp).toFloat()
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        canvas.drawPath(wavePath, wavePaint)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
