package com.bgbxxx.originplayer.overlay

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.PlayerCardStyle
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.AudioOutputType
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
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
    val systemBlurEnabled: Boolean,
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
    val systemBlurEnabled: Boolean,
    val liveBlurActive: Boolean,
    val targetBlurPx: Int,
    val outputType: AudioOutputType
)

object OriginCardBridge {
    private val pendingPayload = AtomicReference<OriginCardLaunchPayload?>(null)
    private val activeLock = Any()
    private var activeActivityRef: WeakReference<OriginCardActivity>? = null
    private var activeLaunchId: Int = -1

    fun setPending(payload: OriginCardLaunchPayload) {
        pendingPayload.set(payload)
    }

    fun consumePending(): OriginCardLaunchPayload? = pendingPayload.getAndSet(null)

    /**
     * Atomically clears the pending payload only if it belongs to launchId.
     * Returns the cleared payload when OverlayWindowManager still owns its Bitmap,
     * or null if OriginCardActivity already consumed it.
     */
    fun clearPendingIfMatches(launchId: Int): OriginCardLaunchPayload? {
        while (true) {
            val cur = pendingPayload.get() ?: return null
            if (cur.launchId != launchId) return null
            if (pendingPayload.compareAndSet(cur, null)) return cur
        }
    }

    fun attachActivity(activity: OriginCardActivity, launchId: Int) {
        synchronized(activeLock) {
            activeActivityRef = WeakReference(activity)
            activeLaunchId = launchId
        }
    }

    fun detachActivity(activity: OriginCardActivity) {
        synchronized(activeLock) {
            if (activeActivityRef?.get() === activity) {
                activeActivityRef = null
                activeLaunchId = -1
            }
        }
    }

    fun isLaunchAttached(launchId: Int): Boolean {
        synchronized(activeLock) {
            return activeLaunchId == launchId && activeActivityRef?.get() != null
        }
    }

    fun dispatchState(state: OriginCardLiveState) {
        val activity = synchronized(activeLock) { activeActivityRef?.get() }
        activity?.applyLiveState(state)
    }

    fun requestImmediateClose() {
        val activity = synchronized(activeLock) { activeActivityRef?.get() }
        activity?.closeImmediately()
    }

    fun requestCloseIfMatches(launchId: Int) {
        val activity = synchronized(activeLock) {
            if (activeLaunchId == launchId) activeActivityRef?.get() else null
        }
        activity?.closeImmediately()
    }
}

/**
 * Translucent Activity host for fullscreen ORIGIN_CARD.
 * Runs at TYPE_BASE_APPLICATION Z-order (above normal apps/games, strictly BELOW
 * Status Bar, Control Center/Notification Shade, Volume Panel, and Screenshot Preview).
 */
class OriginCardActivity : ComponentActivity() {

    private var overlayView: PlayerOverlayView? = null
    private var ownedScreenshotBackdrop: Bitmap? = null
    private var launchId: Int = -1
    private var onClosedCallback: ((Int) -> Unit)? = null
    private var closedNotified: Boolean = false
    private var systemBlurEnabled: Boolean = false
    private var liveBlurActive: Boolean = false
    private var targetBlurPx: Int = 0
    private var lastAppliedBlurPx: Int = -1
    private var lastBlurFraction: Float = 0f
    private var lastBlurUpdateMs: Long = 0L
    private var lastConfigOrientation: Int = Configuration.ORIENTATION_UNDEFINED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerZeroTransitions()

        lastConfigOrientation = resources.configuration.orientation
        volumeControlStream = AudioManager.STREAM_MUSIC
        configureWindow()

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

