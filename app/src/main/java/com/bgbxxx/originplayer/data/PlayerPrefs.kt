package com.bgbxxx.originplayer.data

import android.content.Context
import android.content.SharedPreferences
import com.bgbxxx.originplayer.theme.ColorSourceMode
import com.bgbxxx.originplayer.theme.CustomColorConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PlayerSettings(
    val colorSourceMode: ColorSourceMode = ColorSourceMode.ALBUM_ART,
    val customAccentArgb: Int = 0xFFF9B4C7.toInt(),
    val customSurfaceArgb: Int = 0xFF181316.toInt(),
    val veilAlpha: Int = 96,
    val blurRadiusDp: Int = 22,
    val scaleFactor: Float = 1.0f,
    val allowLandscape: Boolean = false,
    val edgeGlowEnabled: Boolean = true,
    val triggerWidthDp: Int = 22,
    val triggerHeightDp: Int = 140,
    val triggerBottomOffsetDp: Int = 96,
    val showEdgeIndicator: Boolean = false,
    val hideOnKeyboard: Boolean = true
) {
    fun toCustomColorConfig(): CustomColorConfig = CustomColorConfig(
        accentArgb = customAccentArgb,
        surfaceArgb = customSurfaceArgb,
        veilAlpha = veilAlpha
    )
}

class PlayerPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val stateFlow: MutableStateFlow<PlayerSettings> = obtainSharedFlow(prefs)
    val settings: StateFlow<PlayerSettings> = stateFlow.asStateFlow()

    fun read(): PlayerSettings = readFrom(prefs)

    fun update(transform: (PlayerSettings) -> PlayerSettings) {
        val updated = synchronized(LOCK) {
            val current = readFrom(prefs)
            val next = transform(current)
            prefs.edit()
                .putString(KEY_COLOR_MODE, next.colorSourceMode.name)
                .putInt(KEY_CUSTOM_ACCENT, next.customAccentArgb)
                .putInt(KEY_CUSTOM_SURFACE, next.customSurfaceArgb)
                .putInt(KEY_VEIL_ALPHA, next.veilAlpha)
                .putInt(KEY_BLUR_RADIUS_DP, next.blurRadiusDp)
                .putFloat(KEY_SCALE_FACTOR, next.scaleFactor)
                .putBoolean(KEY_ALLOW_LANDSCAPE, next.allowLandscape)
                .putBoolean(KEY_EDGE_GLOW, next.edgeGlowEnabled)
                .putInt(KEY_TRIGGER_WIDTH, next.triggerWidthDp)
                .putInt(KEY_TRIGGER_HEIGHT, next.triggerHeightDp)
                .putInt(KEY_TRIGGER_OFFSET, next.triggerBottomOffsetDp)
                .putBoolean(KEY_SHOW_EDGE_INDICATOR, next.showEdgeIndicator)
                .putBoolean(KEY_HIDE_ON_KEYBOARD, next.hideOnKeyboard)
                .apply()
            next
        }
        stateFlow.value = updated
    }

    companion object {
        private const val PREFS_NAME = "origin_player_prefs"
        private const val KEY_COLOR_MODE = "color_mode"
        private const val KEY_CUSTOM_ACCENT = "custom_accent"
        private const val KEY_CUSTOM_SURFACE = "custom_surface"
        private const val KEY_VEIL_ALPHA = "veil_alpha"
        private const val KEY_BLUR_RADIUS_DP = "blur_radius_dp"
        private const val KEY_SCALE_FACTOR = "scale_factor"
        private const val KEY_ALLOW_LANDSCAPE = "allow_landscape"
        private const val KEY_EDGE_GLOW = "edge_glow"
        private const val KEY_TRIGGER_WIDTH = "trigger_width"
        private const val KEY_TRIGGER_HEIGHT = "trigger_height"
        private const val KEY_TRIGGER_OFFSET = "trigger_offset"
        private const val KEY_SHOW_EDGE_INDICATOR = "show_edge_indicator"
        private const val KEY_HIDE_ON_KEYBOARD = "hide_on_keyboard"

        private val LOCK = Any()

        // Single process-wide MutableStateFlow shared by MainActivity and EdgeAccessibilityService.
        // Avoids SharedPreferences WeakHashMap listener GC under R8 dead-field elimination.
        private var sharedStateFlow: MutableStateFlow<PlayerSettings>? = null

        private fun obtainSharedFlow(prefs: SharedPreferences): MutableStateFlow<PlayerSettings> {
            synchronized(LOCK) {
                val existing = sharedStateFlow
                if (existing != null) {
                    existing.value = readFrom(prefs)
                    return existing
                }
                return MutableStateFlow(readFrom(prefs)).also { sharedStateFlow = it }
            }
        }

        private fun readFrom(prefs: SharedPreferences): PlayerSettings {
            val modeName = prefs.getString(KEY_COLOR_MODE, ColorSourceMode.ALBUM_ART.name)
            val mode = runCatching { ColorSourceMode.valueOf(modeName ?: "") }
                .getOrDefault(ColorSourceMode.ALBUM_ART)
            return PlayerSettings(
                colorSourceMode = mode,
                customAccentArgb = prefs.getInt(KEY_CUSTOM_ACCENT, 0xFFF9B4C7.toInt()),
                customSurfaceArgb = prefs.getInt(KEY_CUSTOM_SURFACE, 0xFF181316.toInt()),
                veilAlpha = prefs.getInt(KEY_VEIL_ALPHA, 96).coerceIn(0, 220),
                blurRadiusDp = prefs.getInt(KEY_BLUR_RADIUS_DP, 22).coerceIn(0, 40),
                scaleFactor = prefs.getFloat(KEY_SCALE_FACTOR, 1.0f).coerceIn(0.75f, 1.25f),
                allowLandscape = prefs.getBoolean(KEY_ALLOW_LANDSCAPE, false),
                edgeGlowEnabled = prefs.getBoolean(KEY_EDGE_GLOW, true),
                triggerWidthDp = prefs.getInt(KEY_TRIGGER_WIDTH, 22).coerceIn(12, 40),
                triggerHeightDp = prefs.getInt(KEY_TRIGGER_HEIGHT, 140).coerceIn(72, 200),
                triggerBottomOffsetDp = prefs.getInt(KEY_TRIGGER_OFFSET, 96).coerceIn(24, 320),
                showEdgeIndicator = prefs.getBoolean(KEY_SHOW_EDGE_INDICATOR, false),
                hideOnKeyboard = prefs.getBoolean(KEY_HIDE_ON_KEYBOARD, true)
            )
        }
    }
}
