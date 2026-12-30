package com.bgbxxx.originplayer.overlay

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class OverlayPreviewState(
    val gestureZonePinned: Boolean = false,
    val gestureZonePulseUntilMs: Long = 0L,
    val windowSizePinned: Boolean = false,
    val windowSizePulseUntilMs: Long = 0L,
    val openPlayerSeq: Int = 0
)

object OverlayPreviewBus {

    private val _state = MutableStateFlow(OverlayPreviewState())
    val state: StateFlow<OverlayPreviewState> = _state.asStateFlow()

    fun setGestureZonePinned(pinned: Boolean) {
        val current = _state.value
        _state.value = current.copy(
            gestureZonePinned = pinned,
            gestureZonePulseUntilMs = if (pinned) current.gestureZonePulseUntilMs else 0L
        )
    }

    fun pulseGestureZone(durationMs: Long = 1600L) {
        val until = SystemClock.uptimeMillis() + durationMs
        _state.value = _state.value.copy(gestureZonePulseUntilMs = until)
    }

    fun setWindowSizePinned(pinned: Boolean) {
        val current = _state.value
        _state.value = current.copy(
            windowSizePinned = pinned,
            windowSizePulseUntilMs = if (pinned) current.windowSizePulseUntilMs else 0L
        )
    }

    fun pulseWindowSize(durationMs: Long = 1800L) {
        val until = SystemClock.uptimeMillis() + durationMs
        _state.value = _state.value.copy(windowSizePulseUntilMs = until)
    }

    fun requestOpenPlayerOverlay() {
        val current = _state.value
        _state.value = current.copy(openPlayerSeq = current.openPlayerSeq + 1)
    }

    fun clearAllPreviews() {
        val current = _state.value
        _state.value = current.copy(
            gestureZonePinned = false,
            gestureZonePulseUntilMs = 0L,
            windowSizePinned = false,
            windowSizePulseUntilMs = 0L
        )
    }
}
