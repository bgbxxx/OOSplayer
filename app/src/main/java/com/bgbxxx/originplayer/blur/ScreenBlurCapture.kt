package com.bgbxxx.originplayer.blur

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

object ScreenBlurCapture {

    /**
     * Downscales a fullscreen screenshot and applies a fast 2-pass separable box blur
     * (repeated 3 times to approximate Gaussian blur without deprecated RenderScript).
     */
    fun downscaleAndBlur(
        source: Bitmap,
        downscaleFactor: Int = 6,
        radius: Int = 10,
        passes: Int = 3
    ): Bitmap {
        val factor = downscaleFactor.coerceAtLeast(1)
        val targetW = max(2, source.width / factor)
        val targetH = max(2, source.height / factor)

        val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
        val mutable = if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) {
            scaled
        } else {
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, true)
            if (scaled !== source) scaled.recycle()
            copy
        }

        val r = radius.coerceIn(1, min(targetW, targetH) - 1)
        val pixels = IntArray(targetW * targetH)
        val temp = IntArray(targetW * targetH)
        mutable.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)

        repeat(passes.coerceAtLeast(1)) {
            boxBlurHorizontal(pixels, temp, targetW, targetH, r)
            boxBlurVertical(temp, pixels, targetW, targetH, r)
        }

        mutable.setPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        return mutable
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0

            for (i in -r..r) {
                val c = src[row + i.coerceIn(0, w - 1)]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }

            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or
                    ((rSum / window) shl 16) or
                    ((gSum / window) shl 8) or
                    (bSum / window)

                val outIdx = row + (x - r).coerceIn(0, w - 1)
                val inIdx = row + (x + r + 1).coerceIn(0, w - 1)
                val cOut = src[outIdx]
                val cIn = src[inIdx]

                rSum += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                gSum += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                bSum += (cIn and 0xFF) - (cOut and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = r * 2 + 1
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0

            for (i in -r..r) {
                val c = src[i.coerceIn(0, h - 1) * w + x]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }

            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or
                    ((rSum / window) shl 16) or
                    ((gSum / window) shl 8) or
                    (bSum / window)

                val outIdx = (y - r).coerceIn(0, h - 1) * w + x
                val inIdx = (y + r + 1).coerceIn(0, h - 1) * w + x
                val cOut = src[outIdx]
                val cIn = src[inIdx]

                rSum += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                gSum += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                bSum += (cIn and 0xFF) - (cOut and 0xFF)
            }
        }
    }
}
