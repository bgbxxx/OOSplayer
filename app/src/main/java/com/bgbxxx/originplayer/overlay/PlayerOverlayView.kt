package com.bgbxxx.originplayer.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.BlurFallbackMode
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.PlayerCardStyle
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.AudioOutputHelper
import com.bgbxxx.originplayer.media.AudioOutputType
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.theme.PlayerPalette
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import com.bgbxxx.originplayer.ui.MainActivity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure View MD3E player overlay supporting all 5 card styles:
 * COMPACT, ORIGIN_CARD (fullscreen blur + centered card), ARTWORK_GLASS, VINYL, MINI_PILL.
 * Includes live audio output switcher in all styles, AOSP fallback blur backdrop,
 * optimistic heart toggle, marquee metadata, album art crossfade, and unified edge dismiss.
 */
class PlayerOverlayView(
    context: Context,
    private val cardStyle: PlayerCardStyle,
    private val edgeSide: EdgeSide,
    private val isLandscape: Boolean,
    private val layoutSpec: OverlayLayoutSpec,
    private val dismissTravelPx: Float,
    private val screenshotBackdrop: Bitmap?,
    private val onDragChanged: (offsetOutwardPx: Float, windowAlpha: Float) -> Unit,
    private val onBlurFractionChanged: (blurFraction: Float) -> Unit,
    private val onDismissStarted: () -> Unit,
    private val onDismissFinished: () -> Unit
) : FrameLayout(context) {

    private val isFullscreenMode: Boolean = cardStyle.isFullscreenBackdrop
    private val outwardSign: Float = if (edgeSide == EdgeSide.LEFT) -1f else 1f

    // Fullscreen blurred/dimmed backdrop for ORIGIN_CARD
    private val fullscreenBackdrop = BackdropBlurView(context)
    // Card shell (full window for floating styles; centered cardRect for ORIGIN_CARD)
    private val cardShell = FrameLayout(context)
    // In-card backdrop for ARTWORK_GLASS and floating AOSP fallback blur
    private val cardBackdrop = BackdropBlurView(context)
    private val cardContainer = LinearLayout(context)

    private val artContainer = FrameLayout(context)
    private val artPreviousView = ImageView(context)
    private val artView = ImageView(context)
    private val artPlaceholderIcon = ImageView(context)
    private var vinylDiscView: VinylDiscView? = null

    private val titleView = TextView(context)
    private val artistView = TextView(context)
    private val sourcePill = TextView(context)

    // Audio output button (present in ALL 5 styles)
    private val audioOutputBtn = ImageView(context)
    private val audioOutputBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }

    // ORIGIN_CARD full-bleed gradient dissolve layer & extra buttons
    private var originArtFadeView: OriginArtFadeView? = null
    private var settingsBtn: ImageView? = null
    private val settingsBtnBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private var originControlsRow: LinearLayout? = null
    private var playerSwitchContainer: FrameLayout? = null
    private var playerSwitchIconClip: FrameLayout? = null
    private var playerSwitchIcon: ImageView? = null
    private var playerSwitchBadge: TextView? = null
    private val playerSwitchBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val playerSwitchBadgeBg = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }

    private var scrubPreviewFraction: Float? = null
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekOriginMs: Long = 0L
    private var pendingSeekStartedElapsedMs: Long = 0L
    private var pendingSeekWasPlaying: Boolean = false
    private var pendingSeekSpeed: Float = 1f
    private var pendingSeekUntilMs: Long = 0L
    private var holdSeekDirection: Int = 0
    private var holdSeekStartedElapsedMs: Long = 0L
    private var holdSeekCurrentMs: Long = 0L
    private var holdSeekActive: Boolean = false
    private val miniHoldCancelers = ArrayList<() -> Unit>()

    // Standard seek bar (used in COMPACT, ORIGIN_CARD, ARTWORK_GLASS, VINYL)
    private val seekBar = WavySeekBarView(
        context = context,
        onScrubPreview = { previewFrac ->
            scrubPreviewFraction = previewFrac
            if (previewFrac != null) {
                clearPendingSeek()
            }
            val dur = currentSession?.durationMs ?: 0L
            if (previewFrac != null && dur > 0L) {
                posTimeView.text = formatDuration((dur * previewFrac).toLong())
            } else {
                refreshPlaybackProgress()
            }
        },
        onSeekCommitted = { fraction ->
            scrubPreviewFraction = null
            val session = currentSession
            val dur = session?.durationMs ?: 0L
            if (session != null && dur > 0L) {
                val targetMs = (dur * fraction).toLong().coerceIn(0L, dur)
                pendingSeekOriginMs = session.currentEstimatedPositionMs()
                pendingSeekTargetMs = targetMs
                pendingSeekStartedElapsedMs = SystemClock.elapsedRealtime()
                pendingSeekWasPlaying = session.isPlaying
                pendingSeekSpeed = session.playbackSpeed.takeIf { it > 0f } ?: 1f
                pendingSeekUntilMs = SystemClock.uptimeMillis() + SEEK_HOLD_TIMEOUT_MS
                posTimeView.text = formatDuration(targetMs)
                MediaHubService.seekTo(targetMs, session.packageName)
            }
        }
    )
    private val posTimeView = TextView(context)
    private val durTimeView = TextView(context)

    // MINI_PILL bottom progress bar & compact playback buttons
    private var miniProgressTrack: FrameLayout? = null
    private var miniProgressFill: View? = null
    private val miniProgressTrackBg = GradientDrawable()
    private val miniProgressFillBg = GradientDrawable()
    private var miniPrevBtn: ImageView? = null
    private var miniPlayBtn: ImageView? = null
    private var miniNextBtn: ImageView? = null
    private val miniPrevBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val miniPlayBg = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    private val miniNextBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }

    // Expressive button group (used in COMPACT, ORIGIN_CARD, ARTWORK_GLASS, VINYL)
    private val buttonGroup = ExpressiveButtonGroup(context)
    private var prevBtn: ExpressiveButtonGroup.ExpressiveButton? = null
    private var playPauseBtn: ExpressiveButtonGroup.ExpressiveButton? = null
    private var nextBtn: ExpressiveButtonGroup.ExpressiveButton? = null
    private var likeBtn: ExpressiveButtonGroup.ExpressiveButton? = null

    private val cardBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
    }
    // Drawn on cardShell.foreground so the border stays crisp over ARTWORK_GLASS & AOSP fallback backdrops
    private val cardBorderDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.TRANSPARENT)
    }
    val windowBackgroundDrawable: GradientDrawable = cardBg

    private val sourcePillBg = GradientDrawable()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var enterAnimator: ValueAnimator? = null
    private var snapBackAnimator: ValueAnimator? = null
    private var dismissAnimator: ValueAnimator? = null
    private var cardBgColorAnimator: ValueAnimator? = null
    private var dismissCancelledByDetach: Boolean = false

    private var currentSettings: PlayerSettings = PlayerSettings()
    private var currentSession: MediaSessionSnapshot? = null
    private var currentPalette: PlayerPalette? = null
    private var currentOutputType: AudioOutputType = AudioOutputType.SPEAKER
    private var currentSurfaceColorArgb: Int? = null
    private var lastDisplayedArtIdentity: Long = 0L
    private var lastDisplayedArtBitmap: Bitmap? = null
    private var liveBlurActive: Boolean = true
    private var systemBlurEnabled: Boolean = true
    private var layoutInitialized: Boolean = false
    private var isDismissing: Boolean = false
    private var tickerScheduled: Boolean = false
    private var miniProgressPostPending: Boolean = false
    private var pendingMiniProgressFraction: Float = 0f
    private var cardCornerRadiusPx: Float = -1f
    private var artCornerRadiusPx: Float = -1f
    private var slideHardwareLayerActive: Boolean = false
    private var enterPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null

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
    private var downOutsideCard = false

    private val velSamplesX = FloatArray(VELOCITY_RING_SIZE)
    private val velSamplesTimeMs = LongArray(VELOCITY_RING_SIZE)
    private var velSampleCount = 0
    private var velSampleHead = 0

    private val touchSlopPx = dp(8f)
    private val dismissVelocityPxPerSec = dp(320f)
    private val dismissMinDragPx = dp(40f)

    private val startEnterRunnable = Runnable { startEdgeSlideEnterAnimation() }

    private val miniProgressRetryRunnable = Runnable {
        miniProgressPostPending = false
        if (isAttachedToWindow && !isDismissing) {
            updateMiniProgress(pendingMiniProgressFraction)
        }
    }

    private val positionTicker = object : Runnable {
        override fun run() {
            tickerScheduled = false
            refreshPlaybackProgress()
            syncPositionTicker()
        }
    }

    private fun syncPositionTicker() {
        val shouldTick = isAttachedToWindow && !isDismissing && currentSession?.isPlaying == true
        if (shouldTick) {
            if (!tickerScheduled) {
                tickerScheduled = true
                mainHandler.postDelayed(positionTicker, 450L)
            }
        } else if (tickerScheduled) {
            mainHandler.removeCallbacks(positionTicker)
            tickerScheduled = false
        }
    }

    init {
        isClickable = true
        isFocusable = false
        setBackgroundColor(Color.TRANSPARENT)

        configureAudioOutputButton()
        buildRootHierarchy()
    }

    private fun configureAudioOutputButton() {
        audioOutputBtn.scaleType = ImageView.ScaleType.CENTER_INSIDE
        audioOutputBtn.background = audioOutputBg
        audioOutputBtn.contentDescription = context.getString(R.string.cd_audio_output)
        audioOutputBtn.setImageResource(AudioOutputHelper.iconResFor(currentOutputType))
        audioOutputBtn.setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (AudioOutputHelper.openOutputSwitcher(context, currentSession?.packageName)) {
                // Keep ORIGIN_CARD alive under floating MediaRouter2 output sheet; Settings/BT launches close it via onStop()
                if (!isFullscreenMode) animateDismiss(0f)
            }
        }
        audioOutputBtn.setOnLongClickListener {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            AudioOutputHelper.openVolumePanel(context)
            true
        }
        if (cardStyle == PlayerCardStyle.ORIGIN_CARD) {
            attachSubtleIconPress(audioOutputBtn)
        }
    }

    private fun attachSubtleIconPress(view: View) {
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.86f).scaleY(0.86f).alpha(0.72f).setDuration(85L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }
            }
            false
        }
    }

    private fun buildRootHierarchy() {
        cardShell.clipToOutline = true
        cardShell.isClickable = true
        cardShell.foreground = cardBorderDrawable
        cardShell.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = cardCornerRadiusPx.coerceAtLeast(0f)
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }

        cardBackdrop.visibility = View.GONE
        cardShell.addView(
            cardBackdrop,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        buildCardHierarchy()
        if (cardStyle == PlayerCardStyle.ORIGIN_CARD) {
            val cardW = layoutSpec.cardRect.width().roundToInt().coerceAtLeast(1)
            val cardH = layoutSpec.cardRect.height().roundToInt().coerceAtLeast(1)
            val artLp = if (isLandscape) {
                LayoutParams((cardW * 0.56f).roundToInt().coerceAtLeast(1), LayoutParams.MATCH_PARENT).apply {
                    gravity = Gravity.TOP or Gravity.START
                }
            } else {
                LayoutParams(LayoutParams.MATCH_PARENT, (cardH * 0.66f).roundToInt().coerceAtLeast(1)).apply {
                    gravity = Gravity.TOP or Gravity.START
                }
            }
            cardShell.addView(artContainer, artLp)
            val fade = OriginArtFadeView(context, isLandscape)
            originArtFadeView = fade
            cardShell.addView(fade, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        cardShell.addView(
            cardContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        val initialTravel = resolveDismissTravelPx()
        currentDragOffsetOutward = initialTravel
        currentWindowAlpha = if (isFullscreenMode) 0f else 1f

        if (isFullscreenMode) {
            fullscreenBackdrop.alpha = 0f
            addView(
                fullscreenBackdrop,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
            val cardW = layoutSpec.cardRect.width().roundToInt().coerceAtLeast(1)
            val cardH = layoutSpec.cardRect.height().roundToInt().coerceAtLeast(1)
            val cardLp = LayoutParams(cardW, cardH).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = layoutSpec.cardRect.left.roundToInt()
                topMargin = layoutSpec.cardRect.top.roundToInt()
            }
            cardShell.background = cardBg
            cardShell.alpha = 1f
            cardShell.scaleX = 1f
            cardShell.scaleY = 1f
            cardShell.translationX = initialTravel * outwardSign
            addView(cardShell, cardLp)
            addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                val vw = right - left
                val vh = bottom - top
                if (vw <= 0 || vh <= 0) return@addOnLayoutChangeListener
                val lp = cardShell.layoutParams as? LayoutParams ?: return@addOnLayoutChangeListener
                val marginPx = dp(8f).roundToInt()
                val maxW = (vw - marginPx * 2).coerceAtLeast(1)
                val maxH = (vh - marginPx * 2).coerceAtLeast(1)
                val targetW = lp.width.coerceIn(1, maxW)
                val targetH = lp.height.coerceIn(1, maxH)
                val targetLeft = lp.leftMargin.coerceIn(marginPx, (vw - targetW - marginPx).coerceAtLeast(0))
                val targetTop = lp.topMargin.coerceIn(marginPx, (vh - targetH - marginPx).coerceAtLeast(0))
                if (lp.width != targetW || lp.height != targetH || lp.leftMargin != targetLeft || lp.topMargin != targetTop) {
                    lp.width = targetW
                    lp.height = targetH
                    lp.leftMargin = targetLeft
                    lp.topMargin = targetTop
                    cardShell.layoutParams = lp
                }
            }
        } else {
            cardShell.background = null
            addView(
                cardShell,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
        }
    }

    private fun setSlideHardwareLayerActive(active: Boolean) {
        if (slideHardwareLayerActive == active) return
        slideHardwareLayerActive = active
        if (active) {
            // Cache cardShell as a single GPU texture & freeze inner animated views so slide runs at locked 120fps
            cardShell.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            seekBar.setExternalAnimationPaused(true)
            vinylDiscView?.setExternalAnimationPaused(true)
            titleView.isSelected = false
            artistView.isSelected = false
        } else {
            cardShell.setLayerType(View.LAYER_TYPE_NONE, null)
            seekBar.setExternalAnimationPaused(false)
            vinylDiscView?.setExternalAnimationPaused(false)
            if (isAttachedToWindow && !isDismissing) {
                titleView.isSelected = true
                artistView.isSelected = true
            }
        }
    }

    private fun clearEnterPreDrawListener() {
        val listener = enterPreDrawListener ?: return
        enterPreDrawListener = null
        if (viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnPreDrawListener(listener)
        }
    }

    private fun startEdgeSlideEnterAnimation() {
        if (!isAttachedToWindow || isDismissing) return
        clearEnterPreDrawListener()
        enterAnimator?.cancel()
        setSlideHardwareLayerActive(true)
        val startOffsetOutward = resolveDismissTravelPx()
        val curve = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
        enterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = curve
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val offsetOutward = startOffsetOutward * (1f - f)
                currentDragOffsetOutward = offsetOutward
                if (isFullscreenMode) {
                    currentWindowAlpha = f
                    fullscreenBackdrop.alpha = f
                    cardShell.alpha = 1f
                    cardShell.translationX = offsetOutward * outwardSign
                    onBlurFractionChanged(f)
                } else {
                    currentWindowAlpha = 1f
                    updateFloatingLensOffset(offsetOutward)
                    onDragChanged(offsetOutward, 1f)
                    onBlurFractionChanged(f)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    enterAnimator = null
                    if (!isDismissing) {
                        setSlideHardwareLayerActive(false)
                    }
                }
            })
            start()
        }
    }

    private fun cancelEnterAnimationForInteraction() {
        clearEnterPreDrawListener()
        removeCallbacks(startEnterRunnable)
        val anim = enterAnimator ?: return
        enterAnimator = null
        anim.cancel()
        if (!isDismissing) {
            setSlideHardwareLayerActive(false)
        }
    }

    /**
     * Releases all ImageView Bitmap references and RenderEffects immediately before a caller
     * recycles any screenshot backdrop Bitmap.
     */
    fun clearBackdrops() {
        artView.animate().cancel()
        artView.alpha = 1f
        artView.setImageDrawable(null)
        artPreviousView.setImageDrawable(null)
        artPreviousView.visibility = View.GONE
        vinylDiscView?.setAlbumArt(null)
        cardBackdrop.clear()
        fullscreenBackdrop.clear()
        lastDisplayedArtBitmap = null
        lastDisplayedArtIdentity = 0L
        scrubPreviewFraction = null
        clearPendingSeek()
        currentSession = null
    }

    private fun clearPendingSeek() {
        pendingSeekTargetMs = null
        pendingSeekOriginMs = 0L
        pendingSeekStartedElapsedMs = 0L
        pendingSeekWasPlaying = false
        pendingSeekUntilMs = 0L
    }

    private fun cancelAllMiniHoldRunnables() {
        for (i in 0 until miniHoldCancelers.size) {
            miniHoldCancelers[i]()
        }
    }

    private fun beginButtonHoldSeek(direction: Int): Boolean {
        val session = currentSession ?: return false
        val dur = session.durationMs
        if (dur <= 0L) return false
        val startPos = session.currentEstimatedPositionMs().let { if (it >= 0L) it else 0L }
        clearPendingSeek()
        holdSeekActive = true
        holdSeekDirection = direction
        holdSeekStartedElapsedMs = SystemClock.elapsedRealtime()
        holdSeekCurrentMs = startPos.coerceIn(0L, dur)
        return true
    }

    private fun stepButtonHoldSeek() {
        if (!holdSeekActive) return
        val session = currentSession ?: return
        val dur = session.durationMs
        if (dur <= 0L) return
        val heldMs = (SystemClock.elapsedRealtime() - holdSeekStartedElapsedMs).coerceAtLeast(0L)
        val stepMs = when {
            heldMs >= 3000L -> 10_000L
            heldMs >= 1500L -> 6_000L
            else -> 3_000L
        }
        holdSeekCurrentMs = (holdSeekCurrentMs + holdSeekDirection * stepMs).coerceIn(0L, dur)
        val frac = (holdSeekCurrentMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        scrubPreviewFraction = frac
        posTimeView.text = formatDuration(holdSeekCurrentMs)
        seekBar.setPlaybackState(frac, playing = session.isPlaying, canSeek = true)
        updateMiniProgress(frac)
    }

    private fun finishButtonHoldSeek(commit: Boolean) {
        if (!holdSeekActive) return
        val targetMs = holdSeekCurrentMs
        holdSeekActive = false
        holdSeekDirection = 0
        scrubPreviewFraction = null
        val session = currentSession
        val dur = session?.durationMs ?: 0L
        if (commit && session != null && dur > 0L) {
            val clampedTarget = targetMs.coerceIn(0L, dur)
            pendingSeekOriginMs = session.currentEstimatedPositionMs().coerceAtLeast(0L)
            pendingSeekTargetMs = clampedTarget
            pendingSeekStartedElapsedMs = SystemClock.elapsedRealtime()
            pendingSeekWasPlaying = session.isPlaying
            pendingSeekSpeed = session.playbackSpeed.takeIf { it > 0f } ?: 1f
            pendingSeekUntilMs = SystemClock.uptimeMillis() + SEEK_HOLD_TIMEOUT_MS
            posTimeView.text = formatDuration(clampedTarget)
            val frac = (clampedTarget.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            seekBar.setPlaybackState(frac, playing = session.isPlaying, canSeek = true)
            updateMiniProgress(frac)
            MediaHubService.seekTo(clampedTarget, session.packageName)
        } else {
            refreshPlaybackProgress()
        }
    }

    private fun attachMiniHoldSeekTouch(
        view: View,
        direction: Int,
        onShortClick: () -> Unit
    ) {
        val hitSlop = dp(8f)
        var touchInside = false
        var localHold = false
        val repeatRun = object : Runnable {
            override fun run() {
                if (!localHold || !view.isAttachedToWindow) return
                stepButtonHoldSeek()
                view.postDelayed(this, 180L)
            }
        }
        val startRun = Runnable {
            if (!touchInside || !view.isAttachedToWindow) return@Runnable
            if (beginButtonHoldSeek(direction)) {
                localHold = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                stepButtonHoldSeek()
                view.postDelayed(repeatRun, 180L)
            }
        }
        val stopHold: (Boolean) -> Unit = { commit ->
            view.removeCallbacks(startRun)
            view.removeCallbacks(repeatRun)
            if (localHold) {
                localHold = false
                finishButtonHoldSeek(commit)
            }
        }
        miniHoldCancelers.add { stopHold(false) }

        view.setOnTouchListener { v, ev ->
            val inside = ev.x >= -hitSlop && ev.x <= v.width + hitSlop &&
                ev.y >= -hitSlop && ev.y <= v.height + hitSlop
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchInside = true
                    stopHold(false)
                    v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80L).start()
                    v.postDelayed(startRun, 360L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (touchInside && !inside) {
                        touchInside = false
                        stopHold(true)
                        v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val wasHold = localHold
                    val doClick = !wasHold && touchInside && inside
                    touchInside = false
                    stopHold(true)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    if (doClick) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onShortClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchInside = false
                    stopHold(false)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    true
                }
                else -> false
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncPositionTicker()
        rescheduleAutoHide()
        updateFloatingLensOffset(currentDragOffsetOutward)
        clearEnterPreDrawListener()
        removeCallbacks(startEnterRunnable)
        // Pause inner animations & upload card texture on first offscreen draw before starting the enter clock
        setSlideHardwareLayerActive(true)
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (viewTreeObserver.isAlive) {
                    viewTreeObserver.removeOnPreDrawListener(this)
                }
                if (enterPreDrawListener === this) {
                    enterPreDrawListener = null
                }
                removeCallbacks(startEnterRunnable)
                postOnAnimation(startEnterRunnable)
                return true
            }
        }
        enterPreDrawListener = listener
        viewTreeObserver.addOnPreDrawListener(listener)
        // Safety fallback: if WMS skips pre-draw for an offscreen floating window in landscape, still slide it in
        postDelayed(startEnterRunnable, 50L)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        clearEnterPreDrawListener()
        removeCallbacks(startEnterRunnable)
        setSlideHardwareLayerActive(false)
        miniProgressTrack?.removeCallbacks(miniProgressRetryRunnable)
        miniProgressPostPending = false
        mainHandler.removeCallbacks(positionTicker)
        tickerScheduled = false
        mainHandler.removeCallbacks(optimisticLikeRevertRunnable)
        mainHandler.removeCallbacks(autoHideRunnable)
        optimisticLikeTarget = null
        optimisticLikeTrackKey = null
        enterAnimator?.cancel()
        enterAnimator = null
        snapBackAnimator?.cancel()
        snapBackAnimator = null
        cardBgColorAnimator?.cancel()
        cardBgColorAnimator = null
        cancelAllMiniHoldRunnables()
        finishButtonHoldSeek(commit = false)
        dismissCancelledByDetach = true
        dismissAnimator?.cancel()
        dismissAnimator = null
        clearBackdrops()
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

    private fun isPointInsideCardShell(x: Float, y: Float): Boolean {
        if (!isFullscreenMode) return true
        val left = cardShell.x
        val top = cardShell.y
        return x >= left && x <= left + cardShell.width && y >= top && y <= top + cardShell.height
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
        max(dismissTravelPx, max(cardShell.width.toFloat() + dp(24f), dp(240f)))

    private fun applyDragVisuals(offsetOutward: Float, windowAlpha: Float) {
        currentDragOffsetOutward = offsetOutward
        currentWindowAlpha = windowAlpha
        val travel = resolveDismissTravelPx().coerceAtLeast(1f)
        val slideVis = (1f - (offsetOutward / travel).coerceIn(0f, 1f))
        val blurVis = min(windowAlpha, slideVis).coerceIn(0f, 1f)
        if (isFullscreenMode) {
            fullscreenBackdrop.alpha = blurVis
            cardShell.translationX = offsetOutward * outwardSign
            cardShell.alpha = if (windowAlpha <= 0.02f) 0f else (0.35f + 0.65f * windowAlpha).coerceIn(0f, 1f)
            onBlurFractionChanged(blurVis)
            onDragChanged(0f, windowAlpha)
        } else {
            updateFloatingLensOffset(offsetOutward)
            onDragChanged(offsetOutward, windowAlpha)
            onBlurFractionChanged(blurVis)
        }
    }

    private fun updateFloatingLensOffset(offsetOutward: Float) {
        if (isFullscreenMode) return
        val baseX = layoutSpec.cardRect.left
        val baseY = layoutSpec.cardRect.top
        val curX = baseX + offsetOutward * outwardSign
        cardBackdrop.updateMatrixLensOffset(curX, baseY)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            animateDismiss(0f)
            return true
        }
        if (isDismissing) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                snapBackAnimator?.cancel()
                downOutsideCard = isFullscreenMode && !isPointInsideCardShell(event.x, event.y)
                if (downOutsideCard) cancelEnterAnimationForInteraction()
                dragStartRawX = event.rawX - currentDragOffsetOutward * outwardSign
                dragStartRawY = event.rawY
                draggingCard = false
                resetRawVelocity()
                recordRawVelocitySample(event.rawX, event.eventTime)
                return downOutsideCard
            }
            MotionEvent.ACTION_MOVE -> {
                recordRawVelocitySample(event.rawX, event.eventTime)
                val outwardDx = (event.rawX - dragStartRawX) * outwardSign
                val dy = abs(event.rawY - dragStartRawY)
                if (outwardDx > touchSlopPx && outwardDx > dy * 0.85f) {
                    if (enterAnimator != null) {
                        cancelEnterAnimationForInteraction()
                        dragStartRawX = event.rawX - currentDragOffsetOutward * outwardSign
                    }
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
                downOutsideCard = isFullscreenMode && !isPointInsideCardShell(event.x, event.y)
                if (downOutsideCard) cancelEnterAnimationForInteraction()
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
                    if (enterAnimator != null) {
                        cancelEnterAnimationForInteraction()
                        dragStartRawX = event.rawX - currentDragOffsetOutward * outwardSign
                    }
                    buttonGroup.clearPressedButton()
                    draggingCard = true
                }
                if (draggingCard) {
                    val travel = resolveDismissTravelPx()
                    val tx = outwardDx.coerceIn(0f, travel)
                    val dragFrac = (tx / travel).coerceIn(0f, 1f)
                    val alpha = (1f - dragFrac * dragFrac * 0.75f).coerceIn(0.25f, 1f)
                    applyDragVisuals(tx, alpha)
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
                    val cardW = cardShell.width.coerceAtLeast(1)
                    val shouldDismiss = tx > cardW * 0.16f ||
                        tx > dismissMinDragPx ||
                        (outwardVx > dismissVelocityPxPerSec && tx > dp(10f))
                    if (shouldDismiss) {
                        animateDismiss(outwardVx.coerceAtLeast(0f))
                    } else {
                        animateSnapBack()
                    }
                } else if (downOutsideCard) {
                    downOutsideCard = false
                    animateDismiss(0f)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                resetRawVelocity()
                downOutsideCard = false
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
     * Single continuous velocity-matched exit maneuver toward the active edge for ALL close paths.
     */
    fun animateDismiss(initialVelocityPxPerSec: Float = 0f) {
        if (isDismissing) return
        isDismissing = true
        draggingCard = false
        downOutsideCard = false
        cancelAllMiniHoldRunnables()
        finishButtonHoldSeek(commit = false)
        buttonGroup.clearPressedButton()
        clearEnterPreDrawListener()
        removeCallbacks(startEnterRunnable)
        enterAnimator?.cancel()
        enterAnimator = null
        setSlideHardwareLayerActive(true)
        snapBackAnimator?.cancel()
        snapBackAnimator = null
        mainHandler.removeCallbacks(positionTicker)
        tickerScheduled = false
        mainHandler.removeCallbacks(autoHideRunnable)
        onDismissStarted()

        val targetX = resolveDismissTravelPx()
        val startX = currentDragOffsetOutward.coerceIn(0f, targetX)
        val startAlpha = currentWindowAlpha.coerceIn(0f, 1f)
        val dist = (targetX - startX).coerceAtLeast(0f)

        if (dist <= dp(2f) || startAlpha <= 0.02f) {
            applyDragVisuals(targetX, 0f)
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
                applyDragVisuals(x, alpha)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    dismissAnimator = null
                    if (!dismissCancelledByDetach) {
                        applyDragVisuals(targetX, 0f)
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
            applyDragVisuals(0f, 1f)
            return
        }
        snapBackAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                applyDragVisuals(startTx * f, 1f - (1f - startAlpha) * f)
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

    private fun openOriginPlayerSettings() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val intent = Intent(context.applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { context.startActivity(intent) }
        animateDismiss(0f)
    }

    private fun configureCommonMetadataViews() {
        artContainer.clipToOutline = true
        artContainer.isClickable = true
        artContainer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = artCornerRadiusPx.coerceAtLeast(0f)
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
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

        titleView.apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            setHorizontallyScrolling(true)
            isSelected = true
            isFocusable = false
            isFocusableInTouchMode = false
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { openActivePlayerApp() }
        }

        artistView.apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            setHorizontallyScrolling(true)
            isSelected = true
            isFocusable = false
            isFocusableInTouchMode = false
            setOnClickListener { openActivePlayerApp() }
        }
    }

    private fun populateExpressiveButtons() {
        val isOrigin = cardStyle == PlayerCardStyle.ORIGIN_CARD
        val playWeight = when (cardStyle) {
            PlayerCardStyle.ORIGIN_CARD -> 1.12f
            PlayerCardStyle.MD3E_CARD -> 1.32f
            else -> 1.44f
        }
        buttonGroup.iconOnlyMode = isOrigin
        prevBtn = buttonGroup.addExpressiveButton(
            baseWeight = 1.0f,
            iconRes = R.drawable.ic_md3_skip_previous,
            onHoldStart = { beginButtonHoldSeek(-1) },
            onHoldTick = { stepButtonHoldSeek() },
            onHoldEnd = { commit -> finishButtonHoldSeek(commit) }
        ) {
            MediaHubService.skipPrevious(currentSession?.packageName)
        }

        playPauseBtn = buttonGroup.addExpressiveButton(
            baseWeight = playWeight,
            iconRes = R.drawable.ic_md3_play
        ) {
            MediaHubService.togglePlayPause(currentSession?.packageName)
        }

        nextBtn = buttonGroup.addExpressiveButton(
            baseWeight = 1.0f,
            iconRes = R.drawable.ic_md3_skip_next,
            onHoldStart = { beginButtonHoldSeek(+1) },
            onHoldTick = { stepButtonHoldSeek() },
            onHoldEnd = { commit -> finishButtonHoldSeek(commit) }
        ) {
            MediaHubService.skipNext(currentSession?.packageName)
        }

        likeBtn = buttonGroup.addExpressiveButton(
            baseWeight = 1.0f,
            iconRes = R.drawable.ic_md3_favorite_border
        ) { handleLikeClick() }

        if (cardStyle == PlayerCardStyle.ORIGIN_CARD) {
            buttonGroup.iconOnlyMode = true
            prevBtn?.iconPaddingScale = 0.88f
            playPauseBtn?.iconPaddingScale = 0.62f
            nextBtn?.iconPaddingScale = 0.88f
            likeBtn?.iconPaddingScale = 0.90f
        }
    }

    private fun buildTimeRow(): LinearLayout {
        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        posTimeView.minLines = 1
        posTimeView.maxLines = 1
        posTimeView.fontFeatureSettings = "tnum"
        durTimeView.minLines = 1
        durTimeView.maxLines = 1
        durTimeView.fontFeatureSettings = "tnum"
        durTimeView.gravity = Gravity.END
        timeRow.addView(posTimeView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(durTimeView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return timeRow
    }

    private fun buildCardHierarchy() {
        cardContainer.orientation = LinearLayout.VERTICAL
        cardContainer.background = null
        cardContainer.clipToPadding = false
        cardContainer.clipChildren = false
        cardContainer.isClickable = true

        configureCommonMetadataViews()

        when (cardStyle) {
            PlayerCardStyle.COMPACT -> buildCompactCard()
            PlayerCardStyle.ORIGIN_CARD -> buildOriginCard()
            PlayerCardStyle.MD3E_CARD -> buildMd3eCard()
            PlayerCardStyle.ARTWORK_GLASS -> buildArtworkGlassCard()
            PlayerCardStyle.VINYL -> buildVinylCard()
            PlayerCardStyle.MINI_PILL -> buildMiniPillCard()
        }
    }

    private fun buildSourceAndOutputRow(): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pillHolder = FrameLayout(context).apply {
            addView(
                sourcePill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
            )
        }
        row.addView(
            pillHolder,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(audioOutputBtn)
        return row
    }

    private fun buildCompactCard() {
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(artContainer)

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        metaCol.addView(
            buildSourceAndOutputRow(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        metaCol.addView(titleView)
        metaCol.addView(artistView)
        topRow.addView(metaCol)

        cardContainer.addView(
            topRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContainer.addView(
            seekBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24f).roundToInt())
        )
        cardContainer.addView(
            buildTimeRow(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        populateExpressiveButtons()
        cardContainer.addView(
            buttonGroup,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    private fun buildArtworkGlassCard() {
        cardContainer.addView(
            buildSourceAndOutputRow(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContainer.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        cardContainer.addView(
            titleView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContainer.addView(
            artistView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContainer.addView(
            seekBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24f).roundToInt())
        )
        cardContainer.addView(
            buildTimeRow(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        populateExpressiveButtons()
        cardContainer.addView(
            buttonGroup,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    private fun buildVinylCard() {
        val disc = VinylDiscView(context).apply {
            isClickable = true
            setOnClickListener { openActivePlayerApp() }
        }
        vinylDiscView = disc

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(disc)

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        metaCol.addView(
            buildSourceAndOutputRow(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        metaCol.addView(titleView)
        metaCol.addView(artistView)
        topRow.addView(metaCol)

        cardContainer.addView(
            topRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContainer.addView(
            seekBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24f).roundToInt())
        )
        cardContainer.addView(
            buildTimeRow(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        populateExpressiveButtons()
        cardContainer.addView(
            buttonGroup,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    private fun buildOriginCard() {
        seekBar.flatOriginStyle = true
        artContainer.clipToOutline = false

        val gear = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = settingsBtnBg
            setImageResource(R.drawable.ic_md3_settings)
            contentDescription = context.getString(R.string.cd_open_settings)
            setOnClickListener { openOriginPlayerSettings() }
        }
        attachSubtleIconPress(gear)
        settingsBtn = gear

        // Bottom-left circular player app logo (OriginOS Atomic Player style)
        val switchBox = FrameLayout(context).apply {
            isClickable = true
            clipChildren = false
            clipToPadding = false
            contentDescription = context.getString(R.string.cd_switch_player)
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140L)
                            .setInterpolator(DecelerateInterpolator()).start()
                    }
                }
                false
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (MediaHubService.sessions.value.size > 1) {
                    MediaHubService.cycleSession()
                } else {
                    openActivePlayerApp()
                }
            }
        }
        val iconClip = FrameLayout(context).apply {
            background = playerSwitchBg
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        val switchIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_md3_music_note)
        }
        iconClip.addView(switchIv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val switchBadge = TextView(context).apply {
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = playerSwitchBadgeBg
            visibility = View.GONE
        }
        switchBox.addView(iconClip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        switchBox.addView(
            switchBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.END
            }
        )
        playerSwitchContainer = switchBox
        playerSwitchIconClip = iconClip
        playerSwitchIcon = switchIv
        playerSwitchBadge = switchBadge

        populateExpressiveButtons()
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        originControlsRow = controlsRow
        controlsRow.addView(switchBox)
        controlsRow.addView(
            buttonGroup,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val artTapArea = View(context).apply {
            isClickable = true
            setOnClickListener { openActivePlayerApp() }
        }

        if (isLandscape) {
            // Left half: open full-bleed art tap zone; Right half: floating icons + metadata + controls over seamless fade
            cardContainer.orientation = LinearLayout.HORIZONTAL
            cardContainer.gravity = Gravity.CENTER_VERTICAL

            val leftCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.48f)
            }
            leftCol.addView(audioOutputBtn)
            leftCol.addView(artTapArea, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            cardContainer.addView(leftCol)

            val rightCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.52f)
            }
            val rightTop = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            rightTop.addView(gear)
            rightCol.addView(
                rightTop,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            rightCol.addView(
                titleView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(
                artistView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(
                seekBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(26f).roundToInt())
            )
            rightCol.addView(
                buildTimeRow(),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(
                controlsRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(rightCol)
        } else {
            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topBar.addView(audioOutputBtn)
            topBar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            topBar.addView(gear)

            cardContainer.orientation = LinearLayout.VERTICAL
            cardContainer.addView(
                topBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                artTapArea,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            cardContainer.addView(
                titleView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                artistView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                seekBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28f).roundToInt())
            )
            cardContainer.addView(
                buildTimeRow(),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                controlsRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun buildMd3eCard() {
        val gear = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = settingsBtnBg
            setImageResource(R.drawable.ic_md3_settings)
            contentDescription = context.getString(R.string.cd_open_settings)
            setOnClickListener { openOriginPlayerSettings() }
        }
        settingsBtn = gear

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(audioOutputBtn)
        topBar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(gear)

        val switchBox = FrameLayout(context).apply {
            isClickable = true
            clipChildren = false
            clipToPadding = false
            contentDescription = context.getString(R.string.cd_switch_player)
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(90L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140L)
                            .setInterpolator(DecelerateInterpolator()).start()
                    }
                }
                false
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (MediaHubService.sessions.value.size > 1) {
                    MediaHubService.cycleSession()
                } else {
                    openActivePlayerApp()
                }
            }
        }
        val iconClip = FrameLayout(context).apply {
            background = playerSwitchBg
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        val switchIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.ic_md3_music_note)
        }
        iconClip.addView(switchIv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val switchBadge = TextView(context).apply {
            maxLines = 1
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = playerSwitchBadgeBg
            visibility = View.GONE
        }
        switchBox.addView(iconClip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        switchBox.addView(
            switchBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.END
            }
        )
        playerSwitchContainer = switchBox
        playerSwitchIconClip = iconClip
        playerSwitchIcon = switchIv
        playerSwitchBadge = switchBadge

        populateExpressiveButtons()
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        originControlsRow = controlsRow
        controlsRow.addView(switchBox)
        controlsRow.addView(
            buttonGroup,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        if (isLandscape) {
            cardContainer.orientation = LinearLayout.HORIZONTAL
            cardContainer.gravity = Gravity.CENTER_VERTICAL

            cardContainer.addView(artContainer)

            val rightCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            }
            rightCol.addView(
                topBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            rightCol.addView(
                titleView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(
                artistView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(
                seekBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(22f).roundToInt())
            )
            rightCol.addView(
                buildTimeRow(),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rightCol.addView(
                controlsRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(rightCol)
        } else {
            cardContainer.orientation = LinearLayout.VERTICAL
            cardContainer.addView(
                topBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                artContainer,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            )
            cardContainer.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            cardContainer.addView(
                titleView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                artistView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                seekBar,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24f).roundToInt())
            )
            cardContainer.addView(
                buildTimeRow(),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            cardContainer.addView(
                controlsRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun buildMiniPillCard() {
        artContainer.setOnLongClickListener {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            MediaHubService.cycleSession()
            true
        }

        val mainRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        mainRow.addView(artContainer)

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        metaCol.addView(titleView)
        metaCol.addView(artistView)
        mainRow.addView(metaCol)

        val prevIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = miniPrevBg
            setImageResource(R.drawable.ic_md3_skip_previous)
            contentDescription = context.getString(R.string.cd_previous)
        }
        attachMiniHoldSeekTouch(prevIv, direction = -1) {
            MediaHubService.skipPrevious(currentSession?.packageName)
        }
        val playIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = miniPlayBg
            setImageResource(R.drawable.ic_md3_play)
            contentDescription = context.getString(R.string.cd_play_pause)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                MediaHubService.togglePlayPause(currentSession?.packageName)
            }
        }
        val nextIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = miniNextBg
            setImageResource(R.drawable.ic_md3_skip_next)
            contentDescription = context.getString(R.string.cd_next)
        }
        attachMiniHoldSeekTouch(nextIv, direction = +1) {
            MediaHubService.skipNext(currentSession?.packageName)
        }
        miniPrevBtn = prevIv
        miniPlayBtn = playIv
        miniNextBtn = nextIv

        mainRow.addView(audioOutputBtn)
        mainRow.addView(prevIv)
        mainRow.addView(playIv)
        mainRow.addView(nextIv)

        cardContainer.addView(mainRow)

        val track = FrameLayout(context).apply {
            background = miniProgressTrackBg
        }
        val fill = View(context).apply {
            background = miniProgressFillBg
        }
        track.addView(fill, LayoutParams(0, LayoutParams.MATCH_PARENT))
        miniProgressTrack = track
        miniProgressFill = fill
        cardContainer.addView(
            track,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3.5f).roundToInt())
        )
    }

    fun bindState(
        settings: PlayerSettings,
        session: MediaSessionSnapshot?,
        sessionIndex: Int = 1,
        sessionCount: Int = 1,
        liveBlurActive: Boolean = true,
        outputType: AudioOutputType = currentOutputType,
        systemBlurEnabled: Boolean = liveBlurActive
    ) {
        val prevSession = currentSession
        val scaleChanged = !layoutInitialized || currentSettings.scaleFactor != settings.scaleFactor
        val playingChanged = prevSession?.isPlaying != session?.isPlaying
        val autoHideChanged = currentSettings.autoHideSeconds != settings.autoHideSeconds

        val activePendingTarget = pendingSeekTargetMs
        if (activePendingTarget != null) {
            val trackChanged = session == null ||
                prevSession?.packageName != session.packageName ||
                prevSession?.title != session.title
            if (trackChanged) {
                clearPendingSeek()
            } else if (session != null) {
                val reportedPos = session.currentEstimatedPositionMs()
                val distToTarget = abs(reportedPos - activePendingTarget)
                val distToOrigin = abs(reportedPos - pendingSeekOriginMs)
                val seekDelta = abs(activePendingTarget - pendingSeekOriginMs)
                val freshUpdate = session.lastPositionUpdateMs >= pendingSeekStartedElapsedMs - 50L
                val elapsedSinceSeek = SystemClock.elapsedRealtime() - pendingSeekStartedElapsedMs
                val arrivedAtTarget = freshUpdate && distToTarget <= SEEK_ARRIVAL_TOLERANCE_MS && (
                    (seekDelta >= 2500L && distToTarget < distToOrigin) ||
                    (seekDelta < 2500L && elapsedSinceSeek >= 220L)
                )
                if (arrivedAtTarget) {
                    clearPendingSeek()
                }
            }
        }

        currentSettings = settings
        currentSession = session
        currentOutputType = outputType
        this.liveBlurActive = liveBlurActive
        this.systemBlurEnabled = systemBlurEnabled
        reconcileOptimisticLike(session)

        val palette = PlayerThemeResolver.resolve(
            context = context,
            mode = settings.colorSourceMode,
            albumArt = session?.albumArt,
            custom = settings.toCustomColorConfig()
        )
        currentPalette = palette
        applyPalette(palette, session, sessionIndex, sessionCount, settings)
        if (scaleChanged) {
            applyLayoutMetrics()
        } else if (playingChanged) {
            updatePlayPauseCornerShape(settings.scaleFactor.coerceIn(0.75f, 1.25f), session?.isPlaying == true)
        }
        if (autoHideChanged) {
            rescheduleAutoHide()
        }
        syncPositionTicker()
    }

    private fun updatePlayPauseCornerShape(scale: Float, isPlaying: Boolean) {
        val btn = playPauseBtn ?: return
        val pillRadius = btn.height.takeIf { it > 0 }?.div(2f) ?: dp(22f * scale)
        btn.restingCornerRadiusPx = if (isPlaying) dp(15f * scale) else pillRadius
        btn.applyCornerRadiusForProgress()
    }

    private fun updateCardBackgroundColor(targetColor: Int) {
        val prevColor = currentSurfaceColorArgb
        if (prevColor == null) {
            currentSurfaceColorArgb = targetColor
            cardBg.setColor(targetColor)
            cardBg.invalidateSelf()
            originArtFadeView?.setTintColor(targetColor)
            return
        }
        if (prevColor == targetColor) return
        cardBgColorAnimator?.cancel()
        cardBgColorAnimator = ValueAnimator.ofObject(ArgbEvaluator(), prevColor, targetColor).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val c = anim.animatedValue as Int
                currentSurfaceColorArgb = c
                cardBg.setColor(c)
                cardBg.invalidateSelf()
                originArtFadeView?.setTintColor(c)
            }
            start()
        }
    }

    private fun updateBackdrops(palette: PlayerPalette, session: MediaSessionSnapshot?, settings: PlayerSettings) {
        val blurOffByUser = settings.blurRadiusDp <= 0
        val blurPx = dp(settings.blurRadiusDp.coerceIn(0, 40).toFloat())
        val fallbackMode = settings.blurFallbackMode

        if (isFullscreenMode) {
            // Fullscreen backdrop for ORIGIN_CARD
            when {
                liveBlurActive -> {
                    fullscreenBackdrop.setBackdrop(
                        bitmap = null,
                        blurRadiusPx = 0f,
                        scrimTopColor = ColorUtils.setAlphaComponent(Color.BLACK, 84)
                    )
                }
                blurOffByUser -> {
                    fullscreenBackdrop.setBackdrop(
                        bitmap = null,
                        blurRadiusPx = 0f,
                        scrimTopColor = ColorUtils.setAlphaComponent(Color.BLACK, 160)
                    )
                }
                !systemBlurEnabled && fallbackMode == BlurFallbackMode.SCREENSHOT_BLUR &&
                    screenshotBackdrop != null && !screenshotBackdrop.isRecycled -> {
                    fullscreenBackdrop.setBackdrop(
                        bitmap = screenshotBackdrop,
                        blurRadiusPx = blurPx.coerceAtLeast(dp(8f)),
                        scrimTopColor = ColorUtils.setAlphaComponent(Color.BLACK, 118)
                    )
                }
                !systemBlurEnabled &&
                    (fallbackMode == BlurFallbackMode.ALBUM_AMBIENT || fallbackMode == BlurFallbackMode.SCREENSHOT_BLUR) &&
                    session?.albumArt != null && !session.albumArt.isRecycled -> {
                    fullscreenBackdrop.setBackdrop(
                        bitmap = session.albumArt,
                        blurRadiusPx = (blurPx * 1.2f).coerceIn(dp(6f), dp(42f)),
                        scrimTopColor = ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, 138),
                        scrimBottomColor = ColorUtils.setAlphaComponent(Color.BLACK, 196)
                    )
                }
                else -> {
                    fullscreenBackdrop.setBackdrop(
                        bitmap = null,
                        blurRadiusPx = 0f,
                        scrimTopColor = ColorUtils.setAlphaComponent(Color.BLACK, 184)
                    )
                }
            }
            cardBackdrop.visibility = View.GONE
            return
        }

        // ARTWORK_GLASS always shows album art inside the card (crisp dimmed if blurRadiusDp == 0)
        if (cardStyle == PlayerCardStyle.ARTWORK_GLASS && session?.albumArt != null && !session.albumArt.isRecycled) {
            cardBackdrop.visibility = View.VISIBLE
            cardBackdrop.setBackdrop(
                bitmap = session.albumArt,
                blurRadiusPx = if (blurOffByUser) 0f else (blurPx * 0.55f).coerceIn(dp(4f), dp(22f)),
                scrimTopColor = ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, 108),
                scrimBottomColor = ColorUtils.setAlphaComponent(Color.BLACK, 212),
                useMatrixLens = false
            )
            return
        }

        if (blurOffByUser) {
            cardBackdrop.visibility = View.GONE
            return
        }

        if (!systemBlurEnabled && fallbackMode == BlurFallbackMode.SCREENSHOT_BLUR &&
            screenshotBackdrop != null && !screenshotBackdrop.isRecycled
        ) {
            cardBackdrop.visibility = View.VISIBLE
            cardBackdrop.setBackdrop(
                bitmap = screenshotBackdrop,
                blurRadiusPx = blurPx.coerceAtLeast(dp(8f)),
                scrimTopColor = ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, 172),
                useMatrixLens = true
            )
            updateFloatingLensOffset(currentDragOffsetOutward)
            return
        }

        if (!systemBlurEnabled && fallbackMode == BlurFallbackMode.ALBUM_AMBIENT &&
            session?.albumArt != null && !session.albumArt.isRecycled
        ) {
            cardBackdrop.visibility = View.VISIBLE
            cardBackdrop.setBackdrop(
                bitmap = session.albumArt,
                blurRadiusPx = (blurPx * 1.1f).coerceIn(dp(6f), dp(36f)),
                scrimTopColor = ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, 162),
                scrimBottomColor = ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, 212),
                useMatrixLens = false
            )
            return
        }

        cardBackdrop.visibility = View.GONE
    }

    private fun updateAlbumArt(bitmap: Bitmap?) {
        vinylDiscView?.setAlbumArt(bitmap)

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
        val isOriginStyle = cardStyle == PlayerCardStyle.ORIGIN_CARD
        val cornerDp = when (cardStyle) {
            PlayerCardStyle.MINI_PILL -> 24f
            PlayerCardStyle.ORIGIN_CARD -> 34f
            else -> 28f
        }
        val cornerPx = dp(cornerDp * scale)

        updateBackdrops(palette, session, settings)

        val hasInCardBackdrop = !isFullscreenMode && cardBackdrop.visibility == View.VISIBLE
        val targetSurface = if (isOriginStyle) {
            ColorUtils.setAlphaComponent(palette.richSurfaceArgb, 255)
        } else {
            val surfaceAlpha = when {
                isFullscreenMode -> 228
                hasInCardBackdrop -> 0
                liveBlurActive -> 196
                else -> 234
            }
            ColorUtils.setAlphaComponent(palette.surfaceIslandArgb, surfaceAlpha)
        }
        cardBg.cornerRadius = cornerPx
        cardBorderDrawable.cornerRadius = cornerPx
        val strokeColor = if (isOriginStyle) {
            ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 28)
        } else {
            ColorUtils.setAlphaComponent(0xFFFFFFFF.toInt(), 72)
        }
        cardBorderDrawable.setStroke(dp(if (isOriginStyle) 0.9f else 1.2f).roundToInt().coerceAtLeast(1), strokeColor)
        updateCardBackgroundColor(targetSurface)

        if (abs(cardCornerRadiusPx - cornerPx) >= 0.5f) {
            cardCornerRadiusPx = cornerPx
            cardShell.invalidateOutline()
        }

        val pillFill = if (cardStyle == PlayerCardStyle.ARTWORK_GLASS) {
            ColorUtils.setAlphaComponent(palette.surfacePillArgb, 182)
        } else {
            palette.surfacePillArgb
        }

        sourcePillBg.setColor(pillFill)
        sourcePillBg.cornerRadius = dp(12f * scale)

        audioOutputBg.setColor(if (isOriginStyle) Color.TRANSPARENT else pillFill)
        audioOutputBtn.setImageResource(AudioOutputHelper.iconResFor(currentOutputType))
        audioOutputBtn.imageTintList = ColorStateList.valueOf(
            if (isOriginStyle) {
                if (currentOutputType == AudioOutputType.SPEAKER) 0xF2FFFFFF.toInt() else palette.accentArgb
            } else {
                if (currentOutputType == AudioOutputType.SPEAKER) palette.onSurfaceArgb else palette.accentArgb
            }
        )

        settingsBtnBg.setColor(if (isOriginStyle) Color.TRANSPARENT else pillFill)
        settingsBtn?.imageTintList = ColorStateList.valueOf(if (isOriginStyle) 0xEBFFFFFF.toInt() else palette.onSurfaceArgb)

        playerSwitchBg.setColor(if (isOriginStyle) ColorUtils.setAlphaComponent(Color.WHITE, 26) else pillFill)
        playerSwitchBadgeBg.setColor(palette.accentArgb)
        playerSwitchBadgeBg.cornerRadius = dp(7f * scale)
        playerSwitchBadge?.setTextColor(palette.onAccentArgb)

        sourcePill.setTextColor(palette.accentArgb)
        if (isOriginStyle) {
            titleView.setTextColor(0xFFFFFFFF.toInt())
            artistView.setTextColor(0xB8FFFFFF.toInt())
            posTimeView.setTextColor(0x99FFFFFF.toInt())
            durTimeView.setTextColor(0x99FFFFFF.toInt())
            seekBar.setColors(0xF0FFFFFF.toInt(), 0xB8FFFFFF.toInt())
        } else {
            titleView.setTextColor(palette.onSurfaceArgb)
            artistView.setTextColor(palette.onSurfaceMutedArgb)
            posTimeView.setTextColor(palette.onSurfaceMutedArgb)
            durTimeView.setTextColor(palette.onSurfaceMutedArgb)
            seekBar.setColors(palette.accentArgb, palette.onSurfaceMutedArgb)
        }

        prevBtn?.setFillColor(if (isOriginStyle) Color.TRANSPARENT else pillFill)
        prevBtn?.setIconTint(if (isOriginStyle) 0xF5FFFFFF.toInt() else palette.onSurfaceArgb)

        nextBtn?.setFillColor(if (isOriginStyle) Color.TRANSPARENT else pillFill)
        nextBtn?.setIconTint(if (isOriginStyle) 0xF5FFFFFF.toInt() else palette.onSurfaceArgb)

        applyLikeButtonStyle(palette, resolveDisplayedLiked(session))

        val isPlaying = session?.isPlaying == true
        if (isOriginStyle) {
            playPauseBtn?.setFillColor(Color.TRANSPARENT)
            playPauseBtn?.setVectorIcon(
                if (isPlaying) R.drawable.ic_md3_pause else R.drawable.ic_md3_play,
                0xFFFFFFFF.toInt()
            )
        } else {
            playPauseBtn?.setFillColor(palette.accentArgb)
            playPauseBtn?.setVectorIcon(
                if (isPlaying) R.drawable.ic_md3_pause else R.drawable.ic_md3_play,
                palette.onAccentArgb
            )
        }

        // MINI_PILL controls
        miniPrevBg.setColor(pillFill)
        miniPrevBtn?.imageTintList = ColorStateList.valueOf(palette.onSurfaceArgb)
        miniNextBg.setColor(pillFill)
        miniNextBtn?.imageTintList = ColorStateList.valueOf(palette.onSurfaceArgb)
        miniPlayBg.setColor(palette.accentArgb)
        miniPlayBg.cornerRadius = if (isPlaying) dp(11f * scale) else dp(20f * scale)
        miniPlayBtn?.setImageResource(if (isPlaying) R.drawable.ic_md3_pause else R.drawable.ic_md3_play)
        miniPlayBtn?.imageTintList = ColorStateList.valueOf(palette.onAccentArgb)
        miniProgressTrackBg.setColor(ColorUtils.setAlphaComponent(palette.onSurfaceMutedArgb, 64))
        miniProgressTrackBg.cornerRadius = dp(2f)
        miniProgressFillBg.setColor(palette.accentArgb)
        miniProgressFillBg.cornerRadius = dp(2f)

        artContainer.setBackgroundColor(if (isOriginStyle) Color.TRANSPARENT else pillFill)
        artPlaceholderIcon.imageTintList = ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(palette.accentArgb, 180)
        )
        vinylDiscView?.setColors(palette.accentArgb, pillFill)
        vinylDiscView?.setPlaying(isPlaying)

        if (session != null) {
            val nextSourceText = if (sessionCount > 1) {
                "${session.appLabel} · $sessionIndex/$sessionCount"
            } else {
                session.appLabel
            }
            if (sourcePill.text?.toString() != nextSourceText) {
                sourcePill.text = nextSourceText
            }
            if (titleView.text?.toString() != session.title) {
                titleView.text = session.title
                if (!slideHardwareLayerActive) titleView.isSelected = true
            }
            if (artistView.text?.toString() != session.artist) {
                artistView.text = session.artist
                if (!slideHardwareLayerActive) artistView.isSelected = true
            }
            likeBtn?.let { btn ->
                val nextVis = if (session.hasLikeAction) View.VISIBLE else View.GONE
                if (btn.visibility != nextVis) btn.visibility = nextVis
            }
            updateAlbumArt(session.albumArt)

            playerSwitchIcon?.let { iv ->
                val appIcon = MediaHubService.getAppIcon(context, session.packageName)
                val iconTag = if (appIcon != null) {
                    "app|${session.packageName}"
                } else {
                    "fallback|${session.packageName}|$scale|${palette.accentArgb}"
                }
                if (iv.tag != iconTag) {
                    iv.tag = iconTag
                    if (appIcon != null) {
                        iv.setPadding(0, 0, 0, 0)
                        iv.scaleType = ImageView.ScaleType.CENTER_CROP
                        iv.imageTintList = null
                        iv.setImageDrawable(appIcon)
                    } else {
                        val p = dp(10f * scale).roundToInt()
                        iv.setPadding(p, p, p, p)
                        iv.scaleType = ImageView.ScaleType.CENTER_INSIDE
                        iv.setImageResource(R.drawable.ic_md3_music_note)
                        iv.imageTintList = ColorStateList.valueOf(palette.accentArgb)
                    }
                }
            }
            playerSwitchBadge?.let { badge ->
                if (sessionCount > 1) {
                    val nextBadge = "$sessionIndex/$sessionCount"
                    if (badge.text?.toString() != nextBadge) badge.text = nextBadge
                    if (badge.visibility != View.VISIBLE) badge.visibility = View.VISIBLE
                } else if (badge.visibility != View.GONE) {
                    badge.visibility = View.GONE
                }
            }
        } else {
            val appName = context.getString(R.string.app_name)
            val emptyTitle = context.getString(R.string.overlay_no_player_title)
            val emptyArtist = context.getString(R.string.overlay_no_player_artist)
            if (sourcePill.text?.toString() != appName) sourcePill.text = appName
            if (titleView.text?.toString() != emptyTitle) titleView.text = emptyTitle
            if (artistView.text?.toString() != emptyArtist) artistView.text = emptyArtist
            likeBtn?.let { btn -> if (btn.visibility != View.GONE) btn.visibility = View.GONE }
            updateAlbumArt(null)
            playerSwitchIcon?.let { iv ->
                val emptyTag = "empty|$scale|${palette.accentArgb}"
                if (iv.tag != emptyTag) {
                    iv.tag = emptyTag
                    val p = dp(10f * scale).roundToInt()
                    iv.setPadding(p, p, p, p)
                    iv.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    iv.setImageResource(R.drawable.ic_md3_music_note)
                    iv.imageTintList = ColorStateList.valueOf(palette.accentArgb)
                }
            }
            playerSwitchBadge?.let { badge -> if (badge.visibility != View.GONE) badge.visibility = View.GONE }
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
        val btn = likeBtn ?: return
        if (cardStyle == PlayerCardStyle.ORIGIN_CARD) {
            btn.setFillColor(Color.TRANSPARENT)
            btn.setVectorIcon(
                if (isLiked) R.drawable.ic_md3_favorite else R.drawable.ic_md3_favorite_border,
                if (isLiked) palette.accentArgb else 0xCCFFFFFF.toInt()
            )
            return
        }
        val basePill = if (cardStyle == PlayerCardStyle.ARTWORK_GLASS) {
            ColorUtils.setAlphaComponent(palette.surfacePillArgb, 182)
        } else {
            palette.surfacePillArgb
        }
        btn.setFillColor(
            if (isLiked) ColorUtils.blendARGB(basePill, palette.accentArgb, 0.28f)
            else basePill
        )
        btn.setVectorIcon(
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
        if (holdSeekActive) return
        val session = currentSession
        if (session == null) {
            if (posTimeView.text?.toString() != "0:00") posTimeView.text = "0:00"
            if (durTimeView.text?.toString() != "0:00") durTimeView.text = "0:00"
            seekBar.setPlaybackState(0f, playing = false, canSeek = false)
            updateMiniProgress(0f)
            return
        }
        val pos = session.currentEstimatedPositionMs()
        val dur = session.durationMs
        val pendingTarget = pendingSeekTargetMs?.takeIf { SystemClock.uptimeMillis() < pendingSeekUntilMs }
        if (pendingTarget == null && pendingSeekTargetMs != null) {
            clearPendingSeek()
        }
        val projectedPendingPos = pendingTarget?.let { target ->
            val elapsed = (SystemClock.elapsedRealtime() - pendingSeekStartedElapsedMs).coerceAtLeast(0L)
            val projected = if (pendingSeekWasPlaying) {
                target + (elapsed * pendingSeekSpeed).toLong()
            } else {
                target
            }
            if (dur > 0L) projected.coerceIn(0L, dur) else projected.coerceAtLeast(0L)
        }
        val effectivePos = projectedPendingPos ?: pos
        val displayedPos = if (dur > 0L) {
            scrubPreviewFraction?.let { (dur * it).toLong() } ?: effectivePos
        } else {
            effectivePos
        }
        val nextPosText = if (displayedPos >= 0L) formatDuration(displayedPos) else "--:--"
        val nextDurText = if (dur > 0L) formatDuration(dur) else "--:--"
        if (posTimeView.text?.toString() != nextPosText) posTimeView.text = nextPosText
        if (durTimeView.text?.toString() != nextDurText) durTimeView.text = nextDurText
        val frac = if (dur > 0L && effectivePos >= 0L) (effectivePos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        val effectivePlaying = if (pendingTarget != null) (pendingSeekWasPlaying || session.isPlaying) else session.isPlaying
        seekBar.setPlaybackState(frac, playing = effectivePlaying, canSeek = dur > 0L)
        updateMiniProgress(frac)
    }

    private fun updateMiniProgress(fraction: Float) {
        val track = miniProgressTrack ?: return
        val fill = miniProgressFill ?: return
        pendingMiniProgressFraction = fraction
        val totalW = track.width
        if (totalW <= 0) {
            if (isAttachedToWindow && !isDismissing && !miniProgressPostPending) {
                miniProgressPostPending = true
                track.post(miniProgressRetryRunnable)
            }
            return
        }
        val targetW = (totalW * fraction.coerceIn(0f, 1f)).roundToInt()
        val lp = fill.layoutParams
        if (lp.width != targetW) {
            lp.width = targetW
            fill.layoutParams = lp
        }
    }

    private fun applyLayoutMetrics() {
        layoutInitialized = true
        val scale = currentSettings.scaleFactor.coerceIn(0.75f, 1.25f)

        when (cardStyle) {
            PlayerCardStyle.MINI_PILL -> applyMiniPillMetrics(scale)
            PlayerCardStyle.ORIGIN_CARD -> applyOriginCardMetrics(scale)
            PlayerCardStyle.MD3E_CARD -> applyMd3eCardMetrics(scale)
            PlayerCardStyle.VINYL -> applyVinylMetrics(scale)
            PlayerCardStyle.ARTWORK_GLASS -> applyArtworkGlassMetrics(scale)
            PlayerCardStyle.COMPACT -> applyCompactMetrics(scale)
        }
    }

    private fun applyStandardButtonMetrics(
        scale: Float,
        btnHeightDp: Float,
        topMarginDp: Float,
        maxSquareHeightPx: Int = Int.MAX_VALUE,
        btnGapDp: Float = 7f
    ) {
        val desiredH = dp(btnHeightDp * scale).roundToInt()
        val btnH = min(desiredH, maxSquareHeightPx).coerceAtLeast(dp(26f).roundToInt())
        val btnGap = dp(btnGapDp * scale).roundToInt()
        val iconPad = (btnH * 0.23f).roundToInt().coerceAtLeast(dp(7f).roundToInt())
        (buttonGroup.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(topMarginDp * scale).roundToInt()

        val pillRadius = btnH / 2f
        val pressedRadius = dp(11f * scale)
        val isPlaying = currentSession?.isPlaying == true

        prevBtn?.restingCornerRadiusPx = pillRadius
        prevBtn?.pressedCornerRadiusPx = pressedRadius
        nextBtn?.restingCornerRadiusPx = pillRadius
        nextBtn?.pressedCornerRadiusPx = pressedRadius
        likeBtn?.restingCornerRadiusPx = pillRadius
        likeBtn?.pressedCornerRadiusPx = pressedRadius

        playPauseBtn?.restingCornerRadiusPx = if (isPlaying) dp(15f * scale) else pillRadius
        playPauseBtn?.pressedCornerRadiusPx = dp(10f * scale)

        buttonGroup.updateMetrics(heightPx = btnH, gapPx = btnGap, iconPaddingPx = iconPad)
    }

    private fun applyArtRoundedOutline(radiusPx: Float) {
        if (abs(artCornerRadiusPx - radiusPx) >= 0.5f) {
            artCornerRadiusPx = radiusPx
            artContainer.invalidateOutline()
        }
    }

    private fun applySmallActionBtnSize(btn: ImageView, sizeDp: Float, iconPadDp: Float, scale: Float, marginStartDp: Float = 0f) {
        val sz = dp(sizeDp * scale).roundToInt().coerceAtLeast(dp(26f).roundToInt())
        val pad = dp(iconPadDp * scale).roundToInt().coerceAtLeast(dp(5f).roundToInt())
        btn.setPadding(pad, pad, pad, pad)
        btn.layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
            if (marginStartDp > 0f) marginStart = dp(marginStartDp * scale).roundToInt()
        }
    }

    private fun floatingUnitBtnWidthPx(padPx: Int, scale: Float): Int {
        val innerW = (layoutSpec.cardRect.width() - padPx * 2f).coerceAtLeast(dp(160f))
        return ((innerW - dp(7f * scale) * 3f) / 4.44f).roundToInt()
    }

    private fun applyCompactMetrics(scale: Float) {
        val pad = dp(15f * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

        val artSize = dp(58f * scale).roundToInt().coerceAtLeast(dp(44f).roundToInt())
        artContainer.layoutParams = LinearLayout.LayoutParams(artSize, artSize).apply {
            marginEnd = dp(12f * scale).roundToInt()
        }
        val artIconPad = dp(14f * scale).roundToInt()
        artPlaceholderIcon.setPadding(artIconPad, artIconPad, artIconPad, artIconPad)
        applyArtRoundedOutline(dp(16f * scale))

        sourcePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)
        sourcePill.setPadding(dp(9f * scale).roundToInt(), dp(3f * scale).roundToInt(), dp(9f * scale).roundToInt(), dp(3f * scale).roundToInt())
        applySmallActionBtnSize(audioOutputBtn, 28f, 6f, scale, marginStartDp = 6f)

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f * scale)
        (titleView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(4f * scale).roundToInt()
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * scale)

        (seekBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
            height = dp(30f * scale).roundToInt().coerceAtLeast(dp(26f).roundToInt())
            topMargin = dp(7f * scale).roundToInt()
        }
        posTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        durTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        applyStandardButtonMetrics(scale, btnHeightDp = 48f, topMarginDp = 10f, maxSquareHeightPx = floatingUnitBtnWidthPx(pad, scale))
    }

    private fun applyArtworkGlassMetrics(scale: Float) {
        val pad = dp(16f * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

        sourcePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)
        sourcePill.setPadding(dp(10f * scale).roundToInt(), dp(4f * scale).roundToInt(), dp(10f * scale).roundToInt(), dp(4f * scale).roundToInt())
        applySmallActionBtnSize(audioOutputBtn, 30f, 6.5f, scale, marginStartDp = 8f)

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f * scale)
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * scale)
        (artistView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(2f * scale).roundToInt()

        (seekBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
            height = dp(30f * scale).roundToInt().coerceAtLeast(dp(26f).roundToInt())
            topMargin = dp(7f * scale).roundToInt()
        }
        posTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        durTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        applyStandardButtonMetrics(scale, btnHeightDp = 48f, topMarginDp = 10f, maxSquareHeightPx = floatingUnitBtnWidthPx(pad, scale))
    }

    private fun applyVinylMetrics(scale: Float) {
        val pad = dp(14f * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

        val discSize = dp(64f * scale).roundToInt().coerceAtLeast(dp(50f).roundToInt())
        vinylDiscView?.layoutParams = LinearLayout.LayoutParams(discSize, discSize).apply {
            marginEnd = dp(12f * scale).roundToInt()
        }

        sourcePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)
        sourcePill.setPadding(dp(9f * scale).roundToInt(), dp(3f * scale).roundToInt(), dp(9f * scale).roundToInt(), dp(3f * scale).roundToInt())
        applySmallActionBtnSize(audioOutputBtn, 28f, 6f, scale, marginStartDp = 6f)

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f * scale)
        (titleView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(4f * scale).roundToInt()
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f * scale)

        (seekBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
            height = dp(28f * scale).roundToInt().coerceAtLeast(dp(24f).roundToInt())
            topMargin = dp(5f * scale).roundToInt()
        }
        posTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        durTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        applyStandardButtonMetrics(scale, btnHeightDp = 46f, topMarginDp = 8f, maxSquareHeightPx = floatingUnitBtnWidthPx(pad, scale))
    }

    private fun applyOriginCardMetrics(scale: Float) {
        val hPad = dp((if (isLandscape) 18f else 22f) * scale).roundToInt()
        val topPad = dp((if (isLandscape) 14f else 18f) * scale).roundToInt()
        val botPad = dp((if (isLandscape) 14f else 18f) * scale).roundToInt()
        cardContainer.setPadding(hPad, topPad, hPad, botPad)

        val topBtnDp = if (isLandscape) 34f else 38f
        applySmallActionBtnSize(audioOutputBtn, topBtnDp, 6.5f, scale)
        settingsBtn?.let { applySmallActionBtnSize(it, topBtnDp, 6.5f, scale) }

        val cardW = layoutSpec.cardRect.width()
        val cardH = layoutSpec.cardRect.height()
        val artIconPad = (min(cardW, cardH) * 0.24f).roundToInt()
        artPlaceholderIcon.setPadding(artIconPad, artIconPad, artIconPad, artIconPad)

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (isLandscape) 18.5f else 21.5f) * scale)
        (titleView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(4f * scale).roundToInt()
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (isLandscape) 12.5f else 13.5f) * scale)
        (artistView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(2f * scale).roundToInt()

        (seekBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
            height = dp((if (isLandscape) 26f else 30f) * scale).roundToInt().coerceAtLeast(dp(24f).roundToInt())
            topMargin = dp((if (isLandscape) 6f else 10f) * scale).roundToInt()
        }
        posTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)
        durTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f * scale)

        val innerW = (cardW - hPad * 2f).coerceAtLeast(dp(160f))
        val controlsAvailW = if (isLandscape) (innerW * 0.52f).coerceAtLeast(dp(150f)) else innerW
        val btnGapDp = if (isLandscape) 4f else 6f
        val btnGap = dp(btnGapDp * scale).roundToInt()
        val unitBtnW = ((controlsAvailW - btnGap * 4f) / 5.12f).roundToInt()
        val desiredBtnDp = if (isLandscape) 40f else 44f
        val btnH = min(dp(desiredBtnDp * scale).roundToInt(), unitBtnW)
            .coerceAtLeast(dp(28f).roundToInt())
        val switchSize = (btnH * 0.86f).roundToInt().coerceAtLeast(dp(28f).roundToInt())

        (originControlsRow?.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
            dp((if (isLandscape) 8f else 12f) * scale).roundToInt()
        playerSwitchContainer?.layoutParams = LinearLayout.LayoutParams(switchSize, switchSize).apply {
            marginEnd = dp((if (isLandscape) 6f else 10f) * scale).roundToInt()
            topMargin = 0
        }
        playerSwitchIconClip?.invalidateOutline()
        playerSwitchBadge?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f * scale)
        playerSwitchBadge?.setPadding(dp(4f).roundToInt(), dp(1f).roundToInt(), dp(4f).roundToInt(), dp(1f).roundToInt())

        applyStandardButtonMetrics(
            scale = scale,
            btnHeightDp = desiredBtnDp,
            topMarginDp = 0f,
            maxSquareHeightPx = unitBtnW,
            btnGapDp = btnGapDp
        )
    }

    private fun applyMd3eCardMetrics(scale: Float) {
        val pad = dp((if (isLandscape) 14f else 16f) * scale).roundToInt()
        cardContainer.setPadding(pad, pad, pad, pad)

        val topBtnDp = if (isLandscape) 32f else 36f
        applySmallActionBtnSize(audioOutputBtn, topBtnDp, 7.5f, scale)
        settingsBtn?.let { applySmallActionBtnSize(it, topBtnDp, 7.5f, scale) }

        val cardW = layoutSpec.cardRect.width()
        val cardH = layoutSpec.cardRect.height()
        val innerW = (cardW - pad * 2f).coerceAtLeast(dp(160f))
        val innerH = (cardH - pad * 2f).coerceAtLeast(dp(160f))

        val artSize = if (isLandscape) {
            min(innerH, innerW * 0.44f).roundToInt().coerceAtLeast(dp(110f).roundToInt())
        } else {
            val reserved = dp(208f * scale)
            min(innerW, (innerH - reserved).coerceAtLeast(dp(120f))).roundToInt()
        }

        artContainer.layoutParams = LinearLayout.LayoutParams(artSize, artSize).apply {
            if (isLandscape) {
                marginEnd = dp(14f * scale).roundToInt()
            } else {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12f * scale).roundToInt()
            }
        }
        val artIconPad = (artSize * 0.28f).roundToInt()
        artPlaceholderIcon.setPadding(artIconPad, artIconPad, artIconPad, artIconPad)
        applyArtRoundedOutline(dp(22f * scale))

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (isLandscape) 16.5f else 18f) * scale)
        (titleView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10f * scale).roundToInt()
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (isLandscape) 13f else 14f) * scale)
        (artistView.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(2f * scale).roundToInt()

        (seekBar.layoutParams as? LinearLayout.LayoutParams)?.apply {
            height = dp(34f * scale).roundToInt().coerceAtLeast(dp(28f).roundToInt())
            topMargin = dp(3f * scale).roundToInt()
        }
        posTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)
        durTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)

        val btnGapDp = if (isLandscape) 5.5f else 6.5f
        val btnGap = dp(btnGapDp * scale).roundToInt()
        val controlsAvailW = if (isLandscape) {
            (innerW - artSize - dp(14f * scale)).coerceAtLeast(dp(160f))
        } else {
            innerW
        }
        val unitBtnW = ((controlsAvailW - btnGap * 4f) / 5.32f).roundToInt()
        val desiredBtnDp = if (isLandscape) 40f else 44f
        val btnH = min(dp(desiredBtnDp * scale).roundToInt(), unitBtnW)
            .coerceAtLeast(dp(26f).roundToInt())

        (originControlsRow?.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10f * scale).roundToInt()
        playerSwitchContainer?.layoutParams = LinearLayout.LayoutParams(btnH, btnH).apply {
            marginEnd = btnGap
            topMargin = 0
        }
        playerSwitchIconClip?.invalidateOutline()
        playerSwitchBadge?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f * scale)
        playerSwitchBadge?.setPadding(dp(4f).roundToInt(), dp(1f).roundToInt(), dp(4f).roundToInt(), dp(1f).roundToInt())

        applyStandardButtonMetrics(
            scale = scale,
            btnHeightDp = desiredBtnDp,
            topMarginDp = 0f,
            maxSquareHeightPx = unitBtnW,
            btnGapDp = btnGapDp
        )
    }

    private fun applyMiniPillMetrics(scale: Float) {
        val hPad = dp(11f * scale).roundToInt()
        val vPad = dp(9f * scale).roundToInt()
        cardContainer.setPadding(hPad, vPad, hPad, dp(7f * scale).roundToInt())

        val artSize = dp(46f * scale).roundToInt().coerceAtLeast(dp(36f).roundToInt())
        artContainer.layoutParams = LinearLayout.LayoutParams(artSize, artSize).apply {
            marginEnd = dp(9f * scale).roundToInt()
        }
        val artIconPad = dp(10f * scale).roundToInt()
        artPlaceholderIcon.setPadding(artIconPad, artIconPad, artIconPad, artIconPad)
        applyArtRoundedOutline(dp(12f * scale))

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f * scale)
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * scale)

        applySmallActionBtnSize(audioOutputBtn, 28f, 6f, scale, marginStartDp = 6f)
        miniPrevBtn?.let { applySmallActionBtnSize(it, 28f, 6f, scale, marginStartDp = 4f) }
        miniPlayBtn?.let { applySmallActionBtnSize(it, 36f, 8f, scale, marginStartDp = 4f) }
        miniNextBtn?.let { applySmallActionBtnSize(it, 28f, 6f, scale, marginStartDp = 4f) }

        (miniProgressTrack?.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(6f * scale).roundToInt()
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val min = (totalSec % 3600L) / 60L
        val sec = totalSec % 60L
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, min, sec)
        }
        val fmt = if (cardStyle == PlayerCardStyle.ORIGIN_CARD) "%02d:%02d" else "%d:%02d"
        return String.format(Locale.US, fmt, min, sec)
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private class OriginArtFadeView(
        context: Context,
        private val landscape: Boolean
    ) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var tintColor: Int = 0xFF181316.toInt()
        private var shaderW: Int = -1
        private var shaderH: Int = -1
        private var shaderColor: Int = 0

        init {
            isClickable = false
            isFocusable = false
        }

        fun setTintColor(argb: Int) {
            val opaque = ColorUtils.setAlphaComponent(argb, 255)
            if (tintColor == opaque) return
            tintColor = opaque
            shaderW = -1
            invalidate()
        }

        private fun ensureShader(w: Int, h: Int) {
            if (w == shaderW && h == shaderH && tintColor == shaderColor) return
            shaderW = w
            shaderH = h
            shaderColor = tintColor

            val c = tintColor
            val topVignette = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(c, Color.BLACK, 0.35f),
                if (landscape) 86 else 132
            )
            val colors = intArrayOf(
                topVignette,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                ColorUtils.setAlphaComponent(c, 185),
                c,
                c
            )
            val positions = if (landscape) {
                floatArrayOf(0f, 0.14f, 0.34f, 0.48f, 0.56f, 1f)
            } else {
                floatArrayOf(0f, 0.16f, 0.40f, 0.57f, 0.66f, 1f)
            }
            paint.shader = if (landscape) {
                LinearGradient(0f, 0f, w.toFloat(), 0f, colors, positions, Shader.TileMode.CLAMP)
            } else {
                LinearGradient(0f, 0f, 0f, h.toFloat(), colors, positions, Shader.TileMode.CLAMP)
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            ensureShader(width, height)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    companion object {
        private const val OPTIMISTIC_LIKE_TIMEOUT_MS = 4500L
        private const val SEEK_HOLD_TIMEOUT_MS = 1600L
        private const val SEEK_ARRIVAL_TOLERANCE_MS = 2200L
        private const val VELOCITY_RING_SIZE = 8
    }
}
