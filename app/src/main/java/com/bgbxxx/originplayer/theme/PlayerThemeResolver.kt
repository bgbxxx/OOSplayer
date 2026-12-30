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
    val surfaceArgb: Int = 0xFF181316.toInt(),
    val veilAlpha: Int = 96
)

data class PlayerPalette(
    val surfaceIslandArgb: Int,
    val surfacePillArgb: Int,
    val accentArgb: Int,
    val onAccentArgb: Int,
    val onSurfaceArgb: Int,
    val onSurfaceMutedArgb: Int,
    val veilArgb: Int,
    val veilAlpha: Int = 96
)

object PlayerThemeResolver {

    fun resolve(
        context: Context,
        mode: ColorSourceMode,
        albumArt: Bitmap?,
        custom: CustomColorConfig
    ): PlayerPalette = when (mode) {
        ColorSourceMode.ALBUM_ART -> fromAlbumArt(albumArt, custom.veilAlpha) ?: fromCustom(custom)
        ColorSourceMode.WALLPAPER -> fromWallpaper(context, custom.veilAlpha) ?: fromCustom(custom)
        ColorSourceMode.CUSTOM -> fromCustom(custom)
    }

    private fun fromAlbumArt(bitmap: Bitmap?, veilAlpha: Int): PlayerPalette? {
        if (bitmap == null || bitmap.isRecycled) return null
        return runCatching {
            val softwareCopy = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                null
            }
            val target = softwareCopy ?: bitmap
            try {
                val palette = Palette.from(target).maximumColorCount(16).generate()
                val seedAccent = palette.getLightVibrantColor(
                    palette.getVibrantColor(
                        palette.getLightMutedColor(0xFFF9B4C7.toInt())
                    )
                )
                val darkTint = palette.getDarkMutedColor(
                    palette.getDarkVibrantColor(0xFF181316.toInt())
                )
                buildMd3eDarkPalette(seedAccent, darkTint, veilAlpha)
            } finally {
                softwareCopy?.recycle()
            }
        }.getOrNull()
    }

    private fun fromWallpaper(context: Context, veilAlpha: Int): PlayerPalette? {
        return runCatching {
            val accent = context.getColor(android.R.color.system_accent1_200)
            val surface = context.getColor(android.R.color.system_neutral1_900)
            buildMd3eDarkPalette(accent, surface, veilAlpha)
        }.getOrNull()
    }

    private fun fromCustom(config: CustomColorConfig): PlayerPalette =
        buildMd3eDarkPalette(config.accentArgb, config.surfaceArgb, config.veilAlpha)

    private fun buildMd3eDarkPalette(
        accentArgb: Int,
        baseDarkArgb: Int,
        veilAlpha: Int
    ): PlayerPalette {
        val deepSurface = ColorUtils.blendARGB(0xFF121012.toInt(), baseDarkArgb, 0.28f)
        val pillSurface = ColorUtils.blendARGB(0xFF221E22.toInt(), accentArgb, 0.14f)
        val onAccent = if (ColorUtils.calculateLuminance(accentArgb) > 0.45) {
            0xFF1A1114.toInt()
        } else {
            0xFFF8F2F4.toInt()
        }

        return PlayerPalette(
            surfaceIslandArgb = ColorUtils.setAlphaComponent(deepSurface, 224),
            surfacePillArgb = ColorUtils.setAlphaComponent(pillSurface, 212),
            accentArgb = accentArgb,
            onAccentArgb = onAccent,
            onSurfaceArgb = 0xFFF6EEF0.toInt(),
            onSurfaceMutedArgb = 0xFFBBAEB3.toInt(),
            veilArgb = deepSurface,
            veilAlpha = veilAlpha.coerceIn(0, 220)
        )
    }
}
