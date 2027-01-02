package com.bgbxxx.originplayer.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.bgbxxx.originplayer.overlay.OverlayHostCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import kotlin.math.abs

// Optional Accessibility service: adds keyboard detection, tap pass-through, lockscreen overlay & AOSP screen blur
class EdgeAccessibilityService : AccessibilityService() {

    private val imeBoundsRect = Rect()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val delayedImeRefresh = Runnable { refreshKeyboardVisibility() }
    private var launcherPackages: Set<String> = emptySet()
    private var lastForegroundAppPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        launcherPackages = resolveLauncherPackages()
        _isRunning.value = true
        refreshKeyboardVisibility()
        refreshHomeForegroundState(null)
        OverlayHostCoordinator.onAccessibilityConnected(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleKeyboardRefresh()
        OverlayHostCoordinator.onConfigurationChanged(newConfig)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val evType = event?.eventType ?: return
        val evPkg = event.packageName?.toString()
        // Never trigger Accessibility IPCs on our own overlay/activity opening or while menu is animating
        if (evPkg == packageName) return
        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            updateHomeForegroundFast(evPkg)
        }
        if (overlayActive) return
        when (evType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                scheduleKeyboardRefresh()
                OverlayHostCoordinator.onWindowActivitySignal()
            }
        }
    }

    private fun scheduleKeyboardRefresh() {
        refreshKeyboardVisibility()
        mainHandler.removeCallbacks(delayedImeRefresh)
        mainHandler.postDelayed(delayedImeRefresh, IME_ANIMATION_RECHECK_MS)
    }

    /**
     * Forwards a non-swipe tap, long-press, or vertical scroll that started inside the edge strip
     * to the underlying app while the strip is temporarily marked FLAG_NOT_TOUCHABLE.
     */
    fun dispatchPassThroughGesture(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        onFinished: () -> Unit
    ): Boolean {
        val sx = startX.coerceAtLeast(0f)
        val sy = startY.coerceAtLeast(0f)
        val ex = endX.coerceAtLeast(0f)
        val ey = endY.coerceAtLeast(0f)

        val path = Path().apply {
            moveTo(sx, sy)
            if (abs(ex - sx) >= 1f || abs(ey - sy) >= 1f) {
                lineTo(ex, ey)
            }
        }
        val safeDuration = durationMs.coerceIn(10L, 900L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                onFinished()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                onFinished()
            }
        }
        return runCatching {
            dispatchGesture(gesture, callback, null)
        }.getOrDefault(false)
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
            val minImeHeightPx = (96f * resources.displayMetrics.density).toInt()
            val minImeWidthPx = (screenW * 0.40f).toInt()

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

    private fun resolveLauncherPackages(): Set<String> {
        val result = LinkedHashSet<String>()
        runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
                ?.takeIf { it.isNotBlank() && it != "android" }
                ?.let { result.add(it) }
            packageManager.queryIntentActivities(homeIntent, 0)
                .mapNotNull { it.activityInfo?.packageName }
                .filter { it.isNotBlank() && it != "android" }
                .forEach { result.add(it) }
        }
        return result
    }

    private fun isLauncherPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (launcherPackages.isEmpty()) {
            launcherPackages = resolveLauncherPackages()
        }
        return pkg in launcherPackages
    }

    private fun resolveTopApplicationPackageFromWindows(): String? = runCatching {
        val selfPkg = packageName
        windows
            .asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }
            .mapNotNull { win ->
                val root = win.root
                val pkg = root?.packageName?.toString()
                pkg?.takeIf { it.isNotBlank() && it != selfPkg && it != "com.android.systemui" }
            }
            .firstOrNull()
    }.getOrNull()

    private fun updateHomeForegroundFast(eventPkg: String?) {
        val selfPkg = packageName
        if (eventPkg.isNullOrBlank() || eventPkg == selfPkg || eventPkg == "com.android.systemui") {
            return
        }
        lastForegroundAppPackage = eventPkg
        val onHome = isLauncherPackage(eventPkg)
        if (_isHomeScreenForeground.value != onHome) {
            _isHomeScreenForeground.value = onHome
        }
    }

    private fun refreshHomeForegroundState(eventPkg: String?) {
        if (!eventPkg.isNullOrBlank()) {
            updateHomeForegroundFast(eventPkg)
            return
        }
        val topPkg = lastForegroundAppPackage ?: resolveTopApplicationPackageFromWindows()
        if (!topPkg.isNullOrBlank()) {
            lastForegroundAppPackage = topPkg
        }
        val onHome = isLauncherPackage(topPkg)
        if (_isHomeScreenForeground.value != onHome) {
            _isHomeScreenForeground.value = onHome
        }
    }

    fun checkHomeScreenActiveNow(): Boolean {
        // Zero-IPC fast path: read cached foreground package from TYPE_WINDOW_STATE_CHANGED
        // instead of dumping AccessibilityNodeInfo view trees on Frame 0.
        val pkg = lastForegroundAppPackage ?: return _isHomeScreenForeground.value
        val onHome = isLauncherPackage(pkg)
        if (_isHomeScreenForeground.value != onHome) {
            _isHomeScreenForeground.value = onHome
        }
        return onHome
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        mainHandler.removeCallbacks(delayedImeRefresh)
        overlayActive = false
        if (instanceRef?.get() === this) instanceRef = null
        _isRunning.value = false
        _isKeyboardVisible.value = false
        _isHomeScreenForeground.value = false
        OverlayHostCoordinator.onAccessibilityDisconnected(this)
        super.onDestroy()
    }

    companion object {
        private const val IME_ANIMATION_RECHECK_MS = 160L
        private var instanceRef: WeakReference<EdgeAccessibilityService>? = null

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isKeyboardVisible = MutableStateFlow(false)
        val isKeyboardVisible: StateFlow<Boolean> = _isKeyboardVisible.asStateFlow()

        @Volatile
        private var overlayActive: Boolean = false

        private val _isHomeScreenForeground = MutableStateFlow(false)
        val isHomeScreenForeground: StateFlow<Boolean> = _isHomeScreenForeground.asStateFlow()

        fun setOverlayActive(active: Boolean) {
            if (overlayActive == active) return
            overlayActive = active
            val svc = instanceRef?.get() ?: return
            if (active) {
                svc.mainHandler.removeCallbacks(svc.delayedImeRefresh)
            } else {
                svc.mainHandler.removeCallbacks(svc.delayedImeRefresh)
                svc.mainHandler.postDelayed(svc.delayedImeRefresh, IME_ANIMATION_RECHECK_MS)
            }
        }

        fun requestKeyboardRefresh() {
            val svc = instanceRef?.get() ?: return
            svc.mainHandler.post { svc.scheduleKeyboardRefresh() }
        }

        fun isHomeScreenActiveNow(): Boolean {
            return instanceRef?.get()?.checkHomeScreenActiveNow() ?: _isHomeScreenForeground.value
        }
    }
}
