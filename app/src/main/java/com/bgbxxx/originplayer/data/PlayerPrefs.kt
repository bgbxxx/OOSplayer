package com.bgbxxx.originplayer.data

import android.content.Context
import android.content.SharedPreferences
import com.bgbxxx.originplayer.theme.ColorSourceMode
import com.bgbxxx.originplayer.theme.CustomColorConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class EdgeSide {
    RIGHT,
    LEFT
}

enum class PlayerCardStyle {
    COMPACT,
    ORIGIN_CARD,
    MD3E_CARD,
    ARTWORK_GLASS,
    VINYL,
    MINI_PILL;

    val isFullscreenBackdrop: Boolean
        get() = this == ORIGIN_CARD || this == MD3E_CARD
}

enum class BlurFallbackMode {
    DIM,
    ALBUM_AMBIENT,
    SCREENSHOT_BLUR
}

enum class EdgeTriggerVisibility {
    ALWAYS,
    ACTIVE_MEDIA,
    PLAYING_ONLY
}

enum class MediaAppFilterMode {
    ALL,
    ALLOWLIST,
    BLOCKLIST
}

data class PlayerSettings(
    val colorSourceMode: ColorSourceMode = ColorSourceMode.ALBUM_ART,
    val customAccentArgb: Int = 0xFFF9B4C7.toInt(),
    val customSurfaceArgb: Int = 0xFF181316.toInt(),
    val cardStyle: PlayerCardStyle = PlayerCardStyle.COMPACT,
    val blurRadiusDp: Int = 22,
    val blurFallbackMode: BlurFallbackMode = BlurFallbackMode.DIM,
    val scaleFactor: Float = 1.0f,
    val playerVerticalPositionPct: Int = -1,
    val allowLandscape: Boolean = false,
    val edgeSide: EdgeSide = EdgeSide.RIGHT,
    val triggerWidthDp: Int = 26,
    val triggerHeightDp: Int = 140,
    val triggerBottomOffsetDp: Int = 96,
    val triggerVerticalPositionPct: Int = 18,
    val triggerVisibility: EdgeTriggerVisibility = EdgeTriggerVisibility.ALWAYS,
    val showEdgeIndicator: Boolean = false,
    val edgeIndicatorAlpha: Float = 0.54f,
    val edgeIndicatorWave: Boolean = false,
    val autoHideSeconds: Int = 0,
    val hideOnKeyboard: Boolean = true,
    val blockOnLockscreen: Boolean = false,
    val allowOutsideTouchThrough: Boolean = true,
    val overlayPaused: Boolean = false,
    val mediaAppFilterMode: MediaAppFilterMode = MediaAppFilterMode.ALL,
    val filteredMediaPackages: Set<String> = emptySet()
) {
    fun sanitized(): PlayerSettings = copy(
        blurRadiusDp = blurRadiusDp.coerceIn(0, 40),
        scaleFactor = scaleFactor.coerceIn(0.75f, 1.25f),
        playerVerticalPositionPct = playerVerticalPositionPct.coerceIn(-1, 100),
        triggerWidthDp = triggerWidthDp.coerceIn(12, 48),
        triggerHeightDp = triggerHeightDp.coerceIn(72, 196),
        triggerBottomOffsetDp = triggerBottomOffsetDp.coerceIn(24, 320),
        triggerVerticalPositionPct = triggerVerticalPositionPct.coerceIn(0, 100),
        edgeIndicatorAlpha = edgeIndicatorAlpha.coerceIn(0.15f, 1.0f),
        autoHideSeconds = autoHideSeconds.coerceIn(0, 30),
        filteredMediaPackages = filteredMediaPackages.filterTo(LinkedHashSet()) { it.isNotBlank() }
    )

    fun toCustomColorConfig(): CustomColorConfig = CustomColorConfig(
        accentArgb = customAccentArgb,
        surfaceArgb = customSurfaceArgb
    )
}

class PlayerPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val stateFlow: MutableStateFlow<PlayerSettings> = obtainSharedFlow(prefs)
    val settings: StateFlow<PlayerSettings> = stateFlow.asStateFlow()

    fun read(): PlayerSettings = stateFlow.value

    fun update(transform: (PlayerSettings) -> PlayerSettings) {
        synchronized(LOCK) {
            val current = stateFlow.value
            val next = transform(current).sanitized()
            if (next == current) return
            prefs.edit()
                .putString(KEY_COLOR_MODE, next.colorSourceMode.name)
                .putInt(KEY_CUSTOM_ACCENT, next.customAccentArgb)
                .putInt(KEY_CUSTOM_SURFACE, next.customSurfaceArgb)
                .putString(KEY_CARD_STYLE, next.cardStyle.name)
                .putInt(KEY_BLUR_RADIUS_DP, next.blurRadiusDp)
                .putString(KEY_BLUR_FALLBACK_MODE, next.blurFallbackMode.name)
                .putFloat(KEY_SCALE_FACTOR, next.scaleFactor)
                .putInt(KEY_PLAYER_VERTICAL_POS_PCT, next.playerVerticalPositionPct)
                .putBoolean(KEY_ALLOW_LANDSCAPE, next.allowLandscape)
                .putString(KEY_EDGE_SIDE, next.edgeSide.name)
                .putInt(KEY_TRIGGER_WIDTH, next.triggerWidthDp)
                .putInt(KEY_TRIGGER_HEIGHT, next.triggerHeightDp)
                .putInt(KEY_TRIGGER_OFFSET, next.triggerBottomOffsetDp)
                .putInt(KEY_TRIGGER_VERTICAL_POS_PCT, next.triggerVerticalPositionPct)
                .putString(KEY_TRIGGER_VISIBILITY, next.triggerVisibility.name)
                .putBoolean(KEY_SHOW_EDGE_INDICATOR, next.showEdgeIndicator)
                .putFloat(KEY_EDGE_INDICATOR_ALPHA, next.edgeIndicatorAlpha)
                .putBoolean(KEY_EDGE_INDICATOR_WAVE, next.edgeIndicatorWave)
                .putInt(KEY_AUTO_HIDE_SECONDS, next.autoHideSeconds)
                .putBoolean(KEY_HIDE_ON_KEYBOARD, next.hideOnKeyboard)
                .putBoolean(KEY_BLOCK_ON_LOCKSCREEN, next.blockOnLockscreen)
                .putBoolean(KEY_ALLOW_OUTSIDE_TOUCH_THROUGH, next.allowOutsideTouchThrough)
                .putBoolean(KEY_OVERLAY_PAUSED, next.overlayPaused)
                .putString(KEY_MEDIA_APP_FILTER_MODE, next.mediaAppFilterMode.name)
                .putStringSet(KEY_FILTERED_MEDIA_PACKAGES, HashSet(next.filteredMediaPackages))
                .apply()
            stateFlow.value = next
        }
    }

    companion object {
        private const val PREFS_NAME = "origin_player_prefs"
        private const val KEY_COLOR_MODE = "color_mode"
        private const val KEY_CUSTOM_ACCENT = "custom_accent"
        private const val KEY_CUSTOM_SURFACE = "custom_surface"
        private const val KEY_CARD_STYLE = "card_style"
        private const val KEY_BLUR_RADIUS_DP = "blur_radius_dp"
        private const val KEY_BLUR_FALLBACK_MODE = "blur_fallback_mode"
        private const val KEY_SCALE_FACTOR = "scale_factor"
        private const val KEY_PLAYER_VERTICAL_POS_PCT = "player_vertical_pos_pct"
        private const val KEY_ALLOW_LANDSCAPE = "allow_landscape"
        private const val KEY_EDGE_SIDE = "edge_side"
        private const val KEY_TRIGGER_WIDTH = "trigger_width"
        private const val KEY_TRIGGER_HEIGHT = "trigger_height"
        private const val KEY_TRIGGER_OFFSET = "trigger_offset"
        private const val KEY_TRIGGER_VERTICAL_POS_PCT = "trigger_vertical_pos_pct"
        private const val KEY_TRIGGER_VISIBILITY = "trigger_visibility"
        private const val KEY_SHOW_EDGE_INDICATOR = "show_edge_indicator"
        private const val KEY_EDGE_INDICATOR_ALPHA = "edge_indicator_alpha"
        private const val KEY_EDGE_INDICATOR_WAVE = "edge_indicator_wave"
        private const val KEY_AUTO_HIDE_SECONDS = "auto_hide_seconds"
        private const val KEY_HIDE_ON_KEYBOARD = "hide_on_keyboard"
        private const val KEY_BLOCK_ON_LOCKSCREEN = "block_on_lockscreen"
        private const val KEY_ALLOW_OUTSIDE_TOUCH_THROUGH = "allow_outside_touch_through"
        private const val KEY_OVERLAY_PAUSED = "overlay_paused"
        private const val KEY_MEDIA_APP_FILTER_MODE = "media_app_filter_mode"
        private const val KEY_FILTERED_MEDIA_PACKAGES = "filtered_media_packages"

        private val LOCK = Any()

        // Single process-wide MutableStateFlow shared by MainActivity, MediaHubService, EdgeAccessibilityService & TileService.
        // Avoids SharedPreferences WeakHashMap listener GC under R8 dead-field elimination.
        private var sharedStateFlow: MutableStateFlow<PlayerSettings>? = null

        private fun obtainSharedFlow(prefs: SharedPreferences): MutableStateFlow<PlayerSettings> {
            synchronized(LOCK) {
                sharedStateFlow?.let { return it }
                return MutableStateFlow(readFrom(prefs)).also { sharedStateFlow = it }
            }
        }

        private fun readFrom(prefs: SharedPreferences): PlayerSettings {
            val modeName = prefs.getString(KEY_COLOR_MODE, ColorSourceMode.ALBUM_ART.name)
            val mode = runCatching { ColorSourceMode.valueOf(modeName ?: "") }
                .getOrDefault(ColorSourceMode.ALBUM_ART)
            val styleName = prefs.getString(KEY_CARD_STYLE, PlayerCardStyle.COMPACT.name)
            val cardStyle = runCatching { PlayerCardStyle.valueOf(styleName ?: "") }
                .getOrDefault(PlayerCardStyle.COMPACT)
            val fallbackName = prefs.getString(KEY_BLUR_FALLBACK_MODE, BlurFallbackMode.DIM.name)
            val blurFallback = runCatching { BlurFallbackMode.valueOf(fallbackName ?: "") }
                .getOrDefault(BlurFallbackMode.DIM)
            val edgeName = prefs.getString(KEY_EDGE_SIDE, EdgeSide.RIGHT.name)
            val edgeSide = runCatching { EdgeSide.valueOf(edgeName ?: "") }
                .getOrDefault(EdgeSide.RIGHT)
            val visName = prefs.getString(KEY_TRIGGER_VISIBILITY, EdgeTriggerVisibility.ALWAYS.name)
            val triggerVisibility = runCatching { EdgeTriggerVisibility.valueOf(visName ?: "") }
                .getOrDefault(EdgeTriggerVisibility.ALWAYS)
            val filterModeName = prefs.getString(KEY_MEDIA_APP_FILTER_MODE, MediaAppFilterMode.ALL.name)
            val filterMode = runCatching { MediaAppFilterMode.valueOf(filterModeName ?: "") }
                .getOrDefault(MediaAppFilterMode.ALL)
            val filteredPkgs = prefs.getStringSet(KEY_FILTERED_MEDIA_PACKAGES, emptySet())
                ?.toSet()
                .orEmpty()
            return PlayerSettings(
                colorSourceMode = mode,
                customAccentArgb = prefs.getInt(KEY_CUSTOM_ACCENT, 0xFFF9B4C7.toInt()),
                customSurfaceArgb = prefs.getInt(KEY_CUSTOM_SURFACE, 0xFF181316.toInt()),
                cardStyle = cardStyle,
                blurRadiusDp = prefs.getInt(KEY_BLUR_RADIUS_DP, 22),
                blurFallbackMode = blurFallback,
                scaleFactor = prefs.getFloat(KEY_SCALE_FACTOR, 1.0f),
                playerVerticalPositionPct = prefs.getInt(KEY_PLAYER_VERTICAL_POS_PCT, -1),
                allowLandscape = prefs.getBoolean(KEY_ALLOW_LANDSCAPE, false),
                edgeSide = edgeSide,
                triggerWidthDp = prefs.getInt(KEY_TRIGGER_WIDTH, 26),
                triggerHeightDp = prefs.getInt(KEY_TRIGGER_HEIGHT, 140),
                triggerBottomOffsetDp = prefs.getInt(KEY_TRIGGER_OFFSET, 96),
                triggerVerticalPositionPct = if (prefs.contains(KEY_TRIGGER_VERTICAL_POS_PCT)) {
                    prefs.getInt(KEY_TRIGGER_VERTICAL_POS_PCT, 18)
                } else if (prefs.contains(KEY_TRIGGER_OFFSET)) {
                    ((prefs.getInt(KEY_TRIGGER_OFFSET, 96).coerceIn(24, 320) - 24) * 100 / 600).coerceIn(0, 100)
                } else {
                    18
                },
                triggerVisibility = triggerVisibility,
                showEdgeIndicator = prefs.getBoolean(KEY_SHOW_EDGE_INDICATOR, false),
                edgeIndicatorAlpha = prefs.getFloat(KEY_EDGE_INDICATOR_ALPHA, 0.54f),
                edgeIndicatorWave = prefs.getBoolean(KEY_EDGE_INDICATOR_WAVE, false),
                autoHideSeconds = prefs.getInt(KEY_AUTO_HIDE_SECONDS, 0),
                hideOnKeyboard = prefs.getBoolean(KEY_HIDE_ON_KEYBOARD, true),
                blockOnLockscreen = prefs.getBoolean(KEY_BLOCK_ON_LOCKSCREEN, false),
                allowOutsideTouchThrough = prefs.getBoolean(KEY_ALLOW_OUTSIDE_TOUCH_THROUGH, true),
                overlayPaused = prefs.getBoolean(KEY_OVERLAY_PAUSED, false),
                mediaAppFilterMode = filterMode,
                filteredMediaPackages = filteredPkgs
            ).sanitized()
        }
    }
}
