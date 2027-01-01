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
        var iconPaddingScale: Float = 1.0f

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
    private val touchHitSlopPx: Float = dp(8f)

    var iconOnlyMode: Boolean = false

    private val weightSprings = ArrayList<SpringAnimation>()
    private val pressSprings = ArrayList<SpringAnimation>()
    private val activeHoldCancelers = ArrayList<() -> Unit>()

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun addExpressiveButton(
        baseWeight: Float,
        @DrawableRes iconRes: Int,
        onHoldStart: (() -> Boolean)? = null,
        onHoldTick: (() -> Unit)? = null,
        onHoldEnd: ((committed: Boolean) -> Unit)? = null,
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
                if (iconOnlyMode) {
                    val s = 1f - 0.14f * p
                    btn.scaleX = s
                    btn.scaleY = s
                    btn.alpha = 1f - 0.25f * p
                } else {
                    btn.applyCornerRadiusForProgress()
                    btn.scaleY = 1f + 0.045f * p
                    btn.scaleX = 1f
                    btn.alpha = 1f
                }
            }
        }
        pressSprings.add(pressSpring)

        var touchInside = false
        var holdActive = false
        val holdRepeatRunnable = object : Runnable {
            override fun run() {
                if (!holdActive || !btn.isAttachedToWindow) return
                onHoldTick?.invoke()
                btn.postDelayed(this, HOLD_REPEAT_INTERVAL_MS)
            }
        }
        val holdStartRunnable = Runnable {
            if (!touchInside || !btn.isAttachedToWindow || onHoldStart == null) return@Runnable
            if (onHoldStart()) {
                holdActive = true
                btn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onHoldTick?.invoke()
                btn.postDelayed(holdRepeatRunnable, HOLD_REPEAT_INTERVAL_MS)
            }
        }
        val cancelHold: (Boolean) -> Unit = { commit ->
            btn.removeCallbacks(holdStartRunnable)
            btn.removeCallbacks(holdRepeatRunnable)
            if (holdActive) {
                holdActive = false
                onHoldEnd?.invoke(commit)
            }
        }
        if (onHoldStart != null) {
            activeHoldCancelers.add { cancelHold(false) }
        }

        btn.setOnTouchListener { v, event ->
            val inside = event.x >= -touchHitSlopPx && event.x <= v.width + touchHitSlopPx &&
                event.y >= -touchHitSlopPx && event.y <= v.height + touchHitSlopPx
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchInside = true
                    cancelHold(false)
                    setPressedButton(index)
                    if (onHoldStart != null) {
                        v.postDelayed(holdStartRunnable, HOLD_TRIGGER_DELAY_MS)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (touchInside && !inside) {
                        touchInside = false
                        cancelHold(true)
                        clearPressedButton()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val wasHolding = holdActive
                    val shouldClick = !wasHolding && touchInside && inside
                    touchInside = false
                    cancelHold(true)
                    clearPressedButton()
                    if (shouldClick) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        v.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchInside = false
                    cancelHold(false)
                    clearPressedButton()
                    true
                }
                else -> false
            }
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
        for (i in 0 until buttons.size) {
            val btn = buttons[i]
            val p = (iconPaddingPx * btn.iconPaddingScale).roundToInt().coerceAtLeast(dp(4f).roundToInt())
            btn.setPadding(p, p, p, p)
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
        var visibleCount = 0
        var posInVisible = -1
        for (i in 0 until buttons.size) {
            if (buttons[i].visibility == View.VISIBLE) {
                if (i == pressedIndex) posInVisible = visibleCount
                visibleCount++
            }
        }
        if (visibleCount == 0) return

        // If the currently pressed button became GONE (e.g. track changed to one without like), reset cleanly
        if (pressedIndex >= 0 && posInVisible < 0) {
            pressedIndex = -1
        }

        val hasLeftNeighbor = posInVisible > 0
        val hasRightNeighbor = posInVisible >= 0 && posInVisible < visibleCount - 1

        var vPos = 0
        for (i in 0 until buttons.size) {
            val btn = buttons[i]
            val isVisible = btn.visibility == View.VISIBLE
            val targetW: Float
            val targetPress: Float

            if (pressedIndex < 0 || !isVisible) {
                targetW = btn.baseWeight
                targetPress = 0f
            } else if (i == pressedIndex) {
                val boost = if (!iconOnlyMode && visibleCount > 1) 0.42f else 0f
                targetW = btn.baseWeight + boost
                targetPress = 1f
            } else {
                val dist = abs(vPos - posInVisible)
                val shrink = if (iconOnlyMode) {
                    0f
                } else {
                    when {
                        dist == 1 && hasLeftNeighbor && hasRightNeighbor -> 0.21f
                        dist == 1 -> 0.30f
                        visibleCount > 2 -> 0.12f / max(1, visibleCount - 2)
                        else -> 0f
                    }
                }
                targetW = (btn.baseWeight - shrink).coerceAtLeast(0.58f)
                targetPress = 0f
            }

            if (isVisible) vPos++
            btn.targetWeight = targetW
            weightSprings[i].animateToFinalPosition(targetW * SPRING_SCALE)
            pressSprings[i].animateToFinalPosition(targetPress * SPRING_SCALE)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = buttonHeightPx + paddingTop + paddingBottom

        var visibleCount = 0
        var totalWeight = 0.0
        for (i in 0 until buttons.size) {
            val btn = buttons[i]
            if (btn.visibility == View.VISIBLE) {
                visibleCount++
                totalWeight += btn.currentWeight.toDouble()
            }
        }

        if (visibleCount > 0 && width > 0) {
            val totalGap = gapPx * (visibleCount - 1)
            val availW = (width - paddingLeft - paddingRight - totalGap).coerceAtLeast(visibleCount)
            val safeWeight = totalWeight.toFloat().coerceAtLeast(0.01f)
            var usedW = 0
            var seen = 0
            val heightSpec = MeasureSpec.makeMeasureSpec(buttonHeightPx, MeasureSpec.EXACTLY)
            for (i in 0 until buttons.size) {
                val btn = buttons[i]
                if (btn.visibility != View.VISIBLE) continue
                seen++
                val w = if (seen == visibleCount) {
                    (availW - usedW).coerceAtLeast(1)
                } else {
                    (availW * (btn.currentWeight / safeWeight)).roundToInt().coerceAtLeast(1)
                }
                usedW += w
                btn.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightSpec)
            }
        }
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var x = paddingLeft
        val top = paddingTop
        for (i in 0 until buttons.size) {
            val btn = buttons[i]
            if (btn.visibility != View.VISIBLE) continue
            val bw = btn.measuredWidth
            val bh = btn.measuredHeight
            btn.layout(x, top, x + bw, top + bh)
            x += bw + gapPx
        }
    }

    override fun onDetachedFromWindow() {
        for (i in 0 until activeHoldCancelers.size) activeHoldCancelers[i]()
        for (i in 0 until weightSprings.size) weightSprings[i].cancel()
        for (i in 0 until pressSprings.size) pressSprings[i].cancel()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        private const val SPRING_SCALE = 1000f
        private const val HOLD_TRIGGER_DELAY_MS = 360L
        private const val HOLD_REPEAT_INTERVAL_MS = 180L
    }
}
