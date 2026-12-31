package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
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
import kotlin.math.roundToInt

// Pass-through overlay with FLAG_WATCH_OUTSIDE_TOUCH so underlying app stays clickable
class OverlayWindowManager(
    private val service: EdgeAccessibilityService,
    private val prefs: PlayerPrefs
) {

    private val windowManager =
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val liveBlurLayers = ProgressiveLiveBlurLayers(service) { tag, err ->
        recordError(tag, err)
    }

    private var edgeTriggerView: EdgeTriggerView? = null
    private var sizePreviewView: WindowSizePreviewView? = null
    private var playerOverlayView: PlayerOverlayView? = null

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
            if (playerOverlayView != null && !enabled) {
                liveBlurLayers.dismiss()
            }
        }
    }

    fun start() {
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
            if (playerOverlayView != null) {
                removePlayerOverlay()
            }
            applyAllOverlays()
        }
    }

    fun stop() {
        mainHandler.removeCallbacks(refreshPreviewRunnable)
        runCatching {
            windowManager.removeCrossWindowBlurEnabledListener(blurEnabledListener)
        }
        scope.cancel()
        removePlayerOverlay()
        removeSizePreview()
        removeEdgeTrigger()
        _triggerAttached.value = false
        _sizePreviewAttached.value = false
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

        val playerOpen = playerOverlayView != null
        val allowedInOrientation = !lastLandscape || lastSettings.allowLandscape
        val blockedByKeyboard = lastSettings.hideOnKeyboard && lastKeyboardVisible

        val gestureHighlight = lastPreview.gestureZonePinned ||
            lastPreview.gestureZonePulseUntilMs > now
        if (!playerOpen && ((!blockedByKeyboard && allowedInOrientation) || gestureHighlight)) {
            ensureEdgeTriggerAttached(gestureHighlight)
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

        playerOverlayView?.bindState(
            settings = lastSettings,
            session = session,
            isLandscape = lastLandscape,
            liveBlurActive = _crossWindowBlurEnabled.value && computeTargetBlurPx() > 0
        )
        _triggerAttached.value = edgeTriggerView != null
        _sizePreviewAttached.value = sizePreviewView != null

        mainHandler.removeCallbacks(refreshPreviewRunnable)
        val nextExpiry = listOf(
            lastPreview.gestureZonePulseUntilMs,
            lastPreview.windowSizePulseUntilMs
        ).filter { it > now }.minOrNull()
        if (nextExpiry != null) {
            mainHandler.postDelayed(refreshPreviewRunnable, (nextExpiry - now) + 32L)
        }
    }

    private fun ensureEdgeTriggerAttached(highlightPreview: Boolean) {
        val widthPx = dp(lastSettings.triggerWidthDp.toFloat()).roundToInt()
        val heightPx = dp(lastSettings.triggerHeightDp.coerceIn(72, 200).toFloat()).roundToInt()
        val bottomOffsetPx = dp(lastSettings.triggerBottomOffsetDp.toFloat()).roundToInt()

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

        val existing = edgeTriggerView
        if (existing == null) {
            val view = EdgeTriggerView(service) {
                openPlayerOverlay()
            }
            view.updateStyle(
                highlightPreview = highlightPreview,
                showSubtleIndicator = lastSettings.showEdgeIndicator
            )
            runCatching {
                windowManager.addView(view, lp)
                edgeTriggerView = view
                clearError()
            }.onFailure { err ->
                recordError("addEdgeTrigger", err)
            }
        } else {
            existing.updateStyle(
                highlightPreview = highlightPreview,
                showSubtleIndicator = lastSettings.showEdgeIndicator
            )
            runCatching {
                windowManager.updateViewLayout(existing, lp)
                existing.invalidate()
                clearError()
            }.onFailure { err ->
                recordError("updateEdgeTrigger", err)
            }
        }
    }

    private fun removeEdgeTrigger() {
        val view = edgeTriggerView ?: return
        edgeTriggerView = null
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
        if (playerOverlayView != null) return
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

        if (liveBlurActive) {
            liveBlurLayers.show(spec, screenW, screenH, targetBlurPx)
        }

        val overlay = PlayerOverlayView(
            context = service,
            onDismissStarted = {
                liveBlurLayers.dismiss()
            },
            onDismissFinished = {
                removePlayerOverlay()
                applyAllOverlays()
            }
        )
        overlay.bindState(
            settings = lastSettings,
            session = activeSession(),
            isLandscape = lastLandscape,
            liveBlurActive = liveBlurActive
        )
        overlay.prepareForEnter()

        val cardW = spec.cardRect.width().roundToInt().coerceAtLeast(1)
        val cardH = spec.cardRect.height().roundToInt().coerceAtLeast(1)

        // Position the overlay window directly over the menu card and watch outside touches
        // so touches elsewhere pass straight through to the app AND dismiss the menu.
        val lp = WindowManager.LayoutParams(
            cardW,
            cardH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = spec.cardRect.left.roundToInt()
            y = spec.cardRect.top.roundToInt()
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        runCatching {
            windowManager.addView(overlay, lp)
            playerOverlayView = overlay
            clearError()
        }.onFailure { err ->
            recordError("addPlayerOverlay", err)
            liveBlurLayers.dismiss()
            playerOverlayView = null
            applyAllOverlays()
        }
    }

    private fun removePlayerOverlay() {
        liveBlurLayers.dismiss()
        val view = playerOverlayView ?: return
        playerOverlayView = null
        runCatching { windowManager.removeViewImmediate(view) }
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

        private val _sizePreviewAttached = MutableStateFlow(false)
        val sizePreviewAttached: StateFlow<Boolean> = _sizePreviewAttached.asStateFlow()

        private val _crossWindowBlurEnabled = MutableStateFlow(true)
        val crossWindowBlurEnabled: StateFlow<Boolean> = _crossWindowBlurEnabled.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()
    }
}
