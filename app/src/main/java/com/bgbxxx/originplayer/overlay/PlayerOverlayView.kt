package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.bgbxxx.originplayer.blur.ProgressiveBlurBackdropView
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.theme.PlayerPalette
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class PlayerOverlayView(
    context: Context,
    private val onDismissRequested: () -> Unit
) : FrameLayout(context) {

    private val backdropView = ProgressiveBlurBackdropView(context)
    private val edgeGlowView = View(context)
    private val cardContainer = LinearLayout(context)

    private val artView = ImageView(context)
    private val titleView = TextView(context)
    private val artistView = TextView(context)
    private val sourcePill = TextView(context)
    private val timeView = TextView(context)

    private val prevBtn = TextView(context)
    private val playPauseBtn = TextView(context)
    private val nextBtn = TextView(context)
    private val likeBtn = TextView(context)

    private val cardBg = GradientDrawable()
    private val sourcePillBg = GradientDrawable()
    private val prevBg = GradientDrawable()
    private val playBg = GradientDrawable()
    private val nextBg = GradientDrawable()
    private val likeBg = GradientDrawable()

    private var currentSettings: PlayerSettings = PlayerSettings()
    private var currentSession: MediaSessionSnapshot? = null
    private var currentIsLandscape: Boolean = false
    private var currentSpec: OverlayLayoutSpec? = null
    private var isDismissing: Boolean = false

    private var dragStartX = 0f
    private var dragStartY = 0f
    private var startedInsideCard = false
    private var draggingCard = false
    private var velocityTracker: VelocityTracker? = null

    private val touchSlopPx = dp(8f)
    private val tapDismissSlopPx = dp(22f)
    private val dismissVelocityPxPerSec = dp(340f)
    private val dismissMinDragPx = dp(44f)

    init {
        isClickable = true
        isFocusable = true

        // 1. Progressive blur backdrop fills whole overlay
        addView(
            backdropView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        // 2. Optional subtle right-edge glow
        addView(
            edgeGlowView,
            LayoutParams(dp(4f).roundToInt(), LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.END
            }
        )

        // 3. MD3E player card
        buildCardHierarchy()
        addView(cardContainer)
    }

    override fun onDetachedFromWindow() {
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    private fun isPointInsideCard(rawX: Float, rawY: Float): Boolean {
        val loc = IntArray(2)
        cardContainer.getLocationOnScreen(loc)
        val l = loc[0].toFloat()
        val t = loc[1].toFloat()
        return rawX >= l && rawX <= l + cardContainer.width &&
            rawY >= t && rawY <= t + cardContainer.height
    }

    private fun ensureVelocityTracker(): VelocityTracker {
        return velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (isDismissing) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartX = event.rawX
                dragStartY = event.rawY
                startedInsideCard = isPointInsideCard(event.rawX, event.rawY)
                draggingCard = false
                recycleVelocityTracker()
                ensureVelocityTracker().addMovement(event)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                ensureVelocityTracker().addMovement(event)
                val dx = event.rawX - dragStartX
                val dy = abs(event.rawY - dragStartY)
                if (dx > touchSlopPx && dx > dy * 0.85f) {
                    draggingCard = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!draggingCard) {
                    recycleVelocityTracker()
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isDismissing) return true
        ensureVelocityTracker().addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartX = event.rawX
                dragStartY = event.rawY
                startedInsideCard = isPointInsideCard(event.rawX, event.rawY)
                draggingCard = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragStartX
                val dy = abs(event.rawY - dragStartY)
                if (!draggingCard && dx > touchSlopPx && dx > dy * 0.85f) {
                    draggingCard = true
                }
                if (draggingCard) {
                    val tx = dx.coerceAtLeast(0f)
                    cardContainer.translationX = tx
                    val fadeRange = max(width * 0.65f, dp(180f))
                    alpha = (1f - (tx / fadeRange) * 0.65f).coerceIn(0.35f, 1f)
                    syncBackdropToCard()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val vt = velocityTracker
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                recycleVelocityTracker()

                if (draggingCard) {
                    draggingCard = false
                    val tx = cardContainer.translationX
                    val shouldDismiss = tx > cardContainer.width * 0.18f ||
                        tx > dismissMinDragPx ||
                        (vx > dismissVelocityPxPerSec && tx > dp(12f))
                    if (shouldDismiss) {
                        dismissAnimated()
                    } else {
                        animateCardToRest()
                    }
                } else if (!startedInsideCard) {
                    val dx = abs(event.rawX - dragStartX)
                    val dy = abs(event.rawY - dragStartY)
                    if (dx <= tapDismissSlopPx && dy <= tapDismissSlopPx) {
                        dismissAnimated()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                recycleVelocityTracker()
                if (draggingCard) {
                    draggingCard = false
                    animateCardToRest()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK &&
            event.action == android.view.KeyEvent.ACTION_UP
        ) {
            dismissAnimated()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun buildCardHierarchy() {
        cardContainer.orientation = LinearLayout.VERTICAL
        cardContainer.background = cardBg
        cardContainer.clipToPadding = false
        cardContainer.isClickable = true

        // Top row: album art + metadata
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        artView.scaleType = ImageView.ScaleType.CENTER_CROP
        artView.clipToOutline = true
        topRow.addView(artView)

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        sourcePill.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            background = sourcePillBg
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                MediaHubService.cycleSession()
            }
        }
        metaCol.addView(
            sourcePill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        titleView.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
        }
        metaCol.addView(titleView)

        artistView.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        metaCol.addView(artistView)

        topRow.addView(metaCol)
        cardContainer.addView(
            topRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Middle time row
        timeView.apply {
            maxLines = 1
            gravity = Gravity.START
        }
        cardContainer.addView(
            timeView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Bottom controls row
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun setupBtn(view: TextView, text: String, bg: GradientDrawable, onClick: () -> Unit) {
            view.text = text
            view.gravity = Gravity.CENTER
            view.typeface = Typeface.DEFAULT_BOLD
            view.background = bg
            view.setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }

        setupBtn(prevBtn, "⏮", prevBg) { MediaHubService.skipPrevious() }
        setupBtn(playPauseBtn, "▶", playBg) { MediaHubService.togglePlayPause() }
        setupBtn(nextBtn, "⏭", nextBg) { MediaHubService.skipNext() }
        setupBtn(likeBtn, "♥", likeBg) { MediaHubService.triggerLike() }

        controlsRow.addView(prevBtn)
        controlsRow.addView(playPauseBtn)
        controlsRow.addView(nextBtn)
        controlsRow.addView(likeBtn)

        cardContainer.addView(
            controlsRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Swipe-right dismissal is intercepted at root PlayerOverlayView
    }

    fun setBlurredBackground(bitmap: Bitmap?) {
        backdropView.setBlurredBackground(bitmap)
    }

    fun bindState(
        settings: PlayerSettings,
        session: MediaSessionSnapshot?,
        isLandscape: Boolean
    ) {
        currentSettings = settings
        currentSession = session
        currentIsLandscape = isLandscape

        val palette = PlayerThemeResolver.resolve(
            context = context,
            mode = settings.colorSourceMode,
            albumArt = session?.albumArt,
            custom = settings.toCustomColorConfig()
        )
        applyPalette(palette, session, settings)
        applyLayoutMetrics()
    }

    private fun applyPalette(
        palette: PlayerPalette,
        session: MediaSessionSnapshot?,
        settings: PlayerSettings
    ) {
        val scale = settings.scaleFactor
        backdropView.setThemeVeilColor(palette.veilArgb, palette.veilAlpha)

        cardBg.setColor(palette.surfaceIslandArgb)
        cardBg.cornerRadius = dp(28f * scale)
        cardBg.setStroke(dp(1.2f).roundToInt(), ColorUtils.setAlphaComponent(palette.accentArgb, 95))

        sourcePillBg.setColor(palette.surfacePillArgb)
        sourcePillBg.cornerRadius = dp(12f * scale)

        prevBg.setColor(palette.surfacePillArgb)
        nextBg.setColor(palette.surfacePillArgb)
        likeBg.setColor(palette.surfacePillArgb)

        playBg.setColor(palette.accentArgb)
        // MD3E morph: squircle when playing, circle when paused
        val isPlaying = session?.isPlaying == true
        playBg.cornerRadius = if (isPlaying) dp(16f * scale) else dp(28f * scale)

        sourcePill.setTextColor(palette.accentArgb)
        titleView.setTextColor(palette.onSurfaceArgb)
        artistView.setTextColor(palette.onSurfaceMutedArgb)
        timeView.setTextColor(palette.onSurfaceMutedArgb)

        prevBtn.setTextColor(palette.onSurfaceArgb)
        nextBtn.setTextColor(palette.onSurfaceArgb)
        likeBtn.setTextColor(palette.accentArgb)
        playPauseBtn.setTextColor(palette.onAccentArgb)

        if (settings.edgeGlowEnabled) {
            edgeGlowView.visibility = View.VISIBLE
            edgeGlowView.background = GradientDrawable(
                GradientDrawable.Orientation.RIGHT_LEFT,
                intArrayOf(
                    ColorUtils.setAlphaComponent(palette.accentArgb, 165),
                    Color.TRANSPARENT
                )
            )
        } else {
            edgeGlowView.visibility = View.GONE
        }

        if (session != null) {
            sourcePill.text = session.appLabel
            titleView.text = session.title
            artistView.text = session.artist
            playPauseBtn.text = if (session.isPlaying) "⏸" else "▶"
            likeBtn.visibility = if (session.hasLikeAction) View.VISIBLE else View.GONE

            val pos = formatDuration(session.currentEstimatedPositionMs())
            val dur = if (session.durationMs > 0L) formatDuration(session.durationMs) else "--:--"
            timeView.text = "$pos  /  $dur"

            if (session.albumArt != null) {
                artView.setImageBitmap(session.albumArt)
                artView.setBackgroundColor(Color.TRANSPARENT)
            } else {
                artView.setImageDrawable(null)
                artView.setBackgroundColor(palette.surfacePillArgb)
            }
        } else {
            sourcePill.text = "OriginPlayer"
            titleView.text = "Нет активного плеера"
            artistView.text = "Включи музыку в любом приложении"
            timeView.text = "0:00  /  0:00"
            playPauseBtn.text = "▶"
            likeBtn.visibility = View.GONE
            artView.setImageDrawable(null)
            artView.setBackgroundColor(palette.surfacePillArgb)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyLayoutMetrics()
    }

    private fun applyLayoutMetrics() {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val h = if (height > 0) height else resources.displayMetrics.heightPixels
        if (w <= 0 || h <= 0) return

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val bottomInset = wm?.currentWindowMetrics
            ?.windowInsets
            ?.getInsets(WindowInsets.Type.systemBars())
            ?.bottom ?: 0

        val spec = PlayerOverlayGeometry.compute(
            screenWidthPx = w,
            screenHeightPx = h,
            density = resources.displayMetrics.density,
            bottomInsetPx = bottomInset,
            scaleFactor = currentSettings.scaleFactor,
            isLandscape = currentIsLandscape
        )
        currentSpec = spec

        val scale = spec.scaleFactor
        val pad = dp(16f * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

        val cardLp = (cardContainer.layoutParams as? LayoutParams) ?: LayoutParams(0, 0)
        cardLp.width = spec.cardRect.width().roundToInt()
        cardLp.height = spec.cardRect.height().roundToInt()
        cardLp.gravity = Gravity.TOP or Gravity.START
        cardLp.leftMargin = spec.cardRect.left.roundToInt()
        cardLp.topMargin = spec.cardRect.top.roundToInt()
        cardContainer.layoutParams = cardLp

        val artSize = dp(60f * scale).roundToInt().coerceAtLeast(dp(44f).roundToInt())
        val artRadius = dp(16f * scale)
        artView.layoutParams = LinearLayout.LayoutParams(artSize, artSize).apply {
            marginEnd = dp(12f * scale).roundToInt()
        }
        artView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, artRadius)
            }
        }

        sourcePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)
        sourcePill.setPadding(
            dp(9f * scale).roundToInt(),
            dp(3f * scale).roundToInt(),
            dp(9f * scale).roundToInt(),
            dp(3f * scale).roundToInt()
        )
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * scale)
        (titleView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(4f * scale).roundToInt()
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * scale)

        timeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f * scale)
        (timeView.layoutParams as? LinearLayout.LayoutParams)?.apply {
            topMargin = dp(10f * scale).roundToInt()
            bottomMargin = dp(10f * scale).roundToInt()
        }

        // Enforce 44dp minimum touch target even at 0.75x scale
        val minTouch = dp(44f).roundToInt()
        val sideBtnSize = max(minTouch, dp(44f * scale).roundToInt())
        val playW = max(dp(56f).roundToInt(), dp(64f * scale).roundToInt())
        val playH = max(minTouch, dp(46f * scale).roundToInt())
        val btnGap = dp(8f * scale).roundToInt()

        prevBg.cornerRadius = sideBtnSize / 2f
        nextBg.cornerRadius = sideBtnSize / 2f
        likeBg.cornerRadius = sideBtnSize / 2f

        prevBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * scale)
        playPauseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * scale)
        nextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * scale)
        likeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * scale)

        prevBtn.layoutParams = LinearLayout.LayoutParams(sideBtnSize, sideBtnSize).apply { marginEnd = btnGap }
        playPauseBtn.layoutParams = LinearLayout.LayoutParams(playW, playH).apply { marginEnd = btnGap }
        nextBtn.layoutParams = LinearLayout.LayoutParams(sideBtnSize, sideBtnSize).apply { marginEnd = btnGap }
        likeBtn.layoutParams = LinearLayout.LayoutParams(sideBtnSize, sideBtnSize)

        syncBackdropToCard()
    }

    fun playEnterAnimation() {
        val startOffset = dp(140f)
        cardContainer.translationX = startOffset
        alpha = 0f
        animate().alpha(1f).setDuration(150L).start()

        SpringAnimation(cardContainer, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring.dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY
            spring.stiffness = 420f
            addUpdateListener { _, _, _ -> syncBackdropToCard() }
            start()
        }
    }

    private fun animateCardToRest() {
        animate().alpha(1f).setDuration(120L).start()
        SpringAnimation(cardContainer, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
            spring.stiffness = SpringForce.STIFFNESS_MEDIUM
            addUpdateListener { _, _, _ -> syncBackdropToCard() }
            start()
        }
    }

    fun dismissAnimated() {
        if (isDismissing) return
        isDismissing = true
        val targetX = max(cardContainer.width.toFloat(), dp(180f))
        cardContainer.animate().cancel()
        animate().cancel()
        cardContainer.animate()
            .translationX(targetX)
            .setDuration(140L)
            .setUpdateListener { syncBackdropToCard() }
            .start()
        animate()
            .alpha(0f)
            .setDuration(140L)
            .withEndAction { onDismissRequested() }
            .start()
    }

    private fun syncBackdropToCard() {
        val spec = currentSpec ?: return
        val tx = cardContainer.translationX
        val viewW = if (width > 0) width.toFloat() else spec.blurZoneRect.right
        val viewH = if (height > 0) height.toFloat() else spec.blurZoneRect.bottom
        val blurRight = if (spec.openRight) spec.cardRect.right + tx else viewW
        val blurBottom = if (spec.openBottom) spec.cardRect.bottom else viewH
        backdropView.updateContentZone(
            left = spec.cardRect.left + tx,
            top = spec.cardRect.top,
            right = blurRight,
            bottom = blurBottom,
            openLeft = spec.openLeft,
            openTop = spec.openTop,
            openRight = spec.openRight,
            openBottom = spec.openBottom,
            isFullWidth = spec.isFullWidth
        )
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "%d:%02d".format(min, sec)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}
