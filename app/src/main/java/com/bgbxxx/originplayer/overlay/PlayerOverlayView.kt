package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.bgbxxx.originplayer.R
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

    private val artContainer = FrameLayout(context)
    private val artView = ImageView(context)
    private val artPlaceholderIcon = ImageView(context)
    private val titleView = TextView(context)
    private val artistView = TextView(context)
    private val sourcePill = TextView(context)

    private val seekBar = WavySeekBarView(context) { fraction ->
        val dur = currentSession?.durationMs ?: 0L
        if (dur > 0L) {
            MediaHubService.seekTo((dur * fraction).toLong())
        }
    }
    private val posTimeView = TextView(context)
    private val durTimeView = TextView(context)

    private val buttonGroup = ExpressiveButtonGroup(context)
    private lateinit var prevBtn: ExpressiveButtonGroup.ExpressiveButton
    private lateinit var playPauseBtn: ExpressiveButtonGroup.ExpressiveButton
    private lateinit var nextBtn: ExpressiveButtonGroup.ExpressiveButton
    private lateinit var likeBtn: ExpressiveButtonGroup.ExpressiveButton

    private val cardBg = GradientDrawable()
    private val sourcePillBg = GradientDrawable()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var enterSpring: SpringAnimation? = null
    private var restSpring: SpringAnimation? = null

    private var currentSettings: PlayerSettings = PlayerSettings()
    private var currentSession: MediaSessionSnapshot? = null
    private var currentIsLandscape: Boolean = false
    private var currentSpec: OverlayLayoutSpec? = null
    private var isDismissing: Boolean = false
    private var enterPending: Boolean = false

    private var dragStartX = 0f
    private var dragStartY = 0f
    private var startedInsideCard = false
    private var draggingCard = false
    private var velocityTracker: VelocityTracker? = null

    private val touchSlopPx = dp(8f)
    private val tapDismissSlopPx = dp(22f)
    private val dismissVelocityPxPerSec = dp(320f)
    private val dismissMinDragPx = dp(40f)

    private val positionTicker = object : Runnable {
        override fun run() {
            refreshPlaybackProgress()
            if (isAttachedToWindow && !isDismissing) {
                mainHandler.postDelayed(this, 450L)
            }
        }
    }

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

    /**
     * Prepares invisible off-screen state BEFORE WindowManager.addView() so frame 0 never flashes.
     */
    fun prepareForEnter() {
        enterPending = true
        alpha = 0f
        cardContainer.translationX = dp(96f)
        cardContainer.scaleX = 0.96f
        cardContainer.scaleY = 0.96f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mainHandler.removeCallbacks(positionTicker)
        mainHandler.postDelayed(positionTicker, 450L)

        if (enterPending) {
            enterPending = false
            viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    viewTreeObserver.removeOnPreDrawListener(this)
                    startSilkyEnterAnimation()
                    return true
                }
            })
        }
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(positionTicker)
        enterSpring?.cancel()
        restSpring?.cancel()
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
                    buttonGroup.clearPressedButton()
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
                    buttonGroup.clearPressedButton()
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
                    val shouldDismiss = tx > cardContainer.width * 0.16f ||
                        tx > dismissMinDragPx ||
                        (vx > dismissVelocityPxPerSec && tx > dp(10f))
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            event.action == KeyEvent.ACTION_UP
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
        cardContainer.clipChildren = false
        cardContainer.isClickable = true

        // Top row: album art + metadata
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        artContainer.clipToOutline = true
        artView.scaleType = ImageView.ScaleType.CENTER_CROP
        artContainer.addView(
            artView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        artPlaceholderIcon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        artPlaceholderIcon.setImageResource(R.drawable.ic_md3_music_note)
        artContainer.addView(
            artPlaceholderIcon,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        topRow.addView(artContainer)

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

        // Middle: MD3E wavy seekbar + compact timestamps
        cardContainer.addView(
            seekBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(24f).roundToInt()
            )
        )

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        posTimeView.maxLines = 1
        durTimeView.maxLines = 1
        durTimeView.gravity = Gravity.END
        timeRow.addView(
            posTimeView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        timeRow.addView(
            durTimeView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        cardContainer.addView(
            timeRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Bottom: MD3E Expressive button group (vector icons only, expand-on-press / squeeze neighbors)
        prevBtn = buttonGroup.addExpressiveButton(
            baseWeight = 1.0f,
            iconRes = R.drawable.ic_md3_skip_previous
        ) { MediaHubService.skipPrevious() }

        playPauseBtn = buttonGroup.addExpressiveButton(
            baseWeight = 1.48f,
            iconRes = R.drawable.ic_md3_play
        ) { MediaHubService.togglePlayPause() }

        nextBtn = buttonGroup.addExpressiveButton(
            baseWeight = 1.0f,
            iconRes = R.drawable.ic_md3_skip_next
        ) { MediaHubService.skipNext() }

        likeBtn = buttonGroup.addExpressiveButton(
            baseWeight = 0.95f,
            iconRes = R.drawable.ic_md3_favorite
        ) { MediaHubService.triggerLike() }

        cardContainer.addView(
            buttonGroup,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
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

        sourcePill.setTextColor(palette.accentArgb)
        titleView.setTextColor(palette.onSurfaceArgb)
        artistView.setTextColor(palette.onSurfaceMutedArgb)
        posTimeView.setTextColor(palette.onSurfaceMutedArgb)
        durTimeView.setTextColor(palette.onSurfaceMutedArgb)

        seekBar.setColors(palette.accentArgb, palette.onSurfaceMutedArgb)

        // Button fills & vector icon tints
        prevBtn.setFillColor(palette.surfacePillArgb)
        prevBtn.setIconTint(palette.onSurfaceArgb)

        nextBtn.setFillColor(palette.surfacePillArgb)
        nextBtn.setIconTint(palette.onSurfaceArgb)

        likeBtn.setFillColor(palette.surfacePillArgb)
        likeBtn.setIconTint(palette.accentArgb)

        playPauseBtn.setFillColor(palette.accentArgb)
        val isPlaying = session?.isPlaying == true
        playPauseBtn.setVectorIcon(
            if (isPlaying) R.drawable.ic_md3_pause else R.drawable.ic_md3_play,
            palette.onAccentArgb
        )

        artContainer.setBackgroundColor(palette.surfacePillArgb)
        artPlaceholderIcon.imageTintList = ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(palette.accentArgb, 180)
        )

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
            likeBtn.visibility = if (session.hasLikeAction) View.VISIBLE else View.GONE

            if (session.albumArt != null) {
                artView.setImageBitmap(session.albumArt)
                artView.visibility = View.VISIBLE
                artPlaceholderIcon.visibility = View.GONE
            } else {
                artView.setImageDrawable(null)
                artView.visibility = View.GONE
                artPlaceholderIcon.visibility = View.VISIBLE
            }
        } else {
            sourcePill.text = "OriginPlayer"
            titleView.text = "Нет активного плеера"
            artistView.text = "Включи музыку в любом приложении"
            likeBtn.visibility = View.GONE
            artView.setImageDrawable(null)
            artView.visibility = View.GONE
            artPlaceholderIcon.visibility = View.VISIBLE
        }

        refreshPlaybackProgress()
    }

    private fun refreshPlaybackProgress() {
        val session = currentSession
        if (session == null) {
            posTimeView.text = "0:00"
            durTimeView.text = "0:00"
            seekBar.setPlaybackState(0f, playing = false, canSeek = false)
            return
        }
        val pos = session.currentEstimatedPositionMs()
        val dur = session.durationMs
        posTimeView.text = formatDuration(pos)
        durTimeView.text = if (dur > 0L) formatDuration(dur) else "--:--"
        val frac = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        seekBar.setPlaybackState(frac, playing = session.isPlaying, canSeek = dur > 0L)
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
        val pad = dp(15f * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

        val cardLp = (cardContainer.layoutParams as? LayoutParams) ?: LayoutParams(0, 0)
        cardLp.width = spec.cardRect.width().roundToInt()
        cardLp.height = spec.cardRect.height().roundToInt()
        cardLp.gravity = Gravity.TOP or Gravity.START
        cardLp.leftMargin = spec.cardRect.left.roundToInt()
        cardLp.topMargin = spec.cardRect.top.roundToInt()
        cardContainer.layoutParams = cardLp

        val artSize = dp(58f * scale).roundToInt().coerceAtLeast(dp(44f).roundToInt())
        val artRadius = dp(16f * scale)
        artContainer.layoutParams = LinearLayout.LayoutParams(artSize, artSize).apply {
            marginEnd = dp(12f * scale).roundToInt()
        }
        val artIconPad = dp(14f * scale).roundToInt()
        artPlaceholderIcon.setPadding(artIconPad, artIconPad, artIconPad, artIconPad)
        artContainer.outlineProvider = object : ViewOutlineProvider() {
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
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f * scale)
        (titleView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(4f * scale).roundToInt()
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * scale)

        (seekBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
            height = dp(24f * scale).roundToInt().coerceAtLeast(dp(20f).roundToInt())
            topMargin = dp(10f * scale).roundToInt()
        }
        posTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        durTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)

        // Button group metrics (minimum 44dp touch height)
        val btnH = max(dp(44f).roundToInt(), dp(48f * scale).roundToInt())
        val btnGap = dp(8f * scale).roundToInt()
        val iconPad = dp(11f * scale).roundToInt().coerceAtLeast(dp(8f).roundToInt())
        (buttonGroup.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10f * scale).roundToInt()

        val pillRadius = btnH / 2f
        val pressedRadius = dp(12f * scale)
        val isPlaying = currentSession?.isPlaying == true

        prevBtn.restingCornerRadiusPx = pillRadius
        prevBtn.pressedCornerRadiusPx = pressedRadius
        nextBtn.restingCornerRadiusPx = pillRadius
        nextBtn.pressedCornerRadiusPx = pressedRadius
        likeBtn.restingCornerRadiusPx = pillRadius
        likeBtn.pressedCornerRadiusPx = pressedRadius

        playPauseBtn.restingCornerRadiusPx = if (isPlaying) dp(16f * scale) else pillRadius
        playPauseBtn.pressedCornerRadiusPx = dp(11f * scale)

        buttonGroup.updateMetrics(heightPx = btnH, gapPx = btnGap, iconPaddingPx = iconPad)

        syncBackdropToCard()
    }

    /**
     * Single Choreographer-synced spring (0 -> 1000) driving translation, scale, alpha and blur
     * with hardware-composited card layer and zero per-frame allocations.
     */
    private fun startSilkyEnterAnimation() {
        enterSpring?.cancel()
        val startOffset = dp(96f)
        cardContainer.setLayerType(LAYER_TYPE_HARDWARE, null)
        cardContainer.translationX = startOffset
        cardContainer.scaleX = 0.96f
        cardContainer.scaleY = 0.96f
        alpha = 0f
        syncBackdropToCard()

        val holder = FloatValueHolder(0f)
        enterSpring = SpringAnimation(holder).apply {
            spring = SpringForce(1000f).apply {
                dampingRatio = 0.80f
                stiffness = 460f
            }
            addUpdateListener { _, value, _ ->
                val p = (value / 1000f).coerceIn(0f, 1.15f)
                val easedAlpha = (p / 0.38f).coerceIn(0f, 1f)
                alpha = easedAlpha
                cardContainer.translationX = startOffset * (1f - p)
                val s = 0.96f + 0.04f * p.coerceIn(0f, 1f)
                cardContainer.scaleX = s
                cardContainer.scaleY = s
                syncBackdropToCard()
            }
            addEndListener { _, _, _, _ ->
                cardContainer.setLayerType(LAYER_TYPE_NONE, null)
                alpha = 1f
                cardContainer.translationX = 0f
                cardContainer.scaleX = 1f
                cardContainer.scaleY = 1f
                syncBackdropToCard()
            }
            start()
        }
    }

    private fun animateCardToRest() {
        restSpring?.cancel()
        animate().alpha(1f).setDuration(120L).start()
        restSpring = SpringAnimation(cardContainer, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
            spring.stiffness = SpringForce.STIFFNESS_MEDIUM
            addUpdateListener { _, _, _ -> syncBackdropToCard() }
            start()
        }
    }

    fun dismissAnimated() {
        if (isDismissing) return
        isDismissing = true
        enterSpring?.cancel()
        restSpring?.cancel()
        cardContainer.setLayerType(LAYER_TYPE_HARDWARE, null)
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
            .withEndAction {
                cardContainer.setLayerType(LAYER_TYPE_NONE, null)
                onDismissRequested()
            }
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
