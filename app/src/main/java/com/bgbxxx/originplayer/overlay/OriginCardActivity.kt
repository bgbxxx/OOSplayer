package com.bgbxxx.originplayer.overlay

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.PlayerCardStyle
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.AudioOutputType
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

data class OriginCardLaunchPayload(
    val launchId: Int,
    val settings: PlayerSettings,
    val session: MediaSessionSnapshot?,
    val sessionIndex: Int,
    val sessionCount: Int,
    val edgeSide: EdgeSide,
    val isLandscape: Boolean,
    val layoutSpec: OverlayLayoutSpec,
    val dismissTravelPx: Float,
    val screenshotBackdrop: Bitmap?,
    val liveBlurActive: Boolean,
    val targetBlurPx: Int,
    val outputType: AudioOutputType,
    val onAttached: (Int) -> Unit,
    val onClosed: (Int) -> Unit
)

data class OriginCardLiveState(
    val settings: PlayerSettings,
    val session: MediaSessionSnapshot?,
    val sessionIndex: Int,
    val sessionCount: Int,
    val liveBlurActive: Boolean,
    val targetBlurPx: Int,
    val outputType: AudioOutputType
)

object OriginCardBridge {
    @Volatile
    private var pendingPayload: OriginCardLaunchPayload? = null
    private var activeActivityRef: WeakReference<OriginCardActivity>? = null

    fun setPending(payload: OriginCardLaunchPayload) {
        pendingPayload = payload
    }

    fun consumePending(): OriginCardLaunchPayload? {
        val p = pendingPayload
        pendingPayload = null
        return p
    }

    fun clearPendingIfMatches(launchId: Int) {
        if (pendingPayload?.launchId == launchId) {
            pendingPayload = null
        }
    }

    fun attachActivity(activity: OriginCardActivity) {
        activeActivityRef = WeakReference(activity)
    }

    fun detachActivity(activity: OriginCardActivity) {
        if (activeActivityRef?.get() === activity) {
            activeActivityRef = null
        }
    }

    fun dispatchState(state: OriginCardLiveState) {
        activeActivityRef?.get()?.applyLiveState(state)
    }

    fun requestImmediateClose() {
        activeActivityRef?.get()?.closeImmediately()
    }
}

/**
 * Translucent Activity host for fullscreen ORIGIN_CARD.
 * Runs at TYPE_BASE_APPLICATION Z-order (above normal apps/games, strictly BELOW
 * Status Bar, Control Center/Notification Shade, Volume Panel, and Screenshot Preview).
 */
class OriginCardActivity : ComponentActivity() {

    private var overlayView: PlayerOverlayView? = null
    private var launchId: Int = -1
    private var onClosedCallback: ((Int) -> Unit)? = null
    private var closedNotified: Boolean = false
    private var liveBlurActive: Boolean = false
    private var targetBlurPx: Int = 0
    private var lastAppliedBlurPx: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitionAnimations(isOpen = true)

        val payload = OriginCardBridge.consumePending()
        if (payload == null) {
            finishWithoutAnimation()
            return
        }

        launchId = payload.launchId
        onClosedCallback = payload.onClosed
        liveBlurActive = payload.liveBlurActive
        targetBlurPx = payload.targetBlurPx

        volumeControlStream = AudioManager.STREAM_MUSIC
        configureWindow()

        val overlay = PlayerOverlayView(
            context = this,
            cardStyle = PlayerCardStyle.ORIGIN_CARD,
            edgeSide = payload.edgeSide,
            isLandscape = payload.isLandscape,
            layoutSpec = payload.layoutSpec,
            dismissTravelPx = payload.dismissTravelPx,
            screenshotBackdrop = payload.screenshotBackdrop,
            onDragChanged = { _, _ -> },
            onBlurFractionChanged = { frac ->
                updateWindowBlurFraction(frac)
            },
            onDismissStarted = {
                window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            },
            onDismissFinished = {
                finishWithoutAnimation()
            }
        )
        overlay.bindState(
            settings = payload.settings,
            session = payload.session,
            sessionIndex = payload.sessionIndex,
            sessionCount = payload.sessionCount,
            liveBlurActive = payload.liveBlurActive,
            outputType = payload.outputType
        )
        overlayView = overlay
        setContentView(overlay)

        OriginCardBridge.attachActivity(this)
        payload.onAttached(payload.launchId)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val view = overlayView
                if (view != null) {
                    view.animateDismiss(0f)
                } else {
                    finishWithoutAnimation()
                }
            }
        })
    }

    private fun configureWindow() {
        val win = window ?: return
        win.setDecorFitsSystemWindows(false)
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        @Suppress("DEPRECATION")
        win.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        win.navigationBarColor = Color.TRANSPARENT
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        win.attributes = win.attributes.apply {
            format = PixelFormat.TRANSLUCENT
            dimAmount = 0f
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        lastAppliedBlurPx = 0
        runCatching { win.setBackgroundBlurRadius(0) }
    }

    private fun updateWindowBlurFraction(fraction: Float) {
        val win = window ?: return
        val maxBlur = if (liveBlurActive) targetBlurPx else 0
        val nextBlur = (maxBlur * fraction.coerceIn(0f, 1f)).roundToInt().coerceIn(0, MAX_BLUR_RADIUS_PX)
        if (nextBlur == lastAppliedBlurPx) return
        lastAppliedBlurPx = nextBlur
        runCatching { win.setBackgroundBlurRadius(nextBlur) }
    }

    fun applyLiveState(state: OriginCardLiveState) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val blurChanged = liveBlurActive != state.liveBlurActive || targetBlurPx != state.targetBlurPx
            liveBlurActive = state.liveBlurActive
            targetBlurPx = state.targetBlurPx
            overlayView?.bindState(
                settings = state.settings,
                session = state.session,
                sessionIndex = state.sessionIndex,
                sessionCount = state.sessionCount,
                liveBlurActive = state.liveBlurActive,
                outputType = state.outputType
            )
            if (blurChanged && lastAppliedBlurPx > 0) {
                updateWindowBlurFraction(1f)
            }
        }
    }

    fun closeImmediately() {
        runOnUiThread {
            finishWithoutAnimation()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        finishWithoutAnimation()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        finishWithoutAnimation()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) {
            finishWithoutAnimation()
        }
    }

    override fun onDestroy() {
        OriginCardBridge.detachActivity(this)
        notifyClosedOnce()
        super.onDestroy()
    }

    private fun notifyClosedOnce() {
        if (closedNotified) return
        closedNotified = true
        val id = launchId
        val cb = onClosedCallback
        onClosedCallback = null
        if (id >= 0) cb?.invoke(id)
    }

    private fun finishWithoutAnimation() {
        notifyClosedOnce()
        if (!isFinishing) {
            finish()
        }
        disableTransitionAnimations(isOpen = false)
    }

    private fun disableTransitionAnimations(isOpen: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(
                    if (isOpen) OVERRIDE_TRANSITION_OPEN else OVERRIDE_TRANSITION_CLOSE,
                    0,
                    0
                )
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }

    companion object {
        private const val MAX_BLUR_RADIUS_PX = 140
    }
}
