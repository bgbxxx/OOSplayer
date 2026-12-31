package com.bgbxxx.originplayer.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.theme.PlayerPalette
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure View MD3E player content hosted directly inside the unified blur Dialog window.
 * Exposes `windowBackgroundDrawable` so DecorView clips BackgroundBlurDrawable to the
 * exact card rounded rect — blur and card stay locked 1:1 during enter, drag, and dismiss.
 */
class PlayerOverlayView(
    context: Context,
    private val edgeSide: EdgeSide,
    private val dismissTravelPx: Float,
    private val onDragChanged: (offsetOutwardPx: Float, windowAlpha: Float) -> Unit,
    private val onDismissStarted: () -> Unit,
    private val onDismissFinished: () -> Unit
) : FrameLayout(context) {

    private val outwardSign: Float = if (edgeSide == EdgeSide.LEFT) -1f else 1f

    private val cardContainer = LinearLayout(context)

    private val artContainer = FrameLayout(context)
    private val artPreviousView = ImageView(context)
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

    private val cardBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
    }
    val windowBackgroundDrawable: GradientDrawable = cardBg

    private val sourcePillBg = GradientDrawable()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var snapBackAnimator: ValueAnimator? = null
    private var dismissAnimator: ValueAnimator? = null
    private var cardBgColorAnimator: ValueAnimator? = null
    private var dismissCancelledByDetach: Boolean = false

    private var currentSettings: PlayerSettings = PlayerSettings()
    private var currentSession: MediaSessionSnapshot? = null
    private var currentPalette: PlayerPalette? = null
    private var currentSurfaceColorArgb: Int? = null
    private var lastDisplayedArtIdentity: Long = 0L
    private var lastDisplayedArtBitmap: Bitmap? = null
    private var liveBlurActive: Boolean = true
    private var layoutInitialized: Boolean = false
    private var isDismissing: Boolean = false

    private var optimisticLikeTarget: Boolean? = null
    private var optimisticLikeTrackKey: String? = null
    private val optimisticLikeRevertRunnable = Runnable {
        if (optimisticLikeTarget != null) {
            optimisticLikeTarget = null
            optimisticLikeTrackKey = null
            currentPalette?.let { pal ->
                applyLikeButtonStyle(pal, currentSession?.isLiked == true)
            }
        }
    }

    private val autoHideRunnable = Runnable {
        if (isAttachedToWindow && !isDismissing && !draggingCard) {
            animateDismiss(0f)
        }
    }

    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var currentDragOffsetOutward = 0f
    private var currentWindowAlpha = 1f
    private var draggingCard = false

    // Screen-space (rawX) velocity ring buffer — immune to window lp.x movement during drag.
    private val velSamplesX = FloatArray(VELOCITY_RING_SIZE)
    private val velSamplesTimeMs = LongArray(VELOCITY_RING_SIZE)
    private var velSampleCount = 0
    private var velSampleHead = 0

    private val touchSlopPx = dp(8f)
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
        isFocusable = false
        setBackgroundColor(Color.TRANSPARENT)

        buildCardHierarchy()
        addView(
            cardContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mainHandler.removeCallbacks(positionTicker)
        mainHandler.postDelayed(positionTicker, 450L)
        rescheduleAutoHide()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(positionTicker)
        mainHandler.removeCallbacks(optimisticLikeRevertRunnable)
        mainHandler.removeCallbacks(autoHideRunnable)
        optimisticLikeTarget = null
        optimisticLikeTrackKey = null
        snapBackAnimator?.cancel()
        snapBackAnimator = null
        cardBgColorAnimator?.cancel()
        cardBgColorAnimator = null
        artView.animate().cancel()
        dismissCancelledByDetach = true
        dismissAnimator?.cancel()
        dismissAnimator = null
        resetRawVelocity()
        super.onDetachedFromWindow()
    }

    private fun rescheduleAutoHide() {
        mainHandler.removeCallbacks(autoHideRunnable)
        val sec = currentSettings.autoHideSeconds
        if (sec > 0 && isAttachedToWindow && !isDismissing) {
            mainHandler.postDelayed(autoHideRunnable, sec * 1000L)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> mainHandler.removeCallbacks(autoHideRunnable)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> rescheduleAutoHide()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun resetRawVelocity() {
        velSampleCount = 0
        velSampleHead = 0
    }

    private fun recordRawVelocitySample(rawX: Float, eventTimeMs: Long) {
        if (velSampleCount > 0) {
            val prevIdx = (velSampleHead - 1 + VELOCITY_RING_SIZE) % VELOCITY_RING_SIZE
            if (velSamplesTimeMs[prevIdx] == eventTimeMs) {
                velSamplesX[prevIdx] = rawX
                return
            }
        }
        velSamplesX[velSampleHead] = rawX
        velSamplesTimeMs[velSampleHead] = eventTimeMs
        velSampleHead = (velSampleHead + 1) % VELOCITY_RING_SIZE
        if (velSampleCount < VELOCITY_RING_SIZE) {
            velSampleCount++
        }
    }

    private fun computeRawVelocityPxPerSec(nowMs: Long): Float {
        if (velSampleCount < 2) return 0f
        val newestIdx = (velSampleHead - 1 + VELOCITY_RING_SIZE) % VELOCITY_RING_SIZE
        val newestTime = velSamplesTimeMs[newestIdx]
        if (nowMs - newestTime > 120L) return 0f
        val newestX = velSamplesX[newestIdx]

        var refIdx = -1
        for (back in 1 until velSampleCount) {
            val idx = (newestIdx - back + VELOCITY_RING_SIZE) % VELOCITY_RING_SIZE
            val dt = newestTime - velSamplesTimeMs[idx]
            if (dt > 110L) break
            refIdx = idx
            if (dt >= 45L) break
        }
        if (refIdx < 0) return 0f

        val dtMs = newestTime - velSamplesTimeMs[refIdx]
        if (dtMs < 8L) return 0f
        return (newestX - velSamplesX[refIdx]) * 1000f / dtMs.toFloat()
    }

    private fun resolveDismissTravelPx(): Float =
        max(dismissTravelPx, max(width.toFloat() + dp(16f), dp(220f)))

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            animateDismiss(0f)
            return true
        }
        if (isDismissing) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                snapBackAnimator?.cancel()
                dragStartRawX = event.rawX - currentDragOffsetOutward * outwardSign
                dragStartRawY = event.rawY
                draggingCard = false
                resetRawVelocity()
                recordRawVelocitySample(event.rawX, event.eventTime)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                recordRawVelocitySample(event.rawX, event.eventTime)
                val outwardDx = (event.rawX - dragStartRawX) * outwardSign
                val dy = abs(event.rawY - dragStartRawY)
                if (outwardDx > touchSlopPx && outwardDx > dy * 0.85f) {
                    buttonGroup.clearPressedButton()
                    draggingCard = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!draggingCard) {
                    resetRawVelocity()
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            animateDismiss(0f)
            return true
        }
        if (isDismissing) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                snapBackAnimator?.cancel()
                dragStartRawX = event.rawX - currentDragOffsetOutward * outwardSign
                dragStartRawY = event.rawY
                draggingCard = false
                resetRawVelocity()
                recordRawVelocitySample(event.rawX, event.eventTime)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                recordRawVelocitySample(event.rawX, event.eventTime)
                val outwardDx = (event.rawX - dragStartRawX) * outwardSign
                val dy = abs(event.rawY - dragStartRawY)
                if (!draggingCard && outwardDx > touchSlopPx && outwardDx > dy * 0.85f) {
                    buttonGroup.clearPressedButton()
                    draggingCard = true
                }
                if (draggingCard) {
                    val travel = resolveDismissTravelPx()
                    val tx = outwardDx.coerceIn(0f, travel)
                    val dragFrac = (tx / travel).coerceIn(0f, 1f)
                    currentDragOffsetOutward = tx
                    currentWindowAlpha = (1f - dragFrac * dragFrac * 0.75f).coerceIn(0.25f, 1f)
                    onDragChanged(currentDragOffsetOutward, currentWindowAlpha)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                recordRawVelocitySample(event.rawX, event.eventTime)
                val outwardVx = computeRawVelocityPxPerSec(event.eventTime) * outwardSign
                resetRawVelocity()

                if (draggingCard) {
                    draggingCard = false
                    val tx = currentDragOffsetOutward
                    val shouldDismiss = tx > width * 0.16f ||
                        tx > dismissMinDragPx ||
                        (outwardVx > dismissVelocityPxPerSec && tx > dp(10f))
                    if (shouldDismiss) {
                        animateDismiss(outwardVx.coerceAtLeast(0f))
                    } else {
                        animateSnapBack()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                resetRawVelocity()
                if (draggingCard) {
                    draggingCard = false
                    animateSnapBack()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /**
     * Single continuous velocity-matched exit maneuver for ALL close paths
     * (fast flick, slow drag release, tap/swipe outside, auto-hide, opening player app).
     */
    fun animateDismiss(initialVelocityPxPerSec: Float = 0f) {
        if (isDismissing) return
        isDismissing = true
        draggingCard = false
        buttonGroup.clearPressedButton()
        snapBackAnimator?.cancel()
        snapBackAnimator = null
        mainHandler.removeCallbacks(positionTicker)
        mainHandler.removeCallbacks(autoHideRunnable)
        onDismissStarted()

        val targetX = resolveDismissTravelPx()
        val startX = currentDragOffsetOutward.coerceIn(0f, targetX)
        val startAlpha = currentWindowAlpha.coerceIn(0f, 1f)
        val dist = (targetX - startX).coerceAtLeast(0f)

        if (dist <= dp(2f) || startAlpha <= 0.02f) {
            currentDragOffsetOutward = targetX
            currentWindowAlpha = 0f
            onDragChanged(targetX, 0f)
            onDismissFinished()
            return
        }

        val v0 = initialVelocityPxPerSec.coerceAtLeast(0f)
        val baseDurationSec = (0.185f * sqrt((dist / targetX).coerceIn(0.05f, 1f)))
            .coerceIn(0.11f, 0.19f)
        val durationSec = if (v0 > 1f) {
            val velDurationSec = (1.35f * dist) / v0
            min(baseDurationSec, velDurationSec).coerceAtLeast(0.032f)
        } else {
            baseDurationSec
        }

        val accel = 2f * (dist - v0 * durationSec) / (durationSec * durationSec)
        val durationMs = (durationSec * 1000f).roundToInt().coerceAtLeast(32).toLong()

        dismissCancelledByDetach = false
        dismissAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val u = anim.animatedValue as Float
                val t = u * durationSec
                val x = (startX + v0 * t + 0.5f * accel * t * t).coerceIn(startX, targetX)
                val alpha = (startAlpha * (1f - u * u)).coerceIn(0f, 1f)
                currentDragOffsetOutward = x
                currentWindowAlpha = alpha
                onDragChanged(x, alpha)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    dismissAnimator = null
                    if (!dismissCancelledByDetach) {
                        currentDragOffsetOutward = targetX
                        currentWindowAlpha = 0f
                        onDragChanged(targetX, 0f)
                        onDismissFinished()
                    }
                }
            })
            start()
        }
    }

    private fun animateSnapBack() {
        snapBackAnimator?.cancel()
        val startTx = currentDragOffsetOutward
        val startAlpha = currentWindowAlpha
        if (startTx <= 0.5f && startAlpha >= 0.99f) {
            currentDragOffsetOutward = 0f
            currentWindowAlpha = 1f
            onDragChanged(0f, 1f)
            return
        }
        snapBackAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                currentDragOffsetOutward = startTx * f
                currentWindowAlpha = 1f - (1f - startAlpha) * f
                onDragChanged(currentDragOffsetOutward, currentWindowAlpha)
            }
            start()
        }
    }

    private fun openActivePlayerApp() {
        val session = currentSession ?: return
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (MediaHubService.openPlayerApp(context, session.packageName)) {
            animateDismiss(0f)
        }
    }

    private fun buildCardHierarchy() {
        cardContainer.orientation = LinearLayout.VERTICAL
        cardContainer.background = null
        cardContainer.clipToPadding = false
        cardContainer.clipChildren = false
        cardContainer.isClickable = true

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        artContainer.clipToOutline = true
        artContainer.isClickable = true
        artContainer.setOnClickListener { openActivePlayerApp() }

        artPreviousView.scaleType = ImageView.ScaleType.CENTER_CROP
        artPreviousView.visibility = View.GONE
        artContainer.addView(
            artPreviousView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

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
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isHorizontallyScrolling = true
            isSelected = true
            isFocusable = false
            isFocusableInTouchMode = false
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { openActivePlayerApp() }
        }
        metaCol.addView(titleView)

        artistView.apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isHorizontallyScrolling = true
            isSelected = true
            isFocusable = false
            isFocusableInTouchMode = false
            setOnClickListener { openActivePlayerApp() }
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
            iconRes = R.drawable.ic_md3_favorite_border
        ) { handleLikeClick() }

        cardContainer.addView(
            buttonGroup,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    fun bindState(
        settings: PlayerSettings,
        session: MediaSessionSnapshot?,
        sessionIndex: Int = 1,
        sessionCount: Int = 1,
        liveBlurActive: Boolean = true
    ) {
        val layoutDirty = !layoutInitialized ||
            currentSettings.scaleFactor != settings.scaleFactor ||
            (currentSession?.isPlaying != session?.isPlaying) ||
            (currentSession?.hasLikeAction != session?.hasLikeAction)
        val autoHideChanged = currentSettings.autoHideSeconds != settings.autoHideSeconds

        currentSettings = settings
        currentSession = session
        this.liveBlurActive = liveBlurActive
        reconcileOptimisticLike(session)

        val palette = PlayerThemeResolver.resolve(
            context = context,
            mode = settings.colorSourceMode,
            albumArt = session?.albumArt,
            custom = settings.toCustomColorConfig()
        )
        currentPalette = palette
        applyPalette(palette, session, sessionIndex, sessionCount, settings)
        if (layoutDirty) {
            applyLayoutMetrics()
        }
        if (autoHideChanged) {
            rescheduleAutoHide()
        }
    }

    private fun updateCardBackgroundColor(targetColor: Int) {
        val prevColor = currentSurfaceColorArgb
        if (prevColor == null) {
            currentSurfaceColorArgb = targetColor
            cardBg.setColor(targetColor)
            cardBg.invalidateSelf()
            return
        }
        if (prevColor == targetColor) return
        cardBgColorAnimator?.cancel()
        cardBgColorAnimator = ValueAnimator.ofObject(ArgbEvaluator(), prevColor, targetColor).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val c = anim.animatedValue as Int
                currentSurfaceColorArgb = c
                cardBg.setColor(c)
                cardBg.invalidateSelf()
            }
            start()
        }
    }

    private fun updateAlbumArt(bitmap: Bitmap?) {
        val nextIdentity = if (bitmap != null && !bitmap.isRecycled) {
            (System.identityHashCode(bitmap).toLong() shl 32) xor bitmap.generationId.toLong()
        } else {
            0L
        }
        if (nextIdentity == lastDisplayedArtIdentity &&
            ((bitmap != null && artView.visibility == View.VISIBLE) ||
                (bitmap == null && artPlaceholderIcon.visibility == View.VISIBLE))
        ) {
            return
        }

        val prevBitmap = lastDisplayedArtBitmap
        val animateCrossfade = layoutInitialized && isAttachedToWindow &&
            prevBitmap != null && !prevBitmap.isRecycled && bitmap != null && !bitmap.isRecycled

        lastDisplayedArtIdentity = nextIdentity
        lastDisplayedArtBitmap = bitmap
        artView.animate().cancel()

        if (bitmap != null && !bitmap.isRecycled) {
            if (animateCrossfade) {
                artPreviousView.setImageBitmap(prevBitmap)
                artPreviousView.visibility = View.VISIBLE
                artView.setImageBitmap(bitmap)
                artView.alpha = 0f
                artView.visibility = View.VISIBLE
                artPlaceholderIcon.visibility = View.GONE
                artView.animate()
                    .alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        artPreviousView.setImageDrawable(null)
                        artPreviousView.visibility = View.GONE
                    }
                    .start()
            } else {
                artPreviousView.setImageDrawable(null)
                artPreviousView.visibility = View.GONE
                artView.alpha = 1f
                artView.setImageBitmap(bitmap)
                artView.visibility = View.VISIBLE
                artPlaceholderIcon.visibility = View.GONE
            }
        } else {
            artPreviousView.setImageDrawable(null)
            artPreviousView.visibility = View.GONE
            artView.alpha = 1f
            artView.setImageDrawable(null)
            artView.visibility = View.GONE
            artPlaceholderIcon.visibility = View.VISIBLE
        }
    }

    private fun applyPalette(
        palette: PlayerPalette,
        session: MediaSessionSnapshot?,
        sessionIndex: Int,
        sessionCount: Int,
        settings: PlayerSettings
    ) {
        val scale = settings.scaleFactor.coerceIn(0.75f, 1.25f)

        val surfaceAlpha = if (liveBlurActive) 196 else 234
        val targetSurface = ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, surfaceAlpha)
        cardBg.cornerRadius = dp(28f * scale)
        cardBg.setStroke(dp(1.2f).roundToInt(), ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 72))
        updateCardBackgroundColor(targetSurface)

        sourcePillBg.setColor(palette.surfacePillArgb)
        sourcePillBg.cornerRadius = dp(12f * scale)

        sourcePill.setTextColor(palette.accentArgb)
        titleView.setTextColor(palette.onSurfaceArgb)
        artistView.setTextColor(palette.onSurfaceMutedArgb)
        posTimeView.setTextColor(palette.onSurfaceMutedArgb)
        durTimeView.setTextColor(palette.onSurfaceMutedArgb)

        seekBar.setColors(palette.accentArgb, palette.onSurfaceMutedArgb)

        prevBtn.setFillColor(palette.surfacePillArgb)
        prevBtn.setIconTint(palette.onSurfaceArgb)

        nextBtn.setFillColor(palette.surfacePillArgb)
        nextBtn.setIconTint(palette.onSurfaceArgb)

        applyLikeButtonStyle(palette, resolveDisplayedLiked(session))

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

        if (session != null) {
            sourcePill.text = if (sessionCount > 1) {
                "${session.appLabel} · $sessionIndex/$sessionCount"
            } else {
                session.appLabel
            }
            if (titleView.text != session.title) {
                titleView.text = session.title
                titleView.isSelected = true
            }
            if (artistView.text != session.artist) {
                artistView.text = session.artist
                artistView.isSelected = true
            }
            likeBtn.visibility = if (session.hasLikeAction) View.VISIBLE else View.GONE
            updateAlbumArt(session.albumArt)
        } else {
            sourcePill.text = context.getString(R.string.app_name)
            val emptyTitle = context.getString(R.string.overlay_no_player_title)
            val emptyArtist = context.getString(R.string.overlay_no_player_artist)
            if (titleView.text != emptyTitle) titleView.text = emptyTitle
            if (artistView.text != emptyArtist) artistView.text = emptyArtist
            likeBtn.visibility = View.GONE
            updateAlbumArt(null)
        }

        refreshPlaybackProgress()
    }

    private fun sessionTrackKey(session: MediaSessionSnapshot?): String? {
        if (session == null) return null
        return "${session.packageName}|${session.title}|${session.artist}"
    }

    private fun reconcileOptimisticLike(session: MediaSessionSnapshot?) {
        val target = optimisticLikeTarget ?: return
        val key = sessionTrackKey(session)
        if (session == null || !session.hasLikeAction || key != optimisticLikeTrackKey || session.isLiked == target) {
            mainHandler.removeCallbacks(optimisticLikeRevertRunnable)
            optimisticLikeTarget = null
            optimisticLikeTrackKey = null
        }
    }

    private fun resolveDisplayedLiked(session: MediaSessionSnapshot?): Boolean {
        if (session == null) return false
        val target = optimisticLikeTarget
        if (target != null && sessionTrackKey(session) == optimisticLikeTrackKey) {
            return target
        }
        return session.isLiked
    }

    private fun applyLikeButtonStyle(palette: PlayerPalette, isLiked: Boolean) {
        likeBtn.setFillColor(
            if (isLiked) ColorUtils.blendARGB(palette.surfacePillArgb, palette.accentArgb, 0.24f)
            else palette.surfacePillArgb
        )
        likeBtn.setVectorIcon(
            if (isLiked) R.drawable.ic_md3_favorite else R.drawable.ic_md3_favorite_border,
            if (isLiked) palette.accentArgb else palette.onSurfaceArgb
        )
    }

    private fun handleLikeClick() {
        val session = currentSession ?: return
        if (!session.hasLikeAction) return
        val targetLiked = !resolveDisplayedLiked(session)
        val dispatched = MediaHubService.triggerLike(session.packageName)
        if (!dispatched) return

        optimisticLikeTrackKey = sessionTrackKey(session)
        optimisticLikeTarget = targetLiked
        currentPalette?.let { pal ->
            applyLikeButtonStyle(pal, targetLiked)
        }
        mainHandler.removeCallbacks(optimisticLikeRevertRunnable)
        mainHandler.postDelayed(optimisticLikeRevertRunnable, OPTIMISTIC_LIKE_TIMEOUT_MS)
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

    private fun applyLayoutMetrics() {
        layoutInitialized = true
        val scale = currentSettings.scaleFactor.coerceIn(0.75f, 1.25f)
        val pad = dp(15f * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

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
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    companion object {
        private const val OPTIMISTIC_LIKE_TIMEOUT_MS = 4500L
        private const val VELOCITY_RING_SIZE = 8
    }
}
