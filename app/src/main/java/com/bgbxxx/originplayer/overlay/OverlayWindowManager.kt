package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.graphics.Bitmap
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

class OverlayWindowManager(
    private val service: EdgeAccessibilityService,
    private val prefs: PlayerPrefs
) {

    private val windowManager =
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var edgeTriggerView: EdgeTriggerView? = null
    private var sizePreviewView: WindowSizePreviewView? = null
    private var playerOverlayView: PlayerOverlayView? = null
    private var activeBlurredBitmap: Bitmap? = null

    private var lastOpenSeq = OverlayPreviewBus.state.value.openPlayerSeq
    private var lastSettings: PlayerSettings = prefs.read()
    private var lastSessions: List<MediaSessionSnapshot> = emptyList()
    private var lastSelectedPkg: String? = null
    private var lastLandscape: Boolean = EdgeAccessibilityService.isLandscape.value
    private var lastKeyboardVisible: Boolean = EdgeAccessibilityService.isKeyboardVisible.value
    private var lastPreview: OverlayPreviewState = OverlayPreviewBus.state.value

    private val refreshPreviewRunnable = Runnable { applyAllOverlays() }

    fun start() {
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
        mainHandler.post { applyAllOverlays() }
    }

    fun stop() {
        mainHandler.removeCallbacks(refreshPreviewRunnable)
        scope.cancel()
        removePlayerOverlay()
        removeSizePreview()
        removeEdgeTrigger()
        _triggerAttached.value = false
        _sizePreviewAttached.value = false
    }

    private fun activeSession(): MediaSessionSnapshot? =
        lastSessions.firstOrNull { it.packageName == lastSelectedPkg } ?: lastSessions.firstOrNull()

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

        // 1. Edge trigger strip (blocks system Back gesture inside this region)
        val gestureHighlight = lastPreview.gestureZonePinned ||
            lastPreview.gestureZonePulseUntilMs > now
        if (!playerOpen && ((!blockedByKeyboard && allowedInOrientation) || gestureHighlight)) {
            ensureEdgeTriggerAttached(palette.accentArgb, gestureHighlight)
        } else {
            removeEdgeTrigger()
        }

        // 2. Window size preview overlay (non-touchable, exact MD3E bounds + blur halo)
        val showSizePreview = !playerOpen && (
            lastPreview.windowSizePinned || lastPreview.windowSizePulseUntilMs > now
            )
        if (showSizePreview) {
            ensureSizePreviewAttached(palette)
        } else {
            removeSizePreview()
        }

        // 3. Live update interactive player overlay if open
        playerOverlayView?.bindState(lastSettings, session, lastLandscape)
        _triggerAttached.value = edgeTriggerView != null
        _sizePreviewAttached.value = sizePreviewView != null

        // Schedule auto-refresh when transient preview pulses expire
        mainHandler.removeCallbacks(refreshPreviewRunnable)
        val nextExpiry = listOf(
            lastPreview.gestureZonePulseUntilMs,
            lastPreview.windowSizePulseUntilMs
        ).filter { it > now }.minOrNull()
        if (nextExpiry != null) {
            mainHandler.postDelayed(refreshPreviewRunnable, (nextExpiry - now) + 32L)
        }
    }

    private fun ensureEdgeTriggerAttached(accentArgb: Int, highlightPreview: Boolean) {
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
                accentColorArgb = accentArgb,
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
                accentColorArgb = accentArgb,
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
        val screenW: Int
        val screenH: Int
        val bottomInset: Int
        val metricsResult = runCatching { windowManager.currentWindowMetrics }.getOrNull()
        if (metricsResult != null) {
            screenW = metricsResult.bounds.width()
            screenH = metricsResult.bounds.height()
            bottomInset = metricsResult.windowInsets.getInsets(WindowInsets.Type.systemBars()).bottom
        } else {
            screenW = service.resources.displayMetrics.widthPixels
            screenH = service.resources.displayMetrics.heightPixels
            bottomInset = 0
        }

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

        // Hide trigger & preview overlays cleanly before taking screenshot
        removeSizePreview()
        removeEdgeTrigger()

        service.captureBlurredScreen { blurred ->
            if (playerOverlayView != null) {
                blurred?.recycle()
                return@captureBlurredScreen
            }
            activeBlurredBitmap?.recycle()
            activeBlurredBitmap = blurred

            val overlay = PlayerOverlayView(service) {
                removePlayerOverlay()
                applyAllOverlays()
            }
            overlay.setBlurredBackground(blurred)
            overlay.bindState(lastSettings, activeSession(), lastLandscape)
            overlay.prepareForEnter()

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }

            runCatching {
                windowManager.addView(overlay, lp)
                playerOverlayView = overlay
                clearError()
            }.onFailure { err ->
                recordError("addPlayerOverlay", err)
                blurred?.recycle()
                activeBlurredBitmap = null
                applyAllOverlays()
            }
        }
    }

    private fun removePlayerOverlay() {
        val view = playerOverlayView ?: return
        playerOverlayView = null
        runCatching { windowManager.removeViewImmediate(view) }
        activeBlurredBitmap?.recycle()
        activeBlurredBitmap = null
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
        private val _triggerAttached = MutableStateFlow(false)
        val triggerAttached: StateFlow<Boolean> = _triggerAttached.asStateFlow()

        private val _sizePreviewAttached = MutableStateFlow(false)
        val sizePreviewAttached: StateFlow<Boolean> = _sizePreviewAttached.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()
    }
}
