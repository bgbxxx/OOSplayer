package com.bgbxxx.originplayer.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.bgbxxx.originplayer.overlay.OverlayHostCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Optional Accessibility service: adds keyboard detection, lockscreen overlay & AOSP screen blur
class EdgeAccessibilityService : AccessibilityService() {

    private val imeBoundsRect = Rect()

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isRunning.value = true
        refreshKeyboardVisibility()
        OverlayHostCoordinator.onAccessibilityConnected(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshKeyboardVisibility()
        OverlayHostCoordinator.onConfigurationChanged(newConfig)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                refreshKeyboardVisibility()
            }
        }
    }

    /**
     * RAM-only screen capture strictly used when system cross-window blur is unavailable
     * AND the user explicitly enabled BlurFallbackMode.SCREENSHOT_BLUR.
     * Never writes to disk; caller recycles the returned Bitmap on overlay dismiss.
     */
    fun captureScreenForBlur(onResult: (Bitmap?) -> Unit) {
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val bitmap = try {
                            Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        } catch (_: Throwable) {
                            null
                        } finally {
                            runCatching { buffer.close() }
                        }
                        onResult(bitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(null)
                    }
                }
            )
        }.onFailure {
            onResult(null)
        }
    }

    private fun refreshKeyboardVisibility() {
        val visible = runCatching {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val bounds = wm?.currentWindowMetrics?.bounds
            val screenW = bounds?.width() ?: resources.displayMetrics.widthPixels
            val screenH = bounds?.height() ?: resources.displayMetrics.heightPixels
            val minImeHeightPx = (140f * resources.displayMetrics.density).toInt()
            val minImeWidthPx = (screenW * 0.45f).toInt()

            windows.any { win ->
                if (win.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@any false
                win.getBoundsInScreen(imeBoundsRect)
                if (!imeBoundsRect.intersect(0, 0, screenW, screenH)) return@any false
                imeBoundsRect.height() >= minImeHeightPx && imeBoundsRect.width() >= minImeWidthPx
            }
        }.getOrDefault(false)
        if (_isKeyboardVisible.value != visible) {
            _isKeyboardVisible.value = visible
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        _isRunning.value = false
        _isKeyboardVisible.value = false
        OverlayHostCoordinator.onAccessibilityDisconnected(this)
        super.onDestroy()
    }

    companion object {
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isKeyboardVisible = MutableStateFlow(false)
        val isKeyboardVisible: StateFlow<Boolean> = _isKeyboardVisible.asStateFlow()
    }
}
