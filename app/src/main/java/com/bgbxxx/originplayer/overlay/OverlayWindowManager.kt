package com.bgbxxx.originplayer.overlay

import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.service.EdgeAccessibilityService
import com.bgbxxx.originplayer.theme.PlayerThemeResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// Unified single-Dialog player overlay: card + live blur move 1:1 on the same SurfaceFlinger layer
class OverlayWindowManager(
    private val service: EdgeAccessibilityService,
    private val prefs: PlayerPrefs
) {

    private val windowManager =
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var edgeTriggerView: EdgeTriggerView? = null
    private var lastTriggerWidthPx: Int = -1
    private var lastTriggerHeightPx: Int = -1
    private var lastTriggerBottomOffsetPx: Int = -1
    private var sizePreviewView: WindowSizePreviewView? = null

    private var screenInteractive: Boolean = queryScreenInteractive()
    private var screenReceiverRegistered: Boolean = false
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val nextInteractive = when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> false
                Intent.ACTION_SCREEN_ON -> true
                else -> return
            }
            if (screenInteractive != nextInteractive) {
                screenInteractive = nextInteractive
                applyAllOverlays()
            }
        }
    }

    private var playerDialog: Dialog? = null
    private var playerOverlayView: PlayerOverlayView? = null
    private var playerBaseX: Int = 0
    private var lastAppliedDragX: Int = Int.MIN_VALUE
    private var lastAppliedDragAlpha: Float = -1f

    private var lastOpenSeq = OverlayPreviewBus.state.value.openPlayerSeq
    private var lastSettings: PlayerSettings = prefs.read()
    private var lastSessions: List<MediaSessionSnapshot> = emptyList()
    private var lastSelectedPkg: String? = null
    private var lastLandscape: Boolean = EdgeAccessibilityService.isLandscape.value
    private var lastKeyboardVisible: Boolean = EdgeAccessibilityService.isKeyboardVisible.value
    private var lastPreview: OverlayPreviewState = OverlayPreviewBus.state.value

    private val refreshPreviewRunnable = Runnable { applyAllOverlays() }

    private val blurEnabledListener = java.util.function.Consumer<Boolean> { enabled ->
        _crossWindowBlurEnabled.value = enabled
        mainHandler.post {
            val win = playerDialog?.window ?: return@post
            val radius = if (enabled) computeTargetBlurPx() else 0
            runCatching { win.setBackgroundBlurRadius(radius) }
            applyAllOverlays()
        }
    }

    fun start() {
        screenInteractive = queryScreenInteractive()
        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    service,
                    screenStateReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                screenReceiverRegistered = true
            }
        }
        _crossWindowBlurEnabled.value = queryCrossWindowBlurEnabled()
        runCatching {
            windowManager.addCrossWindowBlurEnabledListener(service.mainExecutor, blurEnabledListener)
        }

        scope.launch {
            val envFlow = combine(
                EdgeAccessibilityService.isLandscape,
                EdgeAccessibilityService.isKeyboardVisible
            ) { landscape, keyboard -> landscape to keyboard }

            combine(
                prefs.settings,
                MediaHubService.sessions,
                MediaHubService.selectedPackage,
                envFlow,
                OverlayPreviewBus.state
            ) { settings, sessions, selectedPkg, env, preview ->
                StateBundle(settings, sessions, selectedPkg, env.first, env.second, preview)
            }.collect { bundle ->
                runCatching {
                    lastSettings = bundle.settings
                    lastSessions = bundle.sessions
                    lastSelectedPkg = bundle.selectedPkg
                    lastLandscape = bundle.isLandscape
                    lastKeyboardVisible = bundle.isKeyboardVisible
                    lastPreview = bundle.preview

                    if (bundle.preview.openPlayerSeq != lastOpenSeq) {
                        lastOpenSeq = bundle.preview.openPlayerSeq
                        openPlayerOverlay(bypassKeyboardGuard = true)
                    }
                    applyAllOverlays()
                }.onFailure { err ->
                    recordError("collect", err)
                }
            }
        }
    }

    fun onConfigurationChanged() {
        mainHandler.post {
            if (playerDialog != null) {
                dismissPlayerOverlay(reapply = false)
            }
            applyAllOverlays()
        }
    }

    fun stop() {
        mainHandler.removeCallbacks(refreshPreviewRunnable)
        if (screenReceiverRegistered) {
            screenReceiverRegistered = false
            runCatching { service.unregisterReceiver(screenStateReceiver) }
        }
        runCatching {
            windowManager.removeCrossWindowBlurEnabledListener(blurEnabledListener)
        }
        scope.cancel()
        dismissPlayerOverlay(reapply = false)
        removeSizePreview()
        removeEdgeTrigger()
        _triggerAttached.value = false
    }

    private fun queryScreenInteractive(): Boolean {
        val pm = service.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isInteractive ?: true
    }

    private fun queryCrossWindowBlurEnabled(): Boolean =
        runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

    private fun activeSession(): MediaSessionSnapshot? =
        lastSessions.firstOrNull { it.packageName == lastSelectedPkg } ?: lastSessions.firstOrNull()

    private fun computeTargetBlurPx(): Int {
        val radiusDp = lastSettings.blurRadiusDp.coerceIn(0, 40)
        if (radiusDp <= 0) return 0
        return dp(radiusDp.toFloat()).roundToInt().coerceIn(0, MAX_BLUR_RADIUS_PX)
    }

    private fun computeScreenMetrics(): Triple<Int, Int, Int> {
        val metricsResult = runCatching { windowManager.currentWindowMetrics }.getOrNull()
        return if (metricsResult != null) {
            Triple(
                metricsResult.bounds.width(),
                metricsResult.bounds.height(),
                metricsResult.windowInsets.getInsets(WindowInsets.Type.systemBars()).bottom
            )
        } else {
            Triple(
                service.resources.displayMetrics.widthPixels,
                service.resources.displayMetrics.heightPixels,
                0
            )
        }
    }

    private fun applyAllOverlays() {
        val now = SystemClock.uptimeMillis()
        val session = activeSession()
        val palette = PlayerThemeResolver.resolve(
            context = service,
            mode = lastSettings.colorSourceMode,
            albumArt = session?.albumArt,
            custom = lastSettings.toCustomColorConfig()
        )

        val playerOpen = playerDialog != null
        val allowedInOrientation = !lastLandscape || lastSettings.allowLandscape
        val blockedByKeyboard = lastSettings.hideOnKeyboard && lastKeyboardVisible

        val gestureHighlight = lastPreview.gestureZonePinned ||
            lastPreview.gestureZonePulseUntilMs > now
        if (!playerOpen && ((!blockedByKeyboard && allowedInOrientation) || gestureHighlight)) {
            ensureEdgeTriggerAttached(gestureHighlight, isPlaying = session?.isPlaying == true)
        } else {
            removeEdgeTrigger()
        }

        val showSizePreview = !playerOpen && (
            lastPreview.windowSizePinned || lastPreview.windowSizePulseUntilMs > now
            )
        if (showSizePreview) {
            ensureSizePreviewAttached(palette)
        } else {
            removeSizePreview()
        }

        val targetBlurPx = computeTargetBlurPx()
        val liveBlurActive = _crossWindowBlurEnabled.value && targetBlurPx > 0
        playerDialog?.window?.let { win ->
            runCatching { win.setBackgroundBlurRadius(if (liveBlurActive) targetBlurPx else 0) }
        }
        playerOverlayView?.bindState(
            settings = lastSettings,
            session = session,
            liveBlurActive = liveBlurActive
        )
        _triggerAttached.value = edgeTriggerView != null

        mainHandler.removeCallbacks(refreshPreviewRunnable)
        val nextExpiry = listOf(
            lastPreview.gestureZonePulseUntilMs,
            lastPreview.windowSizePulseUntilMs
        ).filter { it > now }.minOrNull()
        if (nextExpiry != null) {
            mainHandler.postDelayed(refreshPreviewRunnable, (nextExpiry - now) + 32L)
        }
    }

    private fun ensureEdgeTriggerAttached(highlightPreview: Boolean, isPlaying: Boolean) {
        val widthPx = dp(lastSettings.triggerWidthDp.toFloat()).roundToInt()
        val heightPx = dp(lastSettings.triggerHeightDp.coerceIn(72, 200).toFloat()).roundToInt()
        val bottomOffsetPx = dp(lastSettings.triggerBottomOffsetDp.toFloat()).roundToInt()

        val existing = edgeTriggerView
        if (existing == null) {
            val lp = WindowManager.LayoutParams(
                widthPx,
                heightPx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.END or Gravity.BOTTOM
                x = 0
                y = bottomOffsetPx
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            val view = EdgeTriggerView(service) {
                openPlayerOverlay()
            }
            view.updateStyle(
                highlightPreview = highlightPreview,
                showSubtleIndicator = lastSettings.showEdgeIndicator,
                indicatorAlpha = lastSettings.edgeIndicatorAlpha,
                waveEnabled = lastSettings.edgeIndicatorWave,
                isPlaying = isPlaying,
                screenInteractive = screenInteractive
            )
            runCatching {
                windowManager.addView(view, lp)
                edgeTriggerView = view
                lastTriggerWidthPx = widthPx
                lastTriggerHeightPx = heightPx
                lastTriggerBottomOffsetPx = bottomOffsetPx
                clearError()
            }.onFailure { err ->
                recordError("addEdgeTrigger", err)
            }
        } else {
            existing.updateStyle(
                highlightPreview = highlightPreview,
                showSubtleIndicator = lastSettings.showEdgeIndicator,
                indicatorAlpha = lastSettings.edgeIndicatorAlpha,
                waveEnabled = lastSettings.edgeIndicatorWave,
                isPlaying = isPlaying,
                screenInteractive = screenInteractive
            )
            val geometryChanged = widthPx != lastTriggerWidthPx ||
                heightPx != lastTriggerHeightPx ||
                bottomOffsetPx != lastTriggerBottomOffsetPx
            if (geometryChanged) {
                val lp = WindowManager.LayoutParams(
                    widthPx,
                    heightPx,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.END or Gravity.BOTTOM
                    x = 0
                    y = bottomOffsetPx
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                runCatching {
                    windowManager.updateViewLayout(existing, lp)
                    lastTriggerWidthPx = widthPx
                    lastTriggerHeightPx = heightPx
                    lastTriggerBottomOffsetPx = bottomOffsetPx
                    clearError()
                }.onFailure { err ->
                    recordError("updateEdgeTrigger", err)
                }
            }
        }
    }

    private fun removeEdgeTrigger() {
        val view = edgeTriggerView ?: return
        edgeTriggerView = null
        lastTriggerWidthPx = -1
        lastTriggerHeightPx = -1
        lastTriggerBottomOffsetPx = -1
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun ensureSizePreviewAttached(palette: com.bgbxxx.originplayer.theme.PlayerPalette) {
        val (screenW, screenH, bottomInset) = computeScreenMetrics()
        val spec = PlayerOverlayGeometry.compute(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = service.resources.displayMetrics.density,
            bottomInsetPx = bottomInset,
            scaleFactor = lastSettings.scaleFactor,
            isLandscape = lastLandscape
        )

        val existing = sizePreviewView
        if (existing == null) {
            val view = WindowSizePreviewView(service)
            view.updatePreview(spec, palette)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            runCatching {
                windowManager.addView(view, lp)
                sizePreviewView = view
                clearError()
            }.onFailure { err ->
                recordError("addSizePreview", err)
            }
        } else {
            existing.updatePreview(spec, palette)
        }
    }

    private fun removeSizePreview() {
        val view = sizePreviewView ?: return
        sizePreviewView = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun openPlayerOverlay(bypassKeyboardGuard: Boolean = false) {
        if (playerDialog != null) return
        if (lastLandscape && !lastSettings.allowLandscape) return
        if (!bypassKeyboardGuard && lastSettings.hideOnKeyboard && lastKeyboardVisible) return

        removeSizePreview()
        removeEdgeTrigger()

        val liveBlurSupported = queryCrossWindowBlurEnabled()
        _crossWindowBlurEnabled.value = liveBlurSupported
        val targetBlurPx = computeTargetBlurPx()
        val liveBlurActive = liveBlurSupported && targetBlurPx > 0

        val (screenW, screenH, bottomInset) = computeScreenMetrics()
        val spec = PlayerOverlayGeometry.compute(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = service.resources.displayMetrics.density,
            bottomInsetPx = bottomInset,
            scaleFactor = lastSettings.scaleFactor,
            isLandscape = lastLandscape
        )

        val cardW = spec.cardRect.width().roundToInt().coerceAtLeast(1)
        val cardH = spec.cardRect.height().roundToInt().coerceAtLeast(1)
        val baseX = spec.cardRect.left.roundToInt()
        val baseY = spec.cardRect.top.roundToInt()

        val themedContext = ContextThemeWrapper(service, R.style.Theme_OriginBlurLayer)
        val shownAtMs = SystemClock.uptimeMillis()
        val dismissTravelPx = (screenW - baseX + dp(12f)).coerceAtLeast(cardW.toFloat())

        val overlay = PlayerOverlayView(
            context = themedContext,
            dismissTravelPx = dismissTravelPx,
            onDragChanged = { offsetX, windowAlpha ->
                updatePlayerWindowDrag(offsetX, windowAlpha)
            },
            onDismissStarted = {
                markPlayerWindowNonTouchable()
            },
            onDismissFinished = {
                dismissPlayerOverlay()
            }
        )
        overlay.bindState(
            settings = lastSettings,
            session = activeSession(),
            liveBlurActive = liveBlurActive
        )

        runCatching {
            val dialog = object : Dialog(themedContext, R.style.Theme_OriginBlurLayer) {
                override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                    if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                        if (SystemClock.uptimeMillis() - shownAtMs > 120L) {
                            overlay.animateDismiss(0f)
                        }
                        return true
                    }
                    return super.dispatchTouchEvent(ev)
                }
            }
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            dialog.setOnDismissListener {
                if (playerDialog === dialog) {
                    playerDialog = null
                    playerOverlayView = null
                    lastAppliedDragX = Int.MIN_VALUE
                    lastAppliedDragAlpha = -1f
                    applyAllOverlays()
                }
            }
            dialog.setContentView(overlay)

            val win = dialog.window ?: error("Dialog window is null")
            win.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            win.setDecorFitsSystemWindows(false)
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            )
            win.setGravity(Gravity.TOP or Gravity.START)

            // Attach the card's rounded GradientDrawable as the window background so
            // DecorView binds BackgroundBlurDrawable to the exact card outline & moves with it 1:1.
            win.setBackgroundDrawable(overlay.windowBackgroundDrawable)
            win.setBackgroundBlurRadius(if (liveBlurActive) targetBlurPx else 0)

            win.attributes = win.attributes.apply {
                x = baseX
                y = baseY
                width = cardW
                height = cardH
                alpha = 1f
                dimAmount = 0f
                format = PixelFormat.TRANSLUCENT
                windowAnimations = R.style.OriginBlurWindowAnim
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }

            playerBaseX = baseX
            lastAppliedDragX = baseX
            lastAppliedDragAlpha = 1f
            playerDialog = dialog
            playerOverlayView = overlay

            dialog.show()
            clearError()
        }.onFailure { err ->
            recordError("addPlayerOverlay", err)
            playerDialog = null
            playerOverlayView = null
            applyAllOverlays()
        }
    }

    private fun markPlayerWindowNonTouchable() {
        val win = playerDialog?.window ?: return
        runCatching {
            win.clearFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        }
    }

    private fun updatePlayerWindowDrag(offsetX: Float, windowAlpha: Float) {
        val win = playerDialog?.window ?: return
        val newX = playerBaseX + offsetX.roundToInt().coerceAtLeast(0)
        val newAlpha = windowAlpha.coerceIn(0f, 1f)
        val forceZeroAlpha = newAlpha == 0f && lastAppliedDragAlpha != 0f
        if (!forceZeroAlpha && newX == lastAppliedDragX && abs(newAlpha - lastAppliedDragAlpha) < 0.005f) return

        lastAppliedDragX = newX
        lastAppliedDragAlpha = newAlpha

        runCatching {
            val lp = win.attributes
            lp.x = newX
            lp.alpha = newAlpha
            win.attributes = lp
        }.onFailure { err ->
            recordError("dragPlayerOverlay", err)
        }
    }

    private fun dismissPlayerOverlay(reapply: Boolean = true) {
        val dialog = playerDialog ?: return
        playerDialog = null
        playerOverlayView = null
        lastAppliedDragX = Int.MIN_VALUE
        lastAppliedDragAlpha = -1f
        runCatching { dialog.dismiss() }
        if (reapply) {
            applyAllOverlays()
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, service.resources.displayMetrics)

    private data class StateBundle(
        val settings: PlayerSettings,
        val sessions: List<MediaSessionSnapshot>,
        val selectedPkg: String?,
        val isLandscape: Boolean,
        val isKeyboardVisible: Boolean,
        val preview: OverlayPreviewState
    )

    private fun recordError(tag: String, err: Throwable) {
        val msg = "$tag: ${err.javaClass.simpleName}: ${err.message.orEmpty()}"
        Log.e("OriginPlayerOverlay", msg, err)
        _lastError.value = msg
    }

    private fun clearError() {
        if (_lastError.value != null) _lastError.value = null
    }

    companion object {
        private const val MAX_BLUR_RADIUS_PX = 140

        private val _triggerAttached = MutableStateFlow(false)
        val triggerAttached: StateFlow<Boolean> = _triggerAttached.asStateFlow()

        private val _crossWindowBlurEnabled = MutableStateFlow(true)
        val crossWindowBlurEnabled: StateFlow<Boolean> = _crossWindowBlurEnabled.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()
    }
}
