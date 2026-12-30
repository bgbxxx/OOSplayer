package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure View implementation of the Material 3 Expressive button group:
 * pressing any button smoothly expands its width while squeezing neighboring buttons,
 * keeping total group width constant, and morphing corner radii on press.
 */
class ExpressiveButtonGroup(context: Context) : ViewGroup(context) {

    class ExpressiveButton(
        context: Context,
        val baseWeight: Float
    ) : ImageView(context) {

        val bgDrawable = GradientDrawable()
        var currentWeight: Float = baseWeight
        var targetWeight: Float = baseWeight
        var restingCornerRadiusPx: Float = 0f
        var pressedCornerRadiusPx: Float = 0f
        var pressProgress: Float = 0f

        init {
            scaleType = ScaleType.CENTER_INSIDE
            background = bgDrawable
            isClickable = true
            isFocusable = true
        }

        fun setVectorIcon(@DrawableRes resId: Int, tintArgb: Int) {
            setImageResource(resId)
            imageTintList = ColorStateList.valueOf(tintArgb)
        }

        fun setIconTint(tintArgb: Int) {
            imageTintList = ColorStateList.valueOf(tintArgb)
        }

        fun setFillColor(colorArgb: Int) {
            bgDrawable.setColor(colorArgb)
        }

        fun applyCornerRadiusForProgress() {
            val r = restingCornerRadiusPx + (pressedCornerRadiusPx - restingCornerRadiusPx) * pressProgress
            bgDrawable.cornerRadius = r.coerceAtLeast(0f)
        }
    }

    private val buttons = ArrayList<ExpressiveButton>()
    private var pressedIndex: Int = -1
    private var gapPx: Int = dp(8f).roundToInt()
    private var buttonHeightPx: Int = dp(48f).roundToInt()
    private var iconPaddingPx: Int = dp(11f).roundToInt()

