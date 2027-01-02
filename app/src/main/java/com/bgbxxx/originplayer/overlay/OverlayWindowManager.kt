package com.bgbxxx.originplayer.overlay

import android.app.ActivityOptions
import android.app.Dialog
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import com.bgbxxx.originplayer.R
import com.bgbxxx.originplayer.data.BlurFallbackMode
import com.bgbxxx.originplayer.data.EdgeSide
import com.bgbxxx.originplayer.data.EdgeTriggerVisibility
import com.bgbxxx.originplayer.data.PlayerCardStyle
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.data.PlayerSettings
import com.bgbxxx.originplayer.media.AudioOutputHelper
import com.bgbxxx.originplayer.media.AudioOutputType
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.media.MediaSessionSnapshot
import com.bgbxxx.originplayer.service.EdgeAccessibilityService
import com.bgbxxx.originplayer.service.OriginPlayerTileService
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

// Unified player overlay manager: runs via MediaHubService + SYSTEM_ALERT_WINDOW or optional Accessibility
class OverlayWindowManager(
    private val appOverlayWindowContext: Context,
    private val a11yWindowContext: Context?,
    private val appContext: Context,
    private val prefs: PlayerPrefs,
    private val screenshotProvider: (((Bitmap?) -> Unit) -> Unit)? = null,
    private val gesturePassThroughProvider: ((Float, Float, Float, Float, Long, () -> Unit) -> Boolean)? = null
) {

    private val canUseA11yOverlay: Boolean = a11yWindowContext != null
    private val appOverlayWm =
        appOverlayWindowContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val a11yWm =
        a11yWindowContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val displayManager =
        appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var stopped: Boolean = false

    private var edgeTriggerView: EdgeTriggerView? = null
    private var lastTriggerWidthPx: Int = -1
    private var lastTriggerHeightPx: Int = -1
    private var lastTriggerBottomOffsetPx: Int = -1
    private var lastTriggerEdgeSide: EdgeSide? = null
    private var lastTriggerWindowType: Int = -1
    private var triggerPassThroughActive: Boolean = false
    private var triggerPassThroughDispatchRunnable: Runnable? = null
    private var triggerPassThroughRestoreRunnable: Runnable? = null
    private var wasAnySessionPlaying: Boolean = false
    private var mediaHideGraceUntilMs: Long = 0L
    private var sizePreviewView: WindowSizePreviewView? = null
    private var lastSizePreviewWindowType: Int = -1

    private var screenInteractive: Boolean = queryScreenInteractive()
    private var keyguardLocked: Boolean = queryKeyguardLocked()
    private var awaitingUnlock: Boolean = keyguardLocked || !screenInteractive
    private var userPresentGraceUntilMs: Long = 0L
    private var unlockRechecksPending: Boolean = false
    private var unlockRecheckStep: Int = 0
    private var displayListenerRegistered: Boolean = false
    private var lastDisplayState: Int = Display.STATE_UNKNOWN

    private val unlockPostConfirmRunnable = Runnable {
        if (stopped) return@Runnable
        screenInteractive = queryScreenInteractive()
        if (screenInteractive && !queryKeyguardLocked()) {
            applyAllOverlays(forceTriggerRefresh = true)
        }
    }

    private val unlockRecheckRunnable = object : Runnable {
        override fun run() {
            if (stopped) {
                unlockRechecksPending = false
                return
            }
            val nowInteractive = queryScreenInteractive()
            screenInteractive = nowInteractive
            if (!nowInteractive) {
                cancelUnlockRechecks()
                return
            }
            val nowLocked = queryKeyguardLocked()
            if (!nowLocked) {
                handleUnlockedNow()
                return
            }
            keyguardLocked = true
            val nextStep = unlockRecheckStep + 1
            if (nextStep < UNLOCK_RECHECK_DELAYS_MS.size) {
                unlockRecheckStep = nextStep
                mainHandler.postDelayed(this, UNLOCK_RECHECK_DELAYS_MS[nextStep])
            } else {
                unlockRechecksPending = false
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (stopped || displayId != Display.DEFAULT_DISPLAY) return
            val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
            val state = display.state
            if (state == lastDisplayState) return
            lastDisplayState = state
            if (state != Display.STATE_ON) {
                screenInteractive = false
                awaitingUnlock = true
                userPresentGraceUntilMs = 0L
                cancelUnlockRechecks()
                keyguardLocked = queryKeyguardLocked()
                if (lastSettings.blockOnLockscreen && isAnyPlayerShown()) {
                    dismissPlayerOverlay(reapply = false)
                }
                applyAllOverlays()
            } else {
                screenInteractive = true
                val nowLocked = queryKeyguardLocked()
                if (!nowLocked) {
                    handleUnlockedNow()
                } else {
                    awaitingUnlock = true
                    keyguardLocked = true
                    applyAllOverlays()
                    scheduleUnlockRechecks()
                }
            }
        }
    }

    private var screenReceiverRegistered: Boolean = false
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (stopped) return
            val action = intent?.action ?: return
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    awaitingUnlock = true
                    userPresentGraceUntilMs = 0L
                    cancelUnlockRechecks()
                    keyguardLocked = queryKeyguardLocked()
                    // Close immediately on SCREEN_OFF (keyguard lock flag can lag slightly behind broadcast)
                    if (lastSettings.blockOnLockscreen && isAnyPlayerShown()) {
                        dismissPlayerOverlay(reapply = false)
                    }
                    applyAllOverlays()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    val nowLocked = queryKeyguardLocked()
                    if (!nowLocked) {
                        handleUnlockedNow()
                    } else {
                        awaitingUnlock = true
                        keyguardLocked = true
                        if (lastSettings.blockOnLockscreen && isAnyPlayerShown()) {
                            dismissPlayerOverlay(reapply = false)
                        }
                        applyAllOverlays()
                        scheduleUnlockRechecks()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    handleUnlockedNow()
                }
            }
        }
    }

    private fun handleUnlockedNow() {
        awaitingUnlock = false
        screenInteractive = true
        keyguardLocked = false
        userPresentGraceUntilMs = SystemClock.uptimeMillis() + USER_PRESENT_GRACE_MS
        cancelUnlockRechecks()
        EdgeAccessibilityService.requestKeyboardRefresh()
        applyAllOverlays(forceTriggerRefresh = true)
        mainHandler.removeCallbacks(unlockPostConfirmRunnable)
        mainHandler.postDelayed(unlockPostConfirmRunnable, UNLOCK_RECHECK_EARLY_MS)
    }

    private fun scheduleUnlockRechecks() {
        mainHandler.removeCallbacks(unlockRecheckRunnable)
        unlockRecheckStep = 0
        unlockRechecksPending = true
        mainHandler.postDelayed(unlockRecheckRunnable, UNLOCK_RECHECK_DELAYS_MS[0])
    }

    private fun cancelUnlockRechecks() {
        unlockRechecksPending = false
        unlockRecheckStep = 0
        mainHandler.removeCallbacks(unlockRecheckRunnable)
        mainHandler.removeCallbacks(unlockPostConfirmRunnable)
    }

    private var currentOutputType: AudioOutputType = AudioOutputHelper.resolveCurrentOutputType(appContext)
    private var audioCallbackRegistered: Boolean = false
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshAudioOutput()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshAudioOutput()
    }

    private var playerDialog: Dialog? = null
    private var playerOverlayView: PlayerOverlayView? = null
    private var activeScreenshotBackdrop: Bitmap? = null
    private var openingOverlayInProgress: Boolean = false
    private var originCardActivityActive: Boolean = false
    private var activeOriginCardLaunchId: Int = -1
    private var originCardFallbackRunnable: Runnable? = null
    private var originCardGraceRunnable: Runnable? = null
    private var openRequestGeneration: Int = 0
    private var playerCardStyle: PlayerCardStyle = PlayerCardStyle.COMPACT
    private var playerEdgeSide: EdgeSide = EdgeSide.RIGHT
    private var playerBaseX: Int = 0
    private var lastAppliedDragX: Int = Int.MIN_VALUE
    private var lastAppliedDragAlpha: Float = -1f
    private var lastAppliedBlurPx: Int = -1
    private var lastDialogBlurFraction: Float = 0f
    private var lastDialogBlurUpdateMs: Long = 0L

    private var lastOpenSeq = OverlayPreviewBus.state.value.openPlayerSeq
    private var lastSettings: PlayerSettings = prefs.read()
    private var lastSessions: List<MediaSessionSnapshot> = emptyList()
    private var lastSelectedPkg: String? = null
    private var lastLandscape: Boolean = OverlayHostCoordinator.isLandscape.value
    private var lastKeyboardVisible: Boolean = EdgeAccessibilityService.isKeyboardVisible.value
    private var lastPreview: OverlayPreviewState = OverlayPreviewBus.state.value

    private val refreshPreviewRunnable = Runnable {
        if (!stopped) applyAllOverlays()
    }

    private val blurEnabledListener = java.util.function.Consumer<Boolean> { enabled ->
        _crossWindowBlurEnabled.value = enabled
        mainHandler.post {
            if (stopped) return@post
            applyAllOverlays()
        }
    }

    private fun contextForWindowType(windowType: Int): Context =
        if (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && a11yWindowContext != null) {
            a11yWindowContext
        } else {
            appOverlayWindowContext
        }

    private fun wmForWindowType(windowType: Int): WindowManager =
        if (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && a11yWm != null) {
            a11yWm
        } else {
            appOverlayWm
        }

    fun start() {
        stopped = false
        screenInteractive = queryScreenInteractive()
        keyguardLocked = queryKeyguardLocked()
        awaitingUnlock = keyguardLocked || !screenInteractive
        lastDisplayState = runCatching {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state
        }.getOrNull() ?: Display.STATE_UNKNOWN
        if (!displayListenerRegistered) {
            runCatching {
                displayManager?.registerDisplayListener(displayListener, mainHandler)
                displayListenerRegistered = true
            }
        }
        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    screenStateReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                screenReceiverRegistered = true
            }
        }
        _crossWindowBlurEnabled.value = queryCrossWindowBlurEnabled()
        runCatching {
            appOverlayWm.addCrossWindowBlurEnabledListener(appContext.mainExecutor, blurEnabledListener)
        }

        scope.launch {
            val envFlow = combine(
                OverlayHostCoordinator.isLandscape,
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
                if (stopped) return@collect
                runCatching {
                    val prevPaused = lastSettings.overlayPaused
                    val prevStyle = lastSettings.cardStyle
                    lastSettings = bundle.settings
                    lastSessions = bundle.sessions
                    lastSelectedPkg = bundle.selectedPkg
                    lastLandscape = bundle.isLandscape
                    lastKeyboardVisible = bundle.isKeyboardVisible
                    lastPreview = bundle.preview

                    if (prevPaused != bundle.settings.overlayPaused) {
                        OriginPlayerTileService.requestTileRefresh(appContext)
                        if (bundle.settings.overlayPaused && isAnyPlayerShown()) {
                            dismissPlayerOverlay(reapply = false)
                        }
                    }

                    if (prevStyle != bundle.settings.cardStyle && isAnyPlayerShown()) {
                        dismissPlayerOverlay(reapply = false)
                    }

                    var justOpened = false
                    if (bundle.preview.openPlayerSeq != lastOpenSeq) {
                        lastOpenSeq = bundle.preview.openPlayerSeq
                        openPlayerOverlay(bypassGuards = true)
                        justOpened = true
                    }
                    applyAllOverlays(skipOverlayBind = justOpened)
                }.onFailure { err ->
                    recordError("collect", err)
                }
            }
        }
    }

    fun refreshEnvironment() {
        mainHandler.post {
            if (stopped) return@post
            _crossWindowBlurEnabled.value = queryCrossWindowBlurEnabled()
            applyAllOverlays()
        }
    }

    private fun isAnyPlayerShown(): Boolean =
        playerDialog != null || originCardActivityActive || openingOverlayInProgress

    fun onWindowActivitySignal() {
        if (stopped) return
        val detached = edgeTriggerView?.isDetachedAfterAttach() == true
        // Zero-IPC fast path during normal unlocked usage
        if (!awaitingUnlock && !keyguardLocked && screenInteractive && !detached) return
        val check = Runnable {
            if (stopped) return@Runnable
            val nowInteractive = queryScreenInteractive()
            val nowLocked = queryKeyguardLocked()
            screenInteractive = nowInteractive
            if (nowInteractive && !nowLocked) {
                handleUnlockedNow()
            } else if (nowInteractive && awaitingUnlock) {
                keyguardLocked = nowLocked
                if (!unlockRechecksPending) {
                    scheduleUnlockRechecks()
                }
            } else if (detached) {
                applyAllOverlays(forceTriggerRefresh = true)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            check.run()
        } else {
            mainHandler.post(check)
        }
    }

    fun onConfigurationChanged() {
        mainHandler.post {
            if (stopped) return@post
            if (isAnyPlayerShown()) {
                dismissPlayerOverlay(reapply = false)
            }
            applyAllOverlays()
        }
    }

    fun stop() {
        stopped = true
        openRequestGeneration++
        openingOverlayInProgress = false
        originCardFallbackRunnable = null
        originCardGraceRunnable = null
        triggerPassThroughActive = false
        triggerPassThroughDispatchRunnable = null
        triggerPassThroughRestoreRunnable = null
        mediaHideGraceUntilMs = 0L
        wasAnySessionPlaying = false
        mainHandler.removeCallbacksAndMessages(null)
        unregisterAudioCallback()
        if (displayListenerRegistered) {
            displayListenerRegistered = false
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        }
        awaitingUnlock = false
        if (screenReceiverRegistered) {
            screenReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(screenStateReceiver) }
        }
        runCatching {
            appOverlayWm.removeCrossWindowBlurEnabledListener(blurEnabledListener)
        }
        scope.cancel()
        cancelUnlockRechecks()
        EdgeAccessibilityService.setOverlayActive(false)
        dismissPlayerOverlay(reapply = false)
        removeSizePreview(immediate = true)
        removeEdgeTrigger(immediate = true)
        _triggerAttached.value = false
    }

    private fun resolveOverlayWindowType(): Int? {
        val canDraw = Settings.canDrawOverlays(appContext)
        if (!keyguardLocked && canDraw) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        if (canUseA11yOverlay) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        return null
    }

    private fun resolveTriggerWindowType(): Int? {
        // Prefer TYPE_ACCESSIBILITY_OVERLAY for the always-on edge strip and preview so Android
        // does not keep a permanent "displaying over other apps" system notification in the shade.
        if (canUseA11yOverlay) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val canDraw = Settings.canDrawOverlays(appContext)
        if (!keyguardLocked && canDraw) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        return null
    }

    private fun registerAudioCallback() {
        if (audioCallbackRegistered) return
        currentOutputType = AudioOutputHelper.resolveCurrentOutputType(appContext)
        runCatching {
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            audioCallbackRegistered = true
        }
    }

    private fun unregisterAudioCallback() {
        if (!audioCallbackRegistered) return
        audioCallbackRegistered = false
        runCatching { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) }
    }

    private fun refreshAudioOutput() {
        if (stopped) return
        val next = AudioOutputHelper.resolveCurrentOutputType(appContext)
        if (next != currentOutputType) {
            currentOutputType = next
            applyAllOverlays()
        }
    }

    private fun queryScreenInteractive(): Boolean {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isInteractive ?: true
    }

    private fun queryKeyguardLocked(): Boolean {
        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return km?.isKeyguardLocked == true
    }

    private fun queryCrossWindowBlurEnabled(): Boolean =
        runCatching { appOverlayWm.isCrossWindowBlurEnabled }.getOrDefault(false)

    private fun activeSessionInfo(): Triple<MediaSessionSnapshot?, Int, Int> {
        val count = lastSessions.size
        if (count == 0) return Triple(null, 0, 0)
        val idx = lastSessions.indexOfFirst { it.packageName == lastSelectedPkg }
        val resolvedIdx = if (idx >= 0) idx else 0
        return Triple(lastSessions[resolvedIdx], resolvedIdx + 1, count)
    }

    private fun computeTargetBlurPx(): Int {
        val radiusDp = lastSettings.blurRadiusDp.coerceIn(0, 40)
        if (radiusDp <= 0) return 0
        return dp(radiusDp.toFloat()).roundToInt().coerceIn(0, MAX_BLUR_RADIUS_PX)
    }

    private data class ScreenMetrics(
        val width: Int,
        val height: Int,
        val topInset: Int,
        val bottomInset: Int,
        val leftInset: Int,
        val rightInset: Int
    ) {
        fun effectiveLandscape(fallback: Boolean): Boolean =
            if (width != height) width > height else fallback
    }

    private fun queryDisplayOrientation(): Pair<Boolean, Int>? {
        val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val rotation = display.rotation
        val mode = display.mode
        val naturalLandscape = mode.physicalWidth > mode.physicalHeight
        val rotated90 = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val expectedLandscape = if (rotated90) !naturalLandscape else naturalLandscape
        return expectedLandscape to rotation
    }

    private fun metricsFromWindowManager(wm: WindowManager?, useMax: Boolean = false): ScreenMetrics? {
        val metricsResult = runCatching {
            if (useMax) wm?.maximumWindowMetrics else wm?.currentWindowMetrics
        }.getOrNull() ?: return null
        val w = metricsResult.bounds.width()
        val h = metricsResult.bounds.height()
        if (w <= 0 || h <= 0) return null
        val insets = metricsResult.windowInsets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return ScreenMetrics(
            width = w,
            height = h,
            topInset = insets.top,
            bottomInset = insets.bottom,
            leftInset = insets.left,
            rightInset = insets.right
        )
    }

    private fun computeScreenMetrics(): ScreenMetrics {
        val displayInfo = runCatching { queryDisplayOrientation() }.getOrNull()
        val expectedLandscape = displayInfo?.first
        val rotation = displayInfo?.second ?: Surface.ROTATION_0

        val candidates = listOfNotNull(
            metricsFromWindowManager(appOverlayWm, useMax = false),
            metricsFromWindowManager(a11yWm, useMax = false),
            metricsFromWindowManager(appOverlayWm, useMax = true),
            metricsFromWindowManager(a11yWm, useMax = true)
        )

        if (expectedLandscape != null) {
            candidates.firstOrNull { m ->
                m.width != m.height && (m.width > m.height) == expectedLandscape
            }?.let { return it }
        }

        val base = candidates.firstOrNull() ?: ScreenMetrics(
            width = appOverlayWindowContext.resources.displayMetrics.widthPixels,
            height = appOverlayWindowContext.resources.displayMetrics.heightPixels,
            topInset = 0,
            bottomInset = 0,
            leftInset = 0,
            rightInset = 0
        )

        if (expectedLandscape != null && base.width != base.height && (base.width > base.height) != expectedLandscape) {
            // OEM ROMs (e.g. OriginOS) can return stale portrait WindowMetrics on cached overlay contexts while rotated
            val swappedW = base.height
            val swappedH = base.width
            val cutoutInset = maxOf(base.topInset, base.leftInset, base.rightInset)
            return when (rotation) {
                Surface.ROTATION_90 -> ScreenMetrics(
                    width = swappedW,
                    height = swappedH,
                    topInset = 0,
                    bottomInset = 0,
                    leftInset = cutoutInset,
                    rightInset = 0
                )
                Surface.ROTATION_270 -> ScreenMetrics(
                    width = swappedW,
                    height = swappedH,
                    topInset = 0,
                    bottomInset = 0,
                    leftInset = 0,
                    rightInset = cutoutInset
                )
                else -> ScreenMetrics(
                    width = swappedW,
                    height = swappedH,
                    topInset = base.topInset,
                    bottomInset = base.bottomInset,
                    leftInset = 0,
                    rightInset = 0
                )
            }
        }
        return base
    }

    private fun applyAllOverlays(skipOverlayBind: Boolean = false, forceTriggerRefresh: Boolean = false) {
        if (stopped) return
        val now = SystemClock.uptimeMillis()
        keyguardLocked = if (now < userPresentGraceUntilMs) false else queryKeyguardLocked()
        val m = computeScreenMetrics()
        val effectiveLandscape = m.effectiveLandscape(lastLandscape)
        val (session, sessionIndex, sessionCount) = activeSessionInfo()

        val playerOpen = isAnyPlayerShown()
        val anyPlaying = lastSessions.any { it.isPlaying }
        if (anyPlaying) {
            wasAnySessionPlaying = true
            mediaHideGraceUntilMs = 0L
        } else if (wasAnySessionPlaying) {
            wasAnySessionPlaying = false
            // Brief grace window avoids blinking the strip during track-change buffering when a session still exists
            mediaHideGraceUntilMs = if (lastSessions.isNotEmpty() && !playerOpen) now + MEDIA_HIDE_GRACE_MS else 0L
        } else if (lastSessions.isEmpty()) {
            mediaHideGraceUntilMs = 0L
        }
        val allowedInOrientation = !effectiveLandscape || lastSettings.allowLandscape
        val blockedByKeyboard = canUseA11yOverlay && lastSettings.hideOnKeyboard && lastKeyboardVisible
        val blockedByLockscreen = lastSettings.blockOnLockscreen && keyguardLocked
        val paused = lastSettings.overlayPaused
        val allowedByMediaState = when (lastSettings.triggerVisibility) {
            EdgeTriggerVisibility.ALWAYS -> true
            EdgeTriggerVisibility.ACTIVE_MEDIA -> lastSessions.isNotEmpty()
            EdgeTriggerVisibility.PLAYING_ONLY -> anyPlaying || (lastSessions.isNotEmpty() && now < mediaHideGraceUntilMs)
        }

        val gestureHighlight = lastPreview.gestureZonePinned ||
            lastPreview.gestureZonePulseUntilMs > now
        if (!playerOpen && ((!paused && !blockedByKeyboard && !blockedByLockscreen && allowedInOrientation && allowedByMediaState) || gestureHighlight)) {
            ensureEdgeTriggerAttached(m, gestureHighlight, isPlaying = anyPlaying, forceRefresh = forceTriggerRefresh)
        } else {
            removeEdgeTrigger()
        }

        val showSizePreview = !playerOpen && (
            lastPreview.windowSizePinned || lastPreview.windowSizePulseUntilMs > now
            )
        if (showSizePreview) {
            val palette = PlayerThemeResolver.resolve(
                context = appContext,
                mode = lastSettings.colorSourceMode,
                albumArt = session?.albumArt,
                custom = lastSettings.toCustomColorConfig()
            )
            ensureSizePreviewAttached(m, effectiveLandscape, palette)
        } else {
            removeSizePreview()
        }

        if (!skipOverlayBind) {
            val targetBlurPx = computeTargetBlurPx()
            val systemBlurEnabled = _crossWindowBlurEnabled.value
            val liveBlurActive = systemBlurEnabled && targetBlurPx > 0
            if (playerDialog != null) {
                updatePlayerWindowBlurFraction(lastDialogBlurFraction)
            }
            playerOverlayView?.bindState(
                settings = lastSettings,
                session = session,
                sessionIndex = sessionIndex,
                sessionCount = sessionCount,
                liveBlurActive = liveBlurActive,
                systemBlurEnabled = systemBlurEnabled,
                outputType = currentOutputType
            )
            if (originCardActivityActive) {
                OriginCardBridge.dispatchState(
                    OriginCardLiveState(
                        settings = lastSettings,
                        session = session,
                        sessionIndex = sessionIndex,
                        sessionCount = sessionCount,
                        systemBlurEnabled = systemBlurEnabled,
                        liveBlurActive = liveBlurActive,
                        targetBlurPx = targetBlurPx,
                        outputType = currentOutputType
                    )
                )
            }
        }
        EdgeAccessibilityService.setOverlayActive(playerOpen)
        _triggerAttached.value = edgeTriggerView != null

        mainHandler.removeCallbacks(refreshPreviewRunnable)
        val mediaGraceExpiry = if (lastSettings.triggerVisibility == EdgeTriggerVisibility.PLAYING_ONLY && mediaHideGraceUntilMs > now) mediaHideGraceUntilMs else 0L
        val nextExpiry = listOf(
            lastPreview.gestureZonePulseUntilMs,
            lastPreview.windowSizePulseUntilMs,
            mediaGraceExpiry
        ).filter { it > now }.minOrNull()
        if (nextExpiry != null) {
            mainHandler.postDelayed(refreshPreviewRunnable, (nextExpiry - now) + 32L)
        }
    }

    private fun buildEdgeTriggerLayoutParams(
        widthPx: Int,
        heightPx: Int,
        bottomOffsetPx: Int,
        edgeSide: EdgeSide,
        windowType: Int,
        passThrough: Boolean = false
    ): WindowManager.LayoutParams = WindowManager.LayoutParams(
        widthPx,
        heightPx,
        windowType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            if (passThrough) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0,
        PixelFormat.TRANSLUCENT
    ).apply {
        // Explicit LEFT/RIGHT avoids any locale-dependent mirroring
        gravity = (if (edgeSide == EdgeSide.LEFT) Gravity.LEFT else Gravity.RIGHT) or Gravity.BOTTOM
        x = 0
        y = bottomOffsetPx
        layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun ensureEdgeTriggerAttached(
        metrics: ScreenMetrics,
        highlightPreview: Boolean,
        isPlaying: Boolean,
        forceRefresh: Boolean = false
    ) {
        val windowType = resolveTriggerWindowType()
        if (windowType == null) {
            removeEdgeTrigger()
            return
        }

        val widthPx = dp(lastSettings.triggerWidthDp.coerceIn(12, 48).toFloat()).roundToInt()
        val minBottomOffsetPx = metrics.bottomInset.coerceAtLeast(0)
        val usableHeightPx = (metrics.height - metrics.topInset - minBottomOffsetPx).coerceAtLeast(1)
        val heightPx = dp(lastSettings.triggerHeightDp.coerceIn(72, 196).toFloat()).roundToInt()
            .coerceAtMost(usableHeightPx)
        val maxBottomOffsetPx = (metrics.height - heightPx - metrics.topInset).coerceAtLeast(minBottomOffsetPx)
        val triggerPosPct = lastSettings.triggerVerticalPositionPct.coerceIn(0, 100)
        val bottomOffsetPx = (minBottomOffsetPx + (maxBottomOffsetPx - minBottomOffsetPx) * (triggerPosPct / 100f))
            .roundToInt()
            .coerceIn(minBottomOffsetPx, maxBottomOffsetPx)
        val edgeSide = lastSettings.edgeSide

        val staleView = edgeTriggerView
        if (staleView != null && (
                staleView.isDetachedAfterAttach() ||
                lastTriggerWindowType != windowType ||
                (forceRefresh && staleView.windowVisibility != View.VISIBLE)
            )
        ) {
            removeEdgeTrigger(immediate = true)
        }

        val wm = wmForWindowType(windowType)
        val ctx = contextForWindowType(windowType)
        val existing = edgeTriggerView
        if (existing == null) {
            val lp = buildEdgeTriggerLayoutParams(widthPx, heightPx, bottomOffsetPx, edgeSide, windowType)
            val view = EdgeTriggerView(
                context = ctx,
                onPassThroughGesture = if (gesturePassThroughProvider != null) {
                    { sx, sy, ex, ey, dur -> forwardEdgeTouchPassThrough(sx, sy, ex, ey, dur) }
                } else {
                    null
                },
                onSwipeInward = {
                    openPlayerOverlay()
                }
            )
            view.updateStyle(
                highlightPreview = highlightPreview,
                showSubtleIndicator = lastSettings.showEdgeIndicator,
                edgeSide = edgeSide,
                indicatorAlpha = lastSettings.edgeIndicatorAlpha,
                waveEnabled = lastSettings.edgeIndicatorWave,
                isPlaying = isPlaying,
                screenInteractive = screenInteractive
            )
            runCatching {
                wm.addView(view, lp)
                edgeTriggerView = view
                lastTriggerWidthPx = widthPx
                lastTriggerHeightPx = heightPx
                lastTriggerBottomOffsetPx = bottomOffsetPx
                lastTriggerEdgeSide = edgeSide
                lastTriggerWindowType = windowType
                clearError()
            }.onFailure { err ->
                recordError("addEdgeTrigger", err)
            }
        } else {
            existing.updateStyle(
                highlightPreview = highlightPreview,
                showSubtleIndicator = lastSettings.showEdgeIndicator,
                edgeSide = edgeSide,
                indicatorAlpha = lastSettings.edgeIndicatorAlpha,
                waveEnabled = lastSettings.edgeIndicatorWave,
                isPlaying = isPlaying,
                screenInteractive = screenInteractive
            )
            val geometryChanged = widthPx != lastTriggerWidthPx ||
                heightPx != lastTriggerHeightPx ||
                bottomOffsetPx != lastTriggerBottomOffsetPx ||
                edgeSide != lastTriggerEdgeSide
            if (geometryChanged || forceRefresh) {
                val lp = buildEdgeTriggerLayoutParams(
                    widthPx,
                    heightPx,
                    bottomOffsetPx,
                    edgeSide,
                    windowType,
                    passThrough = triggerPassThroughActive
                )
                runCatching {
                    wm.updateViewLayout(existing, lp)
                    existing.onScreenUnlocked()
                    lastTriggerWidthPx = widthPx
                    lastTriggerHeightPx = heightPx
                    lastTriggerBottomOffsetPx = bottomOffsetPx
                    lastTriggerEdgeSide = edgeSide
                    clearError()
                }.onFailure { err ->
                    recordError("updateEdgeTrigger", err)
                    removeEdgeTrigger(immediate = true)
                    mainHandler.post { if (!stopped) applyAllOverlays() }
                }
            }
        }
    }

    private fun forwardEdgeTouchPassThrough(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ) {
        if (stopped || triggerPassThroughActive) return
        val dispatchFn = gesturePassThroughProvider ?: return
        val view = edgeTriggerView ?: return
        val windowType = lastTriggerWindowType
        if (windowType < 0 || lastTriggerWidthPx <= 0 || lastTriggerHeightPx <= 0) return

        triggerPassThroughActive = true
        view.setPassThroughActive(true)

        val nonTouchableLp = buildEdgeTriggerLayoutParams(
            widthPx = lastTriggerWidthPx,
            heightPx = lastTriggerHeightPx,
            bottomOffsetPx = lastTriggerBottomOffsetPx,
            edgeSide = lastTriggerEdgeSide ?: lastSettings.edgeSide,
            windowType = windowType,
            passThrough = true
        )
        val updated = runCatching { wmForWindowType(windowType).updateViewLayout(view, nonTouchableLp) }.isSuccess
        if (!updated) {
            restoreEdgeTriggerTouchable()
            return
        }

        val restore = Runnable { restoreEdgeTriggerTouchable() }
        triggerPassThroughRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        triggerPassThroughRestoreRunnable = restore
        mainHandler.postDelayed(restore, durationMs.coerceIn(10L, 900L) + PASS_THROUGH_RESTORE_SAFETY_MS)

        val dispatch = Runnable {
            triggerPassThroughDispatchRunnable = null
            if (stopped || !triggerPassThroughActive) {
                restoreEdgeTriggerTouchable()
                return@Runnable
            }
            val accepted = dispatchFn(startX, startY, endX, endY, durationMs) {
                mainHandler.post { restoreEdgeTriggerTouchable() }
            }
            if (!accepted) {
                restoreEdgeTriggerTouchable()
            }
        }
        triggerPassThroughDispatchRunnable?.let { mainHandler.removeCallbacks(it) }
        triggerPassThroughDispatchRunnable = dispatch
        mainHandler.postDelayed(dispatch, PASS_THROUGH_SYNC_DELAY_MS)
    }

    private fun restoreEdgeTriggerTouchable() {
        triggerPassThroughDispatchRunnable?.let { mainHandler.removeCallbacks(it) }
        triggerPassThroughDispatchRunnable = null
        triggerPassThroughRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        triggerPassThroughRestoreRunnable = null
        if (!triggerPassThroughActive) return
        triggerPassThroughActive = false

        val view = edgeTriggerView ?: return
        view.setPassThroughActive(false)
        val windowType = lastTriggerWindowType
        if (!stopped && windowType >= 0 && lastTriggerWidthPx > 0 && lastTriggerHeightPx > 0) {
            val touchableLp = buildEdgeTriggerLayoutParams(
                widthPx = lastTriggerWidthPx,
                heightPx = lastTriggerHeightPx,
                bottomOffsetPx = lastTriggerBottomOffsetPx,
                edgeSide = lastTriggerEdgeSide ?: lastSettings.edgeSide,
                windowType = windowType,
                passThrough = false
            )
            runCatching {
                wmForWindowType(windowType).updateViewLayout(view, touchableLp)
                view.refreshSystemGestureExclusion()
            }
        }
    }

    private fun removeEdgeTrigger(immediate: Boolean = false) {
        triggerPassThroughDispatchRunnable?.let { mainHandler.removeCallbacks(it) }
        triggerPassThroughDispatchRunnable = null
        triggerPassThroughRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        triggerPassThroughRestoreRunnable = null
        triggerPassThroughActive = false
        val view = edgeTriggerView ?: return
        val prevType = lastTriggerWindowType
        edgeTriggerView = null
        lastTriggerWidthPx = -1
        lastTriggerHeightPx = -1
        lastTriggerBottomOffsetPx = -1
        lastTriggerEdgeSide = null
        lastTriggerWindowType = -1
        runCatching {
            val wm = wmForWindowType(prevType)
            if (immediate) wm.removeViewImmediate(view) else wm.removeView(view)
        }
    }

    private fun ensureSizePreviewAttached(
        metrics: ScreenMetrics,
        effectiveLandscape: Boolean,
        palette: com.bgbxxx.originplayer.theme.PlayerPalette
    ) {
        val windowType = resolveTriggerWindowType()
        if (windowType == null) {
            removeSizePreview()
            return
        }

        val ctx = contextForWindowType(windowType)
        val wm = wmForWindowType(windowType)
        val spec = PlayerOverlayGeometry.compute(
            screenWidthPx = metrics.width,
            screenHeightPx = metrics.height,
            density = ctx.resources.displayMetrics.density,
            topInsetPx = metrics.topInset,
            bottomInsetPx = metrics.bottomInset,
            scaleFactor = lastSettings.scaleFactor,
            isLandscape = effectiveLandscape,
            edgeSide = lastSettings.edgeSide,
            cardStyle = lastSettings.cardStyle,
            verticalPositionPct = lastSettings.playerVerticalPositionPct,
            leftInsetPx = metrics.leftInset,
            rightInsetPx = metrics.rightInset
        )

        if (sizePreviewView != null && lastSizePreviewWindowType != windowType) {
            removeSizePreview()
        }

        val existing = sizePreviewView
        if (existing == null) {
            val view = WindowSizePreviewView(ctx)
            view.updatePreview(spec, palette)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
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
                wm.addView(view, lp)
                sizePreviewView = view
                lastSizePreviewWindowType = windowType
                clearError()
            }.onFailure { err ->
                recordError("addSizePreview", err)
            }
        } else {
            existing.updatePreview(spec, palette)
        }
    }

    private fun removeSizePreview(immediate: Boolean = false) {
        val view = sizePreviewView ?: return
        val prevType = lastSizePreviewWindowType
        sizePreviewView = null
        lastSizePreviewWindowType = -1
        runCatching {
            val wm = wmForWindowType(prevType)
            if (immediate) wm.removeViewImmediate(view) else wm.removeView(view)
        }
    }

    private fun recycleActiveScreenshot() {
        val bmp = activeScreenshotBackdrop ?: return
        activeScreenshotBackdrop = null
        runCatching {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun openPlayerOverlay(bypassGuards: Boolean = false) {
        if (stopped || isAnyPlayerShown()) return
        val m = computeScreenMetrics()
        val effectiveLandscape = m.effectiveLandscape(lastLandscape)
        if (effectiveLandscape && !lastSettings.allowLandscape) return
        keyguardLocked = queryKeyguardLocked()
        if (resolveOverlayWindowType() == null) return
        if (!bypassGuards && lastSettings.overlayPaused) return
        if (!bypassGuards && lastSettings.blockOnLockscreen && keyguardLocked) return
        if (!bypassGuards && canUseA11yOverlay && lastSettings.hideOnKeyboard && lastKeyboardVisible) return
        if (!bypassGuards) {
            val mediaAllowed = when (lastSettings.triggerVisibility) {
                EdgeTriggerVisibility.ALWAYS -> true
                EdgeTriggerVisibility.ACTIVE_MEDIA -> lastSessions.isNotEmpty()
                EdgeTriggerVisibility.PLAYING_ONLY -> lastSessions.any { it.isPlaying }
            }
            if (!mediaAllowed) return
        }

        EdgeAccessibilityService.setOverlayActive(true)
        removeSizePreview()
        removeEdgeTrigger()

        val systemBlurEnabled = queryCrossWindowBlurEnabled()
        _crossWindowBlurEnabled.value = systemBlurEnabled
        val targetBlurPx = computeTargetBlurPx()
        val liveBlurActive = systemBlurEnabled && targetBlurPx > 0
        val cardStyle = lastSettings.cardStyle
        val captureFn = screenshotProvider

        val needsScreenshotFallback = !systemBlurEnabled &&
            targetBlurPx > 0 &&
            captureFn != null &&
            lastSettings.blurFallbackMode == BlurFallbackMode.SCREENSHOT_BLUR &&
            cardStyle != PlayerCardStyle.ARTWORK_GLASS

        if (needsScreenshotFallback && captureFn != null) {
            openingOverlayInProgress = true
            val gen = ++openRequestGeneration
            var finished = false
            val timeoutRunnable = Runnable {
                if (!stopped && !finished && gen == openRequestGeneration) {
                    finished = true
                    openingOverlayInProgress = false
                    showPlayerDialogNow(null, systemBlurEnabled, liveBlurActive, targetBlurPx)
                }
            }
            mainHandler.postDelayed(timeoutRunnable, SCREENSHOT_TIMEOUT_MS)

            captureFn { bmp ->
                mainHandler.post {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (stopped || finished || gen != openRequestGeneration) {
                        runCatching { if (bmp != null && !bmp.isRecycled) bmp.recycle() }
                        return@post
                    }
                    finished = true
                    openingOverlayInProgress = false
                    showPlayerDialogNow(bmp, systemBlurEnabled, liveBlurActive, targetBlurPx)
                }
            }
        } else {
            showPlayerDialogNow(null, systemBlurEnabled, liveBlurActive, targetBlurPx)
        }
    }

    private fun showPlayerDialogNow(
        screenshotBackdrop: Bitmap?,
        systemBlurEnabled: Boolean,
        liveBlurActive: Boolean,
        targetBlurPx: Int,
        allowActivityHost: Boolean = true
    ) {
        if (stopped || playerDialog != null || originCardActivityActive) {
            runCatching { if (screenshotBackdrop != null && !screenshotBackdrop.isRecycled) screenshotBackdrop.recycle() }
            return
        }

        val windowType = resolveOverlayWindowType()
        if (windowType == null) {
            runCatching { if (screenshotBackdrop != null && !screenshotBackdrop.isRecycled) screenshotBackdrop.recycle() }
            applyAllOverlays()
            return
        }

        val edgeSide = lastSettings.edgeSide
        val cardStyle = lastSettings.cardStyle
        val isFullscreen = cardStyle.isFullscreenBackdrop
        val winCtx = contextForWindowType(windowType)

        val m = computeScreenMetrics()
        val effectiveLandscape = m.effectiveLandscape(lastLandscape)
        val spec = PlayerOverlayGeometry.compute(
            screenWidthPx = m.width,
            screenHeightPx = m.height,
            density = winCtx.resources.displayMetrics.density,
            topInsetPx = m.topInset,
            bottomInsetPx = m.bottomInset,
            scaleFactor = lastSettings.scaleFactor,
            isLandscape = effectiveLandscape,
            edgeSide = edgeSide,
            cardStyle = cardStyle,
            verticalPositionPct = lastSettings.playerVerticalPositionPct,
            leftInsetPx = m.leftInset,
            rightInsetPx = m.rightInset
        )

        val cardW = spec.cardRect.width().roundToInt().coerceAtLeast(1)
        val cardH = spec.cardRect.height().roundToInt().coerceAtLeast(1)
        val baseX = spec.cardRect.left.roundToInt()
        val baseY = spec.cardRect.top.roundToInt()

        val dismissTravelPx = if (edgeSide == EdgeSide.LEFT) {
            (baseX + cardW + dp(16f)).coerceAtLeast(cardW.toFloat())
        } else {
            (m.width - baseX + dp(16f)).coerceAtLeast(cardW.toFloat())
        }

        // For fullscreen ORIGIN_CARD inside apps, launch translucent OriginCardActivity (Z-layer 2)
        // so volume panel, Control Center, status bar & screenshot thumbnails stay crisp ABOVE the blur.
        // On the Home Screen, stay in Dialog overlay so the launcher never plays its icon fly-back transition.
        val onHomeScreen = EdgeAccessibilityService.isHomeScreenActiveNow()
        if (allowActivityHost && isFullscreen && !keyguardLocked && !onHomeScreen) {
            if (launchOriginCardActivity(spec, edgeSide, effectiveLandscape, dismissTravelPx, screenshotBackdrop, systemBlurEnabled, liveBlurActive, targetBlurPx)) {
                return
            }
        }

        val themedContext = ContextThemeWrapper(winCtx, R.style.Theme_OriginBlurLayer)
        val shownAtMs = SystemClock.uptimeMillis()

        registerAudioCallback()

        val overlay = PlayerOverlayView(
            context = themedContext,
            cardStyle = cardStyle,
            edgeSide = edgeSide,
            isLandscape = effectiveLandscape,
            layoutSpec = spec,
            dismissTravelPx = dismissTravelPx,
            screenshotBackdrop = screenshotBackdrop,
            onDragChanged = { offsetOutward, windowAlpha ->
                updatePlayerWindowDrag(offsetOutward, windowAlpha)
            },
            onBlurFractionChanged = { frac ->
                updatePlayerWindowBlurFraction(frac)
            },
            onDismissStarted = {
                markPlayerWindowNonTouchable()
            },
            onDismissFinished = {
                dismissPlayerOverlay()
            }
        )
        val (session, sessionIndex, sessionCount) = activeSessionInfo()
        overlay.bindState(
            settings = lastSettings,
            session = session,
            sessionIndex = sessionIndex,
            sessionCount = sessionCount,
            liveBlurActive = liveBlurActive,
            systemBlurEnabled = systemBlurEnabled,
            outputType = currentOutputType
        )

        val allowOutsideThrough = lastSettings.allowOutsideTouchThrough

        runCatching {
            var registeredBackCallback: OnBackInvokedCallback? = null
            val dialog = object : Dialog(themedContext, R.style.Theme_OriginBlurLayer) {
                override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                    if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                        if (SystemClock.uptimeMillis() - shownAtMs > 120L) {
                            overlay.animateDismiss(0f)
                        }
                        return true
                    }
                    // When modal (!allowOutsideThrough) on a floating card, touches outside the card
                    // arrive as regular ACTION_DOWN outside decor bounds — dismiss & swallow so nothing below is clicked.
                    if (!isFullscreen && !allowOutsideThrough && ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        val decor = window?.decorView
                        if (decor != null && decor.width > 0 && decor.height > 0 &&
                            (ev.x < 0f || ev.x > decor.width || ev.y < 0f || ev.y > decor.height)
                        ) {
                            if (SystemClock.uptimeMillis() - shownAtMs > 120L) {
                                overlay.animateDismiss(0f)
                            }
                            return true
                        }
                    }
                    return super.dispatchTouchEvent(ev)
                }

                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                            if (SystemClock.uptimeMillis() - shownAtMs > 120L) {
                                overlay.animateDismiss(0f)
                            }
                        }
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val cb = OnBackInvokedCallback {
                    if (SystemClock.uptimeMillis() - shownAtMs > 120L) {
                        overlay.animateDismiss(0f)
                    }
                }
                registeredBackCallback = cb
                runCatching {
                    dialog.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        cb
                    )
                }
            }
            dialog.setOnDismissListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registeredBackCallback?.let { cb ->
                        runCatching { dialog.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
                    }
                    registeredBackCallback = null
                }
                if (playerDialog === dialog) {
                    playerDialog = null
                    playerOverlayView = null
                    lastAppliedDragX = Int.MIN_VALUE
                    lastAppliedDragAlpha = -1f
                    unregisterAudioCallback()
                    overlay.clearBackdrops()
                    recycleActiveScreenshot()
                    EdgeAccessibilityService.setOverlayActive(false)
                    applyAllOverlays()
                }
            }
            dialog.setContentView(overlay)

            val win = dialog.window ?: error("Dialog window is null")
            win.setType(windowType)
            win.setDecorFitsSystemWindows(false)
            win.volumeControlStream = AudioManager.STREAM_MUSIC
            win.clearFlags(
                WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            )
            // Keep window focusable (with FLAG_ALT_FOCUSABLE_IM) so system Back gesture always closes the player
            var windowFlags = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            if (!isFullscreen) {
                windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                if (allowOutsideThrough) {
                    windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                }
            }
            win.addFlags(windowFlags)
            win.setGravity(Gravity.TOP or Gravity.START)

            if (isFullscreen) {
                win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            } else {
                win.setBackgroundDrawable(overlay.windowBackgroundDrawable)
            }
            // Start blur at 0 and slide window out from behind the active edge via VSYNC enter animator
            lastDialogBlurFraction = 0f
            lastAppliedBlurPx = 0
            win.setBackgroundBlurRadius(0)

            val startTravelInt = dismissTravelPx.roundToInt().coerceAtLeast(cardW)
            val startOffscreenX = if (isFullscreen) 0 else if (edgeSide == EdgeSide.LEFT) {
                baseX - startTravelInt
            } else {
                baseX + startTravelInt
            }

            win.attributes = win.attributes.apply {
                if (isFullscreen) {
                    x = 0
                    y = 0
                    width = WindowManager.LayoutParams.MATCH_PARENT
                    height = WindowManager.LayoutParams.MATCH_PARENT
                } else {
                    x = startOffscreenX
                    y = baseY
                    width = cardW
                    height = cardH
                }
                windowAnimations = R.style.OriginBlurWindowAnimCenter
                alpha = 1f
                dimAmount = 0f
                format = PixelFormat.TRANSLUCENT
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }

            recycleActiveScreenshot()
            activeScreenshotBackdrop = screenshotBackdrop
            playerCardStyle = cardStyle
            playerEdgeSide = edgeSide
            playerBaseX = if (isFullscreen) 0 else baseX
            lastAppliedDragX = startOffscreenX
            lastAppliedDragAlpha = 1f
            playerDialog = dialog
            playerOverlayView = overlay

            dialog.show()
            clearError()
        }.onFailure { err ->
            recordError("addPlayerOverlay", err)
            playerDialog = null
            playerOverlayView = null
            unregisterAudioCallback()
            overlay.clearBackdrops()
            runCatching { if (screenshotBackdrop != null && !screenshotBackdrop.isRecycled) screenshotBackdrop.recycle() }
            recycleActiveScreenshot()
            EdgeAccessibilityService.setOverlayActive(false)
            applyAllOverlays()
        }
    }

    private fun updatePlayerWindowBlurFraction(fraction: Float) {
        val clampedFrac = fraction.coerceIn(0f, 1f)
        lastDialogBlurFraction = clampedFrac
        val win = playerDialog?.window ?: return
        val target = if (_crossWindowBlurEnabled.value) computeTargetBlurPx() else 0
        val nextBlur = (target * clampedFrac).roundToInt().coerceIn(0, MAX_BLUR_RADIUS_PX)
        if (nextBlur == lastAppliedBlurPx) return
        val isEndpoint = clampedFrac <= 0.01f || clampedFrac >= 0.99f || nextBlur == 0 || nextBlur == target
        val now = SystemClock.uptimeMillis()
        if (!isEndpoint && (abs(nextBlur - lastAppliedBlurPx) < DIALOG_BLUR_STEP_PX || (now - lastDialogBlurUpdateMs) < DIALOG_BLUR_MIN_INTERVAL_MS)) {
            return
        }
        lastAppliedBlurPx = nextBlur
        lastDialogBlurUpdateMs = now
        runCatching { win.setBackgroundBlurRadius(nextBlur) }
    }

    private fun markPlayerWindowNonTouchable() {
        val win = playerDialog?.window ?: return
        runCatching {
            win.clearFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            win.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        }
    }

    private fun updatePlayerWindowDrag(offsetOutwardPx: Float, windowAlpha: Float) {
        val win = playerDialog?.window ?: return
        val newX = if (playerCardStyle.isFullscreenBackdrop) {
            0
        } else {
            val clampedOutward = offsetOutwardPx.roundToInt().coerceAtLeast(0)
            if (playerEdgeSide == EdgeSide.LEFT) {
                playerBaseX - clampedOutward
            } else {
                playerBaseX + clampedOutward
            }
        }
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

    private fun launchOriginCardActivity(
        spec: OverlayLayoutSpec,
        edgeSide: EdgeSide,
        effectiveLandscape: Boolean,
        dismissTravelPx: Float,
        screenshotBackdrop: Bitmap?,
        systemBlurEnabled: Boolean,
        liveBlurActive: Boolean,
        targetBlurPx: Int
    ): Boolean {
        val launchId = ++openRequestGeneration
        val (session, sessionIndex, sessionCount) = activeSessionInfo()
        registerAudioCallback()
        recycleActiveScreenshot()
        activeScreenshotBackdrop = screenshotBackdrop
        activeOriginCardLaunchId = launchId
        openingOverlayInProgress = true

        val fallback = Runnable {
            if (stopped || activeOriginCardLaunchId != launchId || originCardActivityActive) return@Runnable
            originCardFallbackRunnable = null
            val unconsumed = OriginCardBridge.clearPendingIfMatches(launchId)
            if (unconsumed != null) {
                // Activity never started (e.g. BAL blocked): we still own the screenshot bitmap
                openingOverlayInProgress = false
                activeOriginCardLaunchId = -1
                val bmp = activeScreenshotBackdrop
                activeScreenshotBackdrop = null
                showPlayerDialogNow(bmp, systemBlurEnabled, liveBlurActive, targetBlurPx, allowActivityHost = false)
            } else {
                // Activity already consumed the payload & owns the bitmap; grant a short grace window for onAttached
                val grace = Runnable {
                    if (stopped || activeOriginCardLaunchId != launchId || originCardActivityActive) return@Runnable
                    originCardGraceRunnable = null
                    if (!OriginCardBridge.isLaunchAttached(launchId)) {
                        activeOriginCardLaunchId = -1
                        openingOverlayInProgress = false
                        activeScreenshotBackdrop = null
                        unregisterAudioCallback()
                        applyAllOverlays()
                    }
                }
                originCardGraceRunnable?.let { mainHandler.removeCallbacks(it) }
                originCardGraceRunnable = grace
                mainHandler.postDelayed(grace, ORIGIN_CARD_GRACE_MS)
            }
        }
        originCardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        originCardFallbackRunnable = fallback
        originCardGraceRunnable?.let { mainHandler.removeCallbacks(it) }
        originCardGraceRunnable = null

        OriginCardBridge.setPending(
            OriginCardLaunchPayload(
                launchId = launchId,
                settings = lastSettings,
                session = session,
                sessionIndex = sessionIndex,
                sessionCount = sessionCount,
                edgeSide = edgeSide,
                isLandscape = effectiveLandscape,
                layoutSpec = spec,
                dismissTravelPx = dismissTravelPx,
                screenshotBackdrop = screenshotBackdrop,
                systemBlurEnabled = systemBlurEnabled,
                liveBlurActive = liveBlurActive,
                targetBlurPx = targetBlurPx,
                outputType = currentOutputType,
                onAttached = { id ->
                    mainHandler.post {
                        if (stopped || activeOriginCardLaunchId != id) {
                            OriginCardBridge.requestCloseIfMatches(id)
                            return@post
                        }
                        originCardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                        originCardFallbackRunnable = null
                        originCardGraceRunnable?.let { mainHandler.removeCallbacks(it) }
                        originCardGraceRunnable = null
                        openingOverlayInProgress = false
                        originCardActivityActive = true
                        // Ownership of screenshotBackdrop transferred cleanly to OriginCardActivity
                        activeScreenshotBackdrop = null
                        playerCardStyle = spec.cardStyle
                        playerEdgeSide = edgeSide
                        clearError()
                    }
                },
                onClosed = { id ->
                    mainHandler.post {
                        if (stopped || activeOriginCardLaunchId != id) return@post
                        originCardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                        originCardFallbackRunnable = null
                        originCardGraceRunnable?.let { mainHandler.removeCallbacks(it) }
                        originCardGraceRunnable = null
                        activeOriginCardLaunchId = -1
                        openingOverlayInProgress = false
                        originCardActivityActive = false
                        activeScreenshotBackdrop = null
                        unregisterAudioCallback()
                        EdgeAccessibilityService.setOverlayActive(false)
                        applyAllOverlays()
                    }
                }
            )
        )

        val intent = Intent(appContext, OriginCardActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        val started = runCatching {
            val opts = ActivityOptions.makeCustomAnimation(
                appContext,
                R.anim.origin_no_anim_enter,
                R.anim.origin_no_anim_enter
            ).toBundle()
            appContext.startActivity(intent, opts)
        }.isSuccess

        if (!started) {
            OriginCardBridge.clearPendingIfMatches(launchId)
            originCardFallbackRunnable = null
            activeOriginCardLaunchId = -1
            openingOverlayInProgress = false
            activeScreenshotBackdrop = null
            return false
        }

        mainHandler.postDelayed(fallback, ORIGIN_CARD_FALLBACK_MS)
        return true
    }

    private fun dismissPlayerOverlay(reapply: Boolean = true) {
        openRequestGeneration++
        val wasOpening = openingOverlayInProgress
        openingOverlayInProgress = false

        originCardFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        originCardFallbackRunnable = null
        originCardGraceRunnable?.let { mainHandler.removeCallbacks(it) }
        originCardGraceRunnable = null

        val pendingLaunchId = activeOriginCardLaunchId
        val hadPendingLaunch = pendingLaunchId >= 0
        activeOriginCardLaunchId = -1

        val wasActivityActive = originCardActivityActive
        originCardActivityActive = false

        var ownsPendingScreenshot = false
        if (hadPendingLaunch) {
            val unconsumed = OriginCardBridge.clearPendingIfMatches(pendingLaunchId)
            if (unconsumed != null) {
                ownsPendingScreenshot = true
            } else {
                // Already consumed by OriginCardActivity: close it and let its onDestroy() recycle the bitmap
                OriginCardBridge.requestCloseIfMatches(pendingLaunchId)
                activeScreenshotBackdrop = null
            }
        } else if (wasActivityActive) {
            OriginCardBridge.requestImmediateClose()
            activeScreenshotBackdrop = null
        }

        val dialog = playerDialog
        val dialogOverlay = playerOverlayView
        playerDialog = null
        playerOverlayView = null
        lastAppliedDragX = Int.MIN_VALUE
        lastAppliedDragAlpha = -1f

        if (dialog != null) {
            dialogOverlay?.clearBackdrops()
            runCatching { dialog.dismiss() }
            recycleActiveScreenshot()
        } else if (ownsPendingScreenshot) {
            recycleActiveScreenshot()
        }

        if (dialog != null || wasActivityActive || wasOpening || hadPendingLaunch) {
            EdgeAccessibilityService.setOverlayActive(false)
            unregisterAudioCallback()
            if (reapply && !stopped) {
                applyAllOverlays()
            }
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, appOverlayWindowContext.resources.displayMetrics)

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
        private const val DIALOG_BLUR_STEP_PX = 3
        private const val DIALOG_BLUR_MIN_INTERVAL_MS = 16L
        private const val SCREENSHOT_TIMEOUT_MS = 280L
        private const val USER_PRESENT_GRACE_MS = 1200L
        private const val UNLOCK_RECHECK_EARLY_MS = 350L
        private const val UNLOCK_RECHECK_LATE_MS = 1300L
        private val UNLOCK_RECHECK_DELAYS_MS = longArrayOf(220L, 430L, 650L, 1000L)
        private const val ORIGIN_CARD_FALLBACK_MS = 450L
        private const val ORIGIN_CARD_GRACE_MS = 350L
        private const val PASS_THROUGH_SYNC_DELAY_MS = 32L
        private const val PASS_THROUGH_RESTORE_SAFETY_MS = 320L
        private const val MEDIA_HIDE_GRACE_MS = 500L

        private val _triggerAttached = MutableStateFlow(false)
        val triggerAttached: StateFlow<Boolean> = _triggerAttached.asStateFlow()

        private val _crossWindowBlurEnabled = MutableStateFlow(true)
        val crossWindowBlurEnabled: StateFlow<Boolean> = _crossWindowBlurEnabled.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()
    }
}
