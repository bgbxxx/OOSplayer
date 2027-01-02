package com.bgbxxx.originplayer.overlay

import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.media.MediaHubService
import com.bgbxxx.originplayer.service.EdgeAccessibilityService
import com.bgbxxx.originplayer.service.OriginPlayerTileService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private enum class OverlayHostMode {
    NONE,
    OVERLAY_ONLY,
    ACCESSIBILITY
}

/**
 * Single-owner coordinator for OverlayWindowManager across the app process.
 * Allows OriginPlayer to run reliably via MediaHubService + SYSTEM_ALERT_WINDOW
 * without requiring AccessibilityService, while upgrading seamlessly if optional
 * EdgeAccessibilityService is enabled (adding keyboard detection & AOSP screen blur).
 */
object OverlayHostCoordinator {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var a11yService: EdgeAccessibilityService? = null
    private var mediaService: MediaHubService? = null
    private var hostMode: OverlayHostMode = OverlayHostMode.NONE
    private var activeOwner: Any? = null
    private var activeManager: OverlayWindowManager? = null

    private val _isHostActive = MutableStateFlow(false)
    val isHostActive: StateFlow<Boolean> = _isHostActive.asStateFlow()

    private val _isLandscape = MutableStateFlow(false)
    val isLandscape: StateFlow<Boolean> = _isLandscape.asStateFlow()

    fun onAccessibilityConnected(service: EdgeAccessibilityService) {
        runOnMain {
            a11yService = service
            _isLandscape.value = queryDisplayLandscape(service)
            reconcileLocked(service)
        }
    }

    fun onAccessibilityDisconnected(service: EdgeAccessibilityService) {
        runOnMain {
            if (a11yService === service) {
                a11yService = null
                reconcileLocked(service)
            }
        }
    }

    fun onMediaServiceConnected(service: MediaHubService) {
        runOnMain {
            mediaService = service
            _isLandscape.value = queryDisplayLandscape(service)
            reconcileLocked(service)
        }
    }

    fun onMediaServiceDisconnected(service: MediaHubService) {
        runOnMain {
            if (mediaService === service) {
                mediaService = null
                reconcileLocked(service)
            }
        }
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        runOnMain {
            _isLandscape.value = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
            activeManager?.onConfigurationChanged()
        }
    }

    fun onWindowActivitySignal() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            activeManager?.onWindowActivitySignal()
        } else {
            mainHandler.post { activeManager?.onWindowActivitySignal() }
        }
    }

    fun reconcile(context: Context? = null) {
        runOnMain {
            // Never overwrite _isLandscape from non-UI contexts like TileService; activeManager reads real display bounds
            if (activeManager == null && context != null) {
                _isLandscape.value = queryDisplayLandscape(context)
            }
            reconcileLocked(context)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun queryDisplayLandscape(context: Context): Boolean {
        val wmLandscape = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val winCtx = if (display != null) {
                context.createWindowContext(
                    display,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null
                )
            } else {
                context
            }
            val wm = winCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val bounds = wm?.currentWindowMetrics?.bounds
            if (bounds != null && bounds.width() != bounds.height()) {
                bounds.width() > bounds.height()
            } else {
                null
            }
        }.getOrNull()
        return wmLandscape ?: (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun buildOverlayWindowContext(service: Context): Context {
        return runCatching {
            val dm = service.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) {
                service.createWindowContext(
                    display,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null
                )
            } else {
                service
            }
        }.getOrDefault(service)
    }

    private fun reconcileLocked(fallbackContext: Context?) {
        val a11y = a11yService
        val media = mediaService
        val checkCtx = a11y ?: media ?: fallbackContext
        val canDrawOverlays = checkCtx != null && Settings.canDrawOverlays(checkCtx)

        val desiredMode: OverlayHostMode
        val desiredOwner: Any?
        when {
            a11y != null -> {
                desiredMode = OverlayHostMode.ACCESSIBILITY
                desiredOwner = a11y
            }
            media != null && canDrawOverlays -> {
                desiredMode = OverlayHostMode.OVERLAY_ONLY
                desiredOwner = media
            }
            else -> {
                desiredMode = OverlayHostMode.NONE
                desiredOwner = null
            }
        }

        if (hostMode == desiredMode && activeOwner === desiredOwner) {
            activeManager?.refreshEnvironment()
            return
        }

        activeManager?.stop()
        activeManager = null
        activeOwner = null

        when (desiredMode) {
            OverlayHostMode.ACCESSIBILITY -> {
                val svc = a11y!!
                val mgr = OverlayWindowManager(
                    appOverlayWindowContext = buildOverlayWindowContext(svc),
                    a11yWindowContext = svc,
                    appContext = svc.applicationContext,
                    prefs = PlayerPrefs(svc),
                    screenshotProvider = { cb -> svc.captureScreenForBlur(cb) },
                    gesturePassThroughProvider = { sx, sy, ex, ey, dur, onDone ->
                        svc.dispatchPassThroughGesture(sx, sy, ex, ey, dur, onDone)
                    }
                )
                activeOwner = svc
                activeManager = mgr
                hostMode = OverlayHostMode.ACCESSIBILITY
                _isHostActive.value = true
                mgr.start()
            }
            OverlayHostMode.OVERLAY_ONLY -> {
                val svc = media!!
                val mgr = OverlayWindowManager(
                    appOverlayWindowContext = buildOverlayWindowContext(svc),
                    a11yWindowContext = null,
                    appContext = svc.applicationContext,
                    prefs = PlayerPrefs(svc),
                    screenshotProvider = null,
                    gesturePassThroughProvider = null
                )
                activeOwner = svc
                activeManager = mgr
                hostMode = OverlayHostMode.OVERLAY_ONLY
                _isHostActive.value = true
                mgr.start()
            }
            OverlayHostMode.NONE -> {
                hostMode = OverlayHostMode.NONE
                _isHostActive.value = false
            }
        }

        checkCtx?.let { OriginPlayerTileService.requestTileRefresh(it) }
    }
}