    private val weightSprings = ArrayList<SpringAnimation>()
    private val pressSprings = ArrayList<SpringAnimation>()

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun addExpressiveButton(
        baseWeight: Float,
        @DrawableRes iconRes: Int,
        onClick: () -> Unit
    ): ExpressiveButton {
        val btn = ExpressiveButton(context, baseWeight)
        btn.setImageResource(iconRes)
        btn.setPadding(iconPaddingPx, iconPaddingPx, iconPaddingPx, iconPaddingPx)

        val index = buttons.size
        buttons.add(btn)
        addView(btn)

        val weightHolder = FloatValueHolder(baseWeight * SPRING_SCALE)
        val weightSpring = SpringAnimation(weightHolder).apply {
            spring = SpringForce(baseWeight * SPRING_SCALE).apply {
                dampingRatio = 0.68f
                stiffness = 560f
            }
            addUpdateListener { _, value, _ ->
                btn.currentWeight = (value / SPRING_SCALE).coerceAtLeast(0.45f)
                requestLayout()
            }
        }
        weightSprings.add(weightSpring)

        val pressHolder = FloatValueHolder(0f)
        val pressSpring = SpringAnimation(pressHolder).apply {
            spring = SpringForce(0f).apply {
                dampingRatio = 0.72f
                stiffness = 620f
            }
            addUpdateListener { _, value, _ ->
                val p = (value / SPRING_SCALE).coerceIn(0f, 1f)
                btn.pressProgress = p
                btn.applyCornerRadiusForProgress()
                btn.scaleY = 1f + 0.04f * p
                btn.scaleX = 1f
                if (btn.drawable != null) {
                    val padDelta = (iconPaddingPx * 0.16f * p).roundToInt()
                    val pad = (iconPaddingPx - padDelta).coerceAtLeast(dp(6f).roundToInt())
                    if (btn.paddingLeft != pad) {
                        btn.setPadding(pad, pad, pad, pad)
                    }
                }
            }
        }
        pressSprings.add(pressSpring)

        btn.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    setPressedButton(index)
                }
                MotionEvent.ACTION_UP -> {
                    val inside = event.x >= -dp(8f) && event.x <= v.width + dp(8f) &&
                        event.y >= -dp(8f) && event.y <= v.height + dp(8f)
                    clearPressedButton()
                    if (inside) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        v.performClick()
                    }
                    return@setOnTouchListener true
                }
                MotionEvent.ACTION_CANCEL -> {
                    clearPressedButton()
                }
            }
            false
        }

        btn.setOnClickListener { onClick() }
        return btn
    }

    fun updateMetrics(
        heightPx: Int,
        gapPx: Int,
        iconPaddingPx: Int
    ) {
        this.buttonHeightPx = heightPx
        this.gapPx = gapPx
        this.iconPaddingPx = iconPaddingPx
        for (btn in buttons) {
            btn.setPadding(iconPaddingPx, iconPaddingPx, iconPaddingPx, iconPaddingPx)
            btn.applyCornerRadiusForProgress()
        }
        requestLayout()
    }

    fun setPressedButton(index: Int) {
        if (pressedIndex == index) return
        pressedIndex = index
        animateTargets()
    }

    fun clearPressedButton() {
        if (pressedIndex == -1) return
        pressedIndex = -1
        animateTargets()
    }

    private fun animateTargets() {
        val visibleIndices = buttons.indices.filter { buttons[it].visibility == View.VISIBLE }
        if (visibleIndices.isEmpty()) return

        val posInVisible = visibleIndices.indexOf(pressedIndex)
        val hasLeftNeighbor = posInVisible > 0
        val hasRightNeighbor = posInVisible >= 0 && posInVisible < visibleIndices.lastIndex

        for (i in buttons.indices) {
            val btn = buttons[i]
            val targetW: Float
            val targetPress: Float

            if (pressedIndex < 0 || btn.visibility != View.VISIBLE) {
                targetW = btn.baseWeight
                targetPress = 0f
            } else if (i == pressedIndex) {
                val boost = if (visibleIndices.size > 1) 0.42f else 0f
                targetW = btn.baseWeight + boost
                targetPress = 1f
            } else {
                val vPos = visibleIndices.indexOf(i)
                val dist = abs(vPos - posInVisible)
                val shrink = when {
                    dist == 1 && hasLeftNeighbor && hasRightNeighbor -> 0.21f
                    dist == 1 -> 0.30f
                    visibleIndices.size > 2 -> 0.12f / max(1, visibleIndices.size - 2)
                    else -> 0f
                }
                targetW = (btn.baseWeight - shrink).coerceAtLeast(0.58f)
                targetPress = 0f
            }

            btn.targetWeight = targetW
            weightSprings[i].animateToFinalPosition(targetW * SPRING_SCALE)
            pressSprings[i].animateToFinalPosition(targetPress * SPRING_SCALE)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = buttonHeightPx + paddingTop + paddingBottom
        val visible = buttons.filter { it.visibility == View.VISIBLE }
        if (visible.isNotEmpty() && width > 0) {
            val totalGap = gapPx * (visible.size - 1)
            val availW = (width - paddingLeft - paddingRight - totalGap).coerceAtLeast(visible.size)
            val totalWeight = visible.sumOf { it.currentWeight.toDouble() }.toFloat().coerceAtLeast(0.01f)
            var usedW = 0
            visible.forEachIndexed { idx, btn ->
                val w = if (idx == visible.lastIndex) {
                    (availW - usedW).coerceAtLeast(1)
                } else {
                    (availW * (btn.currentWeight / totalWeight)).roundToInt().coerceAtLeast(1)
                }
                usedW += w
                btn.measure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(buttonHeightPx, MeasureSpec.EXACTLY)
                )
            }
        }
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val visible = buttons.filter { it.visibility == View.VISIBLE }
        var x = paddingLeft
        val top = paddingTop
        for (btn in visible) {
            val bw = btn.measuredWidth
            val bh = btn.measuredHeight
            btn.layout(x, top, x + bw, top + bh)
            x += bw + gapPx
        }
    }

    override fun onDetachedFromWindow() {
        for (s in weightSprings) s.cancel()
        for (s in pressSprings) s.cancel()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        private const val SPRING_SCALE = 1000f
    }
}
