package com.bgbxxx.originplayer.service

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.bgbxxx.originplayer.blur.ScreenBlurCapture
import com.bgbxxx.originplayer.data.PlayerPrefs
import com.bgbxxx.originplayer.overlay.OverlayWindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

class EdgeAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var overlayManager: OverlayWindowManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        _isRunning.value = true
        _isLandscape.value =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        overlayManager?.stop()
        overlayManager = OverlayWindowManager(this, PlayerPrefs(this)).also { it.start() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        _isLandscape.value = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        overlayManager?.onConfigurationChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { pkg ->
                _foregroundPackage.value = pkg
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        overlayManager?.stop()
        overlayManager = null
        _isRunning.value = false
        if (instanceRef?.get() === this) instanceRef = null
        scope.cancel()
        super.onDestroy()
    }

    fun captureBlurredScreen(onReady: (Bitmap?) -> Unit) {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val colorSpace = screenshot.colorSpace
                    val rawCopy = try {
                        val hw = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                        val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        sw
                    } catch (_: Throwable) {
                        null
                    } finally {
                        buffer.close()
                    }

                    if (rawCopy == null) {
                        onReady(null)
                        return
                    }

                    scope.launch {
                        val blurred = runCatching {
                            ScreenBlurCapture.downscaleAndBlur(rawCopy)
                        }.getOrNull()
                        rawCopy.recycle()
                        withContext(Dispatchers.Main) {
                            onReady(blurred)
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    onReady(null)
                }
            }
        )
    }

    companion object {
        private var instanceRef: WeakReference<EdgeAccessibilityService>? = null

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isLandscape = MutableStateFlow(false)
        val isLandscape: StateFlow<Boolean> = _isLandscape.asStateFlow()

        private val _foregroundPackage = MutableStateFlow<String?>(null)
        val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

        fun requestBlurredScreen(onReady: (Bitmap?) -> Unit) {
            val svc = instanceRef?.get()
            if (svc == null) {
                onReady(null)
                return
            }
            svc.captureBlurredScreen(onReady)
        }
    }
}