        val payload = OriginCardBridge.consumePending()
        if (payload == null) {
            finishWithoutAnimation()
            return
        }
        bindPayload(payload)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val payload = OriginCardBridge.consumePending() ?: return
        registerZeroTransitions()
        bindPayload(payload)
    }

    private fun bindPayload(payload: OriginCardLaunchPayload) {
        // Release any previous payload cleanly before replacing (singleInstance reuse)
        if (overlayView != null) {
            overlayView?.clearBackdrops()
            val prevBmp = ownedScreenshotBackdrop
            ownedScreenshotBackdrop = null
            if (prevBmp != null && prevBmp !== payload.screenshotBackdrop) {
                runCatching { if (!prevBmp.isRecycled) prevBmp.recycle() }
            }
            notifyClosedOnce()
        }

        closedNotified = false
        launchId = payload.launchId
        onClosedCallback = payload.onClosed
        ownedScreenshotBackdrop = payload.screenshotBackdrop
        systemBlurEnabled = payload.systemBlurEnabled
        liveBlurActive = payload.liveBlurActive
        targetBlurPx = payload.targetBlurPx
        lastBlurFraction = 0f
        lastAppliedBlurPx = 0

        window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        runCatching { window?.setBackgroundBlurRadius(0) }

        val overlay = PlayerOverlayView(
            context = this,
            cardStyle = payload.layoutSpec.cardStyle,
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
            systemBlurEnabled = payload.systemBlurEnabled,
            outputType = payload.outputType
        )
        overlayView = overlay
        setContentView(overlay)

        OriginCardBridge.attachActivity(this, payload.launchId)
        payload.onAttached(payload.launchId)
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
        win.isNavigationBarContrastEnforced = false
        win.isStatusBarContrastEnforced = false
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
        val clampedFrac = fraction.coerceIn(0f, 1f)
        lastBlurFraction = clampedFrac
        val win = window ?: return
        val maxBlur = if (liveBlurActive) targetBlurPx else 0
        val nextBlur = (maxBlur * clampedFrac).roundToInt().coerceIn(0, MAX_BLUR_RADIUS_PX)
        if (nextBlur == lastAppliedBlurPx) return
        val isEndpoint = clampedFrac <= 0.01f || clampedFrac >= 0.99f || nextBlur == 0 || nextBlur == maxBlur
        val now = SystemClock.uptimeMillis()
        if (!isEndpoint && (kotlin.math.abs(nextBlur - lastAppliedBlurPx) < BLUR_STEP_PX || (now - lastBlurUpdateMs) < BLUR_MIN_INTERVAL_MS)) {
            return
        }
        lastAppliedBlurPx = nextBlur
        lastBlurUpdateMs = now
        runCatching { win.setBackgroundBlurRadius(nextBlur) }
    }

    fun applyLiveState(state: OriginCardLiveState) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val blurChanged = systemBlurEnabled != state.systemBlurEnabled ||
                liveBlurActive != state.liveBlurActive ||
                targetBlurPx != state.targetBlurPx
            systemBlurEnabled = state.systemBlurEnabled
            liveBlurActive = state.liveBlurActive
            targetBlurPx = state.targetBlurPx
            overlayView?.bindState(
                settings = state.settings,
                session = state.session,
                sessionIndex = state.sessionIndex,
                sessionCount = state.sessionCount,
                liveBlurActive = state.liveBlurActive,
                systemBlurEnabled = state.systemBlurEnabled,
                outputType = state.outputType
            )
            if (blurChanged) {
                updateWindowBlurFraction(lastBlurFraction)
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
        if (lastConfigOrientation != Configuration.ORIENTATION_UNDEFINED &&
            newConfig.orientation != lastConfigOrientation
        ) {
            finishWithoutAnimation()
        } else {
            lastConfigOrientation = newConfig.orientation
        }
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
        // Clear ImageViews first so no final draw frame can reference a recycled screenshot Bitmap
        overlayView?.clearBackdrops()
        overlayView = null
        val bmp = ownedScreenshotBackdrop
        ownedScreenshotBackdrop = null
        if (bmp != null) {
            runCatching { if (!bmp.isRecycled) bmp.recycle() }
        }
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

    private fun registerZeroTransitions() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // On Android 14+, OVERRIDE_TRANSITION_CLOSE must be registered BEFORE finish()
                // with non-zero @AnimRes; passing 0 falls back to the default launcher close animation.
                overrideActivityTransition(
                    OVERRIDE_TRANSITION_OPEN,
                    R.anim.origin_no_anim_enter,
                    R.anim.origin_no_anim_enter
                )
                overrideActivityTransition(
                    OVERRIDE_TRANSITION_CLOSE,
                    R.anim.origin_no_anim_enter,
                    R.anim.origin_no_anim_exit
                )
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }

    private fun finishWithoutAnimation() {
        notifyClosedOnce()
        overlayView?.alpha = 0f
        runCatching { window?.setBackgroundBlurRadius(0) }
        if (!isFinishing) {
            finish()
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }

    companion object {
        private const val MAX_BLUR_RADIUS_PX = 140
        private const val BLUR_STEP_PX = 3
        private const val BLUR_MIN_INTERVAL_MS = 16L
    }
}
