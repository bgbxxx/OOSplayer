package com.bgbxxx.originplayer.theme

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette

enum class ColorSourceMode {
    ALBUM_ART,
    WALLPAPER,
    CUSTOM
}

data class CustomColorConfig(
    val accentArgb: Int = 0xFFF9B4C7.toInt(),
    val surfaceArgb: Int = 0xFF181316.toInt()
)

data class PlayerPalette(
    val surfaceIslandArgb: Int,
    val surfacePillArgb: Int,
    val accentArgb: Int,
    val onAccentArgb: Int,
    val onSurfaceArgb: Int,
    val onSurfaceMutedArgb: Int,
    val richSurfaceArgb: Int = surfaceIslandArgb
)

object PlayerThemeResolver {

    private const val MAX_CACHE_ENTRIES = 8
    private const val PALETTE_AREA_PX = 64 * 64
    private const val MIN_ACCENT_LIGHTNESS = 0.62f

    private data class AlbumArtCacheKey(
        val identityHash: Int,
        val generationId: Int,
        val width: Int,
        val height: Int
    )

    private val cacheLock = Any()
    private val artPaletteCache = object : LinkedHashMap<AlbumArtCacheKey, PlayerPalette>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AlbumArtCacheKey, PlayerPalette>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    /**
     * Background-safe cache pre-warmer called from MediaHubService so Frame 0 overlay open
     * hits the LRU palette cache immediately without blocking the Main Thread.
     */
    fun prewarmAlbumArt(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        fromAlbumArt(bitmap)
    }

    fun resolve(
        context: Context,
        mode: ColorSourceMode,
        albumArt: Bitmap?,
        custom: CustomColorConfig
    ): PlayerPalette = when (mode) {
        ColorSourceMode.ALBUM_ART -> fromAlbumArt(albumArt) ?: fromCustom(custom)
        ColorSourceMode.WALLPAPER -> fromWallpaper(context) ?: fromCustom(custom)
        ColorSourceMode.CUSTOM -> fromCustom(custom)
    }

    private fun fromAlbumArt(bitmap: Bitmap?): PlayerPalette? {
        if (bitmap == null || bitmap.isRecycled) return null
        val key = AlbumArtCacheKey(
            identityHash = System.identityHashCode(bitmap),
            generationId = bitmap.generationId,
            width = bitmap.width,
            height = bitmap.height
        )
        synchronized(cacheLock) {
            artPaletteCache[key]?.let { return it }
        }

        val computed = runCatching {
            val softwareCopy = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                null
            }
            val target = softwareCopy ?: bitmap
            try {
                val palette = Palette.from(target)
                    .resizeBitmapArea(PALETTE_AREA_PX)
                    .maximumColorCount(16)
                    .generate()
                val seedAccent = palette.getLightVibrantColor(
                    palette.getVibrantColor(
                        palette.getLightMutedColor(0xFFF9B4C7.toInt())
                    )
                )
                val darkTint = palette.getDarkMutedColor(
                    palette.getDarkVibrantColor(0xFF181316.toInt())
                )
                val richSeed = palette.darkVibrantSwatch?.rgb
                    ?: palette.vibrantSwatch?.rgb
                    ?: palette.dominantSwatch?.rgb
                    ?: palette.darkMutedSwatch?.rgb
                    ?: palette.mutedSwatch?.rgb
                    ?: darkTint
                val richTint = buildRichOriginSurface(richSeed)
                buildMd3eDarkPalette(seedAccent, darkTint, ensureReadableAccent = true, richSurfaceArgb = richTint)
            } finally {
                softwareCopy?.recycle()
            }
        }.getOrNull()

        if (computed != null) {
            synchronized(cacheLock) {
                artPaletteCache[key] = computed
            }
        }
        return computed
    }

    private fun fromWallpaper(context: Context): PlayerPalette? {
        return runCatching {
            val accent = context.getColor(android.R.color.system_accent1_200)
            val surface = context.getColor(android.R.color.system_neutral1_900)
            val richTint = buildRichOriginSurface(accent)
            buildMd3eDarkPalette(accent, surface, ensureReadableAccent = true, richSurfaceArgb = richTint)
        }.getOrNull()
    }

    private fun fromCustom(config: CustomColorConfig): PlayerPalette =
        buildMd3eDarkPalette(
            config.accentArgb,
            config.surfaceArgb,
            ensureReadableAccent = false,
            richSurfaceArgb = ColorUtils.setAlphaComponent(config.surfaceArgb, 255)
        )

    private fun buildRichOriginSurface(seedArgb: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(seedArgb, hsl)
        // Preserve vivid hue (crimson, navy, forest, etc.) while keeping lightness deep & velvety
        if (hsl[1] > 0.08f) {
            hsl[1] = hsl[1].coerceIn(0.32f, 0.84f)
            hsl[2] = hsl[2].coerceIn(0.11f, 0.19f)
        } else {
            hsl[2] = hsl[2].coerceIn(0.09f, 0.15f)
        }
        val deepColor = ColorUtils.HSLToColor(hsl)
        return ColorUtils.setAlphaComponent(
            ColorUtils.blendARGB(0xFF0A090B.toInt(), deepColor, 0.88f),
            255
        )
    }

    private fun liftAccentLightness(colorArgb: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(colorArgb, hsl)
        if (hsl[2] >= MIN_ACCENT_LIGHTNESS) return colorArgb
        hsl[2] = MIN_ACCENT_LIGHTNESS
        if (hsl[1] > 0.72f) hsl[1] = 0.72f
        return ColorUtils.HSLToColor(hsl)
    }

    private fun buildMd3eDarkPalette(
        accentArgb: Int,
        baseDarkArgb: Int,
        ensureReadableAccent: Boolean,
        richSurfaceArgb: Int = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(0xFF121012.toInt(), baseDarkArgb, 0.28f), 255)
    ): PlayerPalette {
        val finalAccent = if (ensureReadableAccent) liftAccentLightness(accentArgb) else accentArgb
        val deepSurface = ColorUtils.blendARGB(0xFF121012.toInt(), baseDarkArgb, 0.28f)
        val pillSurface = ColorUtils.blendARGB(0xFF221E22.toInt(), finalAccent, 0.14f)
        val onAccent = if (ColorUtils.calculateLuminance(finalAccent) > 0.45) {
            0xFF1A1114.toInt()
        } else {
            0xFFF8F2F4.toInt()
        }

        return PlayerPalette(
            surfaceIslandArgb = ColorUtils.setAlphaComponent(deepSurface, 224),
            surfacePillArgb = ColorUtils.setAlphaComponent(pillSurface, 212),
            accentArgb = finalAccent,
            onAccentArgb = onAccent,
            onSurfaceArgb = 0xFFF6EEF0.toInt(),
            onSurfaceMutedArgb = 0xFFBBAEB3.toInt(),
            richSurfaceArgb = ColorUtils.setAlphaComponent(richSurfaceArgb, 255)
        )
    }
}
